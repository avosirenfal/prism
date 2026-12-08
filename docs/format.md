# The index's file

The index lives in one file, `$XDG_CACHE_HOME/prism/index.prism` by default (`~/.cache/prism/index.prism`): a
cache, since it can always be made again by indexing, and in a folder the index itself leaves out. This document says
what is in it, byte by byte, and why it is laid out so. The code is `prism.index.IndexFile`.

## The idea

A daemon keeps the index current as files change, in memory. Its file is the index **written whole**: one
**snapshot** of it, compacted, each block written as the chunks the index holds it in, which are packed already
(docs/plan.md, "In memory, and on disk"). Packed, an index is small (a few megabytes for millions of entries), so
writing all of it costs little, and a file of one snapshot is read at once. What is in the file is what is in memory,
byte for byte: writing a block is copying its chunks out, and reading one is copying them in, so at no point is an
array as long as the index made.

It is not written often. A daemon writes it once an hour, and as it closes; and once more at the start, as soon as
the first index there is has been read, since reading the disk is the one thing that takes long. What is lost with
an hour that was not written (the power gone) is small: the roots are read again as a daemon starts, so the index is
right either way, and only when the files made in that hour were first seen is forgotten.

The file is never written where it lies. A new one is written under another name beside it, flushed to the disk,
and renamed over the old one, which rename(2) does as one step (`Snapshot`, `shared/whole.kt`): the old index is
there, whole, until the new one is, and is gone only by the rename that puts the new one in its place. A reader sees
the old file or the new one, never half of either, and at no moment is there no index.

### Files with changes after the snapshot

Versions before this one added to the file between snapshots: after the snapshot came **frames of changes**, each a
batch of what had changed since the last, appended every few seconds, and the file was written anew once they were a
quarter of the snapshot's size. Nothing writes those any more, but a file that has them is still read: reading it is
reading the snapshot and making each batch of changes after it, in order. Since every change says what is so now
rather than what happened (an entry and everything under it is as this tree says, or is absent), making one twice is
the same as making it once. The first write after such a file is read makes it one snapshot.

The changes are all made to one working copy of the index (`Index.Changing`), which finds the block a change is made
in by where its root is. Such a file could hold tens of thousands of changes, and they are read before a window
opens: made one at a time to an index made anew for each, every change went over every block the changes before it
had placed, and a day's changes took the best part of a minute to read. Now 24,000 are read in under a second, and
four times as many take four times as long (`FileTest`).

Every frame is compressed with zstd (through zstd-jni, which carries the native library for each platform in its jar),
at level 3, and carries a CRC-32C of its compressed bytes. A block's chunks are packed before they are written, so
compressing a snapshot's frame finds little left to do in them and takes little time; it is what packs the rest
(places, devices, where each chunk starts). A frame that fails its check, and anything after it, is dropped: the
index is what the frames before it say.

## Byte by byte

Numbers in headers are little-endian. Inside a payload, counts and lengths are unsigned LEB128 varints (seven bits a
byte, the low bits first, the top bit set on every byte but the last), and signed numbers are zigzagged first
(`0, -1, 1, -2, ...` as `0, 1, 2, 3, ...`), so a small number either way takes one byte.

### The header: 16 bytes

| offset | size | what |
|---|---|---|
| 0 | 8 | `PRISMIDX` in ASCII |
| 8 | 2 | the version: 5 (version 4 had a block a column at a time, every entry's depth and then every entry's name and so on, the frame compressing them all together; version 3 had no first sightings, and kept what the picker gave, which is now kept on its own; version 2 had each device's number as a stat gives it alone; version 1 was compressed with DEFLATE and had no inodes; a file of another version is not read, and the index is made again) |
| 10 | 6 | zeros |

### A frame: 16 bytes, then the stored payload

| offset | size | what |
|---|---|---|
| 0 | 1 | the kind: 1 a snapshot, 2 changes |
| 1 | 3 | zeros |
| 4 | 4 | the payload's length, decompressed |
| 8 | 4 | the stored length, compressed |
| 12 | 4 | the CRC-32C of the stored bytes |
| 16 | stored length | the payload, compressed: one zstd frame |

### A snapshot's payload

| what | how |
|---|---|
| the roots | a count, then each root's path as bytes |
| the blocks | a count, then each block, one a root, in the order of their roots' paths |

Bytes are written as their length plus one, then the bytes, so that a length of 0 is "none": `[n + 1][n bytes]`.

### A block

A block is one tree of entries in preorder (each entry before everything under it, which follows it at once), the
children of a folder in the order of their names' bytes. The index holds a block packed: its entries are cut into
chunks of 4,096, in their order (the last chunk holds what is left), and each chunk is compressed alone. A block is
written as those chunks:

| what | how |
|---|---|
| the root's path | bytes |
| the devices | a count, then each: its major and minor numbers as a stat gives them, its major and minor numbers as the kernel has them (as mountinfo lists them, and as the watcher names them; on btrfs, not a subvolume's own), and its file system type as bytes (none where unknown) |
| the number of entries | a count |
| the chunks | one for every 4,096 entries, in order, each as below |

The root is the first entry, and is named as the last level of its path (the root `/` has an empty name, the only
one).

### A chunk

A chunk says first where it starts, which is what lets it be read without the chunks before it: the folders its
first entry is in, from the block's root down, and the entry itself last.

| what | how |
|---|---|
| how deep it starts | a count: the levels from the block's root to the chunk's first entry, both counted (1 for the first chunk, which starts at the root) |
| the entry at each level | for each level, a count: which of the block's entries it is; the last is the chunk's first entry |
| where each ends | for each level, a count: the entry after the last one under it |
| the name at each level | for each level, bytes: the entry's name as it is |
| the shape | bytes: a zstd frame |
| the names, folded | bytes: a zstd frame |
| what folding changed | bytes: a zstd frame, or no bytes at all |
| when each was first seen | bytes: a zstd frame, or no bytes at all |
| the devices of the entries | bytes: a zstd frame, or no bytes at all |
| the inodes | bytes: a zstd frame |

The streams are apart so that what reads a chunk unpacks only what it looks at: a search for a name never unpacks an
inode. Each stream is compressed at level 3, and holds, once unpacked:

| stream | what |
|---|---|
| the shape | for each entry, its name's length, a count; then for each entry after the chunk's first, its depth less the depth of the entry before it, signed; then for each entry, its kind, one byte: 0 folder, 1 file, 2 link to a folder, 3 link to a file, 4 link to something else, 5 broken link; then for each folder, a count: how many entries are under it |
| the names, folded | every name's bytes, folded to lower case, back to back |
| what folding changed | every byte of the names as they are, xored with the same byte of the names folded, which is exact whatever the bytes are; no bytes at all where folding changes nothing in the chunk |
| when each was first seen | for each entry, the seconds since 1970 when the index first held it (0 for one held since its root was first indexed, whose age that says nothing of), less those of the entry before it (the chunk's first, less 0), signed, as 32 bits wrap; no bytes at all where every one is 0 |
| the devices of the entries | for each entry, a count: which of the block's devices it is on; no bytes at all where every entry is on the first |
| the inodes | for each entry, its inode less the inode of the entry before it (the chunk's first, less 0), signed, as 64 bits wrap |

Depths step by -1, 0 or 1 most of the time, and entries made together have inodes close together, so both take a
byte an entry before compression and far less after it. An inode that needs all of 64 bits costs its own entry more
bytes, and no other.

Reading a block copies its chunks in, and then reads every one of them through once to check that they are a block
(`Chunks.checked`), since everything else relies on it: that each stream unpacks, and is exactly as long as what is
read of it; that each entry is in a folder, which ends where it is said to; that a folder's entries are in the order
of their names, no two alike, as a child is found by its name among them; that the names folded are the names, folded;
that each chunk starts in the folders it says it does; that every kind is one, and every device one of the block's.
Chunks that are not a block are a frame that does not read, which is dropped as a damaged one is.

A folder's inode is its own, as reading it gives it: for a mount point, the inode of the root of what is mounted there,
not of the folder it covers, since that is the folder a change in it happens in. The watcher names the folder a change
happened in by device and inode, and the index finds it by those two (`Index.foldersAt`), in each device's folders
put in the order of their inodes the first time it is asked.

### A frame of changes' payload

A count, then each change: a kind byte, then its body.

| kind | change | body |
|---|---|---|
| 1 | indexed: a root of the index, held as this tree | a block |
| 2 | present: the entry at the block's root is as this tree says | a block |
| 3 | absent: nothing at this path, nor under it | a path as bytes |

A tree read again is written with every entry seen when it was read; reading the frame back makes the change again,
which keeps for what the index held already when it was first seen, as making it did.

## Sizes

The index of this development container's `/` (192,965 entries, its caches and build trees left out) is 909 KB and
reads back in 45 ms. A made-up tree of 3,000,000 entries (`SearchBenchmark`) writes a file of 11.3 MB in 0.07 to
0.09 s and reads back in 0.20 to 0.25 s, on 4 processors. Version 4, which compressed a block's columns whole and
harder, wrote that tree as 8.4 MB in 1.3 to 1.4 s and read it back in 0.49 s, measured in the same container on the
same day; of the container's `/`, then 190,589 entries, it made 563 KB. So a file is a third to a half again as
large as it was, for a block that is never unpacked whole and a write that is a copy.

## The usage, kept on its own

What the picker gave, and from where, is kept in `$XDG_STATE_HOME/prism/usage.prism` (`prism.index.UsageFile`):
not in the index's file, nor beside it, since the index can be made again from the disk, and this cannot (docs/search.md, "Which results
come first"). It is small (a place for each thing picked lately, and each folder picked from), so it is written whole
each time, beside itself and renamed over, as a snapshot is. Numbers are big-endian, as Java's `DataOutputStream`
writes them.

| what | how |
|---|---|
| `PRISMUSE` | 8 bytes of ASCII |
| the version: 1 | 2 bytes |
| how many places | 4 bytes |
| each place, in the order of their paths' bytes | its path's length (2 bytes) and bytes; its weight, as of when it was last used (an 8-byte double); when it was last used, and when it was last picked itself (the milliseconds since 1970, 8 bytes each; the least 64-bit number for never) |
| a CRC-32C of everything before it | 4 bytes |

A file that is not one, or whose check fails, is read as no usage at all, and the picker says so.
