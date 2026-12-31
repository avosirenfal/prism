package prism.browser

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import prime.concurrent.Guarded
import prime.concurrent.Published
import prime.coroutines.Attempt
import prime.coroutines.Pool
import prime.coroutines.Runs
import prime.coroutines.Stop
import prime.coroutines.attempted
import prime.coroutines.attemptedHere
import prime.coroutines.endedBy
import prime.keys.Chord
import prime.values.Handle
import prime.window.ClipOffer
import prime.window.SystemClipboard
import prism.desktop.Launched
import prism.desktop.Opening
import prism.desktop.Pressing
import prism.preferences.preferences

/**
 * A browser running (a picker, or an explorer): its states, folded from its first [Step] by the reducer over every
 * input in the order they come, and its effects carried out as each step asks for them. What is asked of the disk,
 * the index, the desktop or the clipboard is done on [io] against [services], and each answer joins the inputs; a
 * request for a window is handed to [requests], the application's; a finish completes [outcome], and tells the finder
 * what was picked. The fold is the only thing that holds a state, and it holds each one only until the next.
 *
 * The searches the search's window asks for as the query is typed are run one at a time, the latest only: one asked
 * for while another runs takes the place of any waiting, and the answer of one overtaken is dropped.
 *
 * The preferences are the user's, every window's: when they change (a place pinned here, or in another window), the
 * sidebar is made again from them, here as everywhere.
 */
@Handle
class Session(
	first: Step,
	private val services: Services,
	private val scope: CoroutineScope,
	private val io: CoroutineDispatcher = Pool.machine.waiting,
	private val clipboard: (String) -> Unit = ::toClipboard,
	private val requests: (Request) -> Unit = {},
	private val clock: () -> Instant = Instant::now,
) {
	/** A session with only a disk and an index: a picker that opens nothing and has nothing pinned. */
	constructor(
		first: Step,
		disk: Disk,
		scope: CoroutineScope,
		io: CoroutineDispatcher = Pool.machine.waiting,
		clipboard: (String) -> Unit = ::toClipboard,
		finder: Finder? = null,
		clock: () -> Instant = Instant::now,
	) : this(first, Services(disk, finder), scope, io, clipboard, {}, clock)

	private val inputs = Channel<Input>(Channel.UNLIMITED)

	/**
	 * The tasks this browser has under way, each stopped by its button and all of them when the browser is closed:
	 * one that begins as it closes is stopped as it begins ([Runs]).
	 */
	private val runs = Runs<Task>()

	// The folders made for this browser, to open a place's entries from: gone when it is.
	private val temps: MutableSet<java.nio.file.Path> = ConcurrentHashMap.newKeySet()
	private val ending = CompletableDeferred<Outcome>()

	// The latest search asked for the window, waiting while one runs: a newer one takes its place, and the same one
	// asked for again (the window opened again) is searched again. Kept for whoever runs them to find when it
	// starts: one asked for before then (a session's first event) would otherwise be asked of nobody.
	private val previews =
		MutableSharedFlow<Effect.Search>(
			replay = 1,
			onBufferOverflow = DROP_OLDEST,
		)

	// The latest run of a text search asked for, and the latest file asked to be shown beside its list: each takes
	// the place of the one before it, which is stopped, or whose answer is dropped.
	private val finds =
		MutableSharedFlow<Effect.FindText>(replay = 1, onBufferOverflow = DROP_OLDEST)
	private val shows =
		MutableSharedFlow<Effect.Preview>(replay = 1, onBufferOverflow = DROP_OLDEST)
	private val filters =
		MutableSharedFlow<Effect.FilterText>(replay = 1, onBufferOverflow = DROP_OLDEST)

	// How the Recents page is to be shown, as this window last asked: kept in the preferences one after another, the
	// latest taking the place of any not yet kept (a slider dragged asks many times over).
	private val views =
		MutableSharedFlow<Effect.KeepRecentsView>(replay = 1, onBufferOverflow = DROP_OLDEST)

	/** How the picker ended, once it has. */
	val outcome: Deferred<Outcome> get() = ending

	// The state as it last was made, for whatever carries out an effect to read: set before the state's effects are
	// begun, and there from the first, which [state] is not while this is being made.
	private val latest = Published(first.state)

	// The folder the window was last in, as far as its accesses were told: a state made in the same folder (its
	// rows read, a row chosen, the folder read again) is no going to it.
	private val wentTo = Published<java.nio.file.Path?>(null)

	val state: StateFlow<BrowserState> =
		inputs
			.receiveAsFlow()
			.runningFold(first) { last, input -> step(last.state, input) }
			.onEach {
				latest.set(it.state)
				went(it.state.folder)
				it.effects.forEach(::perform)
			}.map { it.state }
			.stateIn(scope, SharingStarted.Eagerly, first.state)

	/**
	 * The window is in [folder], where it is in one: told to what counts how much each folder is used, where it
	 * was not in it before (gone to by a click, a path typed, Back or Forward; not a folder read again). Nothing
	 * waits for it: what is told is held and written later ([RecentStore.went]), away from whoever makes the states.
	 */
	private fun went(folder: java.nio.file.Path?) {
		if (folder != null && wentTo.now != folder) {
			val at = clock()

			scope.launch(io) { services.recents.went(folder, at) }
		}
		wentTo.set(folder)
	}

	init {
		val home = first.state.home
		val places = services.desktop?.places

		// The sidebar again whenever what it is made of changes: the preferences, in any window, and the drives, as
		// they are plugged in, mounted and taken away.
		if (places != null)
			scope.launch(io) {
				services.preferences.preferences
					.combine(
						services.volumes.drives,
					) { preferences, drives -> sidebarOf(places, home, preferences, drives) }
					.distinctUntilChanged()
					.collect { inputs.send(Answer.Placed(it)) }
			}

		// The search aliases, as the preferences now define them.
		scope.launch(io) {
			services.preferences.preferences
				.map { it.aliases }
				.distinctUntilChanged()
				.collect { inputs.send(Answer.Aliased(aliasesOf(it))) }
		}

		// How listings look, as the preferences now say: a window takes up what they changed.
		scope.launch(io) {
			services.preferences.preferences
				.map { it.listings }
				.distinctUntilChanged()
				.collect { inputs.send(Answer.Relisted(it)) }
		}

		// Whether thumbnails are shown, as any window last said.
		scope.launch(io) {
			services.preferences.preferences
				.map { it.thumbnails }
				.distinctUntilChanged()
				.collect { inputs.send(Answer.Thumbnailed(it)) }
		}

		// The files on the clipboard, as it changes: copied or cut here, in another window, or in another program.
		scope.launch(io) {
			services.clipboard.clips.collect { inputs.send(Answer.Clipboard(it)) }
		}

		// The sections of the Recents page the user has collapsed, in any window.
		scope.launch(io) {
			services.preferences.preferences
				.map { it.recentsCollapsed }
				.distinctUntilChanged()
				.collect { inputs.send(Answer.RecentsFolded(it)) }
		}

		// How the Recents page is shown, as this window asked: kept, the latest asked for, one after another; and
		// each kept told, with what the preferences then say.
		scope.launch(io) {
			views.collect { asked ->
				try {
					services.preferences.update { copy(recentsView = asked.view) }
				} finally {
					inputs.send(
						Answer.RecentsViewKept(
							asked.ask,
							services.preferences.preferences.value.recentsView,
						),
					)
				}
			}
		}

		// How the Recents page is shown, as any window asked.
		scope.launch(io) {
			services.preferences.preferences
				.map { it.recentsView }
				.distinctUntilChanged()
				.collect { inputs.send(Answer.RecentsViewed(it)) }
		}

		// What the user has hidden from the Recents page, in any window.
		scope.launch(io) {
			services.preferences.preferences
				.map { it.recentsHidden }
				.distinctUntilChanged()
				.collect { hidden ->
					inputs.send(
						Answer.RecentsHid(
							hidden
								.mapTo(HashSet()) {
									java.nio.file.Path
										.of(it)
								}.toPersistentSet(),
						),
					)
				}
		}

		// The user's actions and places, with prism's own, and the terminal chosen: read again whenever what the
		// preferences say of them changes.
		scope.launch(io) {
			services.preferences.preferences
				.map { Triple(it.written to it.disabled, it.menu, it.terminal) }
				.distinctUntilChanged()
				.collect { (acted, menu, terminal) ->
					val (written, disabled) = acted

					inputs.send(
						Answer.Configured(
							// Read for this machine: each action as the first of its ways whose programs are here.
							Actions.read(
								listOf(Actions.SHIPPED, written),
								menu.hidden.toSet(),
								disabled,
								services.environment,
								services.world::installed,
							),
							terminal,
							menu,
						),
					)
				}
		}

		// The folder shown is watched, whichever it is, and what changed in it is read again a moment after it
		// does: a moment, so that many changes made at once (a build writing a thousand files) are one change to
		// what is shown, and then no sooner than a little later, so that a folder written to without pause is not
		// read without pause. What is told meanwhile is gathered, every entry of it.
		scope.launch(io) {
			state.map { it.folder }.distinctUntilChanged().collectLatest { folder ->
				if (folder == null)
					return@collectLatest

				val touched = Channel<Touch>(Channel.UNLIMITED)
				val watch = services.watcher.watch(folder) { touched.trySend(it) }

				try {
					for (first in touched) {
						delay(SETTLES_MILLIS)
						inputs.send(
							Answer.Touched(
								folder,
								generateSequence { touched.tryReceive().getOrNull() }.fold(first, Touch::plus),
							),
						)
						delay(RESTS_MILLIS)
					}
				} finally {
					watch.close()
				}
			}
		}

		// The System page, while it is shown, is read again every few seconds: a drive plugged in, a share mounted, a
		// file system filling up, are seen without asking.
		scope.launch(io) {
			state.map { it.system != null }.distinctUntilChanged().collectLatest { shown ->
				// Read until it is left, or until prism goes wrong reading it: that is said once, not every few seconds.
				while (shown) {
					delay(STORAGE_MILLIS)

					val answer = answerOf(Effect.ReadStorage)

					inputs.send(answer)
					if (answer is Answer.Broke)
						break
				}
			}
		}

		// A browser done with (its window closed) leaves nothing behind it, and nothing running.
		// Done as the browser is cancelled, and not once its work has ended: its work is waiting on those commands.
		// Begun here and now, on no thread but this one, so that it is waiting before anything can cancel the
		// browser: one that had yet to be given a thread when the browser was cancelled would never run.
		scope.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
			try {
				awaitCancellation()
			} finally {
				// Files being moved, copied or deleted too: closing their window is stopping them, and each entry is
				// left where it was or where it was going. What had not started is stopped as it does.
				runs.close()
				withContext(NonCancellable + io) {
					temps.forEach(services.temps::remove)
					// The folders it went to that are not written yet, written.
					services.recents.flush(clock())
				}
			}
		}

		// A folder not read for want of an answer is followed for as long as that is what is shown: whenever what
		// is shown, or what is silent, changes, the one is worked out against the other, and the browser told where
		// they differ; that it is over reads the folder again. Nothing here remembers that anything was silent, so
		// nothing can be left saying so.
		scope.launch {
			combine(
				state.map { (it.listing as? Listing.Unreached)?.why }.distinctUntilChanged(),
				services.reach.standing,
			) { why, standing -> why?.let { it to services.reach.now(it, standing) } }
				.collect {
					it?.let { (was, now) ->
						if (now !=
							was
						)
							inputs.send(Answer.Stood(was, now))
					}
				}
		}

		scope.launch(io) {
			previews.collectLatest { search ->
				val answer = answerOf(search)

				// Overtaken while it ran: a later search's answer is the one wanted.
				ensureActive()
				inputs.send(answer)
			}
		}

		scope.launch(io) {
			shows.collectLatest { show ->
				val answer = answerOf(show)

				ensureActive()
				inputs.send(answer)
			}
		}

		scope.launch(io) {
			filters.collectLatest { filter ->
				val answer = answerOf(filter)

				ensureActive()
				inputs.send(answer)
			}
		}

		// One run of a text search's command at a time: the next asked for stops the one under way, and so does
		// the browser's ending.
		scope.launch(io) {
			finds.collectLatest { find -> find.run?.let { finding(it) } }
		}
	}

	/**
	 * [run]'s command run, a moment after it was asked for (what is typed next takes its place before it starts): the
	 * lines it finds sent in as they come, a few times a second and not line by line, and then how it ended. Cancelled
	 * (another run asked for, or the browser done with), its command is stopped, and nothing more is said of it.
	 */
	private suspend fun finding(run: TextRun) =
		kotlinx.coroutines.coroutineScope {
			delay(TYPING_MILLIS)

			val waiting = Guarded(ArrayList<FileHit>())

			fun flush() {
				val hits =
					waiting.guarded {
						toList().also { clear() }
					}

				if (hits.isNotEmpty())
					inputs.trySend(Answer.TextFound(run, hits.toPersistentList()))
			}

			val sending =
				launch {
					while (true) {
						delay(BATCH_MILLIS)
						flush()
					}
				}

			// Its command is ended with this: by another run asked for, or the browser done with.
			val ending =
				try {
					when (
						val came =
							attempted {
								endedBy(io) { ends ->
									found(
										run,
										services.commands,
										object : Watch {
											override fun started(stop: () -> Unit) = ends(stop)
										},
									) { hit -> waiting.guarded { add(hit) } }
								}
							}
					) {
						is Attempt.Did -> came.value
						is Attempt.Failed -> {
							services.report("Searching for “${run.query}”", came.failure)
							TextEnding.Failed(Fault.of(came.failure).said)
						}
					}
				} finally {
					sending.cancel()
				}

			flush()
			inputs.send(Answer.TextEnded(run, ending))
		}

	/** What the conditions of the user's actions are decided by. */
	val world: World get() = services.world

	/** Whether [a] and [b] are on one volume, as the disk says: what a drop with no key held is told by. */
	fun sameVolume(a: java.nio.file.Path, b: java.nio.file.Path): Boolean =
		services.disk.sameVolume(a, b)

	private companion object {
		/** How long after a folder changes it is read again: long enough for what changes together to have. */
		const val SETTLES_MILLIS = 120L

		/** How long after reading a changed folder before it is read again for changing still. */
		const val RESTS_MILLIS = 400L

		/** How often the System page, while it is shown, is read again. */
		const val STORAGE_MILLIS = 3000L

		/** How long after a text search is asked for its command starts: what is typed meanwhile is searched for instead. */
		const val TYPING_MILLIS = 120L

		/** How often the lines a text search's command has found since are sent in to be shown. */
		const val BATCH_MILLIS = 60L
	}

	/** What the user did, to be folded in after whatever came before it. */
	fun send(event: BrowserEvent) {
		inputs.trySend(event)
	}

	private fun perform(effect: Effect) {
		when (effect) {
			is Effect.Search ->
				if (effect.purpose == Purpose.Preview)
					previews.tryEmit(effect)
				else
					scope.launch(io) { inputs.send(answerOf(effect)) }
			is Effect.Preview -> shows.tryEmit(effect)
			is Effect.FilterText -> filters.tryEmit(effect)
			is Effect.FindText -> finds.tryEmit(effect)
			// What changes the disk is brought to its end whether or not this window is still there to hear of it:
			// closed, the window stops it, and each entry is left where it was or where it was going.
			is Effect.Altering -> {
				val run = begun(effect)

				val done =
					services.unfinished.finished(
						io,
						{ run?.close() },
					) { answered(effect, run) }

				scope.launch { inputs.send(done.await()) }
			}
			// What only asks ends with the window, its command killed.
			is Effect.Asking -> {
				val run = begun(effect)

				scope
					.launch(io) {
						inputs.send(answered(effect, run))
					}.invokeOnCompletion { run?.close() }
			}
			is Effect.Copy -> clipboard(effect.text)
			is Effect.Clip ->
				scope.launch(io) {
					services.carried.set(null)
					services.clipboard.put(effect.clip)
				}
			is Effect.Carry -> services.carried.set(effect.carried)
			// Stopped, where its command has started; asked to be as it does, where it has not.
			is Effect.Stop -> runs.stop(effect.task)
			is Effect.Arrange ->
				scope.launch(io) {
					services.preferences.update { arranging(effect.quick) }
				}
			is Effect.ListDrives ->
				scope.launch(io) {
					services.preferences.update { copy(drives = effect.listing) }
				}
			is Effect.Alias ->
				scope.launch(io) {
					// Added to the aliases as they are now, which a settings window may have changed meanwhile:
					// where it is no longer one among them, they are left as they are.
					services.preferences.update {
						copy(
							aliases =
								(
									aliasAdded(
										aliases,
										effect.name,
										effect.query,
									) ?: aliases
								).toPersistentMap(),
						)
					}
				}
			is Effect.Thumbnail ->
				scope.launch(io) {
					services.preferences.update { copy(thumbnails = effect.shown) }
				}
			is Effect.Rekey ->
				scope.launch(io) {
					services.preferences.update { effect.to.applied(this, since = effect.from) }
				}
			is Effect.FoldSidebar ->
				scope.launch(io) {
					services.preferences.update { foldingSidebar(effect.fold, effect.folded) }
				}
			is Effect.FoldRecents ->
				scope.launch(io) {
					services.preferences.update { folding(effect.section, effect.collapsed) }
				}
			is Effect.KeepRecentsView -> views.tryEmit(effect)
			is Effect.HideRecent ->
				scope.launch(io) {
					services.preferences.update {
						hidingRecent(effect.paths.map { it.toString() }, effect.hidden)
					}
				}
			is Effect.Ask -> requests(effect.request)
			// Begun, it is finished though the window is closed meanwhile: a stick half taken away is no state to leave.
			// But the wait for prism's own work on it, which ends with the window that waits; the volume service
			// finishes by itself what it has begun by then.
			is Effect.Drive ->
				if (effect.pressing == Pressing.Wait) {
					scope.launch(io) {
						val done = services.volumes.perform(effect.act, effect.pressing)

						inputs.send(Answer.Drove(effect.act, done, effect.open))
					}
				} else {
					val done =
						services.unfinished.finished(io) {
							services.volumes.perform(effect.act, effect.pressing)
						}

					scope.launch { inputs.send(Answer.Drove(effect.act, done.await(), effect.open)) }
				}
			is Effect.Stay -> services.volumes.stay(effect.volume)
			is Effect.Finish -> {
				(effect.outcome as? Outcome.Chosen)?.let { chosen ->
					services.finder?.let { scope.launch(io) { it.picked(chosen.paths, clock()) } }

					// A picker answered: what it was answered with is the latest used, by whoever asked (a folder
					// picker's folders, a file picker's files), and where it was picked from was gone to.
					val state = latest.now
					val at = clock()

					scope.launch(io) {
						services.recents.picked(
							chosen.paths,
							state.choosing,
							state.asker?.key,
							at,
							state.offered,
						)
						services.recents.flush(at)
					}
				}
				ending.complete(effect.outcome)
			}
		}
	}

	/** prism went wrong answering [asking]: [failed] said in full, and the answer that there is none. */
	private fun broke(asking: Effect.Asking, failed: Exception): Answer {
		services.report(failingOf(asking), failed)

		return Answer.Broke(asking, Fault.of(failed))
	}

	/** [asking] begun, as a task of this browser's where it is one ([Task.of]): stopped already where that is closed. */
	private fun begun(asking: Effect.Asking): Runs<Task>.Run? =
		Task.of(asking)?.let(runs::begin)

	/** Who is told what [task] writes and how far it has come: this session. */
	private fun watching(task: Task): Watch =
		object : Watch {
			// A listing's output is its entries, which are not for reading; what it writes to standard error is.
			override fun said(line: String, error: Boolean) {
				if (error || task is Task.Running)
					inputs.trySend(Answer.Said(task, line))
			}

			override fun progressed(progress: Progress) {
				inputs.trySend(Answer.Progressed(task, progress))
			}
		}

	/** The answer to [asking] where it is no task: what the browser asks for itself. */
	private suspend fun answerOf(asking: Effect.Asking): Answer = answered(asking, null)

	/**
	 * The answer to [asking], stopped by [run]'s stop where it is a task. What the system refused outright, thrown
	 * past whatever answers (an I/O failure), is that effect's own failure, in the system's words, where it has one
	 * to say it with. Anything else thrown is a mistake of prism's: said in full where prism says what goes wrong,
	 * and answered as that ([Answer.Broke]), never as an answer made up to look like one. Cancelled, it answers
	 * nobody.
	 */
	private suspend fun answered(asking: Effect.Asking, run: Runs<Task>.Run?): Answer =
		when (
			val came =
				attemptedHere {
					services.answer(
						asking,
						run?.stop ?: Stop(),
						run?.let { watching(it.key) } ?: Watch.NONE,
					)
				}
		) {
			is Attempt.Did ->
				came.value.also {
					if (it is Answer.TempMade)
						temps.add(it.folder)

					// A folder's rows, sorted and narrowed as the window now shows a folder's, here where it was read:
					// left to the first time they are drawn, a large folder is sorted on the windows' thread, which
					// draws nothing while it does. The listing keeps them; arranged otherwise by then, it arranges again.
					val read = (it as? Answer.Arrived)?.read as? Listing.Shown

					read?.rows(latest.now.arrangement)?.ready()
				}
			is Attempt.Failed ->
				when (val failed = came.failure) {
					is java.io.IOException, is java.io.UncheckedIOException ->
						refusedOf(asking, failed.message ?: failed.toString()) ?: broke(asking, failed)
					else -> broke(asking, failed)
				}
		}
}

/**
 * What says the system refused [asking], for [why]: the failure each effect that has one answers with. None for an
 * effect whose answer has no way to say so (what it gives back is what was read, or nothing): a failure of one of
 * those is not one prism knows how to tell, and is told as its own mistake.
 */
private fun refusedOf(asking: Effect.Asking, why: String): Answer? =
	when (asking) {
		is Effect.Read -> Answer.Arrived(asking.folder, Listing.Unreadable(why))
		is Effect.Make -> Answer.Changed(asking.change, ChangeResult.Failed(why), asking.doing)
		is Effect.Erase -> Answer.Erased(asking.erasing, why)
		Effect.ReadTrash -> Answer.TrashRead(Listing.Unreadable(why))
		is Effect.Open ->
			Answer.Opened(
				Opening(
					persistentListOf(Launched.Failed(countOf(asking.paths), why)),
					persistentListOf(),
				),
			)
		is Effect.Terminal -> Answer.Started(Launched.Failed("a terminal", why))
		is Effect.ListPlace -> Answer.Listed(asking.placed, PlaceListing.Failed(why))
		is Effect.Run -> Answer.Ran(asking.job, why)
		is Effect.Launch -> Answer.Started(Launched.Failed(asking.job.label, why))
		// With no folder to bring them out into, nothing is opened: the action is let go.
		is Effect.Scratch ->
			Answer.Ran(
				Job(asking.pending.action.label, persistentListOf()),
				why,
			)
		is Effect.Temp ->
			Answer.Ran(
				Job(asking.carried.pending.action.label, persistentListOf()),
				why,
			)
		is Effect.Preview -> Answer.Previewed(asking.ask, Preview.Unshown(why))
		is Effect.FilterText -> Answer.TextFiltered(asking.ask, Reading.Wrong(why))
		is Effect.ListFound -> null
		is Effect.Look, is Effect.Locate, Effect.ReadStorage, is Effect.Search, is Effect.Stat,
		is Effect.ReadEntries,
		is Effect.Order, is Effect.ReadClip, is Effect.ReadPaste, is Effect.ReadRecents,
		-> null
	}

/** [text] on the system's clipboard, where there is one: a picker with no display has none, and copies nothing. */
fun toClipboard(text: String) {
	SystemClipboard.put(ClipOffer.text(text))
}

/**
 * The browser [session] runs, drawn: its state as it changes, and what the user does sent to it; the mouse's buttons
 * ([mouseChords]) bound as the keys are.
 */
@Composable
fun SessionBrowser(
	session: Session,
	modifier: Modifier = Modifier,
	mouseChords: kotlinx.coroutines.flow.Flow<Chord> = kotlinx.coroutines.flow.emptyFlow(),
) {
	val state by session.state.collectAsState()

	CompositionLocalProvider(
		LocalVolumes provides session::sameVolume,
		LocalWorld provides session.world,
	) {
		FileBrowser(state, modifier, mouseChords, session::send)
	}
}
