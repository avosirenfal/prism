# Searching the index

The index is there to answer a few typed words with every file on the machine that fits them, the way Everything and
Listary do. This document says what a query means; how its text is read, however unfinished or malformed, into a tree
that can be coloured part by part and a query that can be searched for; how a query is written in Kotlin; and how a
search runs over the index's columns.

## A query, by example

A query is terms separated by spaces, and a result must pass every one of them. Take `report ext:pdf -dir:old`:

- `report` passes any entry whose name, before its extension, contains "report": `q4-report.pdf`, `report.docx`;
- `ext:pdf` passes entries whose extension is `pdf`;
- `-dir:old` passes entries that are not under a folder named `old`.

So the query finds PDFs with "report" in their names, outside any `old` folder. Terms are never combined with "or",
even when two say the same kind of thing: `ext:jpg ext:png` finds nothing, since no name ends in both. Alternatives
are written with braces inside one term instead: `ext:{jpg,png}`.

Every match ignores case, unless a term says otherwise or the search as a whole is made case sensitive (a toggle in
the picker, not part of the language).

## Names: the stem, and the whole name

A name has a stem and an extension. The extension starts at the last `.`, so `v1.2 notes.txt` has the stem
`v1.2 notes` and the extension `txt`. Two exceptions:

- `.tar.` followed by anything is one extension: `archive.tar.gz` has the stem `archive` and the extension `tar.gz`;
- a leading `.` belongs to the stem, so `.gitignore` is all stem, and has no extension.

Which part of a name a term is matched against is decided by where the term's own `.` is:

| the term | is matched against | so |
|---|---|---|
| has no `.` (`report`, `jpg`, `asdf*`) | the stem | `jpg` does not find `photo.jpg`, and does find `jpg.png`; `asdf*` and `*asdf` do not find `whatever.asdf` |
| starts with a `.` (`.jpg`, `.*metis`) | the extension, with its dot; or the whole of a name that begins with a dot | `.jpg` finds `photo.jpg` and a file named `.jpg`; `.git` finds `.gitignore`; `.2` does not find `v1.2 notes.txt` |
| has a `.` elsewhere (`report.pdf`, `awoo.z`) | the whole name | `awoo.z` finds `lets_awoo.zip` |

Typed as far as `.jp`, a term finds `.jpg` and `.jpeg` alike, and `.gz` and `.tar` both find `archive.tar.gz`.
`ext:` (below) is stricter: it is the whole of an extension, and a hidden name has none.

A bare word with no glob characters is found anywhere in what it matches: `report` finds `q4-report.pdf`, and `notes`
finds `v1.2 notes.txt`. Two anchors hold it in place: `^` before a term holds it to the start (`^report`), and `$`
after it holds it to the end (`report$`, `report.pdf$`). `=` before a term is both: `=thing` is a stem that is exactly
`thing` (so `thing.zip` and `thing.tar.gz`), and `=thing.zip` is a whole name that is exactly that.

Because `=` follows the same rule, `=.bashrc` is a whole name that is exactly `.bashrc`, and `.pdf$` a name that ends
in `.pdf`, which is the extension and nothing else.

## Globs

A word with a glob character is a glob, found anywhere in the stem (or the whole name, by the same rule) just as a
plain word is:

| glob | means |
|---|---|
| `*` | any run of characters, none included |
| `?` | one character |
| `[abc]`, `[a-z]`, `[0-5]` | one character of a class; `[!a-z]` one not of it |
| `{a,b}` | one of several; they may hold globs of their own |
| `\` | the next character as itself |

So `.*metis` is an extension, or a hidden name, with `metis` after its dot (`whatever.ngfx-metis`,
`.whatever-metis`); `*.{jpg,png}` a name with `.jpg` or `.png` in it; `img_????` a stem with `img_` and four
characters in it; and
`\[draft\]*` a stem with the literal `[draft]` in it. The anchors hold a glob as they hold a word: `*.jpg$` is a
name that ends in `.jpg` (as `ext:jpg` is), `^img_*` a stem that starts with `img_`, and `=img_????` a stem that is
`img_` and four characters and nothing else. A `*` at an end that nothing holds says nothing: `*.jpg` and `.jpg`
find the same names.

Only a name term is found anywhere. A level of a path (`photos/*.jpg`'s `photos`), and what `dir:`, `ext:`, `type:`
and `mount:` take, are globs over the whole of what they name.

## Quoted and raw terms

`"..."` is a bare term that may hold spaces: `"tax return"`, or the glob `"tax *.pdf"`. `\"` is a quote inside one. A
name that starts with `-` must be quoted (`"-notes"`), since a bare `-` negates.

Flags before the quotes change how it is read, in any order, so `rc"..."` and `cr"..."` are the same:

| flag | means |
|---|---|
| `r` | raw: nothing inside is special, and it is found as a substring: `r"img_*"` is the five characters `img_*` |
| `c` | case sensitive: `c"README"` |
| `i` | case insensitive, whatever the toggle says: `i"readme"` |

`c` and `i` cannot be used together. A raw literal with a quote in it is written `r#"say "hi""#`. Anchors work on
these too: `=r"!weird*name"`, `r"!x"$`.

## Paths

A term with a `/` in it is a path. Each `/` is one level:

- a relative path matches the end of an entry's path: `funny/*.jpg` is a JPEG directly inside any folder named
  `funny`;
- an absolute path matches the whole path: `/home/*/Documents/*.pdf` is a PDF directly in any user's `Documents`;
- `**` is any number of levels, as a whole level (`funny/**/b`) or starting the last one (`funny/**.jpg`, which is
  `funny/**` and then `*.jpg`);
- a trailing `/` is a folder, and a last level of `**` is everything under one, at any depth: `work/2024/`,
  `/mnt/photos/**` (what a folder term finds is the next section);
- `~` is the home folder, and `~name` is a folder the user has named so, an alias for one folder or several:
  `~/Downloads/`, `~reports/`.
- `:here` is the folder the window being searched from shows: `:here` alone is everything under it, at any depth,
  and `:here/notes/` and `:here/*.jpg` are paths that start at it. It is read where there is such a folder (an
  explorer's or a picker's window on a folder, and the results of a search opened from one); where there is none
  (the launcher, the command line) it is a problem, and says so.

The levels before the last are matched exactly (a whole level's name, ignoring case), unless they are globs. The last
level is matched as a name term is: a substring of the stem, with the stem rule and anchors. So `funny/rep` is an
entry directly in a `funny` folder whose stem contains "rep", and `~/Downloads/inv` is one directly in your
`Downloads` whose stem contains "inv".

## Regexes

`r/.../flags` is a Java regular expression, found anywhere in the whole name (the stem rule does not apply to it):
`r/^img_\d{4}\.jpe?g$/`. Its flags:

| flag | means |
|---|---|
| `s` | match the stem only |
| `p` | match the whole path |
| `c` | case sensitive |
| `i` | case insensitive, whatever the toggle says |

`s` and `p` cannot be used together, nor `c` and `i`.

## Modifiers

A modifier is `name:value`; its value may be quoted (`dir:"old photos"`), and a name that is not one of these is an
error.

**`dir:PATTERN[:DEPTH]`** is an entry with an ancestor folder whose name is `PATTERN` (exactly, ignoring case; a glob
or braces are allowed), or, where `PATTERN` has a `/` or starts with `~`, an ancestor at that path. `DEPTH` is how far
up the ancestor may be, the parent being 1: `n` exactly, `a-b` from `a` to `b`, `a-` at least `a`. Without it, any
distance. So `dir:funny:1 type:image` is an image directly in a `funny` folder, and `dir:work dir:2024` is under both
a `work` folder and a `2024` folder, nested either way, where `dir:work/2024` wants the `2024` inside the `work`.

**`ext:EXT`** is an extension, matched at any extension boundary: `archive.tar.gz` has `tar.gz` and `gz`, so both
`ext:gz` and `ext:tar.gz` find it. Globs and braces are allowed (`ext:{jpg,png,webp}`), and so is a regex between
slashes, which must match the whole of an extension (`ext:/jpe?g/i`). A dot before it is the boundary, not part of
it, so `ext:.pdf` is `ext:pdf`; quoted, it takes `c` and `i` as a name term does (`ext:c"PDF"`).

**`type:GROUP`** is any extension of a group: `archive`, `audio`, `code`, `document`, `font`, `image`, `text`,
`video` (the lists are in `prism.index.query.Group`).

**`is:FLAG`** is one of:

| flag | means |
|---|---|
| `hidden` | a name that starts with `.` |
| `file` | a file, or a link to one |
| `dir` | a folder, or a link to one |
| `symlink` | any link, a broken one included |

So `is:file -is:symlink` is regular files only, and `is:dir is:symlink` is links to folders. Braces give
alternatives: `is:{file,symlink}`. A file picker implies `is:file`, and a folder picker `is:dir`.

**`recent:WHEN`** is an entry given by the picker since `WHEN` (as the usage says: "Which
results come first", below): `today` and `yesterday` (from the start of the day),
a weekday such as `wednesday` (from the start of the latest one, today if today is that day), or a duration: a number
and `s`, `m` (minutes), `h`, `d` or `w`: `5m`, `24h`, `2d`, `1w`.

**`new:WHEN`** is an entry the index first saw since `WHEN` (written as `recent:`'s is): made, or moved in, while
the index was kept ("How new something is", below). What was there when its root was first indexed was never seen to
turn up, so `new:` never finds it, however long ago `WHEN` is.

**`mount:FSTYPE`** is an entry on a file system of that type, as `/proc/self/mountinfo` names it: `mount:zfs`,
`-mount:ntfs`.

A `-` before any term negates it, and each negated term excludes on its own: `-ext:jpg -ext:png` excludes both.

## Every example, as a test

`index/src/test/kotlin/prism/index/searchtest.kt` holds every example above and in the original brief, written in
the DSL, run against a tree made for them and indexed by the real indexer, each checked entry for entry against what it
should find. Each one's text form is the comment above it. `parsertest.kt` reads each of those texts and checks that
it reads, with nothing wrong, to the very query the DSL builds.

## Reading a query's text

A query is read as it is typed, a character at a time, and the picker shows results for it at every moment. So most of
the text it reads is not finished: `"tax re` is a quote not closed yet, `img_[0-` a class not closed yet, `report ext:`
a modifier with nothing after it yet. Reading has to give, for any text at all, two things: a query to search for now,
and a tree of the text that says what each part of it is and what is wrong where, to colour it by.

### Three steps

Take `-ext:{jpg,pn`, typed that far.

1. **The grammar** reads the text into a tree, and never fails: a quote not closed runs to the end of the text, a
   character no rule expects is a term's junk, so there is always a tree. Here the tree is one term: a negation at
   0..1, then a modifier whose name `ext` is at 1..4, its colon at 4..5, and its value, the bare words `{jpg,pn`, at
   5..12. Every node has its span (`prism.index.query.TermSyntax`, `BodySyntax`, `TextSyntax`, ...).
2. **The meaning** of each term is made from its part of the tree, with what is wrong with it. Here the value is a glob
   whose `{` is not closed. That runs to the end of the text, so it is *unfinished*: the glob is closed at the end, as
   `{jpg,pn}`, and the term means "not an extension of jpg or pn". Results show at once, and change as `g}` is typed.
3. **The marks** colour the text, from the tree alone: `-` a negation, `ext` a modifier, `:` a colon, `{` `,` a
   wildcard, `jpg` `pn` a modifier's value. A view draws the problems over them.

`QueryText.read(text)` does all three, and gives a `ReadQuery`: its `syntax`, each term's meaning and problems, the
`query` to search for, the `problems`, and the `marks`.

### Unfinished, and invalid

A problem is one of two kinds, by one rule: where it runs to the end of the text (where the cursor most likely is), it
is **unfinished**; anywhere else, or where no more typing would mend it, it is **invalid**.

- An unfinished term is finished as well as it can be, and searched for: a quote or a regex not closed runs to the end
  (`"tax re` is a search for `tax re`), a `[` or `{` not closed is closed at the end. One that has nothing to search
  for yet (`ext:`, `recent:5`, `type:ima`, a lone `-`) is left out until it has.
- An invalid term is left out of the search, and the rest of the query is searched without it. `ic"readme"` says two
  opposite things; `foo:bar` is not a modifier; `dir:funny:5-3` runs backwards; `"abc"def` has no space between its
  terms. So is a problem that was unfinished once more is typed after it: `img_[0-9 report` leaves `img_[0-9` behind
  unclosed, so it is invalid, and the search is for `report` alone.

Every problem has a span, so the text can be marked exactly where it is, and a message saying what is wrong in words:
"Missing closing quote", "Use either “c” or “i”, not both", "Unknown modifier “foo:”. Available: dir:, ext:,
type:, is:, recent:, new:, mount:". Where the picker knows the user's aliases (`QueryText.read(text, aliases)`),
a `~name` that is not one of them is invalid too; otherwise it is left for the search to refuse.

### The grammar

The grammar is built from parser combinators of prism's own (`combinators.kt`): a parser is a function from a text
and a position to a value and the position after it, or to nothing, and bigger parsers are made from smaller ones
(`and`, `firstOf`, `many`, `optional`, `spanned`, `not`, `ahead`, ...). Choice is ordered and backtracks, as in a PEG,
which a query's few dozen characters make free. In outline (`syntax.kt` has it rule by rule):

```
query     = space* (term space*)*
term      = "-"? (regex | alias | modifier | words)? junk?
regex     = "r/" source ("/" flags)?
alias     = [a-zA-Z0-9]+ "@", the whole of its term
modifier  = letters ":" value?
words     = ("=" | "^")? (quoted | bare)? ("$" at the end of the term)?
quoted    = [rci]* "#"* '"' content ('"' "#"*)?
bare      = (escape | a character but a space, or a "$" that ends the term)+
junk      = what follows a term with no space before it
```

Every rule that could fail has a way not to: what closes a quote or a regex is optional, a term's body is optional
(a lone `-`), and whatever is left over is junk. That is how any text reads into a tree, and why recovering is nothing
more than reading the tree that is there. A modifier's value is read by its name: `ext:` takes a regex as well as
words, and `dir:` takes a depth after its pattern (`dir:"old photos":2`).

Two tests hold this to account. Every example in this document is read character by character, as it would be typed,
and at no point is any part of it invalid. And 30,000 texts made at random from the characters the language gives
meaning to are read and searched for, and none of them fails to read or to run (`-Pparser.seed=N -Pparser.texts=N`
reads others).

## Queries in Kotlin

A query is an immutable tree (`prism.index.query`): a `Query` is a list of `Term`s, and a term is a `Test`, negated
or not. Each kind of term is a case of `Test` (`Name`, `InPath`, `Regex`, `Dir`, `Ext`, `Type`, `Is`, `Recent`,
`Mount`), and what the language rules out cannot be built: a term's case is `Default`, `Sensitive` or `Insensitive`,
never two of them; a regex is over the `Name`, the `Stem` or the `Path`, never two of them; a glob is held as it was
parsed, so an unclosed `[` never gets as far as a search.

The DSL writes these trees term by term, as the text writes them. `+` adds a term and `-` adds it negated:

```kotlin
query {
    +word("report")                 // report
    +word("report", start = true)   // ^report
    +exactly("thing")               // =thing
    +word("*.{jpg,png}")            // *.{jpg,png}
    +raw("Img_*", Case.Sensitive)   // rc"Img_*"
    +path("~/Downloads/")           // ~/Downloads/
    +regex("^img_\\d{4}$", RegexOn.Stem) // r/^img_\d{4}$/s
    +dir("funny", Depth.between(3, 5))   // dir:funny:3-5
    -ext("jpg")                     // -ext:jpg
    +isA(Flag.File, Flag.Symlink)   // is:{file,symlink}
    +recent(Since.Within(1.days))   // recent:1d
}
```

What a word means (a substring or a glob, the stem or the whole name) is decided by the same functions the parser
calls (`NamePart.of`, `PathPatterns.parse`, and `Glob`'s reading), so the DSL and the text cannot disagree; the
parser's tests read every example and compare it with the DSL's query.

A query is run with `index.search(query, context)`. The `SearchContext` says what the query itself does not: the
case-sensitivity toggle, the home folder, the aliases, and the time and zone that `recent:` counts from. A query that
cannot be run in its context (an alias that is not defined) is `Searched.Refused`, with why; otherwise the search is
`Searched.Found`, whose `Results` are a list of entries made only as each is asked for.

## How a search runs

The index holds its entries as columns (docs/plan.md, "In memory, and on disk"): one array of parents, one of names
back to back, one of kinds, one of devices, in preorder, so everything under a folder follows it directly. Two more
columns are worked out as the index is loaded: every name folded to lower case at the same offsets, and every name's
stem length.

Each term is compiled once per search into a check of one entry:

- a word becomes bytes, folded or not, found in the `names` column or the `folded` one with a byte compare, so
  matching a name allocates nothing;
- a glob becomes tokens over UTF-8 bytes, matched by the usual backtracking of `*`;
- a path, or a `dir:` with a path, becomes a small automaton over the names of an entry's ancestors, its states the
  bits of a `Long`;
- `type:` becomes a sorted array of the group's extensions, each packed into a `Long`, searched by halving;
- `mount:` becomes, for each block, a flag per device; `recent:` a bit set of the entries the usage says were picked
  since then.

A search then walks each block in order, keeping the folders it is under on a stack, and scores each entry it keeps as
it keeps it ("Which results come first", below). A check that asks about
ancestors (`dir:`, a path) keeps a state at each level of that stack, worked out once as the walk enters a folder, so
it costs one step per folder and one look per entry, never a climb up the tree per entry. Checks are run cheapest
first; every one must pass, so the order changes nothing but the time. A block of more than 16,384 entries is cut into
slices of that many (four chunks: docs/plan.md, "In memory, and on disk"), which the cores walk between them, each
slice starting its stack from the ancestors of its first entry. The first thousand results by score and name are
kept as the walk goes, by each core and not by each slice: a core offers every slice it walks to the same thousand,
so what it kept of one slice says what is not worth keeping of the next, and what is put together at the end is a
thousand from each core. Which thousand come first does not depend on which core walked what: where score and name
are the same, the entry that comes first in its block does.

Measured in this project's development container (4 processors), over a made-up tree of 3,000,000 entries
(`./gradlew :index:test --tests prism.index.SearchBenchmark -Pindex.benchmark=3000000`), the best of seven runs of
each, results ranked and ordered. The benchmark was run twice, and both are given where they differ:

| query | found | time |
|---|---|---|
| `report` | 33,414 | 36 to 40 ms |
| `^img_2024` | 138,368 | 39 to 46 ms |
| `*.jpg` | 1,106,888 | 69 to 79 ms |
| `img_[0-9]*` | 1,106,888 | 72 to 95 ms |
| `ext:pdf` | 264,251 | 39 to 45 ms |
| `type:image` | 1,106,888 | 84 to 93 ms |
| `is:dir` | 131,842 | 35 to 41 ms |
| `dir:photos *.jpg` | 1,106,888 | 81 to 84 ms |
| `dir:project*:1 =readme` | 13,878 | 32 to 35 ms |
| `/home/*/Documents/ *` | 352,114 | 40 to 42 ms |
| `work/2024/ *` | 34,467 | 32 to 35 ms |
| `r/^img_\d{4}/` | 1,106,888 | 123 to 125 ms |
| `r/2024/p` | 180,409 | 250 to 375 ms |

Most of each is unpacking. The index holds its entries packed in chunks (docs/plan.md, "In memory, and on disk"),
733 of them here, and a search unpacks each chunk it reads: its shape, and its names for anything that looks at a
name or ranks what it found. On one thread, over the index of this container's own `/`, that is 30 to 50 µs a chunk
for the shape and about 50 µs more for the names (`prism measure` says what it is for the index there is); at that
rate it is some 60 ms of work for this tree, which the cores a search runs on share between them. Held as arrays as
long as the index (8.1 MB for this container's `/`, against 1.04 MB packed), the same searches took 11 to 168 ms
here on the same day (`report` 39 to 42 ms, `is:dir` 22 to 25 ms, `work/2024/ *` 15 ms, `*.jpg` 145 to 168 ms; and
`r/2024/p` 331 to 391 ms). So a search that finds little pays the unpacking over what it paid then, 10 to 20 ms
of three million entries in this container, whose four processors share the work poorly; one that finds much is
quicker than it was then, since the first results were kept by each slice at that time and are kept by each core
now. What unpacking adds on a machine of many cores is for `prism measure` to say there, which also runs each search
on one thread, so that the two times say how well the cores share it.

A search after a text looks for it in all of a chunk's names at once before it looks at any entry (docs/plan.md,
"In memory, and on disk"), passes over the chunks it is nowhere in, and in the others tests only the entries it is in
the names of. This made-up tree shows little of that, since what its searches are after is in nearly every chunk of
it: `report` went from 65 to 69 ms to 49 to 60 ms by it. Over the files of a real machine, where a word is in few chunks, it is
most of the difference (`prism measure` says, for the index there is).

A filter for each chunk of which three bytes together its names have, to pass over a chunk without unpacking its
names, was measured and not made. It saves what the chunks without a text cost, and how many those are is a matter
of whose files they are and which word: over one machine's 2.4 million entries in 593 chunks, of nine texts tried,
six were in 39% to 74% of the chunks and the rarest in 10%, and a filter of 4 KB a chunk (2.3 MB, a ninth again of
the index) let by from 17% to 84% of the chunks, more than hold the text in each case. What every search of names
pays, whatever is rare there, is unpacking them all and one pass over them.

A glob that is one text with `*` about it (`*.jpg`, `report*`) is not matched as a glob: it is that text found, or
held to an end where no `*` is, which is what a word is, and far less work a name. That is why `*.jpg` is faster
here than it was with arrays, where it was matched as a glob in full.

The first run of each takes up to 250 ms more while the JVM compiles it, which a daemon pays once. A regex over paths
is the slow one, since Java's regexes run over strings and every path is made into one; every other term reads bytes
where they lie.

## Which results come first

Say you search for `report`, and these are found:

- `~/Documents/report.pdf`
- `~/reports` (a folder)
- `~/old/q4-report.pdf`
- `~/myreport.txt`
- `~/.config/report.tmp`

They come back in that order. Each result is given a score as the walk finds it, from what can be known of it
without reading the disk, and the results are put in order of their scores, highest first. A score is a small number,
so ordering them is a counting sort: one pass, however many there are. Here is what counts, worth the most first:

| what | points |
|---|---|
| each word of the query that is the whole name, or the name but for its extension (`report.pdf`) | 4 × 400 |
| ... that the name starts with (`reports`) | 3 × 400 |
| ... that a word in the name starts with: after `-`, `_`, `.` or a space, at one of those itself (the dot of `.pdf`), between a digit and a letter, or at a capital after a small letter (`q4-report`, `QuarterlyReport`) | 2 × 400 |
| ... that is only inside a word (`myreport`) | 1 × 400 |
| how much the user has picked it: for each doubling of its uses | 200, up to 600 |
| how much the user has used the folder it is in: for each doubling | 120, up to 400 |
| how new it is: seen just now, halving every 3 days since (nothing, for what was there when its root was indexed) | up to 300 |
| under the home folder | 200 |
| how deep it is: for each level of its path | −12, up to −150 |
| hidden: a name on its path starts with a dot | −250 |

So a better match of the name outweighs everything but heavy use, and heavy use of a file outweighs one step of its
name's match: a file picked every day, whose name only has the word inside it, comes before one that merely starts
with it. Only the first three words of a query count, and only plain words: a glob, a path or a modifier finds what it
finds, but says nothing of how well. The points are `Ranking`'s, all in one place (`index/.../rank.kt`), to be tuned;
`SearchContext.ranking` takes others.

### Among equals: by name, the greatest number first

Many results have the same score: every `java_*.hprof` in one folder matches `java` as well as the next, is as deep,
and was there when the index began. Equals are put in the order of their names, read as a person reads them: from A
to Z, whatever the case, except that a run of digits is the number it is, and goes from the greatest down. So

- `c_2020.dump` is before `java_2026_11_13_13_36_32.dump`, which is before `kotlin_2027.dump`: letters, from A to Z;
- `java_2026_11_13_13_36_32.dump` is before `java_2026_11_13_09_00_01.dump`, and that before `java_2025_12_31.dump`:
  the latest date first, whatever folder each is in;
- `img_10.png` is before `img_9.png`: 10 is the greater number, though `1` is before `9`.

Names that are the same are in the order of their paths. Ordering by name is a sort, where ordering by score was a
count, so only the first 1,000 results (`Results.EXACT`) are put in it, which is as far as anybody reads down a
listing for the sake of the order. Where a score has more equals than are left of those, the first of them by name
are picked out in one pass over what was found, on every core, each result looked at once against the last of those
kept; the rest stay in the order of their paths, which a block holds them in already. Measured as the table above
was, that leaves a search of some tens of thousands of results costing what it did, and adds 15 to 30 ms to one that
finds a million equals.

### What the user has picked: the usage

Picking something is a use of it, and of the folder it was picked from. A place's uses are kept as one weight that
halves every 14 days (a "frecency"): a file picked every day this week outweighs one picked ten times last year, and
no list of every pick is kept. A place used once some months ago, and not picked in 90 days, is let go.

The usage is not what is on the disk, so it is not the index's. The index can be thrown away and built again from the
disk; the usage cannot. So it is kept in its own file, `$XDG_STATE_HOME/prism/usage.prism` (docs/format.md), where
programs keep state worth keeping (the index, a cache, is in `$XDG_CACHE_HOME`), read with
it, and given to a search in its context (`SearchContext.usage`). `recent:` asks it too.

### How new something is: first sightings

The index keeps, for each entry, when it first held it (a `seen` column in each block). What is there when a root is
first indexed was seen as the index began, which says nothing of how old it is. What turns up after (the watcher saw
it made, or a rescan found it) is seen when it was found. When a folder is read again, what the index held already
keeps when it was first seen: the old tree and the new one are walked side by side, each folder's children matched by
name (both are in the order of their names' bytes), and only names the old tree did not have keep the new time. So
the order things turned up in, after the first scan, says how new each is next to everything else: with a watcher,
that is the order they were made in, as it happened, with no need of the dates the disk keeps. `new:WHEN` searches by
it, and `Index.newest(count)` gives the newest entries, newest first, in one pass over the stamps: what a picker
offers as what was lately made.

## Folders, and what is in them

A path that ends in `/` is a **folder term**: `funny/`, `nsight*/`, `~/projects/`. It says where, and tests nothing
of an entry itself. Every other term is an **entry term**: a word, an extension, `type:`, `is:`, `dir:`, a regex, a
path that ends in a name (`funny/*`), a path that ends in `**`.

- **With an entry term**, a query finds entries, and each folder term says they are inside such a folder, at any
  depth.
- **With folder terms and no entry term**, a query finds the folders themselves, to be gone to, and not what they
  hold. With several, it finds the folders one of them names that are inside what each of the others names, in
  whatever order they are written.

| query | finds |
|---|---|
| `funny/` | the folders named exactly `funny` (not `funny-videos`, and not a file named `funny`) |
| `nsight*/`, `*nsight/`, `*nsight*/` | the folders whose names start with, end with, hold `nsight` |
| `~/projects/` | that one folder |
| `~/projects/ prism/` | the folders named `prism` under `~/projects` |
| `funny/*` | what is directly in folders named `funny` |
| `funny/ *`, `funny/**` | everything under them |
| `funny/ .jpg`, `funny/ type:image` | the JPEGs, the pictures, under them |
| `funny/ is:dir` | the folders under them: `is:dir` is asked of an entry |
| `funny/ -draft/` | the folders named `funny` that are not under a folder named `draft` |

A folder term negated (`-draft/`) says where not to look, and is neither kind: it changes nothing of which case
holds. A folder picker shows only folders, as if `is:dir` were typed; that is the picker's and not the user's, so
`funny/` in one is the folders named `funny` still.

It is decided in one place, `Query.aimed` (`index/query/query.kt`): a query of folder terms alone is searched for as
`Test.Folders`, a folder one of its paths leads to that is under what every other leads to. The index's walk checks
it with the states it already keeps of an entry's ancestors, one step further for the entry's own name: over 1.1
million entries `work/2024/` takes 6 ms, where `work/2024/ *` takes 9.

## Aliases

An alias is a name for a query written often, used in another by its name and an `@`. With `projects` defined as
`~/projects/` and `raws` as `~/Photos/ ext:raw`:

| query | finds |
|---|---|
| `projects@` | the folder `~/projects` |
| `projects@ prism/` | the folders named `prism` under `~/projects`: the prism project's folder, to go to |
| `projects@ prism/ main` | what is named `main` in it |
| `raws@` | the raw files under `~/Photos` |
| `raws@ 2024/` | those of them under a folder named `2024` |
| `-raws@ ext:raw` | the raw files that are not under `~/Photos` |

They are set on the "Aliases" page of the preferences window and of the launcher's settings (the same page, over
the same aliases), kept in `preferences.json` under `aliases` (name to query), and are every search's: the
explorer's, a picker's, the launcher's, and `prism search`. One changed is in the next search, and in the one that is
open.

![The aliases page](aliases.png)

- **What is one.** A term that is letters and digits and then `@`, and nothing else: `me@example.com` and `foo@bar`
  are words, and so is `"raws@"` in quotes. Names are one whatever their case (`Raws@`).
- **What it means.** An alias stands for what its query means, not for its text. Each definition is read once, on
  its own, when the aliases are read (`Aliases.of`, `index/query/aliases.kt`), and a query that uses one is given the
  terms it came to: so nothing in a definition (a quote left open, a `-` at its start) reaches the query around it,
  and by the time the index is walked there are only terms. Negated, an alias of one term is that term the other
  way about, and one of several is "not all of these", which the index checks as a group (`Test.All`).
- **Aliases in aliases.** A definition may use others (`raws2024` as `raws@ 2024/`). One that would come back to
  itself is not an alias, and the page says so; nor is one whose query is wrong, or names an alias there is none of.
- **A folder needs its `/`.** `~/projects` is an entry term, the folder as something found, which nothing else can
  then be inside; `~/projects/` is a folder term, which alone finds the folder and with other terms says where they
  are (above), which is what an alias for a folder is for. The page says so under a query that names a folder
  without it, and mends it when asked.
- **From a search.** "Search results" in the address bar, right-clicked, has "Save as alias…": it asks for a name
  and keeps the search shown under it, held to the same rule as the page's (`Aliases.unfitAdded`). Results found
  within pinned searches are kept as all of those searches written as one (`QueryText.joined`); results found
  inside a place (an archive) are not offered it.
- **Finding one.** A word typed that begins an alias's name lists it (in a browser's search before the matches, in
  the launcher after the applications), and choosing it, or Tab, puts its name in the field with a space after it.
  The search's help lists them all with what each stands for. An alias used is coloured as one; one there is none of
  is underlined and said ("Unknown alias “rawz@”"), and the rest of the query is searched for without it.

`~name` (a named folder, in "Paths") is older and another thing: a place a path starts from, not a query.

## Hidden places

A place the user has hidden (the preferences' "Indexing" page; docs/daemon.md, "What is left out, and what is hidden")
is in the index and in no search's results, until a search names it by a path term: with `~/Games` hidden, `save`
finds nothing under it, `~/Games/ save` finds what is under it, and `~/Games/old/ save` only what is under that. The
path has to reach the hidden place: `~/ save` does not show it. A rule can be a query too (`build/`: every folder
named build), and then it is the folder the rule matched that a path term names (`~/projects/prism/build/ foo`).

## Prism's own things

A window that searches can find, beside the index's files, a few things of prism's own: its settings, its key
bindings, the page of the system's drives, and how a query is written. They are not terms of the language, and the
index is not asked for them: they are `Own` (`index/query/own.kt`), a sealed type whose every case has a title, what
choosing it does, and the words it is found by, and `Own.found(text, offered)` says which of those a window offers
the text asks for:

- a text whose every word begins one of an item's words finds it (`settings`, `set`, `key bind`), once it is
  three letters long, so that a letter or two typed on the way to a file's name finds none;
- the word `prism` scopes a search to them: with it, whole and alone, a letter is enough (`prism s`), and with no
  other word every one offered is found;
- a bare `?` finds how a query is written.

They are listed before what the index found for the same text, which is searched for all the same. Each window has
its own: an explorer's search, a picker's and the launcher's each say which they offer and what choosing one does
(docs/picker.md, "Prism's own things"; docs/launcher.md).

## The language in short

`QueryHelp` (`index/.../query/help.kt`) is a sentence on how a query is read and a handful of queries, each with what
it finds: what the picker's search shows under its `?`. `ParserTest` reads every one of them, and none may have
anything wrong with it. After them the help lists the user's aliases, each with its query, or, where there are none,
how one is used.

## Not yet

- More of what could rank a result: the folder the picker is in, a word matched in a folder's name above it, and
  what the application asked for (its filters, its current folder).
- A trigram index, to find a substring without reading every name; at a few million entries reading them all takes
  milliseconds, so it waits until a measurement says otherwise.
- One table of extensions for `type:` and the picker's icons and kind filters, which have their own today.
