# The layout of the datasets — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** the two stages can write their dataset as one JSON file per test class in a folder per project, with one
context file per project that holds every class, method and field description once; today's form can be rebuilt
from it byte for byte.

**Architecture:** a configuration key chooses the layout (`files`, today's, the default; `classes`, the new one).
In the `classes` layout the oracles stage writes each entry as a class file plus an index; the tokens stage reads
the classes through that index and writes class files in which every description is `{"$": id}` and every list of
a token step is `{"@": id}`, the descriptions going once to `context.jsonl`. A mode of the module rebuilds today's
JSON from a project folder; a Python module reads the layout. The existing tools read the new layout through the
rebuilding mode.

**Tech Stack:** Java 21, Jackson 2.14.2 (records, no annotations except `@JsonInclude(NON_NULL)` on
`OracleDatapoint.assignment`), Maven, JUnit 5; Python 3 standard library.

**Spec:** `docs/superpowers/specs/2026-12-14-dataset-layout-design.md` (approved 2026-12-14).

## Global Constraints

- JDK 21: `export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn;
  export PATH=$JAVA_HOME/bin:$PATH`. One Maven run at a time. `git add` by file name. No push.
- With no `dataset-layout` key, or with `"files"`, both stages write exactly today's files, same bytes.
- The data classes of an entry are the records of `star.tracto.preprocessing.components` (`TestClazzDatapoints`,
  `TestClazz`, `Clazz`, `OracleDatapoint`, `PartialOracleDatapoint`, `TokenStep`, `TokenStep.ContextualInfo`,
  `TokenStep.FieldContextualInfo`, `Callable`, `Callable.Parameter`, `Field`, `Type`, `Assignment`). Their
  components, their order and their JSON names do not change.
- Format marker `"tracto-dataset/2"`. Identifier of a description or of a list: the first 16 hexadecimal
  characters (lower case) of the SHA-256 of its UTF-8 JSON text as written in the context file or in the `lists`
  table. A description: `{"$": "<id>"}`; a list: `{"@": "<id>"}`.
- Descriptions are the objects of type `Clazz`, `Callable`, `Field` and `TokenStep.FieldContextualInfo`, wherever
  they are in an entry (also inside another description and inside a `Type`), except the two that are the
  datapoint itself: `focalClass` of the entry and `testPrefix` of a datapoint, which stay in the class file with
  the descriptions inside them replaced. `testClass` is a `TestClazz` and stays too.
- Kinds in the context file: `class` (`Clazz`), `callable` (`Callable`), `field` (`Field` and
  `FieldContextualInfo`).
- Nothing may depend on the order of a `HashMap`/`HashSet`, on the machine, or on the identity hash. Every file is
  UTF-8, `\n`, compact JSON (no pretty printing), written through the `ObjectMapper` of the stage.
- Across the classes of a project the tokens stage keeps in memory only identifiers and full hashes, not the
  descriptions.
- No test or comparison is weakened to save time. The whole suite never has fewer tests after a task.
- Commits: `[SYMBOLIC MODULE] <what>`, ending with the co-author line of the session that makes them.

## Review Focus

- Two equal descriptions built as two objects (a method resolved twice without its syntax tree): one identifier,
  one line of the context file (Task 1).
- A description with quotes, back-slashes, line breaks and non-ASCII characters in a body: the same identifier on
  every run, and rebuilt to the same bytes (Tasks 1, 4).
- A class the tokens stage cannot process: listed in the index as failed, no class file, the rebuilding skips it,
  the statistics name it (Task 3).
- Two test files with one class name in two folders: two class files (Task 2).
- An empty list, a datapoint without token steps, an entry without datapoints: written and rebuilt exactly
  (Tasks 3, 4).
- A project folder that holds the files of an earlier run, of the same or of the other layout (Tasks 2, 3).

---

### Task 1: Identifiers and the context file

**Files:**
- Create: `src/main/java/star/tracto/dataset/ContentIds.java`, `src/main/java/star/tracto/dataset/ContextStore.java`
- Test: `src/test/java/star/tracto/dataset/ContentIdsTest.java`, `ContextStoreTest.java`

**Interfaces (public final classes, new package `star.tracto.dataset`):**
- `ContentIds`: `static String id(String json)` (16 hexadecimal characters); `static String fullHash(String json)`
  (64 characters).
- `ContextStore implements Closeable`: `ContextStore(Path contextFile)` (creates the file and its folders, UTF-8);
  `String put(String kind, String recordJson)`: returns the identifier; the first time an identifier is seen it
  appends the line `{"id":"<id>","kind":"<kind>","record":<recordJson>}` and `\n`; an identifier seen before with
  another full hash throws `IllegalStateException` naming the identifier and both kinds; `int written()`;
  `close()`.

- [ ] **Step 1: the failing tests.**
  - `ContentIdsTest`: `theIdentifierOfAKnownText` (`ContentIds.id("{\"a\":1}")` equals the first 16 characters of
    the SHA-256 written out in the test; computed once with `shasum -a 256`); `theSameTextTheSameIdentifier`;
    `aNonAsciiTextIsHashedAsUtf8` (`"{\"s\":\"é\"}"` against the value of `printf '{"s":"é"}' | shasum -a 256`).
  - `ContextStoreTest`: `aDescriptionIsWrittenOnce` (put twice: one line, the same identifier, `written()` 1);
    `theLineHoldsIdKindAndRecord` (the exact bytes of the line); `theLinesAreInTheOrderOfFirstUse`;
    `twoTextsWithOneIdentifierAreRefused` (a subclass or a package-private constructor that takes the hash
    function, so that the test can force a collision: `IllegalStateException`); `theFileIsCompleteAfterClose`.
- [ ] **Step 2:** run them: they fail (the classes do not exist).
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the focused tests pass; the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Dataset layout: identifiers by content and the context file`.

### Task 2: The key `dataset-layout`; the oracles stage writes class files and an index

**Files:**
- Create: `src/main/java/star/tracto/data/enums/DatasetLayout.java`,
  `src/main/java/star/tracto/dataset/ClassFiles.java`, `src/main/java/star/tracto/dataset/DatasetIndex.java`
- Modify: `src/main/java/star/tracto/data/records/OraclesDatasetConfig.java`,
  `src/main/java/star/tracto/preprocessing/OraclesDataset.java`,
  `src/test/java/star/tracto/preprocessing/utils/ConfigBuilder.java`, `docs/oracles-dataset-config.md`
- Create: `src/main/resources/dataset/oracles-dataset_config-selection-classes.json` (the selection configuration
  with `"dataset-layout": "classes"`)
- Test: `src/test/java/star/tracto/dataset/ClassFilesTest.java`, `DatasetIndexTest.java`,
  `src/test/java/star/tracto/preprocessing/OraclesDatasetLayoutTest.java`,
  `src/test/java/star/tracto/data/records/OraclesDatasetConfigTest.java`

**Interfaces:**
- `DatasetLayout`: `FILES("files")`, `CLASSES("classes")`, with `@JsonValue` / `@JsonCreator` as
  `TargetStrategyType` does. `OraclesDatasetConfig` gets the component
  `@JsonProperty("dataset-layout") DatasetLayout datasetLayout` (last; absent = `FILES`).
- `ClassFiles`: `static final String FORMAT = "tracto-dataset/2"`;
  `static String classFilePath(String splitClassFilePath)`: `classes` + the path without the suffix of the
  generated class (`OwnTestClass.original` of the file name; that class and method become public for this) and
  with `.json` in place of `.java`
  (`/vavr/src/test/java/io/vavr/RedBlackTreeTest_SplitTest.java` → `classes/vavr/src/test/java/io/vavr/RedBlackTreeTest.json`;
  no leading slash); `static void clear(Path projectFolder)`: removes `index.json`, `context.jsonl` and `classes/`
  of that folder and nothing else; `static void refuseOtherLayout(Path projectFolder, DatasetLayout layout)`:
  `IllegalStateException` when the folder holds files of the other layout (`oracles-datapoints-*.json` for
  `CLASSES`; `index.json` for `FILES`).
- `DatasetIndex`: `record Entry(String path, Integer oracles, Integer tokenSteps, String failed)` (`tokenSteps`
  null in the oracles dataset; `failed` null for a class that was written; `path` always the class file path);
  `DatasetIndex(String project)`; `void add(Entry entry)` (a second entry with the same path:
  `IllegalStateException` that names both classes); `void write(Path projectFolder)` → `index.json`:
  `{"format":"tracto-dataset/2","project":"<id>","classes":[{"path":…,"oracles":…,…}]}` (null fields left out);
  `static DatasetIndex read(Path projectFolder)`; `List<Entry> entries()`.
- `OraclesDataset` with `CLASSES`: `refuseOtherLayout`, `clear`, then for each entry, in today's order, the file
  `<project folder>/<classFilePath>` with the JSON of the entry exactly as the files layout writes that element,
  and an index entry; `index.json` last. The statistics, the census and the log lines stay as they are
  (`testClassesProcessed` = the number of class files).

- [ ] **Step 1: the failing tests.**
  - `ClassFilesTest`: `thePathOfAClassFile` (the example above; a path without a generated suffix keeps its name);
    `clearRemovesOnlyTheLayoutsOwnFiles` (a folder with `index.json`, `context.jsonl`, `classes/a/B.json` and
    `notes.txt`: only `notes.txt` is left); `aFolderOfTheOtherLayoutIsRefused` (both directions).
  - `DatasetIndexTest`: `theIndexFileOfAProject` (exact bytes for two entries, one failed);
    `twoClassesOnOnePathAreRefused`; `readGivesBackTheEntriesInOrder`.
  - `OraclesDatasetConfigTest`: `theLayoutIsFilesWhenTheKeyIsAbsent`, `theLayoutCanBeClasses`,
    `anUnknownLayoutIsRefused`.
  - `OraclesDatasetLayoutTest` (`TokensFixture`-style fixture with two test classes, one of them `com/acme/CalcTest`
    and one `com/other/CalcTest`): `theClassesLayoutWritesOneFilePerTestClassAndAnIndex` (the two class files at
    their paths, `index.json` naming them in the order of the files layout);
    `aClassFileHoldsTheEntryOfTheFilesLayout` (each class file equals, byte for byte, the corresponding element of
    the array written by a run with the files layout on the same fixture);
    `theFilesLayoutIsUnchanged` (with no key: the files of today, and no `index.json`);
    `aSecondRunReplacesTheFirst` (a class file left by an earlier run that the second run does not produce is
    gone).
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the focused tests; the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Dataset layout: the key dataset-layout; the oracles stage writes one file per test class and an index`.

### Task 3: The tokens stage reads and writes the classes layout

**Files:**
- Create: `src/main/java/star/tracto/dataset/OracleEntries.java`,
  `src/main/java/star/tracto/dataset/TokensClassFileWriter.java`
- Modify: `src/main/java/star/tracto/preprocessing/TokensDataset.java`, `src/main/java/star/tracto/Client.java`
  (it reads the oracles dataset the same way), `docs/oracles-dataset-config.md`
- Test: `src/test/java/star/tracto/dataset/TokensClassFileWriterTest.java`, `OracleEntriesTest.java`,
  `src/test/java/star/tracto/preprocessing/TokensDatasetLayoutTest.java`

**Interfaces:**
- `OracleEntries`: `static DatasetLayout layoutOf(Path oraclesProjectFolder)` (`CLASSES` when `index.json` exists);
  `interface Entries extends Iterator<TestClazzDatapoints<OracleDatapoint>>, Closeable`;
  `static Entries open(Path oraclesProjectFolder)`: the entries
  of the project in order, for either layout (files: the files in the numeric order of their counter, each read
  as today; classes: the class files of the index in its order). `TokensDataset` and `Client` read through it.
  The tokens stage writes the layout it reads.
- `TokensClassFileWriter`: `TokensClassFileWriter(ObjectMapper mapper, ContextStore context, String project)`;
  `int write(Path classFile, TestClazzDatapoints<PartialOracleDatapoint> entry)`: writes the class file and
  returns its number of token steps. Keys in order: `format`, `project`, `junitVersion`, `testClass`,
  `focalClass`, `lists`, `datapoints`. Every description (Global Constraints) is written as `{"$": id}` after
  `context.put(kind, <its JSON with the descriptions inside it replaced the same way>)`, the inner ones first.
  Every non-empty list of a `TokenStep` (`nextPossibleProjectTokens`, `nextPossibleJavaTokens`,
  `nextPossibleGenericTokens`) and of a `ContextualInfo` (`currentClasses`, `returnClasses`, `invokedMethods`,
  `invokedConstructors`, `fields`, `enumConstants`) is written as `{"@": id}`, its JSON (after the replacement of
  the descriptions) stored once in `lists` under that identifier; `lists` holds the lists in the order of first
  use. An empty list stays `[]`; every other value is written as today.
- `TokensDataset` with a classes input: `refuseOtherLayout` and `clear` on its own project folder; for each oracle
  entry one class file at the same class file path; `context.jsonl`; `index.json` last, with for every class of
  the oracles index either its oracles and token steps or `"failed": "<message of the exception or error>"`; the
  statistics in ONE file `statistics-tokens-dataset-<mode>/<project>/statistics-<project>.json`: today's map,
  the classes in the order of the index (an insertion-ordered map).

- [ ] **Step 1: the failing tests.**
  - `TokensClassFileWriterTest` (entries built by hand from the records): `aDescriptionIsAReferenceAndIsInTheContext`
    (a `Callable` in `invokedMethods` of a step → `{"$":…}` in the class file, one line of kind `callable` in the
    context); `theSameDescriptionInTwoStepsIsWrittenOnce`; `twoEqualDescriptionsBuiltTwiceHaveOneIdentifier`;
    `aDescriptionInsideADescriptionIsAReference` (a `Clazz` with two methods: the line of the class holds two
    `{"$":…}`, and the lines of the methods come before it); `aClassInsideATypeIsAReference`;
    `theFocalClassAndTheTestPrefixStayInTheClassFile` (objects with their own fields, the descriptions inside
    them replaced); `theListsOfAStepAreStoredOnce` (two steps with the same candidates: one entry in `lists`, two
    `{"@":…}`); `anEmptyListStaysInline`; `theKeysOfAClassFileAreInOrder`; `aBodyWithQuotesAndNonAsciiText`.
  - `OracleEntriesTest`: `theEntriesOfTheFilesLayoutInTheOrderOfTheCounters` (files `-0`, `-1`, `-10`, `-2`: read
    as 0, 1, 2, 10); `theEntriesOfTheClassesLayoutInTheOrderOfTheIndex`.
  - `TokensDatasetLayoutTest` (fixture of Task 2, with the tokens stage): `theTokensStageWritesTheLayoutItReads`;
    `noDescriptionIsWrittenInFullInAClassFile` (no object of a class file below `datapoints[].tokenSteps` has a
    key `body`); `theIndexListsEveryClassOfTheOraclesIndex`;
    `aClassThatFailsIsInTheIndexAndHasNoFile` (the way `StackOverflowRecoveryTest` makes one class fail);
    `theStatisticsOfTheProjectAreInOneFile` (equal, as JSON, to the union of the statistics files of a files
    run); `twoRunsWriteTheSameFiles` (every file of the project folder, byte for byte);
    `theFilesLayoutIsUnchanged`.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement. The identifier of a description may be remembered by object identity while one class
  is written; nothing but identifiers and full hashes is kept from one class to the next.
- [ ] **Step 4:** the focused tests; the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Dataset layout: the tokens stage writes class files with identifiers, the context file and the index`.

### Task 4: Rebuilding today's form

**Files:**
- Create: `src/main/java/star/tracto/dataset/DatasetRebuilder.java`
- Modify: `src/main/java/star/tracto/SymbolicModule.java` (a stage `rebuild`), `docs/oracles-dataset-config.md`
- Test: `src/test/java/star/tracto/dataset/DatasetRebuilderTest.java`,
  `src/test/java/star/tracto/preprocessing/RebuiltDatasetTest.java`, `src/test/java/star/tracto/SymbolicModuleTest.java`

**Interfaces:**
- `DatasetRebuilder`: `static int rebuild(Path projectFolder, OutputStream out) throws IOException`: reads
  `index.json`, and `context.jsonl` when it exists; writes ONE JSON array with the entries of the classes that
  did not fail, in the order of the index, each through the records and the writer of the files layout
  (`JsonArrayWriter` semantics: the bytes of `writeValue` of the list); returns the number of entries. A reference
  to an identifier that the context or the `lists` table does not hold: `IllegalStateException` that names the
  class file and the identifier.
- Command line: `java -jar <jar> rebuild <project folder> <output file or ->`.

- [ ] **Step 1: the failing tests.**
  - `DatasetRebuilderTest`: `anEntryWrittenAndRebuiltIsTheSameBytes` (the hand-built entries of
    `TokensClassFileWriterTest`, written with `TokensClassFileWriter`, rebuilt: equal to
    `mapper.writeValueAsBytes(List.of(entry))`), also for an entry without datapoints, a datapoint without steps,
    an `OracleDatapoint` with and without `assignment`; `aMissingIdentifierIsNamed`; `aFailedClassIsSkipped`.
  - `RebuiltDatasetTest` (fixture of Task 2, both stages, once with each layout):
    `theRebuiltOraclesDatasetIsTheFilesLayout` and `theRebuiltTokensDatasetIsTheFilesLayout`: the rebuilt array
    equals, byte for byte, the file of the files layout (the fixture gives one file).
  - `SymbolicModuleTest`: `theRebuildStageWritesTheFile`, `theRebuildStageWritesToStandardOutput`.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the focused tests; the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Dataset layout: the form of today rebuilt from a project folder`.

### Task 5: The Python reader

**Files:**
- Create: `tools/dataset/tracto_dataset.py`, `tools/dataset/test_tracto_dataset.py`, `tools/dataset/README.md`
  (the layout in one page: folders, a class file, the context file, how to read them)

**Interfaces (standard library only):**
- `Project(folder)`: `.format`, `.project`, `.classes` (the index entries, in order), `.failed`;
  `.raw(path)` → the class file as it is; `.record(identifier)` → the record of the context file;
  `.entry(path, test_cases=False)` → today's structure of the class, every `{"$"}` and `{"@"}` replaced by its
  value (a description that occurs many times is the same Python object: the result is for reading);
  `testClass.testCases` is left out unless `test_cases=True`; `.entries(test_cases=False)` → the entries in order.
  The context file is read once, on first use. A missing identifier raises `KeyError` with the class file.
- Command line: `tracto_dataset.py show <project folder>` (the index as a table);
  `show <project folder> <class file path>` (the tests of the class and their targets);
  `expand <project folder>` (one JSON array on standard output, `testCases` included, keys in the order of the
  files, compact).

- [ ] **Step 1: the failing tests** (`unittest`, a project folder written by hand in a temporary folder):
  `test_index_order`, `test_entry_resolves_descriptions_and_lists`, `test_nested_descriptions`,
  `test_a_shared_description_is_one_object`, `test_test_cases_left_out_by_default`,
  `test_missing_identifier_names_the_class_file`, `test_failed_classes`,
  `test_expand_is_the_json_of_the_entries`, `test_oracles_project_without_context_file`.
- [ ] **Step 2:** run: they fail. **Step 3:** implement. **Step 4:**
  `python3 -m unittest discover -s tools/dataset -p 'test_tracto_dataset.py'`.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Dataset layout: a Python reader`.

### Task 6: The tools read either layout; the check of the two layouts

**Files:**
- Modify: `tools/gen/selection_check.py` (`dataset_files`, `_open_stream`, `oracle_datapoints`,
  `dataset_hashes`), `tools/gen/candidates_check.py` (`folder_files`, `candidate_lines`), their tests
- Create: `tools/dataset/layout_check.py`, `tools/dataset/test_layout_check.py`

**Interfaces:**
- In both tools a project folder with `index.json` is one stream: the output of
  `java -cp <jar> star.tracto.SymbolicModule rebuild <folder> -`; a failure of that command is a failure of the
  tool (exit 2), never an empty dataset. Every check line keeps its meaning.
- `layout_check.py <output of a files run> <output of a classes run> <project> --jar <jar>`: for the oracles and
  the tokens dataset, the bytes of the files of the first run (the files in the numeric order of their counter,
  the outer brackets removed, joined with commas) equal the bytes inside the array rebuilt from the second run,
  compared as streams; the statistics of the tokens stage equal as JSON (the union of the files of the first run
  against the one file of the second); the other statistics files and the census byte for byte. One PASS or FAIL
  line each, with the offset of the first different byte; and one line with the bytes of each layout. Exit 0 only
  when all pass and at least one entry was compared; 2 on a usage error or a failed rebuild.

- [ ] **Step 1: the failing tests**: for each tool, a classes-layout folder is read through a fake rebuild command
  (the tests pass the command as a parameter); a failing rebuild gives exit 2; `test_layout_check.py`: equal
  streams with two files against one array PASS; a different byte FAIL with its offset; an entry missing FAIL;
  nothing compared exit 1; statistics that differ FAIL.
- [ ] **Step 2–4:** run, implement, run (each Python test file on its own).
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Dataset layout: the checking tools read both layouts; the check that the two layouts hold the same entries`.

### Task 7: The proof on the corpus, and its record (controller)

- [ ] **Step 1:** jar `tmp/gen/ab/lay1.jar`; the whole suite; the Python tests.
- [ ] **Step 2 (nothing is lost):** the 33 projects of the corpus, druid and firebase, without and with the
  selection, each run twice with this jar under the constant hash: files layout and classes layout.
  `layout_check.py` on every project: PASS.
- [ ] **Step 3:** the files layout of this jar against the jar before this part: every file byte-identical (the
  default is unchanged).
- [ ] **Step 4:** the Python reader against the rebuilt JSON, every class of the corpus, as parsed JSON.
- [ ] **Step 5:** `selection_check.py` and `candidates_check.py` on the classes runs: the lines of the files runs.
- [ ] **Step 6:** the same again: a second classes run, and one with the default identity hash: the same files.
- [ ] **Step 7:** sizes (per project and in all, both layouts, raw and `zstd -3`), the largest class file and
  context file, the seconds of the tokens stage of druid in both layouts.
- [ ] **Step 8:** `docs/issta2027-dataset-numbers.md` and `docs/resume.md`; commit.

## Notes for the executor

- Order: 1, 2, 3, 4, then 5 and 6 (independent of each other), then 7.
- Tasks 3 and 4 need judgment about Jackson (how a description is written as a reference, how the records are
  read back): a strong model; the others a mid-tier one.
- Not in this plan: the runner (`tools/gen/generate.py`) and the switch of the run to the classes layout (part
  4); the scripts of `scripts/prompt` (they will read through `tracto_dataset.py`, with the training design); the
  two content questions of the spec.
