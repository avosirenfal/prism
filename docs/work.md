# What prism does in the background

Reading folders, copying files, running commands, reading a whole disk into the index: all of it is done off the
thread that draws the windows, as coroutines. This page says how that is arranged, and what each arrangement is there
to make impossible. The parts that are not prism's own are in primelibs' `coroutines` module.

## A copy, followed through

A folder of photographs is copied to a stick. The reducer answers the paste with `Effect.Make(Change.Copy(…))`. The
session, carrying that out, does three things in one line each (`Session.perform`, browser/session.kt):

1. It begins a *run* for the task (`runs.begin(task)`), which gives the copy a stop of its own. From this moment the
   copy's Cancel button, and the window closing, can reach it, though no thread has yet started on it.
2. It starts the copy as a coroutine in a scope that is the process's and not the window's (`Unfinished`), so that the
   copy is brought to a tidy end whether or not the window is still there to hear how it went.
3. It waits, in the window's own scope, for the answer, and sends it to the reducer.

The copy itself (`Hauling.copied`, browser/source.kt) walks the folder on a thread of the pool that waits on the
system, a file at a time and eight megabytes of a file at a time, telling the window how far it has come.

Cancel is pressed. The run's stop is asked. The thread, which is waiting in a write to a slow stick, is interrupted
and the write ends. The half-written file is removed, to its end and without being interrupted again. The copy then
*answers*: "part of it was done, and this is what takes that part back". The window shows nothing under way, and
Ctrl+Z removes the photographs that did go across.

## Stopped, and cancelled

Those are two different things, and the copy above needed the first.

- **Cancelled** is what a coroutine is when its scope is done with. A cancelled coroutine throws
  `CancellationException` out of whatever it was doing, and answers nobody. That is right for a folder being read
  for a window that has closed: there is no one to tell.
- **Stopped** is what work is when someone asks it to go no further and still wants to know what it did. A copy that
  is stopped has to come back with its undo.

Coroutines give the first and not the second. So there is `Stop` (primelibs, `coroutines/stop.kt`). Work that can be
stopped runs each of its pieces through `stop.unlessStopped { … }`. That runs the piece as a child coroutine and
cancels *the child* when the stop is asked, so everything a cancellation does for free (ending a `delay`, interrupting
a blocking call that was started with `interruptibly`) happens to the piece, while the work around it is not
cancelled and goes on to tidy up and answer. `unlessStopped` gives back what the piece made, or `null` where it was
stopped. If it is the *caller* that is cancelled, that is thrown as ever: a stop never hides a cancellation.

What must run to its end whatever is asked meanwhile is wrapped in `whole { … }`: removing the half of a file that
was copied, removing a source once its copy is whole, moving one entry into the trash together with its record.

Three things follow from the types, and need no care at each place that uses them:

- A stop asked before the work has started is not lost: a piece that begins after it is not begun.
- A stop cannot interrupt the tidying up, since `whole` is not the child that was cancelled.
- Nothing has to hand the worker "how to stop me" at the right moment, since the stop exists before the work does.

A window's tasks are kept in `Runs` (`coroutines/runs.kt`): each with its stop, stopped one by one by name, and all
at once when the window closes. It is one value changed whole, so a piece of work was either there when the window
closed, and was stopped, or began afterwards, and is stopped as it begins.

A command prism waits for (an action's, a listing's) is not ended by an interrupt but by being killed, so it is run
with `endedBy`, which is told by the command how to end it and does so on a stop or a cancellation alike.

## Failures that must not be swallowed

`catch (e: Exception)` catches a cancellation too, and so does `runCatching`. Code that does either, in a coroutine,
goes on working after it was told to stop. Rather than remember that at each `try`, there is one function,
`attempted { … }`, that turns a failure into a value (`Attempt.Did`, `Attempt.Failed`) and always throws a
cancellation on; and the house lint (primelibs' `ktlint-rules`) refuses the other ways of doing it:

| Rule | What it refuses | Why |
|---|---|---|
| `no-broad-catch` | `catch` of `Exception`, `Throwable`, `RuntimeException` | takes a cancellation for a failure |
| `no-run-catching` | `runCatching` | the same |
| `no-swallowed-cancellation` | a `CancellationException` caught and not thrown again | the work goes on |
| `no-with-timeout` | `withTimeout` | it says "ran out of time" by cancelling; `withTimeoutOrNull` says it with a value |
| `no-global-dispatchers` | `Dispatchers.Default`, `Dispatchers.IO` | threads outside the pool below |

Where catching everything is right (a callback the system calls, out of which nothing may be thrown), the place says
so with a suppression and the reason. Tests are let off all but the cancellation rule.

## The threads

There is one pool (`Pool.machine`, `coroutines/pool.kt`), with two kinds of thread that cannot take each other's:

- **Computing** threads, for work that uses a core while it runs. There are as many as the machine has cores, less
  one. The one left over is for the thread that draws frames, which therefore always finds a core free. That is so
  because there are no more threads than that, not because of a thread priority, which each system honours in its
  own way or not at all. Work asked of them is done in the order of its rank (`Rank.SEEN` before `Rank.USUAL` before
  `Rank.BULK`), so what someone is looking at is not queued behind what nobody waits for.
- **Waiting** threads, for work that spends its time waiting in the system: a folder read, a file copied. A thread
  that is waiting uses no core, so these are not counted against the cores. There are at most 256, made as they are
  needed and let go when idle.

Reading a whole disk (`Scanner`, index/scan.kt) is a fork-join pool of its own, since its work is a tree that its
threads share by stealing from each other, and its inner loop is not something to suspend in. In the process that
draws windows it *borrows* its threads from the computing threads (`Pool.lend`): while it runs, that many fewer
compute, so the two together are still no more than the cores less one. A command that only scans (`prism scan`,
`prism index`) uses every core, having no frame to draw.

Nothing in a hot loop suspends. A copy looks at its stop between pieces of a file; a scan does not look at all.

## A share that does not answer

A share is mounted from a server (NFS, by default "hard"), and the server goes away. Every call into that share now
waits in the kernel, for ever, and cannot be interrupted: nothing a process does calls it back. A thread that made
such a call is lost until the server returns.

prism cannot prevent that, so it keeps it from spreading (`Reach`, browser/reach.kt, over `Lanes`,
`coroutines/lanes.kt`). An example, as the test follows it (`ReachTest`):

1. The share is clicked. Its folder is asked for, and five seconds pass with no answer and no sign of life. The read
   is given up on. Where the files would be it says **“nas” is not answering**, and under that how many requests
   have been waiting on it and for how long.
2. A folder inside the share is clicked. Nothing is asked of the server at all: the message is shown at once. So one
   thread is lost to the dead share, not one for every click.
3. A folder on the machine's own disk is clicked, and is read as ever.
4. The server comes back. The folder that was showing the message is read and shown, without anyone asking again.

Each read is counted against what its path is on, its *lane*. A share is one lane: it answers or does not as a
whole. A folder of the machine's own disk is a lane to itself, so **local disks are never held back by one
another**, and nothing limits how many reads are asked of anything that answers.

A lane is *silent* while some read begun on it has gone five seconds without finishing or giving a beat (a long
folder gives one with each bufferful, so a folder of a million entries is not taken for a dead one). That is the
whole of the rule, and it is why the message cannot be left up by mistake: what is silent is not set when a read
times out and cleared when something notices, it is *worked out*, by one thread that does nothing else, from the
reads in flight and the clock. When the stuck read returns, however much later and however it ends, the next
working-out finds nothing silent, and the window, which has been following that, reads the folder again
(`Answer.Stood`). The window does not remember that it was told so either: for as long as the
message is what it shows, what it shows is compared with what is silent whenever either changes. The read that was given up on answers to nobody; its result is dropped.

A change (a copy into the share) is not begun where its share is silent, and says why. It is not itself timed:
a large file is long in the writing and gives no sign meanwhile, and that must not be taken for a share that has
gone (which would have a long copy into Downloads say that Downloads is not answering). A change that does come to
wait on a dead share is found out by the next read there.

If every waiting thread is held, and some by shares that do not answer, a read that cannot begin says so in the
same place: **Everything prism reads with is waiting**, with each share, where it is mounted, and how many requests
it holds. That is over as soon as a thread is free, whatever is still silent.

Everything that reads the disk for a window goes through that one gate (`Reach.read`, and `Reach.readEach` for many
paths at once, which asks those on one share together): a folder's entries, the trash, what is at a typed path, the
sizes and dates of search results, the rows of the Recents page, a preview, the properties window. Each says what
"not answered" is in its own terms: a folder says so where its entries would be, a search result's size stays asked
for, a recent file on a dead share is left out. Thumbnails are not made for a share that is silent.

A link from a folder of this machine into a share is followed before anything is asked (`Reach.laneOf`): the link is
read from this machine, which asks nothing of the share, and what it leads into is known by name. So a folder
reached through a link is asked through the share it is really on, and it is the share that is said not to answer.

One limit, plainly. A thumbnail being made when a share first goes silent waits on it, as many at once as thumbnails
are made at once and no more; and the first hang on a share is found by a folder read, not by a thumbnail.

## io_uring

Linux can be asked for many system calls at once through a ring of memory shared with the kernel. prism looks, once,
whether the kernel gives one that works (`Ring.supported`, primelibs' `linux/ring.kt`): it does not on kernels before
5.6, where the administrator has switched it off, or in most containers. `--no-uring`, on any command, says not to
use it. Without it everything is asked by a call of its own, as before.

It is used for one thing: asking about the entries of a folder **on another machine**, 256 at a time, where each
question is a trip to the server and back and they are worth sending together. It is deliberately not used for
folders on the machine's own disks. Measured on 100,000 files in one folder on an SSD:

| | one call each | through a ring |
|---|---|---|
| folder already in memory | 99 ms | 213 ms |
| folder read from the disk (three runs) | 374, 379, 377 ms | 376, 312, 341 ms |

Why a ring is slower here, when it is there to save the cost of calls. What it saves is the crossing into the
kernel and back, and only for operations the kernel can finish on the spot inside the one call that submits them (a
read from a socket that has data). `statx` is not one of those: the kernel marks every `statx` asked through a ring
to be done by a worker thread of its own (`REQ_F_FORCE_ASYNC`, io_uring/statx.c), since looking a path up may sleep.
So each of the 100,000 is queued, a worker is woken, it does the same `statx` a call would have done, and posts the
answer back. The work is unchanged and a hand-off between threads is added to each. The same measurement shows it:

| 100,000 `statx`, folder in memory | |
|---|---|
| plain calls, one thread | 90 ms |
| plain calls, four threads (as many as cores) | 23 ms |
| through a ring, which ran four kernel workers | 217 ms for the whole listing, against 111 ms plain |

What a ring does give is many in flight at once without a thread of prism's for each, which is worth having where
each answer is a wait (a server's) and not where it is a microsecond of work. The measurement is
`RingEntriesTest.howLongEachTakes`, run with `PRISM_BENCH=1`. The gain over a network has not been measured: there
was no share to measure it on.

The kernel has no ring operation for listing a directory, so names are still read with `getdents64`. And a ring is no
way round a dead share: what is asked through it waits in the kernel just as a thread would.

Other calls prism now makes itself rather than through the JVM: `renameat2` with `RENAME_NOREPLACE` (above), and
`unlinkat` relative to an open directory is bound for deleting, though deleting still goes by path.
