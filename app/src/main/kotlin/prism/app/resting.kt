package prism.app

import com.sun.management.HotSpotDiagnosticMXBean
import java.lang.management.ManagementFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import prime.coroutines.attempted
import prime.coroutines.or

/*
 * What a prism that stays holds of memory while it has no window open.
 *
 * With windows, memory is held for speed. The heap is kept between a fifth and a half free (the words its Java is
 * started with, nix/package.nix): less, and a broad search's garbage fills what is free several times a key typed,
 * each time a stop of the whole process. And the pictures last drawn are kept decoded.
 *
 * With none, nobody waits on either, and a daemon is that way most of its life. The half of the heap kept free was
 * 280 MB of a daemon with an index of 2.4 million entries, more than the index itself, and the pictures 60 MB more.
 * So once the last window has been closed a while, the pictures are let go of, the heap is told to keep a twentieth
 * to a tenth free, and garbage is collected once, which gives the rest back to the system. When a window opens
 * the heap is as it was started again, and grows as it is used.
 */

/** How much of the heap is kept free after garbage is collected, in hundredths of it: [least] at least, [most] at most. */
internal data class HeapSlack(
	val least: Int,
	val most: Int,
) {
	init {
		require(least in 0..most && most <= 100) { "$least to $most is no share of a heap" }
	}

	/** This, or [other] where that keeps less: what is never looser than the heap was started. */
	fun atMost(other: HeapSlack): HeapSlack =
		HeapSlack(minOf(least, other.least), minOf(most, other.most))

	companion object {
		/** With no window open. */
		val RESTING = HeapSlack(least = 5, most = 10)
	}
}

/** A JVM's options that can be set as it runs, by name. */
internal interface VmOptions {
	operator fun get(name: String): String

	operator fun set(name: String, value: String)

	companion object {
		/** This JVM's; null where it is not HotSpot. */
		fun ofThisProcess(): VmOptions? =
			try {
				ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java)
			} catch (absent: IllegalArgumentException) {
				null
			} catch (absent: LinkageError) {
				// A JVM that is not HotSpot may not have the class at all.
				null
			}?.let { vm ->
				object : VmOptions {
					override fun get(name: String): String = vm.getVMOption(name).value

					override fun set(name: String, value: String) = vm.setVMOption(name, value)
				}
			}
	}
}

/** The heap's slack, as [options] have it: read, and set. */
internal class Heap private constructor(
	private val options: VmOptions,
	/** As the JVM was started. */
	val started: HeapSlack,
) {
	val slack: HeapSlack get() = HeapSlack(options[LEAST].toInt(), options[MOST].toInt())

	/**
	 * [wanted] kept from the next collection on. The JVM refuses a least above its most at any moment, so whichever
	 * of the two can be set first, is.
	 */
	fun keep(wanted: HeapSlack) {
		val order =
			if (wanted.least <= slack.most)
				listOf(LEAST to wanted.least, MOST to wanted.most)
			else
				listOf(MOST to wanted.most, LEAST to wanted.least)

		order.forEach { (name, value) -> options[name] = value.toString() }
	}

	companion object {
		private const val LEAST = "MinHeapFreeRatio"
		private const val MOST = "MaxHeapFreeRatio"

		/** The heap [options] are of; null where they have no such words (another JVM, or none to ask). */
		fun of(options: VmOptions?): Heap? =
			options?.let {
				attempted { Heap(it, HeapSlack(it[LEAST].toInt(), it[MOST].toInt())) }.or { null }
			}

		/** This process's, read once: how it was started is what it had before anything here changed it. */
		val ofThisProcess: Heap? by lazy { of(VmOptions.ofThisProcess()) }
	}
}

/** What a process lets go of while it has no window ([rest]), and takes up again when it has one ([work]). */
internal class Resting(
	private val heap: Heap?,
	private val forget: () -> Unit,
	private val collect: () -> Unit = System::gc,
) {
	fun rest() {
		forget()
		heap?.run { keep(HeapSlack.RESTING.atMost(started)) }
		// What was let go of is freed, pictures' memory outside the heap with it, and the heap made the size it is
		// now to be: a stop of a fraction of a second, which nothing is waiting through.
		collect()
	}

	fun work() {
		heap?.run { keep(started) }
	}

	/**
	 * [windowless] followed, until cancelled: rested once there has been no window for [after], which a window opened
	 * meanwhile puts off; at work as soon as there is one.
	 */
	suspend fun follow(windowless: Flow<Boolean>, after: Duration = AFTER) {
		windowless.distinctUntilChanged().collectLatest { none ->
			if (none) {
				delay(after)
				rest()
			} else {
				work()
			}
		}
	}

	companion object {
		/** How long after its last window closed a process rests: long enough that one opened again finds its pictures. */
		val AFTER = 1.minutes
	}
}
