package prism.window

import java.io.ByteArrayOutputStream
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.invoke.MethodHandles
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import prism.ffi.KeepsErrno
import prism.ffi.Library
import prism.ffi.lastErrno
import prism.shared.Guarded

/*
 * What is on the clipboard on Wayland, read by prism itself: a `wl_data_device` of its own on the seat, told of each
 * selection as SDL's is, and asked for what it holds through a pipe prism makes.
 *
 * SDL reads the clipboard too, and is still what says which types are there. But what it reads can come back cut
 * short, with nothing to say that it was. The program that copied writes what it holds into a pipe the reader gives
 * it, and SDL gives it one that does not block: when the pipe is full (64 KiB, on Linux), a write to it fails, at
 * once, where a write to any other pipe would wait for the reader. A program that writes as programs write to a pipe
 * (Chromium's, and everything built on it; anything that calls `write` until it fails) stops there, and what SDL
 * returns is what had been written by then: of a picture, its first rows, and the rest of the file missing. A program
 * that waits for the pipe (GTK's, Qt's) is read whole, which is why text and small pictures always were.
 *
 * So the pipe made here blocks whoever writes to it, as GTK's and Qt's do, and it is read until the writer closes
 * it. What stops before then, because the writer said nothing for too long, is nothing at all: never a part of it.
 */

/** A selection the compositor offers: its `wl_data_offer`, and the types it is offered as, in the offerer's order. */
internal class Offered(
	val proxy: MemorySegment,
	val types: PersistentList<String>,
)

/**
 * The seat's selection, heard on a data device of prism's own ([device], which drags are begun from too). Made with
 * the seat, before its thread is begun; what the compositor says of it is heard on that thread.
 */
internal class WaylandSelection(
	private val display: MemorySegment,
	manager: Bound,
	seat: MemorySegment,
	arena: Arena,
) {
	private class Heard {
		/** The offers introduced and not yet said to be anything, each with the types said of it so far. */
		val introduced = HashMap<Long, MutableList<String>>()

		var selection: Offered? = null
	}

	/**
	 * What is heard, changed on the seat's thread and read on whichever asks: an offer is asked for what it holds
	 * and let go of under the one lock, so that none is asked after it is gone.
	 */
	private val heard = Guarded(Heard())

	private val offerListener: MemorySegment =
		listenerOf(
			arena,
			MethodHandles.lookup(),
			this,
			"offered" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS),
			"sourceActions" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT),
			"action" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT),
		)

	private val deviceListener: MemorySegment =
		listenerOf(
			arena,
			MethodHandles.lookup(),
			this,
			"dataOffer" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS),
			"enter" to
				FunctionDescriptor.ofVoid(
					ADDRESS,
					ADDRESS,
					JAVA_INT,
					ADDRESS,
					JAVA_INT,
					JAVA_INT,
					ADDRESS,
				),
			"leave" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS),
			"motion" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT),
			"drop" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS),
			"selection" to FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS),
		)

	/** The seat's data device on prism's connection: on the seat's queue, as what made it is. */
	val device: MemorySegment =
		Wl
			.marshalObject(
				manager.proxy,
				MANAGER_GET_DATA_DEVICE,
				Wl.iface("wl_data_device_interface"),
				manager.version,
				0,
				MemorySegment.NULL,
				seat,
			).also { Wl.addListener(it, deviceListener, MemorySegment.NULL) }

	/** The types the selection is offered as; none where there is no selection, or prism was told of none. */
	fun types(): List<String> = heard.guarded { selection?.types.orEmpty() }

	/**
	 * What the selection holds as [type], asked for: on its way through a pipe, to be read ([Incoming.drained]) on
	 * whichever thread can wait for it. Null where the selection prism was told of is not offered as [type].
	 */
	fun receive(type: String): Incoming? =
		heard.guarded {
			selection?.takeIf { type in it.types }?.let { offered ->
				Posix.pipe()?.let { pipe ->
					Arena.ofConfined().use { name ->
						Wl.marshalReceive(
							offered.proxy,
							OFFER_RECEIVE,
							MemorySegment.NULL,
							Wl.versionOf(offered.proxy),
							0,
							name.allocateFrom(type),
							pipe.writing,
						)
					}
					// The compositor has its own of the end written to, and hands it to whoever copied: this one is
					// closed, so that the pipe ends when theirs is.
					Posix.close(pipe.writing)
					Wl.flush(display)
					Incoming(pipe.reading)
				}
			}
		}

	// ---- what the compositor says, on the seat's thread --------------------------------------------------------------

	/** An offer is introduced: its types follow, and then what it is (the selection, or a drag's). */
	@Suppress("unused", "UNUSED_PARAMETER")
	fun dataOffer(data: MemorySegment, device: MemorySegment, offer: MemorySegment) {
		heard.guarded { introduced[offer.address()] = ArrayList() }
		Wl.addListener(offer, offerListener, MemorySegment.NULL)
	}

	@Suppress("unused", "UNUSED_PARAMETER")
	fun offered(data: MemorySegment, offer: MemorySegment, type: MemorySegment) {
		val name = type.reinterpret(Long.MAX_VALUE).getString(0)

		heard.guarded { introduced[offer.address()]?.add(name) }
	}

	@Suppress("unused", "UNUSED_PARAMETER")
	fun sourceActions(data: MemorySegment, offer: MemorySegment, actions: Int) = Unit

	@Suppress("unused", "UNUSED_PARAMETER")
	fun action(data: MemorySegment, offer: MemorySegment, action: Int) = Unit

	/**
	 * A drag came over one of this process's windows, [offer] what it carries. Drops are SDL's to take, on its own
	 * device, and a compositor may read this device's letting go of the offer as the drop being refused: so it is
	 * only forgotten here, and left as it is.
	 */
	@Suppress("unused", "UNUSED_PARAMETER", "LongParameterList")
	fun enter(
		data: MemorySegment,
		device: MemorySegment,
		serial: Int,
		surface: MemorySegment,
		x: Int,
		y: Int,
		offer: MemorySegment,
	) {
		heard.guarded { introduced.remove(offer.address()) }
	}

	@Suppress("unused", "UNUSED_PARAMETER")
	fun leave(data: MemorySegment, device: MemorySegment) = Unit

	@Suppress("unused", "UNUSED_PARAMETER")
	fun motion(
		data: MemorySegment,
		device: MemorySegment,
		time: Int,
		x: Int,
		y: Int,
	) = Unit

	@Suppress("unused", "UNUSED_PARAMETER")
	fun drop(data: MemorySegment, device: MemorySegment) = Unit

	/** The selection is [offer] from now on, or (NULL) there is none: the one before is let go of. */
	@Suppress("unused", "UNUSED_PARAMETER")
	fun selection(data: MemorySegment, device: MemorySegment, offer: MemorySegment) {
		heard.guarded {
			val was = selection

			selection =
				offer.takeIf { it != MemorySegment.NULL }?.let {
					Offered(it, introduced.remove(it.address()).orEmpty().toPersistentList())
				}
			was?.let {
				Wl.marshalNone(
					it.proxy,
					OFFER_DESTROY,
					MemorySegment.NULL,
					Wl.versionOf(it.proxy),
					Wl.MARSHAL_DESTROY,
					MemorySegment.NULL,
				)
			}
			Log.say { "clipboard: the selection is offered as ${selection?.types ?: "nothing"}" }
		}
		Wl.flush(display)
	}

	private companion object {
		const val MANAGER_GET_DATA_DEVICE = 1
		const val OFFER_RECEIVE = 1
		const val OFFER_DESTROY = 2
	}
}

/** What was asked of the clipboard, on its way: the end of a pipe to read it from, whoever copied writing the other. */
internal class Incoming(
	private val fd: Int,
) {
	/** All of it, read until the writer closes the pipe; null where it did not come whole ([drained]). */
	fun drained(): ByteArray? = Posix.drained(fd)
}

internal fun interface CPipe2 {
	operator fun invoke(fds: MemorySegment, flags: Int): Int
}

internal fun interface CRead {
	operator fun invoke(fd: Int, into: MemorySegment, count: Long): Long
}

internal fun interface CPoll {
	@KeepsErrno
	operator fun invoke(fds: MemorySegment, count: Long, milliseconds: Int): Int
}

/** A pipe's two ends. */
internal class Pipe(
	val reading: Int,
	val writing: Int,
)

/** The C library's pipes, as reading what another program writes needs them. */
internal object Posix {
	private val libc = Library.system
	private val pipe2: CPipe2 = libc.bind("pipe2")
	private val reading: CRead = libc.bind("read")
	private val poll: CPoll = libc.bind("poll")
	private val write: CWrite = libc.bind("write")
	private val closing: CClose = libc.bind("close")

	/** Not handed on to the programs prism starts. */
	private const val O_CLOEXEC = 0x80000
	private const val POLLIN: Short = 1
	private const val CHUNK = 64L * 1024

	/**
	 * How long whoever writes may say nothing before what it writes is given up: long enough for a program to make a
	 * large picture's file before its first byte, and far longer than any takes between two writes.
	 */
	val IDLE: Duration = 15.seconds

	/**
	 * A pipe, both ends blocking: a write to it waits for room, as every program that writes to a pipe expects. Null
	 * where none can be made.
	 */
	fun pipe(): Pipe? =
		Arena.ofConfined().use { memory ->
			val fds = memory.allocate(JAVA_INT, 2)

			if (pipe2(fds, O_CLOEXEC) == 0)
				Pipe(fds.getAtIndex(JAVA_INT, 0), fds.getAtIndex(JAVA_INT, 1))
			else
				null
		}

	fun close(fd: Int) {
		closing(fd)
	}

	/** [bytes] written to [fd], each write waiting for room where the pipe blocks; whether all of it was. */
	fun written(fd: Int, bytes: ByteArray): Boolean =
		Arena.ofConfined().use { memory ->
			val buffer = memory.allocate(bytes.size.toLong().coerceAtLeast(1))

			tailrec fun from(done: Long): Boolean =
				if (done >= bytes.size) {
					true
				} else {
					val wrote = write(fd, buffer.asSlice(done), bytes.size - done)

					if (wrote <= 0)
						false
					else
						from(done + wrote)
				}

			buffer.copyFrom(MemorySegment.ofArray(bytes))
			from(0)
		}

	/**
	 * Everything written to the pipe [fd] reads from, until its writer closes it, and [fd] closed. Null where it did
	 * not come whole: the writer wrote nothing for [idle], the read failed, or there was nothing at all. Never a
	 * part of it, which would be a file cut short that looks like one.
	 */
	fun drained(fd: Int, idle: Duration = IDLE): ByteArray? =
		try {
			Arena.ofConfined().use { memory ->
				val chunk = memory.allocate(CHUNK)
				val waiting = memory.allocate(POLL_FD)
				val read = ByteArrayOutputStream()

				waiting.set(JAVA_INT, 0, fd)
				waiting.set(JAVA_SHORT, POLL_EVENTS, POLLIN)

				/** Whether the rest came, to the writer's closing the pipe. */
				tailrec fun whole(): Boolean {
					val ready = poll(waiting, 1, idle.inWholeMilliseconds.toInt())

					return when {
						ready == 0 -> {
							Log.say { "clipboard: nothing written for $idle; given up" }
							false
						}
						// Woken by a signal, which says nothing of the pipe: waited for again.
						ready < 0 ->
							if (lastErrno() == EINTR)
								whole()
							else
								false
						else -> {
							val count = reading(fd, chunk, CHUNK)

							when {
								count == 0L -> true
								count < 0 -> false
								else -> {
									read.write(chunk.asSlice(0, count).toArray(JAVA_BYTE))
									whole()
								}
							}
						}
					}
				}

				read.takeIf { whole() }?.toByteArray()?.takeIf { it.isNotEmpty() }
			}
		} finally {
			close(fd)
		}

	private const val EINTR = 4

	/** `struct pollfd`: the descriptor, what is waited for, what happened. */
	private val POLL_FD =
		MemoryLayout.structLayout(
			JAVA_INT.withName("fd"),
			JAVA_SHORT.withName("events"),
			JAVA_SHORT.withName("revents"),
		)
	private const val POLL_EVENTS = 4L
}
