# The layout of the datasets (part 2 of the second run)

**Status:** approved by the author on 2026-12-14 ("I approve both designs"), approach A and my calls included. The
structure (one context file per project, one file per test class that holds identifiers) is the author's, of
2026-12-11. The two questions about the content at the end were decided by the author on 2026-12-15 and 2026-12-16
(see there); the plan is executed after this design is amended for them.

## Why

The tokens dataset stores, at every token step, the full description of every class, method and field the step
refers to. The same descriptions are written thousands of times:

- apache/druid, 2,871 oracles: 16.8 GB; one project of the first pass: 149 GB; the tokens stage of druid spends 85
  minutes mostly producing and writing this text;
- the files can only be handled compressed, as one or two files per project, and nobody can open one;
- the outputs are not of one kind (JSON, compressed JSON, JSON lines).

The author asked (2026-12-10, 2026-12-11) for one file per test class, in a folder per project, with one context
file per project that holds each description once and is referenced by identifier, so that the dataset is small,
regular, and can be shared.

Measured on the 32 projects generated with the selection on 2026-12-14 (5,865 oracles, 101,281 token steps;
throwaway script, session scratchpad `layout.py`):

| Layout | Raw | zstd -3 | Largest class file |
|---|---|---|---|
| today | 25,543 MB | 674 MB | — |
| descriptions once per project, class files hold identifiers | 617 MB | 41 MB | 6.7 MB |
| the same, and every list once per class file | 258 MB | 41 MB | 0.9 MB |

The context file of a project: median 2.4 MB, largest 85 MB (druid). Per token step: 252 KB today, 0.84 KB.

## Goals

1. One folder per project; in it one file per test class and one context file. Every file is plain JSON or JSON
   lines, readable in an editor or on a web page.
2. Nothing is lost: from the new files the dataset of today can be rebuilt, byte for byte.
3. The module writes this layout itself, for the oracles dataset and for the tokens dataset. The form of today
   stays available through a configuration key (`"dataset-layout": "files"`, the default until part 4 switches the
   configuration of the run to `"classes"`): it is the reference of the checks, and the tools that read it keep
   working until they read the new layout.
4. A reader for Python (the prompt scripts, the training, the checking tools) that hides the identifiers: it gives
   each test class as today's structure.
5. The same input gives the same files, byte for byte, on every run (as today).

## Not goals

- Changing what is described (which methods, which levels of detail, which candidates): the content of a datapoint
  is the one of part 1. Two content questions found on 2026-12-14 are listed at the end; they are not decided here.
- The runner, the compression for publication, the manifest of a run: part 4.
- The prompt: which descriptions a prompt shows is decided when the prompt is built (`docs/contextual-information.md`:
  "store everything once, choose the prompt later").

**What would make it a failure:** a file that needs another tool than a JSON parser to be read; an identifier that
can point to two different descriptions; a reader that gives something else than today's content.

## Approaches

- **A. The module writes the new layout; a reader rebuilds today's form** (my recommendation). The tokens stage
  stops producing the repeated text, so it is also faster and never needs the disk for the full form. The proof
  that nothing is lost is strict: the rebuilt form of the 33 corpus projects equals the output of the jar before.
- **B. The module stays as it is; a converter runs after each project.** No risk for the module. But every project
  is first written in full (149 GB for one project), and the time of the stage stays.
- **C. Today's form, cut into one compressed file per class.** The simplest. 16 times larger than A when
  compressed, and a reader unpacks hundreds of MB for one class; nothing can be opened by hand.

## The design (approach A)

### Folders and files

```
raw-oracles-dataset-training/<project>/
    index.json
    classes/<path of the test file>.json          one per test class
raw-tokens-dataset-training/<project>/
    index.json
    context.jsonl                                 every description once
    classes/<path of the test file>.json          one per test class
```

- `<path of the test file>` is the path of the original test file in the repository, without `.java`
  (`classes/vavr/src/test/java/io/vavr/collection/RedBlackTreeTest.json`): unique in a project (a class name is
  not: 22 of 351 projects of the first pass have one class name in two files), and independent of the names of the
  generated classes.
- One class file per original test file, as today one entry per split class. The path comes from
  `testClass.filePath` (the path of the split class) without the suffix of the generated class. Two entries that
  would get the same class file stop the stage with a message: nothing is overwritten silently.
- The oracles dataset is small (97 MB compressed for 330 projects in the first pass) and has no repeated context:
  its class files hold today's entry as it is. The tokens stage reads the classes named by the `index.json` of the
  oracles dataset, in its order, one class file at a time, and writes one tokens class file for each.
- `index.json` is written last: the version of the format (`"format": "tracto-dataset/2"`), the project, and the
  classes **in the order in which the stage wrote them** (the order of today's files): for each its path, its
  number of oracles and of token steps. In the tokens dataset a class of the oracles index that the stage could
  not process is listed too, with `"failed": "<reason>"` and no class file (the reason is the exception and its
  message, as the log line "Error while generating the tokens of test class" has it today: today's statistics of
  the tokens stage hold no entry for such a class; part 1 left this list to this layout, its design item 20). A folder
  without `index.json` is not complete.
- A stage that starts for a project first removes what an earlier run left in its own folder of that project
  (`index.json`, `context.jsonl`, `classes/`): a class file of an earlier run can never mix with a new one.
- The census and the statistics of the oracles stage keep their files. The statistics of the tokens stage, today
  one file per file of the dataset, become one file per project (`statistics-<project>.json`, the same content,
  the classes in the order of the index).

### Descriptions and their identifiers

- A *description* is one of these records of today's entry: a method or constructor record
  (`testPrefix.invokedMethods`, `testClass.auxiliaryMethods`, `setupTearDownMethods` and `testCases`,
  `focalClass.methods` and `constructors`, and `invokedMethods` and `invokedConstructors` of a token step); a field
  record (`testClass.fields`, `focalClass.fields`, `fields` of a token step); a class record of a token step
  (`currentClasses`, `returnClasses`). The objects `testClass`, `focalClass` and `testPrefix` themselves stay in
  the class file, with the descriptions inside them replaced.
- Its identifier is the first 16 hexadecimal characters of the SHA-256 of its JSON text as the module writes it
  (compact, fixed key order, UTF-8). It is never a name or a signature (the author's rule of 2026-11-25): two
  descriptions have the same identifier only when they are equal in every field.
- The module refuses to go on if two different descriptions of a project get the same identifier (64 bits: for the
  103,590 descriptions of druid the chance is about 3 in 10 billion; it is checked, not assumed).
- A description that contains other descriptions (a class with its methods) holds their identifiers, and its own
  identifier is the hash of that form. So the descriptions inside it are written first.
- `context.jsonl`: one line per description, `{"id": "<identifier>", "kind": "class|callable|field", "record": {…}}`.
  A description is written the first time the stage needs it, after the descriptions it holds. It is written while
  the stage runs; the stage keeps in memory only the identifier and the full hash of each description written
  (the check for a collision compares the full hashes).

### A class file of the tokens dataset

Today's entry of the class (`junitVersion`, `testClass`, `focalClass`, `datapoints` with `testPrefix`, `target`,
`tokenSteps`), with two replacements:

- wherever today's entry holds a description, the class file holds `{"$": "<identifier>"}`;
- every list of a token step that is not empty — its three lists of candidates (`nextPossibleProjectTokens`,
  `nextPossibleJavaTokens`, `nextPossibleGenericTokens`, lists of strings) and the lists of its contextual
  information (`currentClasses`, `returnClasses`, `invokedMethods`, `invokedConstructors`, `fields`, lists of
  `{"$": …}`, and `enumConstants`) — is stored once in the table `lists` of the file and written as
  `{"@": "<identifier of the list>"}` (the same hash, of the list as stored). The descriptions are replaced first,
  then the lists. A list is shared within its class file only, so a class file needs the context file and nothing
  else. The other lists (the annotations of a method, the methods of the test class) stay where they are.

The keys of a class file, in order: `format`, `project`, `junitVersion`, `testClass`, `focalClass`, `lists`,
`datapoints`. Inside them the order of everything is today's order.

`testClass.testCases` holds the other test cases of the class with their assertions (see the end of this document):
it is kept, as identifiers, because goal 2 needs it; the Python reader leaves it out unless asked for.

### The reader, and rebuilding today's form

- In the module: a mode that reads a project folder of the new layout and writes its entries in today's form, one
  JSON array in the order of the index, through the same data classes and the same writer as today. It exists for
  the checks, and for anyone who wants the full form.
- In Python (`tools/dataset/tracto_dataset.py`, no dependency): `Project(folder)` gives the test classes one at a
  time as today's structure, identifiers resolved on demand; a command line that prints one class or one datapoint.
  The prompt scripts and the checking tools of part 1 (`selection_check.py`, `candidates_check.py`, the regression
  corpus) read through it.

### Verification

1. Unit tests: identifiers (equal descriptions, different descriptions, the refusal of a collision); the class
   file of a fixture; rebuilding gives the entry the old writer gives.
2. **Nothing is lost:** on the 33 projects of the corpus and on druid, without and with the selection, the same
   jar is run with the two layouts under the constant identity hash; the entries rebuilt from the new layout equal
   the entries of the files of today's layout, one by one in order and byte for byte, for both datasets (the
   boundaries between today's files are not content and are not compared). The statistics of the two runs hold
   the same classes with the same values.
3. The Python reader gives, for every class of the corpus, the same content as the rebuilt JSON (compared as
   parsed JSON).
4. The same again: two runs, and the two identity hashes, give the same files.
5. Every check of part 1 passes when it reads the new layout.
6. Size and time, recorded: the bytes of each project against the table above; the time of the tokens stage of
   druid before and after.

## Publication (a proposal; the runner and the packing are part 4)

Every file stays under the 100 MB limit of GitHub for one file, but the whole dataset is too large for a GitHub
repository: about 44 KB per oracle raw and 7 KB compressed, so roughly 10 GB and 2 GB for 300,000 oracles (my
estimate of the size of the final run). Proposal: the data on Zenodo or Hugging Face as one `.tar.zst` per
project; on GitHub the code, the census files and a sample of projects in plain files. During the run the files
stay plain.

## Left to the builder

How the data classes carry an identifier in place of a description; whether `context.jsonl` is written by the
stage directly or through a small store class; the command-line form of the rebuilding mode; the functions of the
Python reader beyond the ones named.

## Two questions about the content, found on 2026-12-14: DECIDED by the author on 2026-12-15 and 2026-12-16

**Decisions (the text below is the state of 2026-12-14, kept for the record).**
- **An oracle that comes from a helper method** (2026-12-15, part 1, design item 25): the oracles are kept; a
  method of the test class that holds an assertion is written without body and without Javadoc; the census records
  the origin of each oracle (`inlinedFrom`). **And (2026-12-16, "I agree with 5"): each datapoint carries the
  origin of its oracle** (the signature of the helper it was copied from, or nothing when it was written in the
  test), so that the results can be reported for the two kinds apart and a later experiment on the bodies knows
  which helper is concerned, without a join with the census.
- **`testClass.testCases`** (2026-12-16, "I agree with 5"): the published class files do NOT carry it. Reasons:
  the annotations of the sibling tests can state expected results (`@Test(expected = …)`, `@CsvSource`,
  `@DisplayName`); several datapoints come from one original test, so the "other tests" include pieces of the
  test being completed; no prompt needs the list (the module already keeps these methods out of the candidates).
  The census still lists every test case and oracle of a class.
- What this changes in THIS design is worked out at the start of part 2, before its plan is executed: goal 2
  ("today's form can be rebuilt byte for byte") must name the two differences; the checking tools that read the
  names of the test methods of a class from `testCases` need another source; the place of the origin in a
  datapoint and in the two datasets.


- **An oracle that comes from a helper method.** The normalization moves the assertions of a helper into the test,
  and they become oracles; the helper stays described with its body, in the test class and in the context. On the
  corpus, 338 of 8,855 datapoints (3.8%) have the exact text of their target in a method body of their context,
  295 of them in a helper of the test class. Proposal: the dataset records, for each oracle, whether its assertion
  comes from the test body or from a helper, and which; then the prompt can hide that helper's body, or the
  evaluation can report these oracles apart. Today the normalization keeps no such record: it needs its own design.
- **`testClass.testCases`** holds the other test cases of the class, targets included
  (`docs/contextual-information.md`); it must never reach a prompt. Whether the new class file should still carry
  it is open.

## Decisions and who made them

- The author (2026-12-10, 2026-12-11): one file per test class in a folder per project; one context file per
  project; class files hold identifiers; one kind of file. (2026-11-25): an identifier is never a name or a
  signature alone.
- My calls, for the author to check: approach A; lists stored once per class file, not per project (245 MB against
  258 MB raw, and a class file then needs only the context file); the path of the test file as the name of the
  class file; the oracles dataset in class files too; JSON lines for the context; 16 hexadecimal characters with a
  check for collisions; plain files during the run, one archive per project for publication.
- My calls after the review of this document by a fresh reader (2026-12-14): today's layout stays behind a
  configuration key and is the reference of the proof; the proof compares entries, not files; the index keeps the
  order and names the classes that failed; a stage clears its own folder of the project before it writes; one
  statistics file per project for the tokens stage; `testCases` kept as identifiers and hidden by the reader by
  default; which records are descriptions, and that the hash of a description is taken with the identifiers of
  the descriptions inside it.
