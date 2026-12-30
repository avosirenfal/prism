package prism.desktop

import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import prime.linux.AtFlags
import prime.linux.DirentBuffer
import prime.linux.Errno
import prime.linux.Fd
import prime.linux.OpenFlags
import prime.linux.RenameFlags
import prime.linux.Sys
import prime.linux.close
import prime.linux.openat
import prime.linux.rename
import prime.linux.statx
import prime.linux.unlink
import prime.platform.FileKind
import prime.platform.Os

/**
 * [from] given the name [to] by one rename, never over anything that is there; [to], once it is.
 *
 * On Linux the kernel is asked to refuse as it renames (`renameat2` with `RENAME_NOREPLACE`), so nothing made at
 * [to] between a look and the rename is written over. Where a file system cannot be asked that, and elsewhere, what
 * is there is looked for first, which leaves that moment.
 *
 * @throws FileAlreadyExistsException where something is at [to]
 * @throws AtomicMoveNotSupportedException where the two are on different volumes, which no rename crosses
 */
fun renamed(from: Path, to: Path): Path {
	val asked =
		if (Os.current == Os.Linux)
			rename(Fd.CWD, from.toString(), Fd.CWD, to.toString(), RenameFlags.NO_REPLACE)
		else
			null

	return when {
		asked is Sys.Ok -> to
		asked is Sys.Failed && asked.errno == Errno.EEXIST -> throw FileAlreadyExistsException(
			to.toString(),
		)
		asked is Sys.Failed && asked.errno == Errno.EXDEV ->
			throw AtomicMoveNotSupportedException(
				from.toString(),
				to.toString(),
				"on different volumes",
			)
		// Not asked, or refused for another reason, which the JVM says the why of better.
		else -> {
			if (Files.exists(to, LinkOption.NOFOLLOW_LINKS))
				throw FileAlreadyExistsException(to.toString())
			Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
		}
	}
}

/**
 * A folder emptied on Linux by its descriptor: each entry is removed by its name under the folder that is open
 * (`unlinkat`), and a folder in it opened by its name under that, never through a link. So what is removed is what
 * is in the folder that was opened, whatever is done meanwhile to the names that led to it (a folder on the way
 * swapped for a link to somewhere else); and a deep tree is not looked up from its root again for every entry.
 */
internal object LinuxErasing {
	val there: Boolean get() = Os.current == Os.Linux

	/**
	 * What [folder] holds removed, [going] asked of each entry before it is; whether all of it is gone. Throws at
	 * the first entry that cannot be, having removed what came before it.
	 */
	fun emptied(folder: Path, going: (Path) -> Boolean): Boolean {
		val dir =
			when (
				val opened =
					openat(
						Fd.CWD,
						folder.toString(),
						OpenFlags.DIRECTORY_FOR_READING,
					)
			) {
				is Sys.Ok -> opened.value
				is Sys.Failed -> throw failed(folder, opened.errno)
			}

		return try {
			emptied(dir, folder, going)
		} finally {
			close(dir)
		}
	}

	private fun emptied(dir: Fd, at: Path, going: (Path) -> Boolean): Boolean =
		Arena.ofConfined().use { arena ->
			val buffer = DirentBuffer(arena)
			val scratch = arena.allocate(STATX_BYTES, 8)

			while (true) {
				val length =
					when (val filled = buffer.fill(dir)) {
						is Sys.Ok -> filled.value
						is Sys.Failed -> throw failed(at, filled.errno)
					}

				if (length == 0)
					break
				buffer.forEach(length) { _, kind, name, nameLength ->
					val named = buffer.nameSegment(name, nameLength)
					val entry = at.resolve(buffer.nameString(name))
					val folder = (kind ?: kindOf(dir, named, scratch)) == FileKind.Directory

					if (folder && !within(dir, named, entry, going))
						return@use false
					if (!going(entry))
						return@use false
					when (val removed = unlink(dir, named, directory = folder)) {
						is Sys.Ok -> Unit
						// Gone already, by another's hand: it was to go.
						is Sys.Failed ->
							if (removed.errno !=
								Errno.ENOENT
							)
								throw failed(entry, removed.errno)
					}
				}
			}

			true
		}

	/** The folder [named] under [dir] emptied, which is at [entry]; whether all of it is gone. */
	private fun within(
		dir: Fd,
		named: MemorySegment,
		entry: Path,
		going: (Path) -> Boolean,
	): Boolean =
		when (val opened = openat(dir, named, OpenFlags.DIRECTORY_FOR_READING)) {
			is Sys.Ok ->
				try {
					emptied(opened.value, entry, going)
				} finally {
					close(opened.value)
				}
			is Sys.Failed ->
				when (opened.errno) {
					Errno.ENOENT -> true
					// Deeper than this process may hold folders open: the rest of the way by its names.
					Errno.EMFILE -> erasedByPath(entry, going, itself = false)
					else -> throw failed(entry, opened.errno)
				}
		}

	private fun kindOf(dir: Fd, named: MemorySegment, scratch: MemorySegment): FileKind? =
		(statx(dir, named, AtFlags.SYMLINK_NO_FOLLOW, scratch) as? Sys.Ok)?.value?.kind

	private fun failed(at: Path, errno: Errno): IOException =
		when (errno) {
			Errno.EACCES, Errno.EPERM -> AccessDeniedException(at.toString())
			Errno.ENOTEMPTY -> DirectoryNotEmptyException(at.toString())
			else -> FileSystemException(at.toString(), null, errno.name)
		}

	private const val STATX_BYTES = 256L
}
