# Selection of the Oracles Before the Split — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The oracles stage lists every assertion of the normalised tests (the census), ranks them per project and
group from a seed, and splits and generates only the selected ones.

**Architecture:** Four small classes next to the splitter (`AssertionKinds`, `OracleRanking`, `CensusRow`,
`OracleCensus`) and one reader (`NewTests`). `TestCaseSplitter` exposes its split points and copies only the selected
ones; `OraclesDataset.generate` runs census → rank → selective split between the normalisation and the split it does
today. Switched on by a `selection` key of the configuration; absent, the stage is the one of today.

**Tech Stack:** Java 21, JavaParser 3.28.2, Jackson, JUnit Jupiter (module); Python 3 with `unittest` (tools).

**Spec:** `docs/superpowers/specs/2026-12-11-selection-before-split-design.md` (read it first; the table of kinds and
the ranking example are there and are not repeated here).

## Global Constraints

- All paths are relative to `scripts/symbolic-module`. Build and test with
  `export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn`
  (the shell default is JDK 11). One test class: `mvn -q test -Dtest=<Class>`; the whole suite: `mvn -q test`
  (536 tests green before this plan; never fewer after a task). Jars: `mvn -q clean package -DskipTests`, never an
  incremental build.
- With no `selection` key in the configuration the module behaves exactly as today: same files, same bytes.
- The configuration of the first pass stays: `split: assertion`, `integrate-auxiliary-methods: true`,
  `keep-statements-after-last-assertion: false`.
- New main classes go in `star.tracto.preprocessing.utils` (package-private, like `TestCaseSplitter`), their tests in
  the same package under `src/test/java` (they reuse `ConfigBuilder` and `FixtureRepo`).
- Nothing may depend on the order of a `HashMap`/`HashSet`, on the machine, or on the identity hash: use sorted or
  insertion-ordered collections wherever an order reaches an output.
- Two jars are compared only under `-XX:+UnlockExperimentalVMOptions -XX:hashCode=2`.
- No test or comparison is weakened or narrowed to save time. A check that fails is reported, not adjusted.
- The module writes generated files into the repository it analyses: run it only on a fresh copy of a clone.
- Commits: `[SYMBOLIC MODULE] <what>` ending with `Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>`; no push.
- Values fixed by the spec: rules name `kinds-v1`; seed `20261211`; `max-rank` `10`; census file
  `oracles-census/<id>/census-<id>.jsonl`.

## Review Focus

1. A test case the splitter refuses (an exception while collecting its split points): the census skips that test,
   counts it, and the project goes on — Task 4.
2. Two test cases with the same name in one class (`@Test void t()` and `@ParameterizedTest void t(int)`): two sets
   of rows, each split from its own test — Tasks 3 and 4.
3. An assertion that is not a top-level statement (inside a `for`, an arrow `switch` entry, a lambda block) or is
   assigned (`E e = assertThrows(…)`): its census `target` and index are those of its datapoint — Task 5.
4. A new-tests file that names a test the census does not have (class without a source class, test discarded by
   the normaliser): counted in the statistics, not an error — Task 5.
5. A target with a line break, a quote or a non-ASCII character: still one line of the census file, read back
   unchanged — Task 4.

---

### Task 1: The group and the variant of an assertion

**Files:**
- Create: `src/main/java/star/tracto/preprocessing/utils/AssertionKinds.java`
- Test: `src/test/java/star/tracto/preprocessing/utils/AssertionKindsTest.java`

**Interfaces:**
- Produces: `static final String RULES = "kinds-v1"`; `static String group(Statement assertion)`;
  `static String variant(Statement assertion)`. `assertion` is an `ExpressionStmt` whose expression is the call of the
  assertion, or an `AssertStmt` (callers unwrap an assigned assertion with `AssignedAssertions.split` first).

- [ ] **Step 1: Write the failing test.** One parameterised test `theGroupOfAnAssertion` (statement parsed with
  `StaticJavaParser.parseStatement`) with exactly these pairs, and one `theVariantOfAnAssertion`:

```java
// group
"assertEquals(ZKPaths.makePath(null, \"/\"), \"/\");"            -> "assertEquals(<obj>.<call>, <string>)"
"assertTrue(startLatch.await(3, TimeUnit.SECONDS));"            -> "assertTrue(<obj>.<call>)"
"assertThrows(IOException.class, () -> reader.read());"         -> "assertThrows(<classLiteral>, <lambda>)"
"Assert.assertEquals(-1, x);"                                   -> "assertEquals(<number>, <name>)"
"assertEquals(1L, helper(x));"                                  -> "assertEquals(<number>, <call>)"
"assertEquals(3, a.b().c());"                                   -> "assertEquals(<number>, <obj>.<call>.<call>)"
"assertEquals(3, a.b().c().d().e());"                           -> "assertEquals(<number>, <obj>.<call>.<call>.<call>…)"
"assertEquals(new A(1).b(), this.x);"                           -> "assertEquals(<obj>.<call>, <name>)"
"assertEquals(Constants.MAX, new A(1));"                        -> "assertEquals(<name>, <new>)"
"assertThat(x, is(y));"                                         -> "assertThat(<name>, <call>)"
"assertTrue(a > b);"                                            -> "assertTrue(<comparison>)"
"assertTrue(x instanceof A);"                                   -> "assertTrue(<instanceof>)"
"assertTrue(a && b);"                                           -> "assertTrue(<logical>)"
"assertTrue(!x);"                                               -> "assertTrue(<not>)"
"assertEquals(\"a\" + b, c);"                                   -> "assertEquals(<concatenation>, <name>)"
"assertEquals(a + b, c);"                                       -> "assertEquals(<arithmetic>, <name>)"
"assertEquals((String) x, (y));"                                -> "assertEquals(<name>, <name>)"
"assertArrayEquals(new int[] { 1 }, a);"                        -> "assertArrayEquals(<newArray>, <name>)"
"assertEquals(a[0], 'c');"                                      -> "assertEquals(<arrayElement>, <char>)"
"assertEquals(c ? a : b, null);"                                -> "assertEquals(<conditional>, null)"
"assertSame(A::b, true);"                                       -> "assertSame(<methodRef>, <boolean>)"
"assertEquals(x = 1, y);"                                       -> "assertEquals(<other>, <name>)"
"fail();"                                                       -> "fail()"
"assert x > 0 : \"m\";"                                         -> "assert <comparison> : <string>"
"assert ok;"                                                    -> "assert <name>"
// variant
"assertEquals(3, list.size());"                                 -> "assertEquals(<number>, <name>.size())"
"assertEquals(ZKPaths.makePath(null, \"/\"), \"/\");"            -> "assertEquals(<name>.makePath(null, <string>), <string>)"
"assertEquals(new Foo(a, 1).bar(), x.y);"                       -> "assertEquals(new Foo(<name>, <number>).bar(), <name>)"
"assertThrows(IOException.class, () -> reader.read());"         -> "assertThrows(<classLiteral>, () -> <name>.read())"
"assert a.b() > 0;"                                             -> "assert <name>.b() > <number>"
```

- [ ] **Step 2:** `mvn -q test -Dtest=AssertionKindsTest` — FAIL (class missing).
- [ ] **Step 3: Implement.** `group`: the name of the assertion method without its scope, then the kind of each
  argument by the table of the spec, read from the node type; a cast and parentheses are looked through; a chain
  counts the method calls along the scope of the argument (1 without a scope → `<call>`; with a scope →
  `<obj>` then `.<call>` once per call, at most three, then `…`). `variant`: the assertion printed on one line with
  every literal (class literals too) replaced by its kind and every name (`NameExpr`, a `FieldAccessExpr` made of
  names, `this`) replaced by `<name>`; method names, constructor types and operators stay. Both are pure functions of
  the tree: no symbol resolution, no comments.
- [ ] **Step 4:** `mvn -q test -Dtest=AssertionKindsTest` — PASS.
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Selection: the group and the variant of an assertion (rules kinds-v1)`.

### Task 2: The census row and the ranks

**Files:**
- Create: `src/main/java/star/tracto/preprocessing/utils/CensusRow.java`,
  `src/main/java/star/tracto/preprocessing/utils/OracleRanking.java`
- Test: `src/test/java/star/tracto/preprocessing/utils/OracleRankingTest.java`

**Interfaces:**
- Produces:
  - `record CensusRow(String clazz, String file, String test, int testOrdinal, int index, String target, String group, String variant, boolean eligible, String key, Integer rank, boolean selected)`,
    JSON names and order: `class, file, test, testOrdinal, index, target, group, variant, eligible, key, rank, selected`
    (`@JsonPropertyOrder`, `clazz` as `class`); `key` and `rank` are `null` for a row that is not eligible.
    `testOrdinal` is the position of the test case among the test cases of its class (0-based): it tells two test
    cases with one name apart.
  - `static String OracleRanking.key(long seed, String projectId, String clazz, int testOrdinal, String test, int index)`
  - `static List<CensusRow> OracleRanking.rank(List<CensusRow> rows, long seed, String projectId, Integer maxRank)`:
    the same rows in the same order, with `key`, `rank`, `selected` set on the eligible ones; `maxRank == null`
    selects every eligible row.

- [ ] **Step 1: Write the failing tests** (rows built with a helper `row(clazz, test, index, group, variant, eligible)`):

```java
@Test void theKeyIsTheSha256OfTheRowAndTheSeed() {
    assertEquals("c7b8fe2b53bb95b4aaf3c42729626eb3e5a03541ce34716c4cac15b0af6fb15a",
            OracleRanking.key(20261211L, "1029084", "org.apache.curator.utils.TestZKPaths", 0, "testMakePath", 0));
}
@Test void theFirstOfEachVariantComeFirst()        // 3 rows of variant A, 1 of B, 1 of C, one group:
                                                    // ranks 1-3 = the first A (by key), B, C in key order; rank 4 and 5 = the other two A in key order
@Test void theRanksDoNotDependOnTheOrderOfTheRows() // rank(shuffled) gives each row the rank it has in rank(sorted)
@Test void eachGroupHasItsOwnRanks()                // two groups of 2 rows: ranks 1, 2 and 1, 2
@Test void aRowThatIsNotEligibleHasNoKeyNoRankAndIsNotSelected()
@Test void theLimitSelectsTheFirstRanks()           // 12 rows of one group, maxRank 10: exactly ranks 1-10 selected
@Test void withoutALimitEveryEligibleRowIsSelected()
@Test void anotherSeedGivesAnotherKey()
```

- [ ] **Step 2:** `mvn -q test -Dtest=OracleRankingTest` — FAIL.
- [ ] **Step 3: Implement.** The key is the lowercase hex SHA-256 of the UTF-8 bytes of
  `seed + "\n" + projectId + "\n" + clazz + "\n" + testOrdinal + "\n" + test + "\n" + index`. `rank`, per group among
  the eligible rows: sort by key; the round of a row is the number of rows before it with its variant; order by
  (round, key); the rank is the position from 1; `selected = maxRank == null || rank <= maxRank`.
- [ ] **Step 4:** `mvn -q test -Dtest=OracleRankingTest` — PASS.
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Selection: the census row and the seeded ranks`.

### Task 3: The splitter copies only the selected split points

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestCaseSplitter.java` (`split`, lines 66–91),
  `src/main/java/star/tracto/preprocessing/utils/TestUtils.java` (`splitTest`, from line 555; `distributeMethods`,
  line 2914: `private` → package-private)
- Test: `src/test/java/star/tracto/preprocessing/utils/SelectiveSplitTest.java`

**Interfaces:**
- Produces:
  - `static List<Statement> TestCaseSplitter.splitPoints(MethodDeclaration testCase, OraclesDatasetConfig config)`:
    the split points in source order, as statements of a copy of the test case (the argument is not changed); the
    statement at position N is the split point of `<test>_split_N`. Throws what `split` throws.
  - `static List<SplitTestCase> TestCaseSplitter.split(MethodDeclaration testCase, OraclesDatasetConfig config, Set<Integer> selected)`:
    `selected == null` is the split of today; otherwise only the split test cases of those indices, each with the
    name of the full split, and never the extra test case of `keep-statements-after-last-assertion`.
  - `static Pair<Path,Path> TestUtils.splitTest(OraclesDatasetConfig config, Path repoRootPath, Path testFilePath, Path outputPath, Map<Integer, Set<Integer>> selected)`:
    key = ordinal of the test case in `distributeMethods(testClass.getMethods()).getValue0()`; `null` is the split of
    today; a test case without an entry gets no copy. Everything else is as today (an ignored test case is kept,
    the support method of an `@Override` test case is added whether or not one of its indices is selected).
  - The existing two-argument `split` and four-argument `splitTest` stay and delegate with `null`.

- [ ] **Step 1: Write the failing tests:**

```java
@Test void theSplitPointsAreTheAssertionsInSourceOrder()   // a test with assertions at top level, in a for, in an if/else, in a try:
                                                            // splitPoints(...).size() == split(...).size(), and the last assertion of split(...).get(n).testCase()
                                                            // prints as splitPoints(...).get(n)
@Test void onlyTheSelectedSplitTestCasesAreGenerated()     // 4 assertions, selected {1, 3}: names t_split_1, t_split_3;
                                                            // testCase() and prefix() print as entries 1 and 3 of split(testCase, config)
@Test void anEmptySelectionGeneratesNothing()
@Test void splitTestWritesOnlyTheSelectedTestCases()       // class with tests a (2 assertions) and b (1): selected {0: {1}}:
                                                            // the split class and the prefix class declare a_split_1 only (no a, b, a_split_0, b_split_0)
@Test void twoTestCasesWithOneNameAreSelectedByTheirOrdinal() // @Test void t() and @ParameterizedTest void t(int x), one assertion each,
                                                            // selected {1: {0}}: one t_split_0, with the parameter x
@Test void withoutASelectionTheSplitIsTheOneOfToday()      // splitTest(…, null) writes the same two files as the four-argument splitTest
```

- [ ] **Step 2:** `mvn -q test -Dtest=SelectiveSplitTest` — FAIL.
- [ ] **Step 3: Implement.** In `split`, the index of a split test case becomes the position of its split point (today
  it is `splitTestCases.size()`, which would renumber a selection); `splitPoints` returns the list `split` already
  collects on its wrapped copy.
- [ ] **Step 4:** `mvn -q test -Dtest='SelectiveSplitTest,TestUtilsSplitTest'` — PASS.
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Selection: the splitter gives its split points and copies only the selected ones`.

### Task 4: The census of a project, its file, the configuration key

**Files:**
- Create: `src/main/java/star/tracto/data/records/SelectionConfig.java`,
  `src/main/java/star/tracto/preprocessing/utils/OracleCensus.java`,
  `src/main/java/star/tracto/preprocessing/utils/NewTests.java`
- Modify: `src/main/java/star/tracto/data/records/OraclesDatasetConfig.java` (new last component),
  `src/test/java/star/tracto/preprocessing/utils/ConfigBuilder.java` (setter `selection(SelectionConfig)`)
- Test: `src/test/java/star/tracto/preprocessing/utils/OracleCensusTest.java`

**Interfaces:**
- Consumes: `AssertionKinds.group/variant/RULES` (Task 1), `CensusRow` (Task 2), `TestCaseSplitter.splitPoints` and
  package-private `TestUtils.distributeMethods` (Task 3), `TestUtils.printTarget`, `AssignedAssertions.split`.
- Produces:
  - `record SelectionConfig(@JsonProperty("seed") long seed, @JsonProperty("max-rank") int maxRank, @JsonProperty("rules") String rules)`;
    its constructor throws `IllegalArgumentException` if `maxRank < 1` or `rules` is not `kinds-v1`.
  - `OraclesDatasetConfig.selection()` (`@JsonProperty("selection")`, `null` when the key is absent).
  - `static Set<String> NewTests.read(Path file)`: the lines `<qualified class>#<method>` of a UTF-8 file, blank
    lines ignored; a line without `#` throws `IllegalArgumentException` naming the line number.
  - `record OracleCensus.Census(List<CensusRow> rows, int testCasesNotListed, Set<String> newTestsNotListed)`
  - `static Census OracleCensus.list(OraclesDatasetConfig config, Path repoRootPath, List<Pair<Path,Path>> normalizedAndOriginalPaths, Optional<Set<String>> newTests)`:
    rows not ranked, sorted by (`file`, `testOrdinal`, `index`).
  - `static void OracleCensus.write(Path file, List<CensusRow> rows)`: JSON Lines, UTF-8, `\n`, one row per line.
  - `static List<String> OracleCensus.withoutDatapoint(List<CensusRow> rows, Set<String> datapoints)`: the selected
    rows whose `<class>#<test>_split_<index>` is not in `datapoints`, as such strings, sorted.

- [ ] **Step 1: Write the failing tests** (a temporary repository with a normalised class written by
  `TestUtils.normalizeTest`, as `TestUtilsSplitTest` does):

```java
@Test void oneRowPerAssertionOfTheNormalisedTests()        // CalcTest: testAdd (2 assertions), testLoop (1 inside a for): 3 rows;
                                                            // class "pkg.CalcTest", file "/src/test/java/pkg/CalcTest.java", indexes 0,1 and 0,
                                                            // target of row 0 == "assertEquals(3, calc.add(1, 2));", its group and variant from AssertionKinds
@Test void theAssertionsOfAnInlinedHelperAreRowsOfTheTest() // testTwice calls a helper with 2 assertions twice: 4 rows of testTwice
@Test void anAssignedAssertionIsListedByItsAssertion()      // "IOException e = assertThrows(IOException.class, () -> r.read());": target starts with "assertThrows(", group "assertThrows(<classLiteral>, <lambda>)"
@Test void anIgnoredTestCaseIsNotListed()                   // @Disabled
@Test void aTestCaseTheSplitterRefusesIsSkippedAndCounted() // config with num-assertions-match STRICT and a test with "assertThat(x).isEqualTo(1);":
                                                            // no row of that test, testCasesNotListed == 1, the other tests listed
@Test void twoTestCasesWithOneNameHaveTheirOwnRows()        // t() and t(int): testOrdinal 0 and 1
@Test void withNewTestsOnlyTheirRowsAreEligible()           // Optional.of(Set.of("pkg.CalcTest#testAdd", "pkg.CalcTest#gone")):
                                                            // eligible only for testAdd; newTestsNotListed == {"pkg.CalcTest#gone"}
@Test void theFileHasOneLinePerRowAndReadsBack()            // a target "assertEquals(\"a\\nb é \\\"q\\\"\", x);" and one with a real line break:
                                                            // Files.readAllLines(file).size() == rows.size(); each line parsed with Jackson equals its row
@Test void aSelectedRowWithoutDatapointIsNamed()            // withoutDatapoint: selected rows A#t_split_0, A#t_split_2, datapoints {A#t_split_0} -> ["A#t_split_2"]
@Test void theSelectionKeyIsOptionalAndChecked()            // readJSON of the committed config: selection() == null; max-rank 0 and rules "x" throw
```

- [ ] **Step 2:** `mvn -q test -Dtest=OracleCensusTest` — FAIL.
- [ ] **Step 3: Implement.** For each pair, in the sorted order of the original paths: parse the normalised class
  (`JavaParserUtils.getCompilationUnit`), take its test cases as `splitTest` does (`distributeMethods(...).getValue0()`,
  ordinal = position in that list), skip the ones annotated `Ignore` or `Disabled`, and for each split point print
  the target exactly as `processSplitTestClass` does (comments removed from a copy, `AssignedAssertions.split`, then
  `printTarget`). `clazz` is the package of the file and the name of the original class; `file` is the original path
  relative to the repository root with a leading `/`. An exception of one test case is logged and counted, the others
  go on.
- [ ] **Step 4:** `mvn -q test -Dtest=OracleCensusTest` then `mvn -q test` — PASS (all).
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Selection: the census of a project, its file and the selection key of the configuration`.

### Task 5: The oracles stage selects before it splits

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/OraclesDataset.java` (`generate`: after the normalisation loop that
  ends at line ~165, the split loop at ~181–200, the statistics at ~249–260),
  `src/main/java/star/tracto/SymbolicModule.java` (the `oracles` branch, lines 46–49)
- Create: `src/main/resources/dataset/oracles-dataset_config-selection.json`
- Test: `src/test/java/star/tracto/preprocessing/OraclesDatasetSelectionTest.java`

**Interfaces:**
- Consumes: `OracleCensus.list/write/withoutDatapoint`, `NewTests.read`, `OracleRanking.rank`, the five-argument
  `TestUtils.splitTest`, `OraclesDatasetConfig.selection()`.
- Produces:
  - `OraclesDataset.generate(Path repoRootPath, Optional<Path> repoTrackPath, Path configPath, Path outputPath, String projectIdentifier, String classpath, Optional<Path> newTestsPath)`;
    the six-argument method stays and passes `Optional.empty()`.
  - Command line: `oracles <id> <repository> <output> <module> <java> <config> [<repository track>] [--new-tests=<file>]`
    (an argument that starts with `--new-tests=` is never taken for the repository track).
  - `oracles-dataset_config-selection.json`: the keys of `oracles-dataset_config.json` plus
    `"selection": { "seed": 20261211, "max-rank": 10, "rules": "kinds-v1" }`.
  - With a selection, the file `<output>/oracles-census/<id>/census-<id>.jsonl` (written after the ranking, before
    the split) and these keys of `statistics-<id>.json`: `selection` (`seed`, `maxRank` or `null` with new tests,
    `rules`), `assertionsListed`, `assertionsEligible`, `groups` (distinct groups of the eligible rows),
    `assertionsSelected`, `testCasesNotListed`, `newTestsNotListed`, `selectedWithoutDatapoint` (the list of
    Task 4's `withoutDatapoint`).

- [ ] **Step 1: Write the failing tests** (a fixture repository as in `OraclesDatasetTest`: `Calc` and `CalcTest`
  with `testMany` holding 12 `assertEquals(<number>, calc.add(…))` and 2 `assertTrue(calc.isZero())`, `testLoop` with an
  assertion inside a `for`, `testThrows` with `E e = assertThrows(…)`, `testSwitch` with
  `switch (k) { case 1 -> assertEquals(1, calc.get()); default -> fail(); }`, `testLambda` with
  `values.forEach(v -> { assertTrue(v > 0); });`):

```java
@Test void withoutASelectionThereIsNoCensusAndTheDatapointsAreThoseOfToday()
@Test void onlyTheRanksUpToTheLimitBecomeDatapoints()       // max-rank 10: the census has every assertion; in the group of the 12, 10 are selected;
                                                             // the identifiers of the datapoints are exactly "<test>_split_<index>" of the selected rows
@Test void aSelectedDatapointIsTheDatapointOfAFullRun()     // two copies of the fixture, selection off and on: for every selected row,
                                                             // the JSON of its datapoint (testPrefix and target) is equal in the two outputs
@Test void theCensusTargetIsTheTargetOfItsDatapoint()       // max-rank 1000: for every datapoint (testLoop, testThrows, testSwitch, testLambda included)
                                                             // datapoint.target() equals the target of the row with its class, test and index
@Test void withNewTestsEveryOracleOfThemIsGeneratedAndNoOther() // --new-tests with "pkg.CalcTest#testMany" and "pkg.CalcTest#gone":
                                                             // 14 datapoints, all of testMany; statistics: selection.maxRank null, newTestsNotListed 1
@Test void twoRunsGiveTheSameCensusBytes()                  // two fresh copies: Files.mismatch(census1, census2) == -1
@Test void aClassWithoutSelectedRowIsNotSplit()             // new tests name only CalcTest: no OtherTestSTARSplitTest.java is written
@Test void theStatisticsCountTheSelection()                 // assertionsListed, assertionsEligible, groups, assertionsSelected as computed by hand for the fixture; selectedWithoutDatapoint == []
```

- [ ] **Step 2:** `mvn -q test -Dtest=OraclesDatasetSelectionTest` — FAIL.
- [ ] **Step 3: Implement.** Only when `selection() != null`: after the normalisation, `OracleCensus.list` on
  `normalizedTestFilePaths`; `OracleRanking.rank` with `maxRank = newTestsPath.isPresent() ? null : selection.maxRank()`;
  write the census; in the split loop give each class the map ordinal → selected indices of its rows and skip a class
  whose map is empty; after the datapoints, fill the statistics (the class of a datapoint is the class of its split
  file without `STARSplitTest`; the reason of a selected oracle without a datapoint stays where it is today, under
  the name of its split test case in `errors-statistics-<id>.json`). `SymbolicModule` reads `--new-tests=` wherever
  it stands after the configuration.
- [ ] **Step 4:** `mvn -q test` — PASS (all, the 536 of before included).
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Oracles stage: the census, the seeded ranks and the split of the selected oracles only (off without the selection key)`.

### Task 6: The new tests of the experiment and validation projects

**Files:**
- Create: `tools/gen/new_tests.py`, `tools/gen/test_new_tests.py`

**Interfaces:**
- Produces: `new_tests(rows) -> dict[str, list[str]]` (project id → sorted unique `class#method` of the rows of
  `walk/targets.csv`, every row: no filter, the spec keeps every new test); command
  `python3 tools/gen/new_tests.py <targets.csv> <output folder>` writes `<output folder>/<id>.txt` (one line each,
  `\n`) and prints the number of projects and of tests.

- [ ] **Step 1: Write the failing test** (`unittest`, as `test_run_order.py`): three rows of project `7` (two oracles
  of `a.T#m`, one of `a.T#n`) and one of project `9` give `{'7': ['a.T#m', 'a.T#n'], '9': ['b.U#k']}`; the command
  writes `7.txt` with exactly `a.T#m\na.T#n\n`.
- [ ] **Step 2:** `python3 -m unittest tools/gen/test_new_tests.py` — FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** `python3 -m unittest tools/gen/test_new_tests.py` — PASS; then
  `python3 tools/gen/new_tests.py tmp/gen/issta2027/walk/targets.csv tmp/gen/issta2027/new-tests` prints 142 projects
  and 87,175 tests.
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Tools: the new test methods of the experiment and validation projects, one file per project`.

### Task 7: The comparison with the first pass

**Files:**
- Create: `tools/gen/selection_check.py`, `tools/gen/test_selection_check.py`, `tools/gen/selection_ab.sh`,
  `tools/gen/DatapointHashes.java` (a copy of `tmp/gen/ab/DatapointHashes.java`, extended)

**Interfaces:**
- Produces:
  - `DatapointHashes.java` (run as `java -cp <jar> tools/gen/DatapointHashes.java`, JSON on stdin): today's line per
    datapoint (`file, test prefix, occurrence, md5, token steps, target`, tab-separated), and a new line per class
    entry `#class <file> <md5 of testClass without its "testCases"> <md5 of focalClass>`.
  - `selection_ab.sh <id> <jar> <label> <config> [<new-tests file>]`: a fresh copy of `tmp/gen/issta2027/run/work/<id>`
    (cleaned of generated files, as `tmp/gen/ab/ab.sh` does) in `tmp/gen/ab/<label>/<id>`, the oracles stage and the
    tokens stage with `-Xmx12g ${JVM_OPTS}`, exit statuses and seconds printed on one line.
  - `selection_check.py <id> <label> [--reference tmp/gen/issta2027/run/output] [--new-tests <file>]` prints one line
    per check and exits 1 if one fails. Pure functions, each tested:
    - `reference_split_cases(folder) -> set[(class, test, index)]`: the `<test>_split_<N>` methods declared in the
      `*STARSplitTest.java` files of `test-split/<id>/regular`;
    - `census_complete(census_rows, reference_cases) -> (missing, extra)`;
    - `targets_agree(census_rows, reference_datapoints) -> list` of rows whose target differs from its datapoint;
    - `selected_agree(census_rows, hashes, reference_hashes) -> (same, different, absent_in_reference, absent_here)`
      over the selected rows, for one kind of dataset;
    - `only_new_tests(datapoints, new_tests) -> list` of datapoints of another test.

- [ ] **Step 1: Write the failing tests** for the five functions with literal inputs (two rows, one mismatch each) and
  for `reference_split_cases` on a temporary `ATestSTARSplitTest.java` declaring `a_split_0`, `a_split_10` and a
  helper `setUp` (only the two split cases are returned, with the qualified class `p.ATest`).
- [ ] **Step 2:** `python3 -m unittest tools/gen/test_selection_check.py` — FAIL.
- [ ] **Step 3:** Implement the functions, the command and the script. The class of a split file is its package and
  its name without `STARSplitTest`.
- [ ] **Step 4:** `python3 -m unittest tools/gen/test_selection_check.py` — PASS; `DatapointHashes.java` on one
  oracles file of the first pass prints as many datapoint lines as `tmp/gen/ab/DatapointHashes.java` with the same
  md5, plus one `#class` line per test class.
- [ ] **Step 5:** Commit `[SYMBOLIC MODULE] Tools: the checks of the selection against the first pass`.

### Task 8: The checks on the corpus, and their record

**Files:**
- Modify: `docs/issta2027-dataset-numbers.md` (section 8, a new subsection "Selection before the split: the checks")

**Interfaces:**
- Consumes: the jar of this branch, `selection_ab.sh`, `selection_check.py`, `new_tests.py`; the corpus
  `tmp/gen/ab/corpus.csv` (experiment, validation and fine-tuning projects of the first pass), the outputs of HEAD
  before this plan under the constant hash in `tmp/gen/ab/cand5h2`.

Before starting: `pmset -g batt` says AC power and the lid stays open; `df -g .` shows more than 300 GiB free (stop
and tell the author otherwise). Every step is recorded with its command and its numbers; a failing check stops the
task and is reported with its output, it is not worked around.

- [ ] **Step 1:** `mvn -q clean package -DskipTests`, copy the jar to `tmp/gen/ab/sel1.jar`, record its sha256;
  `mvn -q test` green.
- [ ] **Step 2 (spec check 2, nothing changes without the selection):** for every id of the corpus
  `JVM_OPTS="-XX:+UnlockExperimentalVMOptions -XX:hashCode=2" tools/gen/selection_ab.sh <id> tmp/gen/ab/sel1.jar sel1-off src/main/resources/dataset/oracles-dataset_config.json`,
  then `cmp` of every file of `tmp/gen/ab/sel1-off/<id>/output/raw-{oracles,tokens}-dataset-training/<id>/` with the
  file of the same name under `tmp/gen/ab/cand5h2/<id>/output/`. Expected: all identical, and no `oracles-census`
  folder.
- [ ] **Step 3 (checks 3, 4, 7):** the same projects with
  `… selection_ab.sh <id> tmp/gen/ab/sel1.jar sel1-on src/main/resources/dataset/oracles-dataset_config-selection.json [tmp/gen/issta2027/new-tests/<id>.txt]`
  (the file for the experiment and validation projects of `resources/issta2027-split.csv`, none for the fine-tuning
  ones); then `python3 tools/gen/selection_check.py <id> sel1-on [--new-tests …]` on each. Expected per project: census complete (0 missing, 0 extra), 0 targets that differ, every selected oracle
  with a datapoint in the first pass equal for both datasets, class records equal without `testCases`, and for the
  experiment and validation projects every datapoint of the first pass that is of a new test generated and no
  other. stargate/data-api is compared with `tmp/gen/ab/cand5h2` instead of the first pass (the known identity-hash
  difference).
- [ ] **Step 4 (check 5, the same again):** the corpus once more, label `sel1-on-b`: census and datasets
  byte-identical to `sel1-on`; and the oracles stage of the corpus with the default hash (no `JVM_OPTS`), label
  `sel1-on-default`: every census file byte-identical to `sel1-on`.
- [ ] **Step 5 (check 6, the two classes):** apache/druid (258737) with the selection: ends, both stages; record
  assertions listed, groups, selected, datapoints, seconds, peak memory. firebase/firebase-admin-java (3271196) with
  its new-tests file: ends, `SyncPointTest` listed and not split. firebase once more without the new-tests file
  (every row eligible, `max-rank` 10), label `sel1-firebase-all`: ends, and the split class of `SyncPointTest` has
  at most 60 test cases.
- [ ] **Step 6:** Write the subsection of the numbers document with the measured values of steps 1–5 (jar sha256,
  per check: projects, rows, datapoints compared, differences), and the list of anything that differed with its
  cause. Commit `[SYMBOLIC MODULE] Numbers: the checks of the selection before the split`.

---

## Notes for the executor

- The identifiers of the first pass: a datapoint is `(file of the test class, test prefix identifier)`; the test
  prefix identifier is `<test>_split_<index>`; the class of a split file ends with `STARSplitTest`.
- Decisions of this plan that the spec left open: the new classes live in `star.tracto.preprocessing.utils`; the
  targets file is `class#method` per line and reaches the module as `--new-tests=<file>`; two test cases with one
  name are told apart by `testOrdinal`, which is also part of the key (a full run today gives both the same
  `_split_N` names; that is kept); the configuration with the selection is a second committed file; the runner
  (compression of the census, counts in the status, the manifest) is part 4 and is not touched here.
