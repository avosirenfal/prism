package prism.browser

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.ClosedWatchServiceException
import java.nio.file.DirectoryIteratorException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.StandardWatchEventKinds.ENTRY_CREATE
import java.nio.file.StandardWatchEventKinds.ENTRY_DELETE
import java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserDefinedFileAttributeView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.time.Duration
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import prime.concurrent.Guarded
import prime.coroutines.Pool
import prime.coroutines.Stop
import prime.coroutines.endedBy
import prime.coroutines.interruptibly
import prime.coroutines.or
import prime.coroutines.whole
import prime.linux.Helped
import prime.macos.EventStream
import prime.macos.FsFlag
import prime.platform.Os
import prime.values.Value
import prism.desktop.Activation
import prism.desktop.Desktop
import prism.desktop.Drives
import prism.desktop.FileSystem
import prism.desktop.FileTypes
import prism.desktop.Holding
import prism.desktop.Launched
import prism.desktop.MimeType
import prism.desktop.Opening
import prism.desktop.Place
import prism.desktop.Places
import prism.desktop.SessionEnvironment
import prism.desktop.Storage
import prism.desktop.Trash
import prism.desktop.TrashEntry
import prism.desktop.TrashFor
import prism.desktop.Trashed
import prism.desktop.Volumes
import prism.desktop.currentDesktop
import prism.desktop.erased
import prism.desktop.renamed
import prism.index.SearchContext
import prism.index.Searched
import prism.index.search
import prism.preferences.Builtin
import prism.preferences.ColumnId
import prism.preferences.MemoryPreferences
import prism.preferences.Order
import prism.preferences.Pin
import prism.preferences.PreferenceStore
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Spot
import prism.preferences.preferences

/*
 * The one place the picker meets a real file system: a [Disk] reads a folder into rows, with every row's text worked
 * out here, says what is at a typed path, and reads a search's results for their sizes and dates. The reducer never
 * reads anything; whoever runs the picker asks a disk (and a [Finder], for a search) for what an effect wants.
 */

/** What the picker reads its folders and looks up typed paths through. */
interface Disk {
	/**
	 * [folder]'s entries, every one, hidden ones too; or why it cannot be read. [beat] is called as it goes, so that
	 * a folder long in the reading is seen to be getting somewhere, and is not taken for one that will never answer.
	 */
	fun read(folder: Path, beat: () -> Unit = {}): Listing.Read

	/**
	 * The entries [names] of [folder], as each is now: its row, or none for one that is not there. What a folder
	 * that changed is asked, of the entries that did: those are read, and no others.
	 */
	fun entries(folder: Path, names: Set<String>): Map<String, Row?>

	/** What is at each of [paths]. */
	fun look(paths: List<Path>): Map<Path, Found>

	/**
	 * [change] made, and what came of it. A paste ([Change.Pasted]) is not the disk's alone: it is [write]'s.
	 *
	 * A change that may take long (files moved or copied to another volume, trashed, put back) tells [watch] how far
	 * it has come, and is stopped by [stop]: it leaves each entry where it was or where it was going, and answers
	 * with what it did ([ChangeResult.Partly]). Cancelled, it leaves them so too, and answers nobody. A disk that
	 * makes a change all at once has nothing to tell.
	 */
	suspend fun make(
		change: Change,
		stop: Stop = Stop(),
		watch: Watch = Watch.NONE,
	): ChangeResult

	/**
	 * A new file made at [path], holding [bytes]: never over what is there, and there whole or not at all, so that
	 * nothing that watches the folder reads half of it. What undoes it trashes it.
	 */
	fun write(path: Path, bytes: ByteArray): ChangeResult

	/**
	 * [erasing] deleted for good: null where all of it was, or why what came after what was could not be. [watch] is
	 * told how many entries are gone, and [stop] stops it between one and the next: stopped, what was deleted is
	 * gone and the rest is as it was, and nothing is said to have failed.
	 */
	suspend fun erase(
		erasing: Erasing,
		stop: Stop = Stop(),
		watch: Watch = Watch.NONE,
	): String?

	/** Every trash's entries, as rows, in no particular order. */
	fun trash(): Listing.Read

	/** What each of [paths] is on disk now: its size and date, as a row of its folder would show them; or gone. */
	fun stat(paths: List<Path>): List<Stat>

	/**
	 * Whether [a] and [b] are on the same volume, so that moving between them is a rename rather than a copy: what
	 * decides whether files dragged with no key held are moved or copied. Where it cannot be told, they are taken to be.
	 */
	fun sameVolume(a: Path, b: Path): Boolean
}

/** What of a folder changed on disk, as whatever watches it says. */
sealed interface Touch {
	/** These of its entries, by their names: made, taken from it, or written to. */
	data class Entries(
		val names: PersistentSet<String>,
	) : Touch

	/** Something, and the watcher cannot say what (it lost count, or the folder itself is gone): all of it is read. */
	data object Everything : Touch

	/** This and [other] together: everything, where either is; the entries of both, otherwise. */
	operator fun plus(other: Touch): Touch =
		if (this is Entries && other is Entries)
			Entries((names + other.names).toPersistentSet())
		else
			Everything

	companion object {
		/** No entry: what a watcher woken for nothing says, which is told to no one. */
		val NOTHING: Touch = Entries(persistentSetOf())
	}
}

/**
 * What tells a browser that the folder it shows has changed on disk, and which of its entries, so that it reads
 * those again: something made in it, taken from it, or written to. How a platform says so is its own (inotify on
 * Linux, through the JVM here; FSEvents and the USN journal elsewhere); a browser only asks to be told.
 */
fun interface FolderWatcher {
	/** [changed] called, on some thread, whenever what [folder] holds changes, until what this gives is closed. */
	fun watch(folder: Path, changed: (Touch) -> Unit): AutoCloseable

	companion object {
		/** Nothing watched: a browser that reads a folder when it is asked to, and not otherwise. */
		val NONE = FolderWatcher { _, _ -> AutoCloseable {} }

		/** The platform's own: FSEvents on a Mac, where the JVM's watch service only polls; the JVM's elsewhere. */
		val SYSTEM: FolderWatcher get() =
			if (Os.current ==
				Os.MacOS
			)
				FsEventsFolderWatcher
			else
				JvmFolderWatcher
	}
}

/**
 * Folders watched through FSEvents, on a Mac: a stream for each folder watched, saying the entries made, removed,
 * renamed or written in it at once (where the JVM's watch service would look every ten seconds). A stream says what
 * happens under the folder too, which a listing of the folder does not show and is left out; where the stream says
 * to read the folder again, or the folder itself changed, the whole folder is.
 */
object FsEventsFolderWatcher : FolderWatcher {
	override fun watch(folder: Path, changed: (Touch) -> Unit): AutoCloseable {
		// FSEvents says a path as it really is (/private/var, of /var): the folder is compared as it really is too.
		val real =
			try {
				folder.toRealPath()
			} catch (gone: IOException) {
				return AutoCloseable {}
			}

		return EventStream.start(listOf(real), latency = LATENCY, failed = {}) { events ->
			val touch =
				events.fold(Touch.NOTHING) { touch, event ->
					when {
						event.path == real || FsFlag.MustScanSubDirs in event.flags -> Touch.Everything
						event.path.parent == real ->
							touch +
								Touch.Entries(setOf(event.path.fileName.toString()).toPersistentSet())
						else -> touch
					}
				}

			if (touch != Touch.NOTHING)
				changed(touch)
		} ?: AutoCloseable {}
	}

	/** How long a burst of changes is gathered into one, in seconds: a moment, as the browser waits a moment itself. */
	private const val LATENCY = 0.05
}

/**
 * Folders watched through the JVM's watch service, which is the platform's own where the JVM has one (inotify on
 * Linux, ReadDirectoryChangesW on Windows) and polling where it has not. One service, and one thread reading it, for
 * every folder watched; a folder watched by several browsers is watched once.
 */
object JvmFolderWatcher : FolderWatcher {
	/** Who is told of each folder watched: reached by whoever watches or lets go, and by the thread that reads. */
	private val watched = Guarded(HashMap<WatchKey, MutableList<(Touch) -> Unit>>())

	private val service: WatchService by lazy {
		FileSystems.getDefault().newWatchService().also { service ->
			Thread({ read(service) }, "prism-folders").apply {
				isDaemon = true
				start()
			}
		}
	}

	override fun watch(folder: Path, changed: (Touch) -> Unit): AutoCloseable {
		val key =
			try {
				folder.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
			} catch (failed: IOException) {
				return AutoCloseable {}
			} catch (unsupported: UnsupportedOperationException) {
				return AutoCloseable {}
			}

		watched.guarded { getOrPut(key, ::ArrayList).add(changed) }

		return AutoCloseable {
			watched.guarded {
				this[key]?.let { told ->
					told.remove(changed)
					// The last to watch it lets go of the folder itself.
					if (told.isEmpty()) {
						remove(key)
						key.cancel()
					}
				}
			}
		}
	}

	private fun read(service: WatchService) {
		try {
			while (true) {
				val key = service.take()

				// What each event is of is the entry's name; one of none is the service saying it lost count.
				val touch =
					key
						.pollEvents()
						.map { event ->
							(event.context() as? Path)
								?.let { Touch.Entries(setOf(it.toString()).toPersistentSet()) }
								?: Touch.Everything
						}.fold(Touch.NOTHING, Touch::plus)

				val told = watched.guarded { this[key]?.toList().orEmpty() }
				// A folder that is gone is watched no longer; whoever watched it is told it changed, all of it.
				val gone = !key.reset()

				if (gone)
					watched.guarded { remove(key) }

				val said =
					if (gone)
						Touch.Everything
					else
						touch

				if (said != Touch.NOTHING)
					told.forEach { it(said) }
			}
		} catch (closed: ClosedWatchServiceException) {
			// The service is closed: nothing more is watched.
		} catch (stopped: InterruptedException) {
			// Stopped: nothing more is read.
		}
	}
}

/**
 * What a browser's effects are carried out against: the [disk], the index it searches ([finder]), the [desktop] it opens
 * files and starts terminals on, the [clipboard] files are copied to, and the user's [preferences]. Without a desktop,
 * nothing can be opened, and is said not to be.
 */
data class Services(
	val disk: Disk,
	val finder: Finder? = null,
	val desktop: Desktop? = null,
	val clipboard: FileClipboard = MemoryFileClipboard(),
	val preferences: PreferenceStore = MemoryPreferences(),
	/** What runs the commands that are waited for: a place's listing, an action's watched command. */
	val commands: Commands = ProcessCommands,
	/** The home folder, which a command is run in where nothing says where. */
	val home: Path = Path(System.getProperty("user.home")),
	/**
	 * The entries of a place copied last, in any window these services are given to: what a paste then brings out. Let
	 * go of when files are copied instead.
	 */
	val carried: AtomicReference<Carried?> = AtomicReference(null),
	/** The folders made for a while, which are removed when they are done with. */
	val temps: Temps = SHARED_TEMPS,
	/** What is being done to the disk that outlives the window that asked for it. */
	val unfinished: Unfinished = Unfinished.SHARED,
	/** What the disk is asked through, wherever it may never answer. */
	val reach: Reach = Reach.SHARED,
	/** What says the folder shown has changed on disk; nothing does, unless whoever runs the browser gives one. */
	val watcher: FolderWatcher = FolderWatcher.NONE,
	/**
	 * Where what goes wrong that should not have is said, with what was being done: standard error, unless told
	 * otherwise. What a window shows of it is a line; this is the whole of it.
	 */
	val report: (String, Throwable) -> Unit = { doing, failure ->
		System.err.println("prism: $doing failed: ${failure.stackTraceToString().trimEnd()}")
	},
	/** The folders pickers were lately answered from: in memory alone, unless whoever runs the browser keeps a file. */
	val recents: RecentStore = MemoryRecents(),
	/** What time it is: when a picker was answered, and what "5 minutes ago" is counted from. */
	val clock: () -> java.time.Instant = java.time.Instant::now,
	/** What prism's environment names: which editor is the user's, where the preferences say none. */
	val environment: (String) -> String? = SessionEnvironment::get,
	/**
	 * What conditions are decided by, and which editor is found where none is said: the desktop's types, the `PATH`,
	 * and the disk.
	 */
	val world: World = SystemWorld(home, desktop?.types),
)

/**
 * The world as this machine has it: types as the desktop names them, programs where [which] finds them (on the user's
 * session's `PATH`, which on a Mac is not prism's own), and what is on disk.
 */
class SystemWorld(
	override val home: Path,
	private val types: FileTypes?,
	private val which: (String) -> Path? = SessionEnvironment::which,
) : World {
	private val found = ConcurrentHashMap<String, Boolean>()

	override fun lineage(thing: Thing): List<String> =
		when {
			thing.kind == ThingKind.Folder -> listOf(MimeType.FOLDER.name)
			types == null -> emptyList()
			else ->
				prime.coroutines
					.attempted {
						// An entry of a place has only its name to tell its type by.
						types
							.lineage(types.of(thing.path ?: Path("/nowhere").resolve(thing.name)))
							.map { it.name }
					}.or { emptyList() }
		}

	override fun installed(program: String): Boolean =
		found.getOrPut(program) {
			which(program) !=
				null
		}

	override fun exists(path: Path): Boolean = Files.exists(path)
}

/**
 * What was on the clipboard written as [change] asks, from what was read of it as the paste was asked for: what the
 * clipboard holds now may be something else, and is not read.
 */
private fun Services.pasted(change: Change.Pasted): ChangeResult =
	change.format.made(change.held)?.let { disk.write(change.path, it) }
		?: ChangeResult.Failed(
			"The clipboard did not give what “${change.path.fileName}” was to be made from " +
				"(${change.format.kind.label.lowercase()}), or gave only part of it.",
		)

/**
 * What is done to the disk and brought to an end whether or not the window that asked for it is still there: a file
 * being written is written, and files being carried or deleted as their window closes, which stops them, are left
 * each where it was or where it was going before anything else happens. The process that has the windows waits for
 * [none] before it ends.
 */
class Unfinished {
	private val scope = CoroutineScope(SupervisorJob())
	private val count = MutableStateFlow(0)

	/** Whether nothing is being done. */
	val none: Flow<Boolean> = count.map { it == 0 }

	/** [work] done on [dispatcher], to its end: what waits for it may stop waiting, and it is done all the same. */
	fun <T> finished(
		dispatcher: CoroutineDispatcher,
		over: () -> Unit = {},
		work: suspend () -> T,
	): Deferred<T> {
		count.update { it + 1 }

		// Counted until it is over, however it comes to be: a coroutine cancelled before it began runs no finally.
		return scope.async(dispatcher) { work() }.also {
			it.invokeOnCompletion {
				over()
				count.update { it - 1 }
			}
		}
	}

	/** Everything still being done cancelled: each entry is left where it was or where it was going. */
	fun abandon() = scope.coroutineContext.cancelChildren()

	/** Whether all of it came to its end, waited for [within] at most. */
	suspend fun settled(within: Duration): Boolean =
		withTimeoutOrNull(within) { none.first { it } } != null

	/**
	 * All of it ended now, as prism ends: cancelled, and waited for [within] at most while it leaves each thing whole
	 * (the half of a file removed). Whether it did.
	 */
	suspend fun ended(within: Duration): Boolean {
		abandon()

		return settled(within)
	}

	companion object {
		/** This process's, every window's. */
		val SHARED: Unfinished = Unfinished()
	}
}

/** How many entries of a folder on another machine are asked about at once: what a share that has gone holds, at most. */
private const val REMOTE_AT_ONCE = 8

/** The temporary folders of this process, made once: every window's, and removed when prism ends. */
private val SHARED_TEMPS: Temps by lazy { Temps() }

/** What [search] finds in the place it says to search, with the search the index of the disk is given. */
private fun findingIn(tree: PlaceTree, search: Effect.Search): Finding =
	when (val found = tree.index.search(search.query, SearchContext(home = Path("/")))) {
		is Searched.Found -> Finding.Matched(search.text, Matches(found.results, tree))
		is Searched.Refused -> Finding.Refused(search.text, found.why)
	}

/**
 * The answer to [asking], from these. What is a task ([Task.of]: a command waited for, files carried or deleted) is
 * watched by [watch], which is told how to stop it, how far it has come, and what it writes.
 */
suspend fun Services.answer(
	asking: Effect.Asking,
	stop: Stop = Stop(),
	watch: Watch = Watch.NONE,
): Answer =
	when (asking) {
		is Effect.Read ->
			Answer.Arrived(
				asking.folder,
				when (val read = reach.read(asking.folder) { disk.read(asking.folder, it::beat) }) {
					is Reach.Asked.Did -> read.value
					is Reach.Asked.Not -> Listing.Unreached(read.why)
				},
			)
		is Effect.Look ->
			Answer.Looked(
				asking.lookup,
				asking.lookup.paths
					.zip(looked(asking.lookup.paths))
					.toMap()
					.toPersistentMap(),
			)
		is Effect.Locate ->
			Answer.Located(
				asking.text,
				asking.path,
				looked(listOf(asking.path)).single(),
			)
		is Effect.Make ->
			Answer.Changed(
				asking.change,
				held(
					asking.change.touched,
					Task.whatOf(asking.change),
					stop,
					ChangeResult::Failed,
				) { hold ->
					reached(asking.change.touched, ChangeResult::Failed) {
						when (val change = asking.change) {
							is Change.Pasted -> pasted(change)
							else ->
								disk.make(change, stop, watch.telling(hold))
						}
					}
				},
				asking.doing,
			)
		is Effect.Erase ->
			Answer.Erased(
				asking.erasing,
				Task.Deleting(asking.erasing).let { task ->
					held(asking.erasing.touched, task.what, stop, { it }) { hold ->
						reached(asking.erasing.touched, { it }) {
							disk.erase(asking.erasing, stop, watch.telling(hold))
						}
					}
				},
			)
		Effect.ReadTrash ->
			Answer.TrashRead(
				when (val read = reach.read(TRASH) { disk.trash() }) {
					is Reach.Asked.Did -> read.value
					is Reach.Asked.Not -> Listing.Unreached(read.why)
				},
			)
		is Effect.ReadRecents -> Answer.RecentsRead(recentPage(asking))
		Effect.ReadStorage ->
			Answer.StorageRead(desktop?.storage?.read() ?: Storage(persistentListOf()))
		is Effect.Search ->
			Answer.Searched(
				asking.within?.let { findingIn(it, asking) } ?: finder.findingOf(asking),
				asking.purpose,
			)
		is Effect.ReadEntries ->
			Answer.EntriesRead(
				asking.folder,
				// Not answered, nothing is said of them: they are as they were shown.
				when (
					val read =
						reach.read(asking.folder) {
							disk.entries(asking.folder, asking.names)
						}
				) {
					is Reach.Asked.Did -> read.value
					is Reach.Asked.Not -> emptyMap()
				}.toPersistentMap(),
			)
		is Effect.Stat ->
			Answer.Stated(
				asking.matches,
				asking.ranks,
				(
					if (asking.matches.tree != null)
						asking.ranks.map(asking.matches::listedStat)
					else
						// What is on a share that is not answering stays asked for, which is what it is.
						reach.readEach(
							asking.ranks.map(asking.matches::pathOf),
							{ it },
							{ _, _ -> Stat.Asked },
						) { paths, _ -> disk.stat(paths) }
				).toPersistentList(),
			)
		is Effect.Order ->
			Answer.Ordered(
				asking.matches,
				asking.column,
				asking.matches.orderedBy(asking.column, Stats.none(asking.matches.size)),
			)
		is Effect.Open -> {
			val edit = asking.edit

			// A line to edit: the file's application told it, where it is an editor prism knows how to tell.
			val told =
				edit?.let {
					asking.paths
						.singleOrNull()
						?.let { path -> desktop?.let { it.applications.defaultFor(it.types.of(path)) } }
						?.let { Editor.told(it, world::exists) }
						?.launch(EDITOR_LABEL, edit.filling, edit.folder)
				}

			if (told != null)
				return Answer.Started(launched(told.job, told.terminal))

			val opening =
				desktop?.let { desktop ->
					val now = preferences.preferences.value

					// On Linux, in a new window of the application's, where the preferences say so of the file's type.
					desktop.open(asking.paths, now.terminal) { type ->
						Os.current == Os.Linux &&
							now.linux.newInstanceFor(desktop.types.lineage(type).map { it.name })
					}
				} ?: Opening(persistentListOf(), asking.paths.toPersistentList())

			edit
				?.otherwise
				?.takeIf { opening.unopened.isNotEmpty() }
				?.let { Answer.Started(launched(it.job, it.terminal)) }
				?: Answer.Opened(opening)
		}
		is Effect.Terminal ->
			Answer.Started(
				desktop?.launcher?.terminal(asking.folder, preferences.preferences.value.terminal)
					?: Launched.Failed("a terminal", "No desktop session is available."),
			)
		is Effect.ReadClip -> Answer.Clipped(asking.into, clipboard.read(), carried.get())
		is Effect.ReadPaste -> Answer.PasteRead(asking.into, ClipContents.of(clipboard.reader))
		is Effect.ListPlace ->
			Answer.Listed(
				asking.placed,
				killed(stop, watch) { listingOf(asking.placed, commands, home, it) },
			)
		// Each command waited for in turn; the first that fails ends them, and is why.
		// The folder made for them to work in goes when they end, however they do.
		// Held for as long as they run are the volumes they work in and what they are given: a command writes where
		// it likes, and those are the places prism knows it was sent to.
		is Effect.Run ->
			try {
				Answer.Ran(
					asking.job,
					held(asking.job.touched, asking.job.label, stop, { it }) {
						asking.job.invocations.firstNotNullOfOrNull { invocation ->
							killed(stop, watch) { commands.run(invocation, it) }
								.takeUnless { it.worked }
								?.why
						}
							// What they made is brought to where it is wanted, once they have all worked.
							?: asking.job.bring?.let(::delivered)
					},
				)
			} finally {
				asking.job.scratch?.let(temps::remove)
			}
		is Effect.Launch -> Answer.Started(launched(asking.job, asking.terminal))
		is Effect.Temp -> Answer.TempMade(temps.make(), asking.carried)
		is Effect.Scratch -> Answer.ScratchMade(temps.make(), asking.pending)
		is Effect.Preview ->
			Answer.Previewed(
				asking.ask,
				when (val read = reach.read(asking.ask.path) { previewOf(asking.ask, commands) }) {
					is Reach.Asked.Did -> read.value
					is Reach.Asked.Not -> Preview.Unshown(saidOf(read.why).first)
				},
			)
		is Effect.FilterText -> Answer.TextFiltered(asking.ask, filtered(asking.ask))
		is Effect.ListFound ->
			found(asking.ask).let { (tree, finding) ->
				Answer.FoundListed(asking.ask, tree, finding)
			}
	}

/** [job]'s commands started on the desktop, each a process of its own, or in a terminal: the first that fails, or the last. */
private fun Services.launched(job: Job, terminal: Boolean): Launched {
	val launcher =
		desktop?.launcher
			?: return Launched.Failed(job.label, "No desktop session is available.")

	val started =
		job.invocations.map { invocation ->
			// A process started detached is not prism's to give an environment: `env` gives it its values.
			val words =
				if (invocation.environment.isEmpty())
					invocation.words
				else
					listOf("env") + invocation.environment.map { (name, value) -> "$name=$value" } +
						invocation.words

			if (terminal)
				launcher.inTerminal(words, invocation.folder, preferences.preferences.value.terminal)
			else
				launcher.run(words, invocation.folder)
		}

	return started.firstOrNull { it is Launched.Failed } ?: started.lastOrNull()
		?: Launched.Failed(job.label, "The action has no command to run.")
}

/** The answer to [asking], from this disk, and from [finder] for a search. */
fun Disk.answer(asking: Effect.Asking, finder: Finder? = null): Answer =
	runBlocking { Services(this@answer, finder).answer(asking) }

/** What [search] finds through this finder; refused where there is none. */
fun Finder?.findingOf(search: Effect.Search): Finding =
	when (val found = this?.find(search.query)) {
		null -> Finding.Refused(search.text, BrowserState.NO_INDEX)
		is Searched.Found -> Finding.Matched(search.text, Matches(found.results))
		is Searched.Refused -> Finding.Refused(search.text, found.why)
	}

/**
 * [work] done with every volume one of [paths] is on held for it ([doing] says what, to whoever asks why a drive
 * cannot leave): nothing is taken away from under it. Not begun at all, and [refused] with why, where one of them is
 * being taken away or formatted this moment.
 */

/**
 * [work], which waits on a command, done where a stop ([asked]) or a cancellation kills the command: it is given
 * who watches it, which the command tells how to end it. Stopped, it answers as the command ended; cancelled,
 * nobody is answered.
 */
private suspend fun <T> killed(asked: Stop, watch: Watch, work: (Watch) -> T): T =
	endedBy(Pool.machine.waiting) { ends ->
		val calling = AtomicReference<AutoCloseable?>(null)

		try {
			work(
				object : Watch by watch {
					override fun started(stop: () -> Unit) {
						ends(stop)
						calling.getAndSet(asked.whenAsked(stop))?.close()
					}
				},
			)
		} finally {
			calling.get()?.close()
		}
	}

/**
 * What the trash is asked through, there being no one folder it is: read, it asks every volume that has one, and
 * says so under this name where one of them does not answer.
 */
private val TRASH: Path = Path("Trash")

/** What is at each of [paths], asked through what each is on; nothing, as far as is known, where that is silent. */
private suspend fun Services.looked(paths: List<Path>): List<Found> =
	reach.readEach(paths, { it }, { _, _ -> Found.Nothing(inFolder = false) }) { these, _ ->
		disk.look(these).let { found ->
			these.map { found[it] ?: Found.Nothing(inFolder = false) }
		}
	}

/** [work], which changes what is at [paths], done; or [refused], with why, where what one is on is not answering. */
private suspend fun <T> Services.reached(
	paths: List<Path>,
	refused: (String) -> T,
	work: suspend () -> T,
): T =
	when (val asked = reach.changing(paths, work)) {
		is Reach.Asked.Did -> asked.value
		is Reach.Asked.Not -> refused(saidOf(asked.why).first)
	}

/**
 * [work] done under a hold on every volume one of [paths] is on, as work called [what] that [stop] ends early; or
 * [refused], with why, where one of them is leaving. Whatever prism does to the disk is done through here.
 */
private inline fun <T> Services.held(
	paths: List<Path>,
	what: String,
	stop: Stop,
	refused: (String) -> T,
	work: (Holding.Held) -> T,
): T =
	when (val hold = volumes.hold(paths, what, stop::stop)) {
		is Holding.Refused -> refused(hold.why)
		is Holding.Held -> hold.use { work(hold) }
	}

/** [this], with whoever waits for a volume [hold] is on told how much is left as well. */
private fun Watch.telling(hold: Holding.Held): Watch =
	object : Watch by this {
		override fun progressed(progress: Progress) {
			(progress as? Progress.Along)?.let { hold.tell(it.left) }
			this@telling.progressed(progress)
		}
	}

/**
 * Where [this] job's commands are known to work: the folder each runs in, every word given one that is a place,
 * and where what they make is brought.
 */
private val Job.touched: List<Path>
	get() =
		invocations.flatMap { invocation ->
			listOf(invocation.folder) +
				invocation.words.filter { it.startsWith("/") }.map(Path::of)
		} + listOfNotNull(bring?.into)

/** Every path [this] change reads or writes: what the volumes they are on are held for while it is made. */
private val Change.touched: List<Path>
	get() =
		when (this) {
			is Change.Rename -> listOf(from, to)
			is Change.Trash -> paths
			is Change.PutBack -> originals
			is Change.MakeFolder -> listOf(path)
			is Change.RemoveFolder -> listOf(path)
			is Change.MakeFile -> listOf(path)
			is Change.RemoveFile -> listOf(path)
			is Change.Pasted -> listOf(path)
			// A path is itself a list of its names: added to a list as one path, it is given as a list of one.
			is Change.Copy -> sources + listOf(into)
			is Change.Link -> sources + listOf(into)
			is Change.Move -> sources + listOf(into)
			is Change.Relocate -> moves.flatMap { listOf(it.from, it.to) }
		}

private val Erasing.touched: List<Path>
	get() =
		when (this) {
			is Erasing.Files -> paths
			is Erasing.FromTrash -> entries.map { it.original }
			// The whole trash: every trash there is, which no one drive stands for.
			Erasing.Everything -> emptyList()
		}

/** The file system through the JVM, with [trash], the user's trashes. */
class JvmDisk(
	private val trash: Trash = Trash.ofUser(),
	/**
	 * Whether what is written to the volume a path is on is made to reach it as it is written, and not left in memory
	 * for the system to write when it will: so of a drive that may be pulled out. How far a copy has come is then how
	 * much is on the drive, and taking the drive away afterwards has nothing left to wait for.
	 */
	private val flushed: (Path) -> Boolean = { false },
	/** What the volume a folder is on has room for: the system's word, unless a test has no small volume to fill. */
	private val room: (Path) -> Room? = ::roomAt,
	/** How often, in nanoseconds, whoever watches work is told how far it has come: a test is told of every step. */
	private val told: Long = Going.TOLD_EVERY,
	/**
	 * How many entries are at a path and under it, where something knows without reading the disk (an index kept as
	 * the disk changes): what says how much there is to delete at once. Only ever shown; null where nothing knows.
	 */
	private val known: (Path) -> Int? = { null },
	/** The threads its work waits on the system on. */
	private val on: CoroutineDispatcher = Pool.machine.waiting,
	/**
	 * Who helps ask about a large folder's entries. One of this machine's disks is asked by the threads that compute,
	 * as many with the one that asked as there are of those, since entries in memory are work and not waiting. One on
	 * another machine is asked by threads that wait, [REMOTE_AT_ONCE] at once, each entry being a trip there and back.
	 */
	private val helped: (Path) -> Helped? = { folder ->
		if (Reach.SHARED.laneOf(folder) is Lane.Mount)
			Helped(Pool.machine.waiting.asExecutor(), REMOTE_AT_ONCE)
		else
			Helped(Pool.machine.compute.asExecutor(), Pool.machine.threads)
	},
	/**
	 * How an entry is renamed from one path to another, which the system refuses between volumes
	 * ([AtomicMoveNotSupportedException]): the system's own, unless a test has no second volume to move to.
	 */
	private val rename: (Path, Path) -> Path = ::renamed,
) : Disk {
	override fun read(folder: Path, beat: () -> Unit): Listing.Read =
		listingOf(folder, beat, helped(folder))

	override fun entries(folder: Path, names: Set<String>): Map<String, Row?> =
		entriesOf(folder, names)

	override fun look(paths: List<Path>): Map<Path, Found> = paths.associateWith(::foundAt)

	/**
	 * [change] made, answered with what undoes it. An entry trashed is put back from where the trash keeps it; trashing
	 * several stops at the first that fails, and what was trashed before it is still put back by the undo. Entries
	 * moved or copied go one after another ([Hauling]), until one fails or [watch] stops them.
	 */
	override suspend fun make(change: Change, stop: Stop, watch: Watch): ChangeResult =
		withContext(on) { made(change, Going(stop, watch, told)) }

	private suspend fun made(change: Change, stop: Going): ChangeResult =
		when (change) {
			is Change.Trash -> trashed(change.paths, stop)
			// Each put back in turn; what trashes again those that were is what undoes it, stopped part of the way too.
			is Change.PutBack ->
				stop.each(change.entries.withIndex().toList(), Change::Trash) { (index, entry) ->
					stop.tell { Progress.Counted(index, change.entries.size, entry.name) }
					// Told of, it is not begun where that was when it was stopped.
					if (stop.stopped)
						null
					else
						whole { trash.putBack(entry) }
				}
			// What undoes copies is trashing them, which can be undone in turn.
			is Change.Copy ->
				Hauling(change.sources, stop, rename, flushed, room).fitting(
					mapOf(change.into to change.sources.filterNot { cloned(it, change.into) }),
				) {
					each(Change::Trash) { source ->
						refuseInto(source, change.into)
						change.into.resolve(freeName(change.into, source.fileName.toString())).takeIf {
							copied(source, it)
						}
					}
				}
			// Only what goes to another volume is copied there, and is what there must be room for.
			is Change.Move ->
				change.sources.filter { it.parent != change.into }.let { sources ->
					Hauling(sources, stop, rename, flushed, room)
						.fitting(mapOf(change.into to sources.filterNot { sameVolume(it, change.into) })) {
							each(::relocating) { source ->
								refuseInto(source, change.into)
								moved(
									source,
									change.into.resolve(freeName(change.into, source.fileName.toString())),
								)
							}
						}
				}
			is Change.Relocate -> {
				val to = change.moves.associate { it.from to it.to }

				val crossing =
					change.moves
						.filterNot { sameVolume(it.from, it.to) }
						.groupBy({ it.to.parent ?: it.to }, { it.from })

				Hauling(change.moves.map { it.from }, stop, rename, flushed, room).fitting(crossing) {
					each(::relocating) { moved(it, to.getValue(it)) }
				}
			}
			is Change.Rename, is Change.MakeFolder, is Change.RemoveFolder,
			is Change.MakeFile, is Change.Pasted, is Change.RemoveFile, is Change.Link,
			->
				attempted {
					when (change) {
						// Never over what is there: the JVM refuses to move onto an existing entry without being told to.
						is Change.Rename ->
							Change.Rename(
								try {
									renamed(change.from, change.to)
								} catch (apart: AtomicMoveNotSupportedException) {
									// A name on another volume is a move there, which the JVM makes, never over either.
									Files.move(change.from, change.to)
								},
								change.from,
							)
						is Change.MakeFolder -> Change.RemoveFolder(Files.createDirectory(change.path))
						// Only an empty folder: what is in it would be lost, and an undo should lose nothing.
						is Change.RemoveFolder -> Change.MakeFolder(change.path.also(Files::delete))
						is Change.MakeFile -> Change.RemoveFile(Files.createFile(change.path))
						// Answered apart, by write: what is written is the clipboard's, which the disk does not read.
						is Change.Pasted -> error("written apart")
						// Only an empty file: what was written into it since would be lost.
						is Change.RemoveFile -> {
							if (Files.size(change.path) != 0L)
								throw IOException("“${change.path.fileName}” is no longer empty.")
							Files.delete(change.path)
							Change.MakeFile(change.path)
						}
						// What undoes links is trashing them, as it is of copies.
						is Change.Link ->
							Change.Trash(
								change.sources
									.map {
										linked(it, change.into)
									}.toPersistentList(),
							)
					}
				}
		}

	/**
	 * [paths] moved each to its drive's trash, in turn, until one fails or [stop] stops it; those on a drive with no
	 * trash left as they are, and said so, for the user to say whether to delete them for good. What was moved before
	 * a failure, or before it was stopped, is still put back by the undo; stopped, nothing more is asked.
	 */
	private suspend fun trashed(paths: List<Path>, stop: Going): ChangeResult {
		val wheres = paths.map { it to trash.whereFor(it) }
		val going = wheres.filter { it.second is TrashFor.In<*> }.map { it.first }

		val gone =
			stop.through(going.withIndex().toList()) { (index, path) ->
				stop.tell {
					Progress.Counted(
						index,
						going.size,
						path.fileName?.toString() ?: "$path",
					)
				}
				if (stop.stopped)
					null
				else
					whole { trash.put(path) }
			}

		val undo = Change.PutBack(gone.went)

		return when (val ended = gone.ended) {
			Going.Ended.Stopped ->
				ChangeResult.Partly(
					undo.takeIf {
						gone.went.isNotEmpty()
					},
					null,
				)
			null, is Going.Ended.Failed ->
				ChangeResult.Trashed(
					undo,
					wheres
						.mapNotNull { (path, where) ->
							(where as? TrashFor.Nowhere)?.let { Untrashable(path, it.why) }
						}.toPersistentList(),
					ended?.why,
				)
		}
	}

	override fun write(path: Path, bytes: ByteArray): ChangeResult =
		attempted {
			// Written beside under a name of its own, then given its name: a link is made only where nothing has the
			// name, and a volume with no links (FAT) moves it, which does not replace either.
			val beside = path.resolveSibling(".${path.fileName}.${System.nanoTime()}.part")

			try {
				Files.write(beside, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
				try {
					Files.createLink(path, beside)
				} catch (unlinked: UnsupportedOperationException) {
					Files.move(beside, path)
				} catch (unlinked: java.nio.file.FileSystemException) {
					if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
						throw unlinked
					Files.move(beside, path)
				}
			} finally {
				Files.deleteIfExists(beside)
			}
			Change.Trash(persistentListOf(path))
		}

	/**
	 * What [erasing] names deleted, one after another, each with all it holds: how much there is said first, so that
	 * how many are gone is a share of all of them, and asked before each entry whether to go on.
	 */
	override suspend fun erase(erasing: Erasing, stop: Stop, watch: Watch): String? =
		withContext(on) {
			val going = Going(stop, watch, told)

			val doomed =
				when (erasing) {
					is Erasing.Files -> erasing.paths.map(::Doomed)
					is Erasing.FromTrash -> erasing.entries.map(::doomed)
					Erasing.Everything -> trash.entries().map { doomed(it.trashed) }
				}

			// How much there is: as the index has it, at once, where it has all of it; else counted from the disk.
			// Stopped while it is counted, nothing is deleted and nothing failed.
			val all =
				doomed.map { known(it.kept) }.takeIf { each -> each.none { it == null } }?.sumOf {
					it
						?: 0
				}
					?: stop.unlessStopped {
						going.tell(now = true) { Progress.Measuring }
						interruptibly { doomed.sumOf { counted(it.kept) { going.stopped } } }
					}
					?: return@withContext null

			val done = AtomicInteger(0)

			val gone =
				going.through(doomed) { one ->
					stop
						.unlessStopped {
							interruptibly {
								one.erase { entry ->
									going.tell {
										// Never more done than there is: where what was counted is behind the disk, it grows.
										Progress.Counted(
											done.get(),
											maxOf(all, done.get() + 1),
											entry.fileName?.toString() ?: "$entry",
										)
									}
									// Asked once it is told of: what is said to be gone is gone, and no more.
									!going.stopped.also { halted ->
										if (!halted)
											done.incrementAndGet()
									}
								}
							}
						}?.takeIf { it }
				}

			(gone.ended as? Going.Ended.Failed)?.why
		}

	/** [entry] of the trash, as something to delete for good. */
	private fun doomed(entry: Trashed) = Doomed(trash.kept(entry)) { trash.erase(entry, it) }

	override fun trash(): Listing.Read =
		try {
			Listing.Shown(trash.entries().map(::rowOf))
		} catch (failed: IOException) {
			Listing.Unreadable(failed.message ?: failed.toString())
		}

	/** A link to [source] made in [into], under a name free there; where it was made. */
	private fun linked(source: Path, into: Path): Path =
		Files.createSymbolicLink(
			into.resolve(freeLinkName(into, source.fileName.toString())),
			source.toAbsolutePath(),
		)

	/** A folder cannot go inside itself. */
	private fun refuseInto(source: Path, into: Path) {
		if (into.toAbsolutePath().normalize().startsWith(source.toAbsolutePath().normalize()))
			throw IOException("“${source.fileName}” can't be placed inside itself.")
	}

	override fun stat(paths: List<Path>): List<Stat> = paths.map(::statOf)

	/**
	 * Whether a copy of [from] into [into] takes no room of its own: within one volume of a file system that gives
	 * a copy the blocks its original has until one of them is written to. Such a copy is not counted against the
	 * room there, which it would be refused for and does not need.
	 */
	private fun cloned(from: Path, into: Path): Boolean =
		sameVolume(from, into) && room(into)?.type in CLONING

	/**
	 * By the device each is on, where the platform says (Linux and macOS, through the JVM's unix view), or else by the
	 * file store; the nearest folder that is there stands for a path that is not.
	 */
	override fun sameVolume(a: Path, b: Path): Boolean =
		try {
			val (one, other) = listOf(a, b).map(::nearestThere)

			try {
				Files.getAttribute(one, "unix:dev") == Files.getAttribute(other, "unix:dev")
			} catch (unsupported: UnsupportedOperationException) {
				Files.getFileStore(one) == Files.getFileStore(other)
			}
		} catch (failed: IOException) {
			true
		}

	private fun nearestThere(path: Path): Path =
		generateSequence(path.toAbsolutePath()) { it.parent }.first { Files.exists(it) }
}

/** What [path] is now, its link followed, with its size and date said as its row would say them; gone if it is not there. */
private fun statOf(path: Path): Stat =
	try {
		val read = Files.readAttributes(path, BasicFileAttributes::class.java)

		Stat.Read(
			if (read.isDirectory)
				null
			else
				read.size().let { Shown(it, sizeOf(it)) },
			read.lastModifiedTime().toInstant(),
		)
	} catch (gone: IOException) {
		Stat.Gone
	} catch (denied: SecurityException) {
		Stat.Read(null, null)
	}

/**
 * [name], or, where [folder] holds something of that name, the first of "a (copy).txt", "a (copy 2).txt", ... it does
 * not: the copy's mark before the extension, as file managers write it.
 */
fun freeName(folder: Path, name: String): String {
	val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
	val stem = name.substring(0, dot)
	val extension = name.substring(dot)

	return (
		sequenceOf(name, "$stem (copy)$extension") +
			generateSequence(2) { it + 1 }.map { "$stem (copy $it)$extension" }
	).first { !Files.exists(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }
}

/** [name], or, where [folder] holds something of that name, "Link to NAME", then "Link to NAME (2)", ... */
fun freeLinkName(folder: Path, name: String): String =
	(
		sequenceOf(name, "Link to $name") +
			generateSequence(2) { it + 1 }.map { "Link to $name ($it)" }
	).first { !Files.exists(folder.resolve(it), LinkOption.NOFOLLOW_LINKS) }

/**
 * Work on the disk that is told the progress of and stopped: files carried, trashed, put back or deleted, one after
 * another. What stops it is a [Stop] (its button) or a cancellation (its window closed); this is what the work
 * itself sees of either, and how it goes through what it has to do.
 */
internal class Going(
	val stop: Stop,
	private val watch: Watch,
	/** How often, in nanoseconds, whoever watches is told how far it has come: a twentieth of a second. */
	private val every: Long = TOLD_EVERY,
) {
	private val told = AtomicLong(System.nanoTime() - every)
	private val left = AtomicReference<PersistentList<String>>(persistentListOf())

	/**
	 * Part of a copy to [target] is still there, the copy having ended early and what it made not removed
	 * ([failed] says why): said with however the work ended, since nothing takes it back.
	 */
	fun leaving(target: Path, failed: IOException) {
		left.updateAndGet {
			it.adding(
				"Part of “${target.fileName ?: target}” was copied and could not be removed" +
					" (${failed.message ?: failed}): it is still at $target.",
			)
		}
	}

	/**
	 * Whether to go no further, as work sees it between one entry and the next, and between one piece of a file and
	 * the next: asked to stop, or cancelled (which interrupts the thread of work that waits in the system).
	 */
	val stopped: Boolean get() = stop.asked || Thread.currentThread().isInterrupted

	/** Whoever watches told how far it has come: no more often than [every], unless [now]. */
	fun tell(now: Boolean = false, progress: () -> Progress) {
		val time = System.nanoTime()
		val last = told.get()

		if ((now || time - last >= every) && told.compareAndSet(last, time))
			watch.progressed(progress())
	}

	/** How it stands: what [went] so far, and why it [ended], where it has. */
	data class Went<T>(
		val went: PersistentList<T> = persistentListOf(),
		val ended: Ended? = null,
	)

	sealed interface Ended {
		data object Stopped : Ended

		data class Failed(
			val why: String,
		) : Ended
	}

	/**
	 * Each of [items] given to [one] in turn, which answers with what it made of it, or with nothing where it was
	 * stopped; until one fails, or it is stopped. What fails once a stop was asked for failed for being stopped (the
	 * read it was waiting on was ended), and is that.
	 */
	suspend fun <S, T : Any> through(items: List<S>, one: suspend (S) -> T?): Went<T> =
		items.fold(Went()) { went, item ->
			// Cancelled, it goes no further, though nothing it does to one entry waits to be told so.
			currentCoroutineContext().ensureActive()
			when {
				went.ended != null -> went
				stop.asked -> went.copy(ended = Ended.Stopped)
				else ->
					when (val made = tried { one(item) }) {
						is Tried.Failed ->
							went.copy(
								ended =
									if (stop.asked)
										Ended.Stopped
									else
										Ended.Failed(made.why),
							)
						is Tried.Did ->
							made.value?.let { went.copy(went = went.went.adding(it)) }
								?: went.copy(ended = Ended.Stopped)
					}
			}
		}

	/** As [through], answered as a change: done, with what takes it back ([undo]); or part of it, and why. */
	suspend fun <S, T : Any> each(
		items: List<S>,
		undo: (PersistentList<T>) -> Change,
		one: suspend (S) -> T?,
	): ChangeResult {
		val gone = through(items, one)

		return when (val ended = gone.ended) {
			null -> ChangeResult.Done(undo(gone.went))
			else ->
				ChangeResult.Partly(
					gone.went.takeIf { it.isNotEmpty() }?.let(undo),
					// Stopped, nothing failed, unless something was left that should not have been.
					(listOfNotNull((ended as? Ended.Failed)?.why) + left.get())
						.takeIf { it.isNotEmpty() }
						?.joinToString("\n"),
				)
		}
	}

	companion object {
		const val TOLD_EVERY = 50_000_000L
	}
}

/**
 * Something to delete for good: where it is [kept], and what deletes it, asked before each entry it holds whether to
 * go on, and answering whether all of it is gone.
 */
private class Doomed(
	val kept: Path,
	val erase: ((Path) -> Boolean) -> Boolean = { erased(kept, it) },
)

/** How many entries are at and under [path]; one, where it cannot be read (it is tried all the same, and says why). */
private fun counted(path: Path, stopped: () -> Boolean): Int =
	try {
		Files.walk(path).use { all -> all.takeWhile { !stopped() }.count().toInt() }
	} catch (unreadable: IOException) {
		1
	} catch (unreadable: java.io.UncheckedIOException) {
		1
	}

/**
 * [sources] moved or copied one after another, as `mv` and `cp` would: each is all where it was or all where it was
 * going, whatever ends the work. An entry moved is renamed where that can be done, which takes no time, and otherwise
 * (to another volume) copied whole and then removed from where it was. What is copied is counted first, so that
 * [watch] is told how much of all of it is done; and [watch] can stop it, between one piece of a file and the next.
 */
private class Hauling(
	private val sources: List<Path>,
	private val stop: Going,
	private val rename: (Path, Path) -> Path,
	private val flushed: (Path) -> Boolean = { false },
	private val room: (Path) -> Room? = ::roomAt,
) {
	// How large each source is, read once anything is to be copied: one moved by then is gone, and counts for nothing.
	private val sizes: Map<Path, Measured> by lazy {
		stop.tell(now = true) { Progress.Measuring }
		sources.associateWith { measured(it) { stop.stopped } }
	}

	// How many files have arrived where they were going, of all the sources.
	private val arrived = AtomicInteger(0)

	// How much of it all is before each source.
	private val before: Map<Path, Long> by lazy {
		sources
			.zip(
				sources.runningFold(0L) { sum, source -> sum + sizes.getValue(source).bytes },
			).toMap()
	}

	/**
	 * Each source given to [one] in turn, which answers with what it made of it, or with nothing where it was stopped;
	 * until one fails, or it is stopped. What takes back those that went is [undo]'s.
	 */
	suspend fun <T : Any> each(
		undo: (PersistentList<T>) -> Change,
		one: suspend Hauling.(Path) -> T?,
	): ChangeResult = stop.each(sources, undo) { one(it) }

	/**
	 * [carry] done, where what is to be copied fits where it is going ([copying]: into each folder, which sources);
	 * and where it does not, nothing done at all and why said. Asked before the first byte is carried, so that a copy
	 * that cannot end well is not begun: one that runs out of room half way has spent the time and left a drive full
	 * of half of what was wanted.
	 *
	 * What is asked is what can be known beforehand: that the volume has as many bytes free as the files hold, and
	 * that none is larger than the file system there can hold (FAT32's four gigabytes). A volume's own bookkeeping
	 * takes room too, so a copy that fits by a hair can still be refused by the system as it runs: that is said then,
	 * and what was copied of that entry is removed.
	 */
	suspend fun fitting(
		copying: Map<Path, List<Path>>,
		carry: suspend Hauling.() -> ChangeResult,
	): ChangeResult =
		copying
			.firstNotNullOfOrNull { (into, these) ->
				unfit(into, these)
			}?.let(ChangeResult::Failed)
			?: carry()

	private fun unfit(into: Path, these: List<Path>): String? {
		if (these.isEmpty())
			return null

		// Somewhere that does not say how full it is: the copy is tried, and fails as it would have.
		val (free, type) = room(into) ?: return null
		val where = "“${into.fileName ?: into}”"
		val limit = FileSystem.of(type)
		val over =
			limit?.largest?.let { most ->
				these.firstNotNullOfOrNull { largestOver(it, most) }
			}
		val needed = these.sumOf { sizes.getValue(it).bytes }

		return when {
			over != null ->
				"“${over.first.fileName}” is ${sizeOf(
					over.second,
				)}, and $where is on a ${limit.label} volume, " +
					"which holds no file over ${sizeOf(limit.largest!!)}"
			needed > free ->
				"There is not room in $where: ${sizeOf(needed)} to copy, and ${sizeOf(free)} free"
			else -> null
		}
	}

	/**
	 * [source] moved to [target], never over something there: renamed, or, where they are on different volumes,
	 * copied and then removed. Where it went, or nothing where it was stopped, and is where it was.
	 */
	suspend fun moved(source: Path, target: Path): Hauled? {
		// A rename goes over a file that is there without a word.
		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
			throw FileAlreadyExistsException(target.toString())

		return try {
			Hauled(Moved(rename(source, target), source), carried = 0)
		} catch (apart: AtomicMoveNotSupportedException) {
			if (copied(source, target)) {
				// Copied whole, what it was copied from goes whole: stopped here, there would be two of part of it.
				whole { erased(source) }
				Hauled(Moved(target, source), sizes.getValue(source).bytes)
			} else {
				null
			}
		}
	}

	/**
	 * [source] copied to [target], with all it holds, a link as the link it is: whether it was, to its end. Stopped, or
	 * failed, what was copied of it is removed again.
	 */
	suspend fun copied(source: Path, target: Path): Boolean {
		val start = before.getValue(source)
		val all = sizes.values.sumOf { it.bytes }
		val files = sizes.values.sumOf { it.files }
		val done = AtomicLong(0)

		fun at(entry: Path): Path = target.resolve(source.relativize(entry).toString())

		fun tell(entry: Path, bytes: Long, now: Boolean = false) {
			val so = done.addAndGet(bytes)

			stop.tell(now) {
				Progress.Carried(
					start + so,
					all,
					entry.fileName?.toString() ?: entry.toString(),
					(files - arrived.get()).coerceAtLeast(0),
				)
			}
		}

		fun going(): FileVisitResult =
			if (stop.stopped)
				FileVisitResult.TERMINATE
			else
				FileVisitResult.CONTINUE

		// Asked once, of where it is going: whether each piece is made to reach the drive before the next is carried.
		val flushing = flushed(target.parent ?: target)

		// Whether what is at the target is this copy's: only what it made is ever removed.
		val made = AtomicBoolean(false)

		// Whether how the copy ended was seen to: come to its end, or cleared for having failed or been cancelled.
		val dealt = AtomicBoolean(false)

		suspend fun cleared() =
			whole {
				if (made.get())
					cleared(target)?.let { stop.leaving(target, it) }
			}

		val poured =
			try {
				stop.stop
					.unlessStopped {
						interruptibly {
							Files.walkFileTree(
								source,
								object : SimpleFileVisitor<Path>() {
									override fun preVisitDirectory(
										dir: Path,
										read: BasicFileAttributes,
									): FileVisitResult {
										if (stop.stopped)
											return FileVisitResult.TERMINATE

										Files.createDirectory(at(dir))
										if (dir == source)
											made.set(true)
										// Each source is told of as it is begun, however lately the last was.
										if (dir == source)
											tell(dir, 0, now = true)

										return FileVisitResult.CONTINUE
									}

									override fun visitFile(file: Path, read: BasicFileAttributes): FileVisitResult {
										if (stop.stopped)
											return FileVisitResult.TERMINATE

										tell(file, 0, now = file == source)
										if (read.isRegularFile)
											poured(file, at(file), flushing, { made.set(made.get() || file == source) }) {
												tell(file, it)
											}
										else
											Files
												.copy(
													file,
													at(file),
													StandardCopyOption.COPY_ATTRIBUTES,
													LinkOption.NOFOLLOW_LINKS,
												).also { made.set(made.get() || file == source) }
										arrived.incrementAndGet()

										return going()
									}

									// A folder is given what its source had once it is full: before, it could not be written into
									// where its source cannot, and each entry made in it would change its date.
									override fun postVisitDirectory(
										dir: Path,
										failed: IOException?,
									): FileVisitResult {
										if (failed != null)
											throw failed
										attributed(dir, at(dir))

										return going()
									}
								},
							)

							!stop.stopped
						}
					}.also { dealt.set(true) }
			} catch (failed: IOException) {
				dealt.set(true)
				cleared()
				throw failed
			} catch (cancelled: CancellationException) {
				dealt.set(true)
				cleared()
				throw cancelled
			} finally {
				// Whatever else ended it (refused by the system's own guard, a mistake of prism's): no half of it left.
				if (!dealt.get())
					cleared()
			}

		if (poured != true)
			cleared()

		return poured == true
	}

	/**
	 * [file]'s bytes written to a new file at [to], a piece at a time, [carried] told of each, until it is all there or
	 * the work is stopped; then given what [file] had. Nobody else reads it while it is being written.
	 */
	private fun poured(
		file: Path,
		to: Path,
		flushing: Boolean,
		opened: () -> Unit,
		carried: (Long) -> Unit,
	) {
		FileChannel.open(file, StandardOpenOption.READ).use { from ->
			FileChannel
				.open(
					to,
					setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE),
					*OWNERS_ALONE,
				).use { into ->
					opened()

					val size = from.size()

					tailrec fun pour(at: Long) {
						if (at >= size || stop.stopped)
							return

						val went = from.transferTo(at, minOf(PIECE, size - at), into)

						// A file cut short while it is read has no more to give.
						if (went <= 0)
							return

						// On a drive that may be pulled out, a piece counts as carried once it is on the drive.
						if (flushing)
							into.force(false)

						carried(went)
						pour(at + went)
					}

					pour(0)
					if (flushing)
						into.force(true)
				}
		}
		if (!stop.stopped)
			attributed(file, to)
	}

	/** What was copied to [target] removed again, the copy having ended early; or why it could not be. */
	private fun cleared(target: Path): IOException? =
		try {
			if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
				erased(target)
			null
		} catch (left: IOException) {
			left
		}

	private companion object {
		/** How much of a file is carried at once: what a stop waits for, at most. */
		const val PIECE = 8L * 1024 * 1024

		/** A file being written is its owner's alone until it is given what its source had. */
		val OWNERS_ALONE: Array<FileAttribute<*>> =
			if ("posix" in FileSystems.getDefault().supportedFileAttributeViews())
				arrayOf(
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")),
				)
			else
				emptyArray()
	}
}

/** An entry moved, as what takes it back says it: and how many bytes were [carried] to another volume to move it. */
private data class Hauled(
	val moved: Moved,
	val carried: Long,
)

/** What takes [hauled] back: each moved to where it was, and how much that copies. */
private fun relocating(hauled: List<Hauled>): Change.Relocate =
	Change.Relocate(hauled.map { it.moved }.toPersistentList(), hauled.sumOf { it.carried })

/** The file systems whose copies within a volume share their originals' blocks, as the system names them. */
private val CLONING = setOf("btrfs", "xfs", "bcachefs", "zfs", "ocfs2", "apfs")

/** What the volume a folder is on has room for: how many bytes are [free], and which file system it is ([type]). */
data class Room(
	val free: Long,
	val type: String,
)

/** The room on the volume [folder] is on, as the system says; null where it does not say. */
private fun roomAt(folder: Path): Room? =
	try {
		Files.getFileStore(folder).let { Room(it.usableSpace, it.type()) }
	} catch (unknown: IOException) {
		null
	}

/** The first file in [path] larger than [most], with its size; null where none is. */
private fun largestOver(path: Path, most: Long): Pair<Path, Long>? =
	try {
		Files.walk(path).use { entries ->
			entries
				.filter {
					Files.isRegularFile(
						it,
						LinkOption.NOFOLLOW_LINKS,
					) && Files.size(it) > most
				}.findFirst()
				.map { it to Files.size(it) }
				.orElse(null)
		}
	} catch (unreadable: IOException) {
		null
	} catch (unreadable: java.io.UncheckedIOException) {
		null
	}

/** How much there is at and under a path: the [bytes] its files hold, and how many [files] there are. */
private data class Measured(
	val bytes: Long,
	val files: Int,
)

/** How much the files at and under [path] are; what cannot be read, or is gone, counts for nothing. */
private fun measured(path: Path, stopped: () -> Boolean): Measured {
	val bytes = AtomicLong(0)
	val files = AtomicInteger(0)

	try {
		Files.walkFileTree(
			path,
			object : SimpleFileVisitor<Path>() {
				override fun visitFile(file: Path, read: BasicFileAttributes): FileVisitResult {
					if (read.isRegularFile)
						bytes.addAndGet(read.size())
					files.incrementAndGet()

					return if (stopped())
						FileVisitResult.TERMINATE
					else
						FileVisitResult.CONTINUE
				}

				override fun visitFileFailed(file: Path, failed: IOException): FileVisitResult =
					FileVisitResult.CONTINUE
			},
		)
	} catch (unread: IOException) {
		// Counted as far as it could be.
	}

	return Measured(bytes.get(), files.get())
}

/**
 * [target] given what [source] has that a copy of it keeps, as `mv` to another volume keeps it: its owner and group
 * (where prism may give them), its permissions, its extended attributes (on a Mac, its resource fork and what
 * Finder keeps of it are among them) and its dates, with when it was made where the system lets that be set (macOS). What the volume it is on has
 * no way to keep (a FAT drive has no owners) is left as the volume made it.
 */
private fun attributed(source: Path, target: Path) {
	fun kept(work: () -> Unit) {
		try {
			work()
		} catch (refused: IOException) {
			// Not this volume's to keep.
		} catch (unknown: UnsupportedOperationException) {
			// Not this platform's.
		} catch (unknown: IllegalArgumentException) {
			// Not this platform's.
		}
	}

	// The owner before the permissions: changing it clears the bits that run a program as its owner.
	listOf("unix:uid", "unix:gid").forEach { name ->
		kept {
			Files.setAttribute(
				target,
				name,
				Files.getAttribute(source, name, LinkOption.NOFOLLOW_LINKS),
				LinkOption.NOFOLLOW_LINKS,
			)
		}
	}
	// Its extended attributes before its permissions, which may be that it is not written to.
	kept {
		val from =
			Files.getFileAttributeView(
				source,
				UserDefinedFileAttributeView::class.java,
				LinkOption.NOFOLLOW_LINKS,
			)

		val to =
			Files.getFileAttributeView(
				target,
				UserDefinedFileAttributeView::class.java,
				LinkOption.NOFOLLOW_LINKS,
			)

		if (from != null && to != null)
			from.list().forEach { name ->
				val value = ByteBuffer.allocate(from.size(name))

				from.read(name, value)
				to.write(name, value.flip())
			}
	}
	kept {
		Files.setAttribute(
			target,
			"unix:mode",
			(Files.getAttribute(source, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Int) and
				PERMISSION_BITS,
			LinkOption.NOFOLLOW_LINKS,
		)
	}
	kept {
		val read =
			Files.readAttributes(
				source,
				BasicFileAttributes::class.java,
				LinkOption.NOFOLLOW_LINKS,
			)

		Files
			.getFileAttributeView(
				target,
				BasicFileAttributeView::class.java,
				LinkOption.NOFOLLOW_LINKS,
			).setTimes(read.lastModifiedTime(), read.lastAccessTime(), read.creationTime())
	}
}

/** The bits of a file's mode that are its permissions, and not what kind of file it is. */
private const val PERMISSION_BITS = 0xFFF

/** What came of work on the disk: what it gave, or why it was not done, in the words a person reads. */
@Value
private sealed interface Tried<out T> {
	data class Did<T>(
		val value: T,
	) : Tried<T>

	data class Failed(
		val why: String,
	) : Tried<Nothing>
}

/** [work] done, or why it was not. */
private inline fun <T> tried(work: () -> T): Tried<T> =
	try {
		Tried.Did(work())
	} catch (taken: FileAlreadyExistsException) {
		Tried.Failed("“${Path(taken.file).fileName}” already exists here.")
	} catch (gone: NoSuchFileException) {
		Tried.Failed("“${Path(gone.file).fileName}” no longer exists.")
	} catch (denied: AccessDeniedException) {
		Tried.Failed("You don't have permission to change “${Path(denied.file).fileName}”.")
	} catch (full: DirectoryNotEmptyException) {
		Tried.Failed("“${Path(full.file).fileName}” is not empty.")
	} catch (failed: IOException) {
		Tried.Failed(failed.message ?: failed.toString())
	} catch (denied: SecurityException) {
		Tried.Failed(denied.message ?: "Permission denied.")
	}

/** [work] done, answered with what undoes it, or why it was not done. */
private inline fun attempted(work: () -> Change): ChangeResult =
	when (val result = tried(work)) {
		is Tried.Did -> ChangeResult.Done(result.value)
		is Tried.Failed -> ChangeResult.Failed(result.why)
	}

/**
 * The state [step] comes to once everything it asks of the disk (and of [finder]) has been answered, in turn, here:
 * the picker as it is once it has settled, for drawing it headless and for tests.
 */
fun Step.settled(disk: Disk, finder: Finder? = null): BrowserState =
	settled(Services(disk, finder))

/** As [settled], with everything asked answered by [services]: a clip and quick access arranged are made there too, at once. */
tailrec fun Step.settled(services: Services): BrowserState {
	effects.filterIsInstance<Effect.Clip>().forEach {
		services.carried.set(null)
		services.clipboard.put(it.clip)
	}
	effects.filterIsInstance<Effect.Carry>().forEach { services.carried.set(it.carried) }
	effects.filterIsInstance<Effect.Arrange>().forEach { arrange ->
		services.preferences.update { arranging(arrange.quick) }
	}
	effects.filterIsInstance<Effect.ListDrives>().forEach { list ->
		services.preferences.update { copy(drives = list.listing) }
	}
	effects.filterIsInstance<Effect.Thumbnail>().forEach { thumbnail ->
		services.preferences.update { copy(thumbnails = thumbnail.shown) }
	}
	effects.filterIsInstance<Effect.FoldRecents>().forEach { fold ->
		services.preferences.update { folding(fold.section, fold.collapsed) }
	}
	effects.filterIsInstance<Effect.Rekey>().forEach { rekey ->
		services.preferences.update { rekey.to.applied(this, since = rekey.from) }
	}
	effects.filterIsInstance<Effect.FoldSidebar>().forEach { fold ->
		services.preferences.update { foldingSidebar(fold.fold, fold.folded) }
	}
	effects.filterIsInstance<Effect.HideRecent>().forEach { hide ->
		services.preferences.update {
			hidingRecent(hide.paths.map { it.toString() }, hide.hidden)
		}
	}

	// A text search's command is run to its end, here, and what it found told all at once.
	val finding = effects.filterIsInstance<Effect.FindText>().lastOrNull()?.run

	if (finding != null) {
		val hits = ArrayList<FileHit>()
		val ending = found(finding, services.commands, found = hits::add)
		val told = step(state, Answer.TextFound(finding, hits.toPersistentList()))
		val ended = step(told.state, Answer.TextEnded(finding, ending))

		return Step(
			ended.state,
			(
				effects.filterNot {
					it is Effect.FindText
				} + told.effects + ended.effects
			).toPersistentList(),
		).settled(services)
	}

	// What is asked of a volume is asked here and waited for, and the sidebar is as the volumes then are.
	val driving = effects.filterIsInstance<Effect.Drive>().firstOrNull()

	if (driving != null) {
		val outcome =
			kotlinx.coroutines.runBlocking {
				services.volumes.perform(driving.act, driving.pressing)
			}
		val drove = step(state, Answer.Drove(driving.act, outcome, driving.open))

		val placed =
			services.desktop?.places?.let {
				step(
					drove.state,
					Answer.Placed(
						sidebarOf(
							it,
							state.home,
							services.preferences.preferences.value,
							services.volumes.drives.value,
						),
					),
				)
			} ?: Step(drove.state)

		return Step(
			placed.state,
			(
				effects.filterNot {
					it === driving
				} + drove.effects + placed.effects
			).toPersistentList(),
		).settled(services)
	}

	val asking = effects.filterIsInstance<Effect.Asking>()
	val first = asking.firstOrNull() ?: return state
	val next = step(state, runBlocking { services.answer(first) })

	return Step(
		next.state,
		(asking.drop(1) + next.effects).toPersistentList(),
	).settled(services)
}

/** [folder] read into a picker that is [choosing], settled: what `prism snapshot` and the tests draw. */
fun pickerOf(
	folder: Path,
	choosing: Choosing,
	disk: Disk = JvmDisk(),
	home: Path = Path(System.getProperty("user.home")),
	title: String = titleOf(choosing),
	places: Places = currentDesktop(Activation.None).places,
): BrowserState =
	opened(choosing, folder, home, sidebarOf(places, home), title).settled(disk)

/** What is at [path], following a link to what it leads to. */
private fun foundAt(path: Path): Found =
	try {
		when {
			Files.isDirectory(path) -> Found.Folder
			Files.exists(path) -> Found.File
			else -> Found.Nothing(inFolder = path.parent?.let(Files::isDirectory) ?: false)
		}
	} catch (denied: SecurityException) {
		Found.Nothing(inFolder = false)
	}

/**
 * An entry of a trash as a row: named as it was, with when it was trashed for its date, and where it was for its
 * folder, as a search's result says where it is.
 */
private fun rowOf(entry: TrashEntry): Row {
	val name =
		entry.trashed.original.fileName
			?.toString() ?: entry.trashed.name

	val category =
		if (entry.folder)
			Category.Folder
		else
			categoryOf(name)

	return Row(
		id = RowId.Trashed(entry.trashed.bin, entry.trashed.name),
		item = Item.InTrash(entry.trashed, entry.deleted),
		name = name,
		category = category,
		type =
			if (entry.folder)
				"Folder"
			else
				typeOf(name, category),
		size = entry.size?.let { Shown(it, sizeOf(it)) },
		modified = entry.modified,
		hidden = false,
	)
}

/**
 * [rows] in [order], folders before files whatever it is, as every file manager has them; in the order they were
 * listed, where it is by no column. Names compare as people read them: case aside, and numbers by their value, so
 * `file2` comes before `file10`. By a time that is not known of every row (when a file was made, which not every
 * file system keeps), those not known are last whichever way, by name among themselves.
 */
fun sorted(rows: List<Row>, order: Order): List<Row> = RowOrder(order).sorted(rows)

/**
 * [sorted], which is in [order], as it is in that order once the rows [gone] are taken from it and the rows [come]
 * put into it: what a folder's rows are after a few of its entries changed, without putting every row in order
 * again. Each row that came is looked for a place among those kept, which are left where they are.
 */
internal fun merged(
	sorted: List<Row>,
	gone: Set<RowId>,
	come: List<Row>,
	order: Order,
): List<Row> = RowOrder(order).merged(sorted, gone, come)

/** How rows are put in an [order]: folders before files, and then as its column says. */
private class RowOrder(
	order: Order,
) {
	private val byName = Comparator<Keyed> { a, b -> naturalOrder(a.row.name, b.row.name) }

	/** By what each row holds, as it is. */
	private fun byRow(compare: Comparator<Row>) =
		ByColumn(
			{ "" },
			Comparator<Keyed> {
				a,
				b,
				->
				compare.compare(a.row, b.row)
			}.then(byName),
		)

	/** By a text made of each row: made once a row, where a sort compares each a dozen times and more. */
	private fun byText(text: (Row) -> String) =
		ByColumn(text, Comparator<Keyed> { a, b -> naturalOrder(a.key, b.key) }.then(byName))

	/** The column's own way, where the order is by one. */
	private val byColumn: ByColumn? =
		order.sort?.let { sort ->
			when (sort.by) {
				ColumnId.Name -> ByColumn({ "" }, byName)
				ColumnId.Modified -> byRow(compareBy { it.modified })
				ColumnId.Type -> byText { it.type }
				ColumnId.Size -> byRow(compareBy { it.size })
				ColumnId.Created -> byRow(compareBy { it.created.at })
				ColumnId.Deleted -> byRow(compareBy { it.deleted })
				ColumnId.Extension -> byText { extensionOf(it.name).orEmpty() }
				ColumnId.Location -> byText { it.location.orEmpty() }
			}
		}

	/** Folders first; then, by a column, as it says, with what it does not know of last whichever way it runs. */
	private val compare: Comparator<Keyed> =
		compareBy<Keyed> { !it.row.isFolder }.let { folders ->
			val sort = order.sort
			val column = byColumn

			if (sort == null || column == null) {
				folders
			} else {
				val directed =
					if (sort.ascending)
						column.compare
					else
						column.compare.reversed()

				val known: ((Row) -> Boolean)? =
					when (sort.by) {
						ColumnId.Created -> { row -> row.created.at != null }
						ColumnId.Deleted -> { row -> row.deleted != null }
						else -> null
					}

				folders.then(
					known?.let {
						Comparator<Keyed> { a, b ->
							when {
								known(a.row) && known(b.row) -> directed.compare(a, b)
								known(a.row) -> -1
								known(b.row) -> 1
								else -> byName.compare(a, b)
							}
						}
					} ?: directed,
				)
			}
		}

	private fun keyed(row: Row) = Keyed(row, byColumn?.key?.invoke(row).orEmpty())

	/** [rows] in the order: as they were listed, among those the order does not tell apart. */
	fun sorted(rows: List<Row>): List<Row> =
		rows.map(::keyed).sortedWith(compare).map { it.row }

	fun merged(sorted: List<Row>, gone: Set<RowId>, come: List<Row>): List<Row> {
		val kept =
			if (gone.isEmpty())
				sorted
			else
				sorted.filterNot { it.id in gone }

		if (come.isEmpty())
			return kept

		val merged = ArrayList<Row>(kept.size + come.size)
		var from = 0

		for (coming in come.map(::keyed).sortedWith(compare)) {
			val at = placeOf(coming, kept, from)

			merged.addAll(kept.subList(from, at))
			merged += coming.row
			from = at
		}
		merged.addAll(kept.subList(from, kept.size))

		return merged
	}

	/** Where [coming] goes among [kept], from [from] on: before the first row that comes after it. */
	private fun placeOf(coming: Keyed, kept: List<Row>, from: Int): Int {
		var low = from
		var high = kept.size

		while (low < high) {
			val middle = (low + high) ushr 1

			if (compare.compare(keyed(kept[middle]), coming) <= 0)
				low = middle + 1
			else
				high = middle
		}

		return low
	}
}

/** A row, with the text it is sorted by where its column is sorted by one. */
private class Keyed(
	val row: Row,
	val key: String,
)

/** How a column puts rows in order: the text it makes of each ([key]; nothing, for a column that compares the rows themselves), and the order. */
private class ByColumn(
	val key: (Row) -> String,
	val compare: Comparator<Keyed>,
)

/**
 * Two names in the order people read them: letters without case, and runs of digits by their value. It is the
 * comparison every sort of a folder makes n log n times, so it walks both names in place rather than splitting them.
 */
fun naturalOrder(a: String, b: String): Int {
	var i = 0
	var j = 0

	while (i < a.length && j < b.length) {
		if (a[i].isAsciiDigit() && b[j].isAsciiDigit()) {
			// Two runs of digits: by value, which for digits without their leading zeros is by length, then by digit.
			val aStart = a.skipping('0', i)
			val bStart = b.skipping('0', j)
			val aEnd = a.digitsEnd(aStart)
			val bEnd = b.digitsEnd(bStart)
			val byLength = (aEnd - aStart).compareTo(bEnd - bStart)

			if (byLength != 0)
				return byLength

			for (k in 0 until aEnd - aStart) {
				val byDigit = a[aStart + k].compareTo(b[bStart + k])

				if (byDigit != 0)
					return byDigit
			}

			i = a.digitsEnd(i)
			j = b.digitsEnd(j)
		} else {
			val byLetter = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())

			if (byLetter != 0)
				return byLetter

			i++
			j++
		}
	}

	val byRest = (a.length - i).compareTo(b.length - j)

	return if (byRest != 0)
		byRest
	else
		a.compareTo(b)
}

private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

private fun String.skipping(char: Char, from: Int): Int {
	var at = from

	while (at < length - 1 && this[at] == char && this[at + 1].isAsciiDigit())
		at++

	return at
}

private fun String.digitsEnd(from: Int): Int {
	var at = from

	while (at < length && this[at].isAsciiDigit())
		at++

	return at
}

private val SIZE_UNITS = listOf("bytes", "KB", "MB", "GB", "TB")

/** "4.2 KB", by the binary units Windows and most file managers show. */
fun sizeOf(bytes: Long): String {
	val units = SIZE_UNITS
	var value = bytes.toDouble()
	var unit = 0

	while (value >= 1024 && unit < units.lastIndex) {
		value /= 1024
		unit++
	}

	return when {
		unit == 0 ->
			if (bytes == 1L)
				"1 byte"
			else
				"$bytes bytes"
		value < 10 -> "%.1f %s".format(Locale.ROOT, value, units[unit])
		else -> "%.0f %s".format(Locale.ROOT, value, units[unit])
	}
}

/** The path to [folder] as crumbs, from the home folder where it is under it and from the root otherwise. */
fun crumbsOf(folder: Path, home: Path): List<Crumb> {
	val underHome = folder.startsWith(home)
	val start = if (underHome) home else folder.root
	val first = Crumb(if (underHome) "Home" else start.toString(), start)
	val rest = start.relativize(folder).filter { it.toString().isNotEmpty() }

	return rest.runningFold(
		first,
	) { previous, part -> Crumb(part.toString(), previous.path.resolve(part)) }
}

/** The sidebar: quick access as [preferences] arrange it, with the folders of prism's own [places] has; then the drives. */
fun sidebarOf(
	places: Places,
	home: Path,
	preferences: Preferences = Preferences.DEFAULT,
	volumes: Drives = Drives(),
): Sidebar {
	val known =
		places
			.known(home)
			.mapNotNull { place ->
				builtinOf(place.kind)?.let {
					it to
						place
				}
			}.toMap()

	return Sidebar(
		quickAccessOf(preferences, known),
		known.toPersistentMap(),
		// The drives are the volume service's where it has found any: what it lists changes as drives come and go, and
		// follows the system's hints. Until it has, and on a desktop with none, they are what is mounted where drives are.
		volumes.shown
			.mapNotNull { volume -> volume.at?.let { Place(volume.label, Place.Kind.Drive, it) } }
			.ifEmpty { places.drives(home) }
			.toPersistentList(),
		preferences.sidebarShown,
		preferences.sidebarFolded,
		volumes,
		preferences.drives,
	)
}

/**
 * Quick access as [preferences] arrange it; or, where only an older version's pins say how, as they had it: the folders
 * pinned in their order, for every window, prism's own folders among them where they are [known], and those of prism's
 * own folders the pins left out unpinned, since the user had unpinned them. The trash is newer than those pins, and
 * pinned.
 */
fun quickAccessOf(preferences: Preferences, known: Map<Builtin, Place>): QuickAccess =
	preferences.quickAccess
		?: preferences.pinned?.let { pins ->
			val spots =
				pins.map { path ->
					known.entries.firstOrNull { it.value.path == path }?.let { Spot.Own(it.key) }
						?: Spot.Folder(path)
				}

			QuickAccess.of(
				spots.map(::Pin),
				known.keys - spots.filterIsInstance<Spot.Own>().map { it.place }.toSet(),
			)
		}
		?: QuickAccess.DEFAULT

/** Which of prism's own places a place of the desktop's [kind] is; none for a folder pinned, or a drive. */
private fun builtinOf(kind: Place.Kind): Builtin? =
	when (kind) {
		Place.Kind.Home -> Builtin.Home
		Place.Kind.Desktop -> Builtin.Desktop
		Place.Kind.Documents -> Builtin.Documents
		Place.Kind.Downloads -> Builtin.Downloads
		Place.Kind.Pictures -> Builtin.Pictures
		Place.Kind.Music -> Builtin.Music
		Place.Kind.Videos -> Builtin.Videos
		Place.Kind.Folder, Place.Kind.Drive -> null
	}

/** The desktop's volumes: none known, and nothing to ask, where there is no desktop. */
val Services.volumes: Volumes get() = desktop?.volumes ?: Volumes.NONE
