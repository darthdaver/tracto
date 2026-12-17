# Two corrections of JavaParser — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** the module carries corrected copies of two JavaParser 3.28.2 classes, so that a comparison of generic types
always ends and the functional method of an interface does not depend on the identity hash.
Added on 2026-12-16 (spec, "Amendments of 2026-12-16", A1-A3): no generated file and no text of a dataset holds a
carriage return; a class without a package gets its record.

**Architecture:** the source of each class as released in 3.28.2 is placed under `src/main/java` with the same
package and name; the module's compiled class takes the place of JavaParser's in the tests and in the assembled
jar. Each change is the smallest one that corrects the defect, marked in the code. Tools check the jar and the two
identity hashes. The checks on real projects are run by the controller.

**Tech Stack:** Java 21, Maven (assembly `jar-with-dependencies`), JavaParser 3.28.2 (javaparser-core,
javaparser-symbol-solver-core), JUnit 5, Python 3 and zsh for the tools.

**Spec:** `docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md`. Evidence:
`<repo>/.superpowers/sdd/2026-12-11-selection-before-split/part3-recursion/` (report, reproduction, the change that
was tried: `patchA/`) and `part3-hash/` (the reproduction and the sweep of 2026-12-11).

## Global Constraints

- JDK 21: `export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn;
  export PATH=$JAVA_HOME/bin:$PATH` before Maven or Java. One Maven run at a time, in the foreground.
- A copied file is the 3.28.2 source, unchanged except for the correction: licence header kept; a line under the
  header says "Copy of JavaParser 3.28.2, changed by the Tracto project: see the lines marked TRACTO"; every changed
  or added line is inside a block that starts with `// TRACTO:` and names the upstream issue.
- A correction may change only what failed for the defect: a comparison that ended gives the same answer; an
  interface whose functional method was found without an exception gives the same answer.
- Nothing may depend on the order of a `HashMap`/`HashSet`, on the machine, or on the identity hash.
- Two jars are compared only under `-XX:+UnlockExperimentalVMOptions -XX:hashCode=2`.
- No test or comparison is weakened to save time. The whole suite never has fewer tests after a task.
- Commits: `[SYMBOLIC MODULE] <what>`, ending with the co-author line of the session that makes them; `git add` by
  file name; no push.
- The catch of `StackOverflowError` in the module and the constant identity hash of the run stay.

## Review Focus

- A project class with the shape `<T extends G<X>> m(G<T>)` called with a subtype of `G<Y>`: the call resolves to
  `m`, as `javac` does (Task 1).
- A type variable `T extends Comparable<T>` passed where `Comparable<String>` and `Object` overloads exist: the
  `Object` overload, as `javac` does (Task 1).
- An interface that inherits the same abstract method from two interfaces (`List`: `add` from `List` and
  `Collection`): no exception whatever the order (Task 2).
- An interface with one abstract method inherited twice with the same signature is functional (Task 2).
- The assembled jar holds the module's copies, every class file of them, and not a mix (Task 3).

---

### Task 1: The comparison of a type with the bound of a type variable ends

**Files:**
- Create: `src/main/java/com/github/javaparser/resolution/types/ResolvedReferenceType.java`
- Test: `src/test/java/star/tracto/javaparser/RecursiveBoundResolutionTest.java`,
  `src/test/java/star/tracto/javaparser/JavaParserVersionTest.java` (new package)

**Interfaces:**
- Consumes: the 3.28.2 source of the class (`mvn dependency:sources` or the sources jar of javaparser-core 3.28.2
  in `~/.m2`), and the change tried in the investigation, to apply as it is:
  `.superpowers/sdd/2026-12-11-selection-before-split/part3-recursion/patchA/ResolvedReferenceType.diff` (in
  `compareConsideringVariableTypeParameters`: a thread-local list of the (this, bound) comparisons in progress; the
  same pair again, `this` identical and bound `equals`, answers false).
- Produces: nothing other tasks call.

- [ ] **Step 1: the failing tests.** Each test parses a source given as a text block with
  `new JavaSymbolSolver(new ReflectionTypeSolver())`, resolves its first `MethodCallExpr` and asserts
  `resolve().getQualifiedSignature()`:
  - `aMethodWhoseParameterHoldsItsBoundedTypeVariableIsResolved`: the source of
    `part3-recursion/repro/input/Sample.java` → `Sample.m(java.util.Collection<T>)`.
  - `aSelfBoundedTypeVariableChoosesTheOverloadJavacChooses`: `SampleFBound.java` → `SampleFBound.n(java.lang.Object)`.
  - `theSampleOfTheUpstreamIssueIsResolved`: `SampleIssue3433.java` → `SampleIssue3433.method1(java.util.Collection<T>)`.
  - `theCaseTheMethodWasWrittenForStillResolves`: `SampleEnumSet.java` → `java.util.EnumSet.noneOf(java.lang.Class<E>)`.
  - `JavaParserVersionTest.theCopiesBelongToThisVersion`: `com.github.javaparser.JavaParserBuild.PROJECT_VERSION`
    is `3.28.2`; the failure message says that the copies under `src/main/java/com/github/javaparser` must be made
    again from the new sources.
- [ ] **Step 2:** run them: the first three end with `StackOverflowError`; the other two pass (keep both outputs).
- [ ] **Step 3:** add the copy with the correction.
- [ ] **Step 4:** the focused tests pass; then the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] JavaParser: the comparison of a type with the bound of a type variable ends (corrected copy of ResolvedReferenceType, upstream issue 3433)`.

### Task 2: The functional method of an interface does not depend on a hash order

**Files:**
- Create: `src/main/java/com/github/javaparser/resolution/logic/FunctionalInterfaceLogic.java`
- Test: `src/test/java/star/tracto/javaparser/FunctionalMethodTest.java`

**Why:** `getFunctionalMethod(ResolvedReferenceTypeDeclaration)` collects the abstract methods in a `HashSet` of
`MethodUsage` (identity hash), takes the first and compares it with the others; when the first two are the same
method inherited twice and return a primitive type, `isReturnTypeSubstituable` throws
`UnsupportedOperationException` ("Return-Type-Substituable must be implemented on reference type"). In another
order the first comparison already answers "not functional". `java.util.List`: 2 exceptions in 2,000 questions with
the default hash, 0 with `-XX:hashCode=2`.

**Interfaces:**
- Consumes: the 3.28.2 source (`part3-hash/FunctionalInterfaceLogic-3.28.2.java`), `part3-hash/Sweep.java`.
- The corrected method: the abstract methods are put in a fixed order (by `getQualifiedSignature()` of their
  declaration, then by the qualified name of the declaring type) and compared in that order; two methods with the
  same signature whose return types are equal are substitutable without calling the case that throws. The answer
  for an interface that today never throws is unchanged.

- [ ] **Step 1: the failing tests** (`ReflectionTypeSolver`; `declaration(Class)` =
  `new ReflectionInterfaceDeclaration(type, solver)`):
  - `theAnswerIsTheSameEveryTime`: for `java.util.List`, `java.util.Collection`, `java.util.Deque`,
    `java.util.SortedSet`, `java.util.concurrent.BlockingQueue`: 2,000 questions each: never an exception, always
    "not functional".
  - `theFunctionalInterfacesOfTheJdk`: `Runnable` → `run`, `java.util.Comparator` → `compare`,
    `java.util.function.Function` → `apply`, `java.util.concurrent.Callable` → `call`.
  - `anAbstractMethodInheritedTwiceIsOne`: an interface parsed from source that extends two interfaces declaring
    `int size();` and declares nothing else → `size`; the same with `String name();`.
  - `twoDifferentAbstractMethodsAreNotFunctional`.
  - `everyPublicInterfaceOfJavaBase`: the loop of `Sweep.java`, 20 questions per interface: no exception, one
    answer per interface.
- [ ] **Step 2:** run them with the default identity hash (no JVM option): `theAnswerIsTheSameEveryTime` and
  `everyPublicInterfaceOfJavaBase` fail (some exceptions); keep the output. If they pass on this run, run them five
  times and report the counts: the defect is by chance.
- [ ] **Step 3:** add the copy with the correction.
- [ ] **Step 4:** the focused tests pass five times in a row with the default hash and once with
  `-DargLine="-XX:+UnlockExperimentalVMOptions -XX:hashCode=2"`; then the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] JavaParser: the functional method of an interface no longer depends on the identity hash (corrected copy of FunctionalInterfaceLogic)`.

### Task 3: The jar holds the copies; a run can be checked under both identity hashes

**Files:**
- Create: `tools/gen/jar_copies_check.py`, `tools/gen/test_jar_copies_check.py`, `tools/gen/two_hash_check.sh`
- Modify: `docs/mac-generation.md` (a paragraph: the two checks and when to run them)

**Interfaces:**
- `jar_copies_check.py <jar> [--classes target/classes] [--sources src/main/java/com/github/javaparser]`: for every
  `.java` under the sources folder, every entry `<its path without .java>.class` and `<…>$*.class` of the jar is
  present once and has the bytes of the file of the same path under `--classes`; and every such entry of the
  javaparser jars in `~/.m2` that the module's build does not produce is named (a class file of the original that
  would be loaded next to the copy). Prints one PASS or FAIL line per copied class; exit 0 only when all pass; exit
  2 on a usage error or when it checked nothing.
- `two_hash_check.sh <id> <jar> <label> <config> [new tests file]`: runs `tools/gen/selection_ab.sh` twice on fresh
  copies, labels `<label>-h2` (constant hash) and `<label>-default`, then compares the census and every dataset
  file with `cmp`; prints PASS or FAIL per file; exit 0 only when all are equal and at least one file was compared.

- [ ] **Step 1: the failing tests** (`test_jar_copies_check.py`, on small jars built in a temporary folder with
  `zipfile`): PASS when the entry equals the compiled copy; FAIL when it equals another content; FAIL when the
  entry is twice in the jar; FAIL when an inner class of the original has no counterpart in the build; exit 2 with
  no source file.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement the two tools.
- [ ] **Step 4:** `mvn -q clean package -DskipTests`, then `python3 tools/gen/jar_copies_check.py target/<the jar>`:
  PASS for both classes. If it fails because the assembly keeps JavaParser's class, stop and report: the build
  must then exclude the two classes from the dependency (the controller decides how).
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Tools: the jar holds the corrected JavaParser classes; one project under the two identity hashes`.

### Task 4: No carriage return in a generated file or in a text of a dataset

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestUtils.java` (where a generated class is written:
  the callers of `refactorCompilationUnitModified`, about lines 415 and 770, and the writer they use),
  `src/main/java/star/tracto/utils/javaParser/JavaParserUtils.java` (`getCallableJavadoc`, the Javadoc of a class,
  `getJavadocByPattern`), and wherever else a raw text of a source file goes into a record;
  `docs/oracles-dataset-config.md` or `docs/contextual-information.md` (one sentence each: the line ending of the
  generated files; no CR in a text)
- Create: `tools/gen/cr_check.py`, `tools/gen/test_cr_check.py`
- Test: `TestUtilsNormalizeBehaviourTest.java` / `TestUtilsSplitTest.java` / `TestUtilsDatapointsTest.java` (the
  nearest to each place)

**Why:** spec A1 and A2. JavaParser can write a generated file of a CRLF source with another line ending,
depending on where the blocks of its reader fall; the Javadoc of a CRLF source carries its CR into the datasets
(405 texts in one project of the corpus).

**Interfaces.**
- One function for both uses, `static String withoutCarriageReturns(String text)` (in `JavaParserUtils` or a small
  class next to it): `\r\n` and a lone `\r` become `\n`; `null` stays `null`.
- Every generated file (normalized, split, prefix class) is written from a text passed through it.
- Every text of a record that is taken raw from a source file is passed through it where it is taken (the Javadoc
  is the known one). The builder searches the record builders for the others and lists in the report every text
  field of a datapoint and of a class record with "printed by the module (LF)" or "raw, now passed through".
- `cr_check.py <folder> [<folder> …]`: reads every `.java` file under a `test-normalize` or `test-split` folder
  and every dataset file (`.json`, `.jsonl`) under the folders given, as bytes and in blocks (never a whole
  dataset in memory); counts the bytes `0x0D` and the escaped forms `\r` and `\u000d` / `\u000D` inside the JSON
  files (an escaped backslash before the `r` is not a CR: `\\r`). One line per file with a count above 0, one
  line of totals; exit 0 when every count is 0 and at least one file was read, 1 when a CR was found, 2 when it
  read nothing.

- [ ] **Step 1: the failing tests.** (a) A fixture test class whose source text has CRLF line endings (written by
  the test with `\r\n`, long enough that the generated file is written at all): the normalized, the split and the
  prefix file hold no `\r`. A second fixture whose text is built so that a CR is the last character of a reader
  block of JavaParser (the size of the block is in `LineEndingProcessingProvider`; if the fixture cannot hit it
  reliably, say so in the report and keep the first fixture). (b) A method with a Javadoc comment in a CRLF
  source, and a class with one: the `javadoc` of their records holds no `\r` and is otherwise the text of today.
  (c) A method whose body holds a block comment and a text block, in a CRLF source: its `body` holds no `\r`.
  (d) `withoutCarriageReturns`: `"a\r\nb\rc\n"` gives `"a\nb\nc\n"`; `null` gives `null`.
  (e) `test_cr_check.py`: a folder with a clean file and dataset: exit 0; one `0x0D` in a `.java` file: exit 1 and
  the file named; a JSON file whose bytes are `"a\rb"` (one backslash and `r`: an escaped CR): exit 1; one whose
  bytes are `"a\\rb"` (two backslashes and `r`: an escaped backslash, then the letter r): exit 0; an empty folder:
  exit 2.
- [ ] **Step 2:** run them; they fail for the right reason (say which of (a)-(c) already pass: the bodies are
  expected to).
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the whole suite; every existing expected value that changes is listed (none is expected: the
  fixtures of the suite have LF).
- [ ] **Step 5:** the documents; commit.

### Task 5: A class without a package gets its record

**Files:**
- Modify: where the record of a class is built (`TestUtils.java`, the builder of `Clazz` records: the place that
  takes the package as the qualified name without its last part), only if the test fails
- Test: `ContextRecordsTest.java` or the nearest test of the class records

**Why:** spec A3. Noticed by the implementer of the list order (2026-12-16): for a top-level class in the default
package the record builder may call `substring(0, -1)`; not reproduced in the module.

- [ ] **Step 1: the test first.** Through the smallest fixture that builds the record of such a class in the
  module: (a) a test class and a focal class without `package`, an oracle that calls a method of the focal class:
  the datapoint exists, the class record has `packageIdentifier` `""` and `identifier` the class name; (b) a field
  whose type is a class without package: the field record is there.
- [ ] **Step 2:** run it. If it fails: Step 3 corrects the builder (an empty package), and the test passes. If it
  passes: no code change; the report says through which path the record is built and why the suspected call is
  not reached or does not throw.
- [ ] **Step 4:** the whole suite. **Step 5:** commit.

### Task 7: The program checks its own classes at the start; four points of the final review

(Added on 2026-12-17, spec A4-A7. Executed while the pass of Task 6 runs with `tmp/gen/ab/jp1.jar`; the jar of this
task is `tmp/gen/ab/jp2.jar`, and Task 6 ends with its outputs compared byte for byte with those of `jp1.jar`.)

**Files:**
- Create: `src/main/java/star/tracto/StartupChecks.java`, `src/test/java/star/tracto/StartupChecksTest.java`
- Modify: `src/main/java/star/tracto/SymbolicModule.java` (`main`: the checks first),
  `src/main/java/com/github/javaparser/resolution/types/ResolvedReferenceType.java` (the TRACTO blocks only, and
  the line under the header), `src/main/java/com/github/javaparser/resolution/logic/FunctionalInterfaceLogic.java`
  (the line under the header only), `tools/gen/two_hash_check.sh`, `tools/gen/jar_copies_check.py`,
  `tools/gen/test_jar_copies_check.py`, `docs/mac-generation.md`, `docs/fixes/javaparser-corrections.md`
- Test: `src/test/java/star/tracto/javaparser/RecursiveBoundResolutionTest.java`

**Interfaces.**
- `StartupChecks` (final, private constructor):
  - `static List<String> problems(Class<?> resolvedReferenceType, Class<?> functionalInterfaceLogic, String javaParserVersion, String lineSeparator)`:
    one sentence per problem, an empty list when all is right: the first class does not declare a field named
    `BOUND_COMPARISONS_IN_PROGRESS` (or the name Step A5 gives it: one constant shared with the test of the copy);
    the second does not declare `ABSTRACT_METHODS_ORDER`; the version is not `3.28.2`; the line separator is not
    `"\n"`. Each sentence says what to do (build the jar with the module's descriptor; make the copies again for
    the new version; run on macOS or Linux).
  - `static void requireAll()`: calls `problems` with the loaded classes, the version read at run time
    (`JavaParserBuild.class.getField("PROJECT_VERSION").get(null)`) and `System.lineSeparator()`; when the list is
    not empty prints each sentence on the standard error and throws `IllegalStateException` with all of them.
- `SymbolicModule.main`: `StartupChecks.requireAll()` is its first statement, for every command.
- `ResolvedReferenceType` (A5): inside the TRACTO blocks only. The thread-local holds a chain: an entry has the
  type, the bound and the entry before it; entering a comparison makes a new head, the `finally` block is ONE
  assignment that puts the previous head back (no method call, no allocation); the search walks the chain. The
  answers are those of the list. The diff against the 3.28.2 source stays: the line under the header and TRACTO
  blocks, no added line outside.
- The line under the licence header of both copies: `Copy of JavaParser 3.28.2, changed by the Tracto project on
  2026-12-17: see the lines marked TRACTO`.
- `two_hash_check.sh <id> <jar> <label> <config> [<new-tests file>]`: the second run uses the JVM options of the
  variable `TWO_HASH_OTHER` (default `-XX:+UnlockExperimentalVMOptions -XX:hashCode=0`) and the label
  `<label>-other`; the first stays `<label>-h2`. An empty `raw-tokens-dataset-training` on both sides is allowed
  only when `raw-oracles-dataset-training` is empty on both sides too; otherwise FAIL. The two variables of its own
  tests get the prefix `TWO_HASH_TEST_`.
- `jar_copies_check.py`: a `.class` file under `--classes` in the folder of the copies whose source file is not
  under `--sources` is a FAIL that names it.

- [ ] **Step 1: the failing tests.** `StartupChecksTest`: all right → empty; each of the four problems alone → one
  sentence that names it (a class without the field: use any JDK class; version `3.28.3`; separator `"\r\n"`);
  two problems → two sentences; `requireAll()` passes in the test JVM. `RecursiveBoundResolutionTest`: after each
  of the three resolutions that used to overflow, and after a resolution that throws from inside a comparison,
  the chain of the current thread is empty (read by reflection); the existing tests unchanged.
  `test_jar_copies_check.py`: a stale `.class` without source → FAIL.
- [ ] **Step 2:** run them; they fail for the right reason.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the whole suite; the diff of each copy against the 3.28.2 source in the report (hunks);
  `test_jar_copies_check` and a stub run of `two_hash_check.sh` (the second side gets the options of
  `TWO_HASH_OTHER`; tokens empty and oracles not empty → FAIL).
- [ ] **Step 5:** the documents (the paragraph of `docs/mac-generation.md`: the check at the start, the hash of the
  second side and why; one sentence in `docs/fixes/javaparser-corrections.md`); commit.

### Task 6: The checks on real projects, and the upstream texts (controller)

(Done on 2026-12-17 with the final jar. Result against the expectation of step 3 below: druid's three oracles
are back; the six test cases of membrane and vespa are NOT: their overflows are other cycles of JavaParser, traced
and left as known limits. See "Outcome" at the end of the design.)

(Changed on 2026-12-16. The corpus is 38 projects, firebase and druid; the jar before is `tmp/gen/ab/sel6.jar`, the
jar of design items 26-28 of part 1, with its outputs `tmp/gen/ab/sel6-off` and `sel6-on`; the kept clones are in
`tmp/gen/corpus-clones`; where a step below says "the 33 projects", read the 38.)


- [ ] **Step 1:** jar `tmp/gen/ab/jp1.jar`; the whole suite; `jar_copies_check.py`: PASS.
- [ ] **Step 2 (only what failed changes):** the 33 projects of the corpus, druid and firebase, without and with
  the selection, against the jar before (the last jar of part 1), constant hash. Every datapoint that differs, and
  every row whose state differs, is listed; each must be a test case that logged a `StackOverflowError` or the
  `Return-Type-Substituable` exception with the jar before. druid: the three test cases of
  `ProcessingBuffersSetTest` have their datapoints. The regression corpus of the tokens stage: no oracle worse.
- [ ] **Step 3 (the two projects of the first pass):** membrane/api-gateway and vespa-engine/vespa with the
  selection: whether both stages end; with the jar before (a run with it), whether their overflow was this cycle.
  Their clones and logs of the first run were removed on 2026-12-16: clone both again at the commits of the list of
  the run (`tmp/gen/issta2027/run-order.csv`: membrane/api-gateway 94601618 at e6f79841, vespa-engine/vespa
  3313842 at fa6d435a), with their dependencies, by the runner (`tools/gen/generate.py`, a
  small run folder of its own, `--keep-repos`), then use the clones as the corpus clones are used.
- [ ] **Step 3b (no carriage return, Task 4):** `cr_check.py` on every output of the new jar (38 full runs, 40
  selected runs): 0 everywhere. Against the outputs of the jar before: every generated file and every dataset
  equal once the CRs of the one of before are removed; the projects where something differs are listed (expected:
  those with CRLF sources, 3269075 among them).
- [ ] **Step 4 (two hashes):** `two_hash_check.sh` on the 38 projects, the second side under `-XX:hashCode=0` (it
  changes at each JVM start; the default hash does not: corrected on 2026-12-17), once more with another label for
  the projects that are quick: PASS. For stargate/data-api (94754612) and
  eec: also without the selection. If the three stargate datapoints still differ, trace them (a separate
  investigation) and report before closing.
  Two more cases to look at first, found on 2026-12-15 (the jar of part 1 after Step 56, with the selection, default
  hash against constant hash; in the two rounds before, the 33 projects were identical): 3261777, class
  `MalformedEncapsulationKeyTest`, a method list holds `anyMatch(IntPredicate)` with one hash and
  `anyMatch(LongPredicate)` with the other; drools 94602013, class `ExprConstraintDescrVisitorTest`, another method
  list differs. The outputs of those runs were removed on 2026-12-16 with every output of the earlier runs (the
  author's decision: a sterile environment before the new run); the two cases are found again by this step's own
  runs under the default hash (the default hash differs from run to run: repeat the two projects a few times if
  the first run shows no difference). (2026-12-17: repeating a run under the DEFAULT hash gives the same order
  again; the repetitions use `-XX:hashCode=0`.)
- [ ] **Step 5:** the two texts for upstream (a comment on issue 3433; a new issue for `getFunctionalMethod`), in
  `docs/fixes/` next to a note of this step; given to the author, who decides whether and from which account they
  are posted.
- [ ] **Step 5b (the jar of Task 7):** `tmp/gen/ab/jp2.jar` (the whole suite, `jar_copies_check.py`); the 38
  projects without and with the selection again: every output file equal, byte for byte, to the one of `jp1.jar`
  (the statistics apart: they hold the folder name); the program started from a jar built with Maven's built-in
  descriptor stops at once with the message of the check.
- [ ] **Step 6:** `docs/issta2027-dataset-numbers.md` (section 8) and `docs/resume.md`; commit.

## Notes for the executor

- Tasks 1 and 2 are independent; Task 3 needs both. Implementers: a mid-tier model for 1 and 3; Task 2 needs
  judgment (the exact correction): a stronger one.
- Tasks 4 and 5 (added on 2026-12-16) are independent of 1-3 and of each other; they come after Task 3 only to
  keep one implementer at a time. Task 6 is the controller's.
- The reproduction files are in the git-ignored SDD workspace: copy what a test needs into the test source as a
  text block; do not reference the workspace from the module.
