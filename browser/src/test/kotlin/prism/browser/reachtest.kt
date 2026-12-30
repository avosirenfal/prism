package prism.browser

import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.coroutines.Pool
import prime.coroutines.Silent

/** A share whose server has gone: what the window shows of it, what it leaves alone, and that it shows it again. */
class ReachTest {
	@TempDir
	lateinit var work: Path

	/** A disk on which reading under [dead] never comes back until it is [released], whatever interrupts it. */
	private inner class Hanging(
		val dead: Path,
	) : Disk by JvmDisk() {
		val released = CountDownLatch(1)
		val asked = AtomicInteger()

		override fun read(folder: Path, beat: () -> Unit): Listing.Read {
			if (folder.startsWith(dead)) {
				asked.incrementAndGet()
				while (released.count > 0)
					try {
						released.await()
					} catch (interrupted: InterruptedException) {
						// A hard mount is not interrupted.
					}
			}

			return listingOf(folder)
		}
	}

	private fun Session.shows(what: (Listing) -> Boolean): BrowserState =
		runBlocking { withTimeout(10_000) { state.first { what(it.listing) } } }

	@Test
	fun aShareThatDoesNotAnswerIsSaidSoWhereItsFilesWouldBe_NothingMoreIsAskedOfIt_AndItIsShownOnceItAnswers() {
		val nas = work.resolve("nas").createDirectories()
		val deeper = nas.resolve("films").createDirectories()
		val local = work.resolve("local").createDirectories()

		nas.resolve("a.txt").writeText("a")
		local.resolve("b.txt").writeText("b")

		val disk = Hanging(nas)
		val pool = Pool(cores = 4, most = 8)
		val reach = Reach(pool, patience = 200.milliseconds, remote = { listOf(nas) })
		val window = CoroutineScope(SupervisorJob() + Dispatchers.Default)

		val session =
			Session(
				opened(
					Choosing.Exploring(),
					local,
					work,
					sidebarOf(prism.desktop.freedesktop.XdgPlaces(), work),
				),
				Services(disk, reach = reach),
				window,
				io = pool.waiting,
			)

		try {
			session.shows { it is Listing.Shown }

			// Gone into, it is waited for, given up on, and said to be not answering.
			session.send(BrowserEvent.Opened(nas))

			val quiet =
				(session.shows { it is Listing.Unreached }.listing as Listing.Unreached)
					.why

			assertEquals(Lane.Mount(nas), (quiet as Unreached.Quiet).lane)
			assertEquals("“nas” is not answering", saidOf(quiet).first)
			assertEquals(1, disk.asked.get())

			// A folder of it is not asked at all: nothing more is held up there.
			session.send(BrowserEvent.Opened(deeper))
			session.shows { it is Listing.Unreached && session.state.value.folder == deeper }
			assertEquals(1, disk.asked.get())

			// What is on this machine is read as ever.
			session.send(BrowserEvent.Opened(local))
			assertEquals(
				listOf("b.txt"),
				(
					session
						.shows {
							it is Listing.Shown
						}.listing as Listing.Shown
				).entries.map { it.name },
			)

			// Back in the share, and the server back: it is shown, nobody having asked again.
			session.send(BrowserEvent.Opened(nas))
			session.shows { it is Listing.Unreached }
			disk.released.countDown()
			assertEquals(
				setOf("a.txt", "films"),
				(
					session
						.shows {
							it is Listing.Shown
						}.listing as Listing.Shown
				).entries.map { it.name }.toSet(),
			)
			// What the read given up on answered, when at last it did, went nowhere.
			assertEquals(nas, session.state.value.folder)
		} finally {
			disk.released.countDown()
			window.cancel()
			reach.close()
			pool.close()
		}
	}

	@Test
	fun whatIsShownForWantOfAnAnswerIsChangedOnlyByWhatBecomesOfThatWant() {
		val nas = Lane.Mount(work.resolve("nas"))
		val was = Unreached.Quiet(nas, Silent(1, 200.milliseconds))
		val more = was.copy(silent = Silent(3, 900.milliseconds))

		val state =
			opened(
				Choosing.Exploring(),
				work,
				work,
				sidebarOf(prism.desktop.freedesktop.XdgPlaces(), work),
			).state.copy(listing = Listing.Unreached(was))

		// What is waiting changes: said.
		assertEquals(
			Listing.Unreached(more),
			step(state, Answer.Stood(was, more)).state.listing,
		)
		// It answers: the folder is read again.
		assertEquals(
			persistentListOf<Effect>(Effect.Read(work)),
			step(state, Answer.Stood(was, null)).effects,
		)
		// Of something no longer shown, nothing comes.
		assertEquals(Step(state), step(state, Answer.Stood(more, null)))

		// What it was is worked out from what is silent now, and from nothing else.
		assertEquals(more, was.now(mapOf(nas to more.silent), full = false))
		assertNull(was.now(emptyMap(), full = true))
		assertNull(was.now(mapOf(Lane.Folder(work) to more.silent), full = true))
		assertInstanceOf(Lane.Folder::class.java, Reach(remote = { emptyList() }).laneOf(work))

		// With every thread held: over as soon as there is one to read with, whatever is still silent.
		val crowded =
			Unreached.Crowded(
				kotlinx.collections.immutable.persistentMapOf(nas to more.silent),
			)

		assertEquals(crowded, crowded.now(mapOf(nas to more.silent), full = true))
		assertNull(crowded.now(mapOf(nas to more.silent), full = false))
		assertNull(crowded.now(emptyMap(), full = true))
		assertTrue(
			saidOf(crowded).second.contains("3 requests have been waiting on it for 0 s"),
		)
	}

	@Test
	fun aChangeThatIsLongInTheMakingIsNoSilence_AndOneIsNotBegunWhereAShareIsSilent() =
		runBlocking<Unit> {
			val nas = work.resolve("nas").createDirectories()
			val local = work.resolve("local").createDirectories()
			val pool = Pool(cores = 4, most = 8)
			val reach = Reach(pool, patience = 100.milliseconds, remote = { listOf(nas) })

			try {
				// Many times as long as a read may say nothing, to a folder of this machine and to the share alike.
				val did =
					reach.changing((0 until 5000).map { local.resolve("file-$it") } + nas.resolve("x")) {
						kotlinx.coroutines.delay(600)
						assertEquals(emptyMap<Lane, Silent>(), reach.standing.first())
						"done"
					}

				assertEquals(Reach.Asked.Did("done"), did)
				assertInstanceOf(Reach.Asked.Did::class.java, reach.read(local) { "read" })
				assertInstanceOf(Reach.Asked.Did::class.java, reach.read(nas) { "read" })

				// The share gone silent: a read of it held, and given up on.
				val held = java.util.concurrent.CountDownLatch(1)

				val gone =
					reach.read(nas) {
						while (held.count > 0)
							try {
								held.await()
							} catch (interrupted: InterruptedException) {
								// A hard mount is not interrupted.
							}
					}

				assertInstanceOf(Reach.Asked.Not::class.java, gone)
				// A change there is not begun; one elsewhere is made.
				assertInstanceOf(
					Reach.Asked.Not::class.java,
					reach.changing(
						listOf(nas.resolve("x")),
					) {
						error("begun")
					},
				)
				assertEquals(Reach.Asked.Did(1), reach.changing(listOf(local.resolve("x"))) { 1 })
				held.countDown()
				withTimeout(10_000) { reach.standing.first { it.isEmpty() } }
				assertEquals(Reach.Asked.Did(2), reach.changing(listOf(nas.resolve("x"))) { 2 })
			} finally {
				reach.close()
				pool.close()
			}
		}

	@Test
	fun aLinkIntoAShareIsAskedThroughTheShare_AndEachOfManyIsAskedThroughWhatItIsOn() =
		runBlocking<Unit> {
			val nas = work.resolve("nas").createDirectories()
			val films = nas.resolve("films").createDirectories()
			val local = work.resolve("local").createDirectories()

			// One link straight in, and one by way of another, said relative to where it is.
			java.nio.file.Files
				.createSymbolicLink(local.resolve("films"), films)
			java.nio.file.Files.createSymbolicLink(
				local.resolve("again"),
				java.nio.file.Path
					.of("films"),
			)
			local.resolve("b.txt").writeText("b")

			val pool = Pool(cores = 4, most = 8)
			val reach = Reach(pool, patience = 100.milliseconds, remote = { listOf(nas) })

			try {
				assertEquals(Lane.Mount(nas), reach.laneOf(local.resolve("films")))
				assertEquals(
					Lane.Mount(nas),
					reach.laneOf(local.resolve("again").resolve("deep").resolve("er")),
				)
				assertEquals(
					Lane.Folder(local.resolve("b.txt")),
					reach.laneOf(local.resolve("b.txt")),
				)
				assertEquals(Lane.Folder(local.resolve("gone")), reach.laneOf(local.resolve("gone")))

				val held = java.util.concurrent.CountDownLatch(1)

				fun hung() {
					while (held.count > 0)
						try {
							held.await()
						} catch (interrupted: InterruptedException) {
							// A hard mount is not interrupted.
						}
				}

				// Gone into by the link, it is the share that is said not to answer.
				val gone = reach.read(local.resolve("films")) { hung() }

				assertEquals(nas, ((gone as Reach.Asked.Not).why as Unreached.Quiet).lane.at)
				assertEquals(nas, reach.silent(films)?.lane?.at)
				assertNull(reach.silent(local))

				// Many asked at once: those of the share not waited for, the rest read, each where it was asked.
				val asked =
					java.util.concurrent.atomic
						.AtomicInteger()

				val paths =
					listOf(
						local.resolve("b.txt"),
						films.resolve("x"),
						local,
						local.resolve("again").resolve("y"),
					)

				val read =
					reach.readEach(paths, { it }, { _, _ -> "unreached" }) { these, _ ->
						asked.incrementAndGet()
						these.map { it.fileName.toString() }
					}

				assertEquals(listOf("b.txt", "unreached", "local", "unreached"), read)
				assertEquals(1, asked.get())
				held.countDown()
			} finally {
				reach.close()
				pool.close()
			}
		}

	@Test
	fun whatACopyLeftBehindIsSaidWithHowItEnded() =
		runBlocking<Unit> {
			val going = Going(prime.coroutines.Stop(), Watch.NONE)

			going.leaving(work.resolve("Album"), java.io.IOException("Device or resource busy"))

			val result = going.each(listOf(1), { error("nothing went") }) { null as Int? }

			assertEquals(
				ChangeResult.Partly(
					null,
					"Part of “Album” was copied and could not be removed (Device or resource busy): " +
						"it is still at ${work.resolve("Album")}.",
				),
				result,
			)
		}
}
