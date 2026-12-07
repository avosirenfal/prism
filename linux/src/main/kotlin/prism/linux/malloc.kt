package prism.linux

import prism.ffi.Library

/*
 * What glibc's `malloc` keeps of the memory given back to it.
 *
 * It has two sizes to go by. A block as large as the first (`M_MMAP_THRESHOLD`) is mapped on its own, and unmapped
 * the moment it is freed. Anything smaller comes out of an arena, of which each thread that allocates is given one of
 * its own (eight for each processor at most); and an arena gives its free end back to the system only once that is as
 * large as the second (`M_TRIM_THRESHOLD`). Both start at 128 KB.
 *
 * Left to itself glibc moves them. The first time a mapped block is freed, the first becomes that block's size (up to
 * 32 MB) and the second twice that, for the whole process and for good: it takes a block that large to be one the
 * program asks for often. An arena is 64 MB at most, so its free end is then never as large as it need be, and none
 * is given back again: not by `free`, and not by `malloc_trim` either (the JVM's `-XX:TrimNativeHeapInterval`), which
 * gives back the free end of the first arena alone.
 *
 * A picture decoded for its thumbnail is such a block: tens of megabytes for a moment, on whichever thread decodes
 * it. After the first, each thread that decoded one kept the most it ever held at once, and a daemon that had run a
 * day on twenty-four processors held 1.2 GB so, free and unused. A size said outright is not moved after.
 */

internal fun interface Mallopt {
	operator fun invoke(parameter: Int, value: Int): Int
}

/** What `mallopt(3)` sets, by its number in glibc's `malloc.h`. */
private enum class MallocSetting(
	val number: Int,
) {
	TrimThreshold(-1),
	MmapThreshold(-3),
}

/** The size both start at, in bytes: glibc's own `DEFAULT_MMAP_THRESHOLD` and `DEFAULT_TRIM_THRESHOLD`. */
private const val AS_STARTED = 128 * 1024

/**
 * Both sizes held where glibc starts them, so that memory freed is given back to the system as it was before any
 * large block was freed. False where the C library takes neither (musl has no `mallopt`), which changes nothing.
 */
fun freedMemoryGivenBack(): Boolean =
	try {
		val mallopt: Mallopt = Library.system.bind("mallopt")

		MallocSetting.entries.all { mallopt(it.number, AS_STARTED) == 1 }
	} catch (absent: UnsatisfiedLinkError) {
		false
	}
