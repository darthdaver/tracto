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

## Follow-up round after the corpus check (2026-12-13)

Task 8 stopped on three results (ledger, "TASK 8: STOPPED"). The author decided on 2026-12-13: fix all three
(spec, "Amendments after the corpus check", items 10–12). Tasks 9–11 are independent; Task 12 runs the checks again.
For these tasks the constraint "with no `selection` key the module behaves exactly as today" reads: the oracles
dataset has the same bytes; the tokens dataset changes only as item 12 of the spec says (Task 11).

### Task 9: The census prints the target with the name of the split class

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestUtils.java` (`refactorCompilationUnitModified`)
- Modify: `src/main/java/star/tracto/preprocessing/utils/OracleCensus.java`
- Test: `src/test/java/star/tracto/preprocessing/utils/OracleCensusTest.java`,
  `src/test/java/star/tracto/preprocessing/utils/TestUtilsSplitTest.java`,
  `src/test/java/star/tracto/preprocessing/OraclesDatasetSelectionTest.java`

**Why:** an assertion can name its own test class. The normalized class is `CalcTestSTARNormalizedTest`; the split
renames every occurrence of that name in the text of the class to `CalcTestSTARSplitTest`
(`refactorCompilationUnitModified`, a regular expression on the printed compilation unit). The datapoint is built
from the split class, so its target says `CalcTestSTARSplitTest.three()`; the census prints the statement of the
normalized class, so its target says `CalcTestSTARNormalizedTest.three()`. On the corpus: 1 of 8,874 rows
(vavr `RedBlackTreeTest`), reported by the statistic `targetMismatches`.

**Interfaces:**
- Produces: `static String TestUtils.renameTestClass(String text, String className, NamingConvention namingConvention)`
  (package-private): the replacement that `refactorCompilationUnitModified` applies to `cu.toString()`, moved out of
  it without any change of the regular expression or of the replacement; `refactorCompilationUnitModified` calls it.
- `OracleCensus`: the `target` of every row (split rows and the row of a test case left whole, index −1) is
  `TestUtils.renameTestClass(TestUtils.printTarget(assertion), <name of the primary type of the normalized class>, NamingConvention.TEST_SPLIT_CLASS)`.
  `group`, `variant`, `key`, `rank`, `selected`, `eligible` of every row stay what they are today (they are computed
  from the statement before the renaming).

- [ ] **Step 1: the failing tests.**
  - `OracleCensusTest`: `targetNamesTheSplitClassWhenTheAssertionNamesItsOwnTestClass`: a fixture test class
    `CalcTest` with a static method `three()` and the test `assertEquals(3, CalcTest.three());` → the row's target
    is `assertEquals(3, CalcTestSTARSplitTest.three());`. The same for a test case left whole (an `@Override` test
    case with a parameter or a return value whose last assertion names the class): the row with index −1 has the
    split name. A second assertion of the fixture that does not name the class keeps its target unchanged.
  - `OracleCensusTest`: `renamingTheTargetChangesNoOtherField`: for the fixture above, group, variant and (after
    ranking through `OracleSelection` or `OracleRanking`) key and rank of the row are equal to the ones of the same
    fixture when the row is built from the statement without the renaming: assert the literal expected `group` and
    `variant` strings, written out in the test.
  - `TestUtilsSplitTest`: `renameTestClassIsTheRenamingOfTheSplit`: `renameTestClass` on four texts with the class
    name `CalcTestSTARNormalizedTest` and `TEST_SPLIT_CLASS`: `CalcTestSTARNormalizedTest.three()` →
    `CalcTestSTARSplitTest.three()`; `new CalcTestSTARNormalizedTest()` → `new CalcTestSTARSplitTest()`;
    `OtherCalcTestSTARNormalizedTest.x()` unchanged; `com.acme.CalcTestSTARNormalizedTest.x()` unchanged (the name
    after a dot is not renamed: the behaviour of the split today, kept).
  - `OraclesDatasetSelectionTest`: `aTargetThatNamesItsOwnTestClassIsNotAMismatch`: the oracles stage with the
    selection on that fixture writes the datapoint; the target of the datapoint equals the target of its census row
    (read from the census file); the statistic `targetMismatches` is empty.
- [ ] **Step 2:** run them: they fail (the census prints `…STARNormalizedTest`; `renameTestClass` does not exist).
- [ ] **Step 3:** implement. No behaviour of the split may change: the existing tests of the split stay green
  unchanged.
- [ ] **Step 4:** the focused tests pass; then the whole suite: `mvn -q test` (655 tests before this task; never
  fewer, none changed).
- [ ] **Step 5:** commit
  `[SYMBOLIC MODULE] Census: the target of an assertion that names its own test class has the name of the split class`.

### Task 10: A stack overflow in one class, one test case or one oracle does not stop a stage

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/OraclesDataset.java`,
  `src/main/java/star/tracto/preprocessing/utils/TestUtils.java`,
  `src/main/java/star/tracto/preprocessing/utils/OracleCensus.java`,
  `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java`,
  `src/main/java/star/tracto/preprocessing/TokensDataset.java`
- Modify: `docs/oracles-dataset-config.md` (the description of `classFailures`: an exception or a stack overflow)
- Test: `src/test/java/star/tracto/preprocessing/StackOverflowRecoveryTest.java` (new)

**Why:** on apache/druid the oracles stage with the selection lists 51,479 assertions and selects 2,922, then dies
with `java.lang.StackOverflowError` (JavaParser, `ResolvedReferenceType.compareConsideringTypeParameters` and
`compareConsideringVariableTypeParameters` calling each other) while it builds the datapoints of one split class
(`ProcessingBuffersSetTestSTARSplitTest`): 2,556 datapoints written, no statistics file, exit 1. The code base
already catches `Exception | StackOverflowError` in ten places (`TestClassScope`, `StaticImports`, `VarTypes`,
`JavaParserUtils`); the recovery points of the two stages catch exceptions only.

**The rule:** wherever the oracles stage or the tokens stage catches an exception in order to drop ONE test case,
ONE test class or ONE oracle and go on with the next, it catches `java.lang.StackOverflowError` in the same clause
and records it in the same place. The recorded text is the message of the exception today; for a throwable without
a message it is `toString()` (`java.lang.StackOverflowError`), never `null`. No other `Error` is caught
(`OutOfMemoryError` must still stop the stage). With no error the outputs do not change by one byte.

The recovery points, at least these (name in your report any other recovery point of the same kind you find on
these paths, and apply the rule to it):
1. `OraclesDataset.generate`: the loop that normalizes the test classes (`catch (Exception e)`: logged);
2. `OraclesDataset.generate`: the loop that splits them (`catch (Exception e)`; with a selection
   `selection.classFailed(...)`: `failureMessage` takes the throwable);
3. `OraclesDataset.generate`: the loop that builds the datapoints of each split class (the same);
4. `TestUtils.processSplitTestClass`: the `catch (RuntimeException e)` of one split test case (the message goes in
   the errors statistics of the class);
5. `TestUtils.splitTest`: the `catch (Exception e)` of one test case ("Error splitting test case");
6. `OracleCensus.list`: the catch of one test case (`testCasesNotListed`) and of one class (`classesNotListed`);
7. `TokensUtils.generateTokenSteps`: the `catch (Exception e)` of one oracle (the message goes in the errors
   statistics of the oracle); `TokensUtils.generateInference` if it has the same catch for one oracle;
8. `TokensDataset.generate`: the `catch (IllegalStateException e)` of one test class (logged with the file of the
   class and the throwable; the class is not written, as today for the exception).

- [ ] **Step 1: the failing tests** (`StackOverflowRecoveryTest`, end to end on a `FixtureRepo` with two test
  classes with source classes, as `OraclesDatasetSelectionTest` builds them). The error must be thrown
  deterministically: Mockito's static mocking is available (`pom.xml`, Mockito 5.2;
  `Mockito.mockStatic(X.class, Mockito.CALLS_REAL_METHODS)` and one static step that throws
  `new StackOverflowError()` for one class or one test case only). Never rely on a deep input and the size of the
  stack: such a test is not deterministic.
  - `aStackOverflowInTheDatapointsOfOneClassIsAClassFailure` (with the selection): `TestUtils.processSplitTestClass`
    throws for one class → `generate` returns normally; the datapoints of the other class are in the oracles
    dataset; the statistics file exists; `classFailures` has the file of the failed class (as the census writes
    it) with a text that contains `java.lang.StackOverflowError`; the selected rows of that class are in
    `selectedWithoutDatapoint`.
  - `aStackOverflowInTheDatapointsOfOneClassWithoutASelection`: the same without the selection: `generate` returns
    normally, the other class is written, the statistics file exists.
  - `aStackOverflowInOneSplitTestCaseDropsOnlyItsDatapoint`: a static step called for one split test case inside
    `processSplitTestClass` throws → the other datapoints of the class are written; the errors statistics of the
    class name the test case with a text that contains `StackOverflowError`.
  - `aStackOverflowInTheSplitOfOneClassIsAClassFailure` (with the selection): `TestUtils.splitTest` throws for one
    class → `classFailures` names it; the other class has its datapoints.
  - `aStackOverflowWhileListingOneTestCase`: `TestCaseSplitter.splitPoints` throws for one test case → the census
    is written, the test case is in `testCasesNotListed`, the other rows are listed.
  - `aStackOverflowInTheTokenStepsOfOneOracle` (tokens stage on the oracles dataset of the fixture): a static step
    of the token steps throws for one oracle → the stage returns normally; the other oracles of the class have
    their tokens datapoints; the errors statistics of the tokens stage have, for that oracle, a text that contains
    `StackOverflowError` (not `null`).
  - `anotherErrorStillStopsTheStage`: the same static step throws `new InternalError("x")` →
    `assertThrows(InternalError.class, ...)` on the stage.
- [ ] **Step 2:** run them: they fail with `StackOverflowError` (the last one passes already: say so).
- [ ] **Step 3:** implement the rule at the recovery points. Keep each change inside its catch clause: no
  restructuring.
- [ ] **Step 4:** focused tests green; whole suite green.
- [ ] **Step 5:** commit
  `[SYMBOLIC MODULE] A stack overflow in one test class, one test case or one oracle is recorded and the stage goes on`.

### Task 11: The class names offered at a token step: alphabetical order, no generated class

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java` (the two places where
  `classPathIdentifiers.keySet()` is added to the candidates, in `generateTokenSteps` and in `generateInference`;
  the branch "The name of a package, in a fully qualified class name", which reads
  `PackageIndex.publicClassesOf`)
- Create: `src/test/java/star/tracto/preprocessing/ClassCandidatesOrderTokensTest.java`
- Create: `tools/gen/candidates_check.py`, `tools/gen/CandidateLists.java`, `tools/gen/test_candidates_check.py`
- Create: `docs/fixes/step-55-class-candidates-order.md` (the format of `docs/fixes/step-54-anonymous-class-members.md`)
- Modify: `docs/resume.md` (the row of Step 55 in the table of the steps, like the row of Step 54)
- Modify: existing tests whose expected lists pin the old order of the class names (only the expected order).

**Why:** corpus check of 2026-12-11, 33 projects, jar of commit 35470776: of the 2,820 selected oracles that have a
tokens datapoint, 7 differ from the full run of the same jar, all in `nextPossibleProjectTokens`:
- 6 (spring-addons 1, vavr 4, endive 1): the same class names in another order. The class names of a step are
  `classPathIdentifiers.keySet()`, a `HashMap`; the names of one bucket come out in the order of their insertion
  and removal. The generated classes of the package of the test class (`XSTARSplitTest`, `XSTARSplitTestPrefix`,
  `XSTARNormalizedTest`, three per test class that was split) are put in the map and removed at the end
  (`updateHashMapOfRootClassIdentifiers`), so the order depends on which of them exist: with a selection fewer
  classes are split.
- 1 (jctools): after `org.jctools.queues.` the full run also offers `MpscCompoundQueueTestSTARSplitTest` and
  `MpscCompoundQueueTestSTARSplitTestPrefix`: the classes of a package named in the oracle
  (`PackageIndex.publicClassesOf`, Step 44) are not cleaned of the generated classes, as the class names of the
  root are since Step 26 (`isGeneratedClassName`).
Steps 24 and 51 met the same map before and fixed the order of insertion; this step ends the dependence.

**The two rules** (spec, amendment 12), in the dataset (`generateTokenSteps`) and at inference
(`generateInference`):
1. At a token step, the class names offered (the block that `classPathIdentifiers.keySet()` adds to
   `nextPossibleProjectTokens`) are in ascending order of `String.compareTo`. Nothing else in the list moves: the
   packages, the methods, the constructors, the fields, the parameters, the lambda names and the enum constants
   stay where and as they are.
2. After the name of a package, a class for which `isGeneratedClassName` is true is not offered.
Not changed: the own split class of an oracle stays not offered (Step 26); the contextual information.

**Interfaces:**
- Produces: `tools/gen/candidates_check.py <old tokens dataset folder> <new tokens dataset folder>`: compares two
  tokens datasets of one project (`*.json` or `*.json.zst` files of test class records, as `selection_check.py`
  reads them; reuse its reading functions by import, do not copy them). The datasets are never loaded (one project
  has up to 11 GB of tokens JSON, one test class record can exceed 1 GB): each file goes as a stream through
  `tools/gen/CandidateLists.java`, a single-file program run as `selection_check.py` runs `DatapointHashes.java`
  (`java -cp <jar with Jackson> CandidateLists.java`, option `--jar`, default `tmp/gen/ab/cand5.jar`), which
  prints one JSON line per datapoint — the file of the test class, the test prefix identifier, the md5 of the
  datapoint with the `nextPossibleProjectTokens` of every step replaced by an empty array, and the
  `nextPossibleProjectTokens` of every step — and one line per test class record (as `DatapointHashes.java` does,
  for the class records). The Python tool reads the two streams side by side, one test class at a time: the two
  folders must hold the same files and the same test classes in the same order (a difference there is reported and
  is exit 1; nothing is sorted or kept in memory beyond one test class). A datapoint is
  `(testClass.filePath, testPrefix.identifier)`; several datapoints with one name are compared in their order.
  For each pair, every field of the datapoint and of each token step must be equal, except
  `nextPossibleProjectTokens`, for which the allowed difference is: let `old'` be the old list without the names
  that end with `STARSplitTestPrefix`, `STARSplitTest` or `STARNormalizedTest`; `new` contains none of those names;
  with `s` the length of the longest common suffix of `old'` and `new` and `k = len(new) - s`:
  `len(old') == len(new)` and `new[:k]` is `old'[:k]` sorted in the order of `String.compareTo` (UTF-16 code
  units: sort by `x.encode('utf-16-be')`). Output: one line of counts — datapoints compared, identical, changed as
  allowed (with the number of steps changed and of generated names removed), OTHER differences, only in the old
  folder, only in the new folder — and for each of the first 10 other differences the datapoint, the step, the
  field. Exit status 0 only when there is no other difference and no datapoint in one folder only; 1 otherwise; 2
  on a usage error or an unreadable folder. An empty or missing folder is an error (exit 2), never a pass.

- [ ] **Step 1: the failing tests.**
  - `ClassCandidatesOrderTokensTest` (end to end with `TokensFixture`, see `ClassNamesTokensTest` and
    `ImportedPackageOrderTokensTest`):
    - `theClassNamesOfAStepAreInAlphabeticalOrder`: at a step that offers class names (for example after
      `assertThrows(`), the candidates up to the first one that is not a class name are in ascending
      `String.compareTo` order, and they contain the classes of `java.lang`, the imported classes and the classes
      of the package that the fixture declares (assert the exact expected sub-list for the fixture's own classes
      and at least `ArithmeticException`, `Integer`, `String`).
    - `theSameAtInference`: the same list through `generateInference` for the same partial oracle.
    - `noGeneratedClassAfterAPackageName`: an oracle that names a class by its fully qualified name
      (`com.acme.Names.…`), in a repository where the test folder of `com.acme` holds the generated classes of
      another test class: after `com.acme.` no candidate ends with `STARSplitTest`, `STARSplitTestPrefix` or
      `STARNormalizedTest`, and `Names` is offered.
    - `theTokenStepsOfAnOracleDoNotDependOnTheOtherSplitClasses`: two test classes `ATest` and `BTest` in one
      package, with source classes; run 1: the oracles stage without a selection, then the tokens stage; run 2 (a
      fresh copy of the repository): the oracles stage with the selection and a new-tests file that names only the
      tests of `ATest` (so `BTest` is not split), then the tokens stage. Every tokens datapoint of `ATest` in run
      2 is equal, as a JSON tree, to the datapoint of the same name in run 1. `ATest` has at least one oracle
      with a fully qualified class name of its package and one `assertThrows`.
  - `tools/gen/test_candidates_check.py` (`python3 -m unittest`, as `test_selection_check.py`): identical datasets
    → exit 0; a step whose class block is reordered as the rule says → exit 0 and counted as allowed; generated
    names removed → exit 0 and counted; a candidate removed that is not a generated name → exit 1; a candidate
    after the class block moved → exit 1; another field of a step changed → exit 1; a datapoint only in one folder
    → exit 1; an empty folder → exit 2; two datapoints with one name compared in order. The rule is tested on
    parsed lines (pure functions); at least one test runs the whole tool, `CandidateLists.java` included, on two
    small dataset folders that the test writes (the Jackson jar: `jackson-core` in `~/.m2`, present after any build
    of the module; the test fails, it does not skip, when no jar is found).
- [ ] **Step 2:** run them: the Java tests fail on the order and on the generated classes (keep the output); the
  Python tests fail (no tool).
- [ ] **Step 3:** implement the two rules and the tool. One helper for the ordered class names, used by both
  places; no other change of `TokensUtils`.
- [ ] **Step 4:** the existing tests that fail because they pin the old order of the class names: change only the
  order of the expected names, and list each one in the report (file, test, old expected list, new expected list).
  No assertion is removed or made weaker; a test that fails for another reason is a finding to report, not to
  adapt.
- [ ] **Step 5:** focused tests green; whole suite green; the Python tests of the selection tools green, one file
  at a time (`python3 -m unittest discover -s tools/gen -p 'test_candidates_check.py'`, the same with
  `test_selection_check.py` and `test_new_tests.py`; a discovery of every `test_*.py` also meets the `test_walk*.py`
  files, which need a Python module this machine does not have).
- [ ] **Step 6:** the fix document (problem with the numbers above, the two rules, the tests, "A/B on the corpus:
  `docs/issta2027-dataset-numbers.md`, section 8"), the row in `docs/resume.md`.
- [ ] **Step 7:** commit
  `[SYMBOLIC MODULE] Step 55: the class names offered at a token step are in alphabetical order, and no generated class is offered after the name of a package`.

### Task 12: The checks on the corpus again, and their record

Run by the controller, as Task 8, on the jar of the commit after Task 11 (`tmp/gen/ab/sel2.jar`), 33 projects (the
29 of `tmp/gen/ab/corpus.csv` and 3265795, 95043105, 3621, 69931485), constant hash unless said. Same conditions as
Task 8 (AC power, more than 300 GiB free). A failing check stops the task and is reported.

- [ ] **Step 1:** `mvn clean package` with the tests; the jar, its sha256.
- [ ] **Step 1b (the regression corpus of the tokens stage, `tools/ab/corpus.py`, nine projects, 1,302 oracles):**
  its expected results record the candidates in their order, so Step 55 changes every digest of a step that offers
  class names. (i) `corpus.py check` with the jar before Step 55 (`tmp/gen/ab/sel1.jar`): IDENTICAL to the expected
  results (the baseline on this machine); its tokens datasets are kept. (ii) `corpus.py check` with `sel2.jar`:
  better 0, WORSE 0, new 0, gone 0; only "same status but other candidates". (iii) `candidates_check.py` on the
  tokens datasets of (i) and (ii), project by project: exit 0. (iv) Only then
  `corpus.py accept --reason "Step 55: ..."`, and `tools/ab/corpus/expected.json` is committed.
- [ ] **Step 2 (nothing else changes without the selection), label `sel2-off`:** every file of the oracles dataset
  byte-identical to `tmp/gen/ab/cand5h2`; every tokens dataset compared with the one of `cand5h2` by
  `tools/gen/candidates_check.py`: exit 0 on every project; record the counts.
- [ ] **Step 3, label `sel2-on`:** `selection_check.py` on each project with
  `--reference tmp/gen/ab/sel2-off/<id>/output` (the full run of the same jar; its oracles dataset is the one of
  the first pass by step 2). Expected: every check PASS, 0 targets that differ, every selected tokens datapoint
  equal to the full run. And: every census file byte-identical to the one of `sel1-on`, except the one row of
  vavr whose target changes.
- [ ] **Step 4, labels `sel2-on-b` and `sel2-on-default`:** the same again and the default hash: census and
  datasets byte-identical to `sel2-on`.
- [ ] **Step 5:** apache/druid (258737) with the selection: both stages end with exit 0; the statistics file
  exists; record `classFailures`, `selectedWithoutDatapoint`, the datapoints, the seconds. firebase (3271196) with
  its new tests, and with every row eligible, as in Task 8.
- [ ] **Step 6:** the numbers document (the subsection of Task 8 updated with the results of the new jar and what
  became of the three open results); commit.

---

## Second follow-up round: the test's own class (2026-12-14)

The author decided on 2026-12-14 that an oracle that names its own test class is ignored and reported (spec,
"Amendments of 2026-12-14", items 13–16). Tasks 13, 14 and 15 are built in this order (14 uses a class of 13; 15
relies on 13: no remaining target names the class). Task 16 waits for the author's choice of the word. Task 17
runs the checks again. Jar before this round: `tmp/gen/ab/sel2.jar` (code of 23d1e6ce); 675 Java tests.

### Task 13: An oracle that names its own test class is excluded in the census

**Files:**
- Create: `src/main/java/star/tracto/preprocessing/utils/JavaLexicalText.java`,
  `src/main/java/star/tracto/preprocessing/utils/OwnTestClass.java`
- Modify: `src/main/java/star/tracto/preprocessing/utils/CensusRow.java`, `OracleCensus.java`, `OracleRanking.java`
  (only if it builds rows), `OracleSelection.java` (statistics)
- Modify: `tools/gen/selection_check.py`, `docs/oracles-dataset-config.md` (the census row and the statistics)
- Test: `JavaLexicalTextTest.java`, `OwnTestClassTest.java` (new, same package under `src/test/java`),
  `OracleCensusTest.java`, `OracleRankingTest.java` or `OracleSelectionTest.java` (where the ranking of rows is
  tested today), `OraclesDatasetSelectionTest.java`, `tools/gen/test_selection_check.py`

**Why:** spec item 13. First pass: 175 of 270,529 oracles name their own test class in code; at the token of the
name their target is not among the candidates, and the class cannot be offered without showing the split tests.

**Interfaces (all package-private, final classes with a private constructor):**
- `JavaLexicalText`: `record Segment(boolean code, String text)`;
  `static List<Segment> segments(String text)`: the text cut into code and non-code segments, in order; the
  concatenation of the segment texts is the input, always. Non-code: a string literal (`"…"`, with `\"` and `\\`
  inside), a character literal (`'"'`, `'\''`), a text block (`"""…"""`), a line comment (`//` to the end of the
  line, the line break is code), a block comment (`/*…*/`, Javadoc included). A literal or comment that does not
  end takes the rest of the text. No other lexical rule (no unicode escapes).
- `OwnTestClass`: `static final String REASON = "names-own-test-class"`;
  `static String original(String name)`: the name without the suffix of a generated class (`NamingConvention`
  `NORMALIZED_TEST_CLASS`, `TEST_SPLIT_CLASS`, `TEST_PREFIX_SPLIT_CLASS`; the longest matching suffix), or the name
  itself; `static Set<String> forms(String name)`: `original(name)` and `original(name)` followed by each of the
  three suffixes; `static boolean namedIn(String javaText, String name)`: whether a code segment of the text
  contains an identifier (a maximal run of `Character.isJavaIdentifierPart` characters) equal to a form.
- `CensusRow`: a new component `@JsonProperty("excluded") String excluded` right after `eligible` (so the line reads
  `…,"eligible":false,"excluded":"names-own-test-class","key":null,"rank":null,"selected":false`); `null` for a row
  that is not excluded, written as `"excluded":null`.
- `OracleCensus`: every row (split rows and the row of a test case left whole) gets
  `excluded = OwnTestClass.namedIn(<its target, as printed in the row>, <normalized name>) ? REASON : null` and
  `eligible = <today's rule> && excluded == null`.
- Statistics of the oracles stage: `assertionsExcluded`: a map reason → number of excluded rows that today's rule
  alone would make eligible (every excluded row of a fine-tuning project; with a "new tests" file, the excluded
  rows of the new tests). Always present with a selection (`{}` when none).
- `selection_check.py`: a new line `excluded`: for every row, the tool decides from `class` and `target` alone
  whether the target names the test class (its own implementation of the rule above, the generated suffixes written
  in the tool) and compares with the row: `PASS <id> <label> excluded: <n> rows, <k> excluded, 0 with another
  value`, `FAIL` with the first rows otherwise; and an excluded row that is eligible, ranked or selected is a
  `FAIL`. The check `new tests` no longer counts as missing a reference datapoint whose row is excluded, and says
  how many it left out for that reason. No other line changes meaning.

- [ ] **Step 1: the failing tests.**
  - `JavaLexicalTextTest`: `theSegmentsAlwaysGiveBackTheText` (ten texts, the ones below included, also `""`,
    an unterminated `"abc` and an unterminated `/* x`); `aStringLiteralIsNotCode` (`a("x\"y", b)` → code `a(`,
    non-code `"x\"y"`, code `, b)`); `aCharacterLiteralIsNotCode` (`f('"', '\'', x)`: `x` is code, the quotes are
    not the start of a string); `aTextBlockIsNotCode` (`s = """\n a "b" c\n """; t`); `aLineCommentEndsAtTheLineBreak`
    (`a // b "c\nd` → `d` is code); `aBlockCommentIsNotCode` (`a /* b "c */ d` and a Javadoc).
  - `OwnTestClassTest`: `theFormsOfAName` (`CalcTest`, `CalcTestSTARNormalizedTest`, `CalcTestSTARSplitTest`,
    `CalcTestSTARSplitTestPrefix` all give the same four forms; `original` of each is `CalcTest`);
    `namedInCode` — true for `assertEquals(3, CalcTestSTARSplitTest.three());`, `new CalcTestSTARSplitTest()`,
    `CalcTestSTARSplitTest::three`, `(CalcTestSTARSplitTest) x`, `List<CalcTestSTARSplitTest>`,
    `CalcTestSTARSplitTest.class`, `com.acme.CalcTest.three()` (the original name, after a dot) and
    `Consumer<CalcTest>`; false for `assertEquals("CalcTestSTARSplitTest.json", name)`,
    `assertTrue(s.contains("CalcTest"))`, `OtherCalcTest.three()`, `CalcTestSTARSplitTestHelper.x()`,
    `calcTest.three()`, and for a target with the name only in a `/* comment */`.
  - `OracleCensusTest`: `aRowThatNamesItsOwnTestClassIsExcluded`: the fixture of
    `targetNamesTheSplitClassWhenTheAssertionNamesItsOwnTestClass`: the row of `assertEquals(3, CalcTest.three())`
    has `excluded` = `names-own-test-class`, `eligible` false; the other rows have `excluded` null and `eligible`
    true; the same for the row of a test case left whole; with a "new tests" set that holds the test, the row is
    still not eligible. `aNameInsideAStringDoesNotExclude`: `assertEquals("CalcTest", name())` → not excluded.
    `theFileHasOneLinePerRowAndReadsBack` extended: the line of an excluded row holds
    `"eligible":false,"excluded":"names-own-test-class","key":null,"rank":null,"selected":false`, a normal line holds
    `"excluded":null`.
  - Ranking (where `OracleRanking.rank` is tested): `anExcludedRowHasNoRankAndFreesItsPlace`: a group of three rows
    with the same group, the first by key excluded and not eligible: it gets no key, no rank, not selected; the two
    others get ranks 1 and 2.
  - `OraclesDatasetSelectionTest`: `anOracleThatNamesItsOwnTestClassIsNotGenerated`: the oracles stage with the
    selection on a class with one such assertion and one normal assertion in the same test: one datapoint (the
    normal one); the statistics hold `assertionsExcluded` = `{"names-own-test-class": 1}`, `assertionsEligible` 1,
    `assertionsListed` 2, `selectedWithoutDatapoint` empty, `targetMismatches` empty.
    `aTargetThatNamesItsOwnTestClassIsNotAMismatch` (Task 9) is rewritten for the new behaviour or removed, with a
    note in the report saying which and why.
  - `test_selection_check.py`: the rule in Python on the same true and false targets as `OwnTestClassTest`
    (kept in step with it by hand); `excluded` line: PASS on a consistent census, FAIL when an excluded row is
    eligible, when a row that names its class is not excluded, and when a row is excluded without naming it; the
    `new tests` check with an excluded row whose datapoint the reference has: not missing, counted as left out.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the focused tests, then the whole suite (`mvn test 2>&1 | tail -30`: 675 before this task, never
  fewer) and the Python tests one file at a time.
- [ ] **Step 5:** commit
  `[SYMBOLIC MODULE] Census: an oracle that names its own test class is excluded, with its reason`.

### Task 14: The split renames whole identifiers in code, nothing else

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestUtils.java` (`renameTestClass`)
- Test: `src/test/java/star/tracto/preprocessing/utils/TestUtilsSplitTest.java`

**Why:** spec item 14. The regular expression runs on the printed text of the class: it renames inside string
literals (first pass: 75 literals in 28 classes of 23 projects, such as
`"./src/test/resources/JsonMergeUtilsTestSTARSplitTest.json"`) and comments, and misses a name followed by `>`
(`Consumer<EventProcessorTest>`, 2 classes).

**Interfaces:**
- Consumes: `JavaLexicalText.segments` (Task 13).
- `TestUtils.renameTestClass(String text, String className, NamingConvention namingConvention)` keeps its signature
  and its replacement; it replaces, in the code segments of the text only, every identifier equal to `className`
  that is not preceded by a dot: the pattern is
  `(?<![\p{javaJavaIdentifierPart}.])` + `Pattern.quote(className)` + `(?!\p{javaJavaIdentifierPart})`, applied to
  each code segment (the replacement through `Matcher.quoteReplacement`). The non-code segments are copied.

- [ ] **Step 1: the failing tests** in `TestUtilsSplitTest` (class name `CalcTestSTARNormalizedTest`,
  `TEST_SPLIT_CLASS`, unless said otherwise):
  - `aNameInsideAStringLiteralIsNotRenamed`: `load("CalcTestSTARNormalizedTest.json"); CalcTestSTARNormalizedTest.x();`
    → the string unchanged, the call renamed; the same with a text block and with `'"'` before the call.
  - `aNameInsideACommentIsNotRenamed`: a line comment, a block comment and a Javadoc with `{@link CalcTestSTARNormalizedTest}`.
  - `aNameIsRenamedWhateverFollowsIt`: `Consumer<CalcTestSTARNormalizedTest> c`, `CalcTestSTARNormalizedTest[] a`,
    `CalcTestSTARNormalizedTest<T> g`, `(CalcTestSTARNormalizedTest) o`, `CalcTestSTARNormalizedTest::m`,
    `x instanceof CalcTestSTARNormalizedTest`, and the name as the last characters of the text.
  - `onlyAWholeIdentifierIsRenamed`: `OtherCalcTestSTARNormalizedTest.x()`, `My_CalcTestSTARNormalizedTest.x()`,
    `CalcTestSTARNormalizedTestHelper.x()` and `com.acme.CalcTestSTARNormalizedTest.x()` unchanged.
  - `aNameWithADollarIsRenamedLiterally`: class name `Calc$TestSTARNormalizedTest`.
  - `renameTestClassIsTheRenamingOfTheSplit` (Task 9) stays green unchanged.
  - A split of a fixture class (through `TestUtils.splitTest` or the stage, as the other tests of this file do)
    whose test loads `"CalcTest.json"` and declares `Consumer<CalcTest> c`: the split class and the prefix class
    hold `"CalcTest.json"` and `Consumer<CalcTestSTARSplitTest>` / `Consumer<CalcTestSTARSplitTestPrefix>`.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the focused tests, then the whole suite. An existing test that fails because it expected a name
  renamed inside a string or a comment is corrected and listed in the report with its old and new expectation; no
  other existing test changes.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Split: the test class is renamed as an identifier in code, not as text`.

### Task 15: A split test never meets its own test class in the tokens stage (Step 56)

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java` (and `TestUtils.java`, `TestClassScope.java`
  only where the rules below need it)
- Modify: `tools/gen/candidates_check.py`, `tools/gen/CandidateLists.java`, `tools/gen/test_candidates_check.py`
- Create: `docs/fixes/step-56-own-test-class.md`; modify `docs/resume.md` (the row of Step 56)
- Test: `src/test/java/star/tracto/preprocessing/utils/OwnTestClassTokensTest.java` (new; `TokensFixture`)

**Why:** spec item 15. Today the original test class is a class candidate for its own split tests (vavr:
`RedBlackTreeTest` among the 248 class names of a step of `RedBlackTreeTestSTARSplitTest`); after a class name the
stage describes the class with the body of every method (`TestUtils.processTypeDeclarationForContextualInfo`), so
the original tests would be in the context. And the bodies of the helper methods written into the context come
from the prefix class file and say `…STARSplitTestPrefix`, while the prefix, the target and the class record of
the same datapoint say `…STARSplitTest` (takes, first pass: `…STARSplitTestPrefix.CONTENT_LENGTH` 948 times).

**Rules (the dataset and the inference alike; "form" = `OwnTestClass.forms` of the test class of the datapoint):**
1. No form of the test class is offered as a class name: not among the class names of a step
   (`classNameCandidates`), not after the name of its package. Another test class of the package is offered as
   today.
2. Wherever the stage lists the members of a class that is a form of the test class, or writes its record into the
   contextual information (reached through `this`, a variable, a field, a parameter or a return value of that
   type), the test methods (`TestClassScope.isTestMethod`) are left out, as they are today for a call without a
   receiver.
3. No string of a tokens datapoint contains the name of the prefix class of its test class, except the value of
   `prefixFilePath`: where a record comes from the prefix class file, the name of the prefix class is written as
   the name of the split class.

- [ ] **Step 1: the failing tests** (`OwnTestClassTokensTest`, each on the dataset; rules 1 and 3 also at inference):
  - `noFormOfTheOwnTestClassIsOfferedAsAClassName`: a fixture with `CalcTest` and `OtherTest` in one package: for
    every step of every oracle of `CalcTest`, none of the four forms is in `nextPossibleProjectTokens`; `OtherTest`
    is, at the steps that offer class names; after the name of the package (`assertEquals(1, com.acme.Calc.one())`
    style target) the candidates hold `OtherTest` and no form of `CalcTest`.
  - `theTestMethodsOfTheOwnClassAreNeverOfferedNorDescribed`: a fixture whose test declares
    `CalcTest other = new CalcTest();` and asserts `assertEquals(1, other.helper());`, plus a second test with two
    assertions: for every step of every oracle, no candidate and no record of the contextual information is a
    method named `…_split_<n>` or a test method of a form of the class, and no `body` in the contextual
    information contains the text of the target of the datapoint or of another datapoint of the class.
    (If the census excludes this oracle because `CalcTest` is named in the prefix only, it is still generated: the
    exclusion looks at the target.)
  - `noTextOfADatapointNamesThePrefixClass`: a fixture whose helper method uses `CalcTest.LIMIT`: the serialized
    datapoint contains `CalcTestSTARSplitTest.LIMIT` in the body of the helper in the contextual information, and
    the string `STARSplitTestPrefix` only in `prefixFilePath`.
  - `ClassCandidatesOrderTokensTest` (Step 55) stays green; a test of it that expected the original test class
    among the candidates is corrected and listed in the report.
  - `test_candidates_check.py`: the tool accepts, as allowed differences between an old and a new tokens folder,
    (a) the original name of the datapoint's own test class missing from the new candidate lists, and (b) the name
    of the prefix class in the old strings where the new ones have the name of the split class; it counts both; any
    other difference is still reported and fails; a new list that still holds a form of its own test class fails.
- [ ] **Step 2:** run them: they fail. Record in the report, for the fixture of the second test, what the stage did
  before (whether the test methods were offered or described).
- [ ] **Step 3:** implement. Say in the report where each rule is enforced and why no other path can offer or
  describe the class.
- [ ] **Step 4:** the focused tests, the whole suite, the Python tests one file at a time.
- [ ] **Step 5:** `docs/fixes/step-56-own-test-class.md` and the row of `docs/resume.md`; commit
  `[SYMBOLIC MODULE] Step 56: a split test is never offered its own test class, nor shown its test methods; the context names the class as the split does`.

### Task 16: The generated classes are named `_NormalizedTest`, `_SplitTest`, `_SplitTestPrefix`

Built AFTER steps 1–7 of Task 17 (the checks of Tasks 13–15 compare with outputs that carry the old names); its own
check is step 8 of Task 17.

**Files:**
- Modify: `src/main/java/star/tracto/data/enums/NamingConvention.java`,
  `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java` (`GENERATED_CLASS_SUFFIXES`, comments),
  `TargetScope.java`, `TestUtils.java` (comments), `src/main/java/star/tracto/preprocessing/OraclesDataset.java`
  (the list of the names already present) and the class that builds the statistics of the stage
- Modify: every test under `src/test` that writes a generated name (17 files), by the same replacement
- Modify: the tools that write a generated name: `tools/gen/selection_check.py`, `candidates_check.py`,
  `CandidateLists.java`, `walk_git.py` and their tests; `tools/ab/corpus.py`, `dev_tokens.py`, `missing_tokens.py`,
  `probe_s47.py`; `tools/deps/test_resolve_maven.py`; `tools/ab/corpus/corpus.json` and
  `tools/ab/corpus/expected.json` (keys and values, by the same replacement)
- Modify: the author's scripts outside the module: `rqs/utils/extract_test_classes_fqn.py`,
  `rqs/RQ1_RQ2_llm_effectiveness_claude_sonnet.py`, `rqs/bash/rq2_correctness_all.sh`,
  `rqs/bash/rq2_correctness_successful.sh`, `scripts/neural-module/finetune_json.py` (the literal names only)
- Modify: `docs/oracles-dataset-config.md` (the names; the new statistic). The other documents are history and
  keep the old names, except a line at the top of `docs/resume.md` that says when and why the names changed.
- Test: `src/test/java/star/tracto/data/enums/NamingConventionTest.java` (new),
  `src/test/java/star/tracto/preprocessing/OraclesDatasetSelectionTest.java` or the test class of the oracles
  stage that already checks the statistics

**Why:** spec item 16.

**Interfaces:**
- `NamingConvention`: `NORMALIZED_TEST_CLASS("_NormalizedTest")`, `NORMALIZED_TEST_FILE("_NormalizedTest.java")`,
  `TEST_SPLIT_CLASS("_SplitTest")`, `TEST_SPLIT_FILE("_SplitTest.java")`,
  `TEST_PREFIX_SPLIT_CLASS("_SplitTestPrefix")`, `TEST_PREFIX_SPLIT_FILE("_SplitTestPrefix.java")`.
- `TokensUtils.GENERATED_CLASS_SUFFIXES` is built from `NamingConvention` (prefix class first: the longest suffix
  first), no literal.
- Statistics of the oracles stage, with or without a selection: `generatedNamesAlreadyPresent`: the sorted paths,
  relative to the repository, of the `.java` files whose name ends with one of the three file conventions, listed
  before the stage writes its first file; one WARN line in the log when the list is not empty. The stage goes on.
- The replacement, wherever a generated name is written (tests, tools, expected results, scripts):
  `STARSplitTestPrefix` → `_SplitTestPrefix`, then `STARNormalizedTest` → `_NormalizedTest`, then `STARSplitTest`
  → `_SplitTest`. A tool that must tell a generated class keeps its three suffixes in one place.

- [ ] **Step 1: the failing tests.**
  - `NamingConventionTest`: `theGeneratedClassesHaveTheNamesOfTheDesign` (the six values above, written out);
    `theSplitClassEndsWithTestAndThePrefixClassDoesNot`; `noSuffixIsTheEndOfAnother` except the prefix one, which
    ends with no other and of which no other is the end (so the longest match is well defined: assert
    `OwnTestClass.original("CalcTest_SplitTestPrefix")`, `("CalcTest_SplitTest")`, `("CalcTest_NormalizedTest")`
    are all `CalcTest`); `noMainSourceWritesAGeneratedSuffix`: no file under `src/main/java` other than
    `NamingConvention.java` contains the text `_SplitTest`, `_NormalizedTest`, `STARSplitTest` or
    `STARNormalizedTest` outside a comment (read the files, cut them with `JavaLexicalText`, look at the code
    segments and the string literals).
  - Oracles stage: `aClassOfTheProjectWithAGeneratedNameIsReported`: a fixture repository that holds
    `com/acme/Odd_SplitTest.java` before the stage runs: the statistics list its path in
    `generatedNamesAlreadyPresent`; a fixture without such a file has the empty list; the files the stage itself
    generates are not in the list.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement: the enum, the list of suffixes, the statistic; then the replacement in the tests, the
  tools, `corpus.json`, `expected.json` and the scripts. No other change in those files.
- [ ] **Step 4:** the whole suite (never fewer tests than before this task, none removed) and the Python tests one
  file at a time. `grep -rn "STARSplitTest\|STARNormalizedTest" src tools ../../rqs ../neural-module` finds nothing
  outside comments that tell the history.
- [ ] **Step 5:** commit
  `[SYMBOLIC MODULE] The generated classes are named _NormalizedTest, _SplitTest, _SplitTestPrefix; a project that already has such a name is reported`.

### Task 17: The checks on the corpus again, and their record

Run by the controller, as Tasks 8 and 12. Steps 1–7 on `tmp/gen/ab/sel3.jar` (after Tasks 13–15, the old names),
constant identity hash, labels `sel3-*`. Then Task 16, then step 8 on `tmp/gen/ab/sel4.jar`, labels `sel4-*`.

**2026-12-15:** the first pass on `sel3.jar` found a defect of Step 56 and three limits of the check tool (Tasks 18
and 19, below). Steps 1–7 are run again on `tmp/gen/ab/sel3b.jar` (after Tasks 18 and 19), labels `sel3b-*`; the
outputs of the first pass (`sel3-*`) are kept. The order is now 13, 14, 15, 17 (first pass), 18, 19, 17 (again), 16,
17 step 8.

**2026-12-15, later:** the second pass on `sel3b.jar` passed (ledger). The review of the whole follow-up rounds
(`final-review-2.md` in the ledger folder; range 67d2d84c..146bb6f4) then found one leak and one missed requirement
(spec items 17 and 18), fixed with five smaller items in ONE fix wave (`final-fix-list-2.md`, spec items 19 and 20)
before Task 16. After the wave and its scoped re-review: `tmp/gen/ab/sel3c.jar`, steps 2–6 once more against
`sel3b` (labels `sel3c-*`; expected: only the effects of the wave, each listed), then Task 16, then step 8 with
`sel3c` in the place of `sel3`.

- [ ] **Step 1:** `mvn clean package`; the whole suite green; the sha256 of the jar in the ledger.
- [ ] **Step 2 (regression corpus of the tokens stage):** `corpus.py prepare` again (the oracles stage changed),
  then `corpus.py check` with `sel2.jar` and with `sel3.jar`: no oracle worse; `candidates_check.py` between the
  two: only the allowed differences. Then `corpus.py accept`, commit `expected.json`.
- [ ] **Step 3 (without the selection, 33 projects, against `sel2-off`):** oracles datasets: byte-identical, except
  the classes listed by a scan of the `sel2-off` split files for the name of the class in a string literal, a
  comment or a position the old renaming missed; each of those compared by hand or by rule and listed. Tokens:
  `candidates_check.py` exit 0 on every project.
- [ ] **Step 4 (with the selection, reference = `sel3-off`):** every line of `selection_check.py` as in Task 12,
  plus `excluded`. The census against `sel2-on`: the same rows; differences only in excluded rows and in the ranks
  of their groups.
- [ ] **Step 5 (projects that hold the cases):** the corpus has one such oracle (vavr). Add yegor256/takes
  (1567862, 110 oracles of this kind), kiegroup or the project 94602013 (`AppPathsTest`, names in strings),
  3263525 (`JsonMergeUtilsTest`, a resource file) and 6368482 (`EventProcessorTest`, the type argument), each
  without and with the selection: the excluded rows are the ones the first pass shows; the string literals are the
  ones of the source; no context holds a split test method (scratch scan of 14 Dec, to be kept as a check).
- [ ] **Step 6:** the same again (second run, default hash); druid and firebase as in Task 12.
- [ ] **Step 7:** record the results of steps 1–6 in the ledger.
- [ ] **Step 8 (the rename, after Task 16):** `sel4.jar`; the 33 projects without and with the selection, druid,
  firebase and the projects of step 5. For every project: the census, the split and normalized files, the
  statistics and both datasets of `sel3`, with the names replaced as Task 16 says (in the file names too), equal
  the ones of `sel4`: the datasets and the census byte for byte, entry by entry in the same order; the statistics
  as parsed JSON, plus the new key `generatedNamesAlreadyPresent`, empty everywhere. Any other difference is
  reported with its cause. The regression corpus of the tokens stage: `corpus.py check` with `sel4.jar` against
  the renamed expected results: identical, or only digests of oracles whose context names the test class, each
  explained; accept and commit. A scan of the repository copies of the corpus and of the first-pass split
  folders: no file of a project has a name that ends with a new suffix.
- [ ] **Step 9:** the numbers document; commit.

### Task 18: A method the split leaves whole is a helper of its class, and the test method of its own datapoint only

Found by the first pass of Task 17 on `sel3.jar` (2026-12-15). The split leaves whole a method annotated with
`@Override` only that is not `void` or has parameters (`TestCaseSplitter.Treatment.LEFT_WHOLE`): it is a helper that
the tests of the class call (`removeCommon(List<String>)` of `FFmpegHlsOutputBuilderTest`, the `assertThat(…)` of the
vavr test classes, `setCoordinate(int, double)` of `ToleranceModifiersTest`), and, when its last statement is an
assertion (so never for a method that ends with `return`), the oracles stage also makes one datapoint from it, named
after the method, whose target is that assertion. Rule (b) of Step 56
(`TestUtils.isTestCase`) counts it as a test method of the class, so `sel3.jar` hides it from every datapoint of the
class: the oracle `assertEquals(removeCommon(command).size(), 0)` of the regression corpus loses the step
`removeCommon` (it was complete), and the description of these helpers leaves the context of the other datapoints
(vavr, geoapi, dsf). Before Step 56 the opposite defect existed: the datapoint made from such a method was shown that
method with its whole body, target included (`ToleranceModifiersTestSTARSplitTest#setCoordinate`, measured on
`sel2-off`).

**The rule.** A test method of a form of the own test class (`TestClassScope.isTestMethodOfTestClass`) is a method
declared in it for which any of these holds: (a) unchanged; (b) the oracles stage counts it as a test case
(`TestUtils.isTestCase`) **and the split does not leave it whole**
(`TestCaseSplitter.treatmentOf(method) != Treatment.LEFT_WHOLE`); (c) and (d) unchanged; **(e) it is the method the
datapoint is made from: it has the name and the parameter types of the test prefix of the datapoint.** (e) depends on
the datapoint, (a) to (d) on the class only. For a split test (e) adds nothing ((a) or (c) already hold); for the
datapoint of a method left whole it hides that method from that datapoint only.

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestClassScope.java` (`isTestMethodOfTestClass`),
  `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java` (the method of the datapoint, set where the
  datapoint starts, in the dataset and at inference; every place that applies `isTestMethodOfTestClass`), and, if the
  records of the test class kept on the nodes need it, `TestUtils.java`.
- Test: `src/test/java/star/tracto/preprocessing/OwnTestClassTokensTest.java`.
- Docs: `docs/fixes/step-56-own-test-class.md` (rule 2: (b) as above, (e) added, the two defects and how they were
  found), `docs/resume.md` if it states the rule.

**Interfaces:**
- Consumes: `TestCaseSplitter.treatmentOf(MethodDeclaration)`, `TestCaseSplitter.Treatment.LEFT_WHOLE`,
  `TestCaseSplitter.isSplitName(String)`, `TestUtils.isTestCase(MethodDeclaration)`.
- Produces: the behaviour above. Task 19 (the check tool) states the same rule on the records of the dataset: a test
  method of the own class is a record of `testClass.testCases` annotated with `@Override`, `void`, without
  parameters, and, in each datapoint, the method with the signature of its test prefix.

**A warning about the records kept on the nodes.** The stage keeps class records on the declarations
(`CONTEXT_CLASS_RECORD`, `CONTEXT_TEST_CLASS_RECORD`, `CALLED_CALLABLE_RECORD`). They are built once for a class and
read by every datapoint of it; (e) differs from one datapoint to the next. A record that holds the method of the
datapoint must not be served from a record built for another datapoint, and the other way round. Find every such
record first (`grep -n "CONTEXT_\|CALLED_CALLABLE" src/main/java -r`) and say in the report how each is handled.

- [ ] **Step 1: the failing tests**, in `OwnTestClassTokensTest`, on a fixture of their own: `BaseTest` (abstract)
  declares `protected abstract List<String> strip(List<String> values);` and
  `protected abstract void check(int index, double value);`; `CalcTest extends BaseTest` overrides both with
  `@Override` only, each with an assertion in its body (`strip`: `assertEquals("a", values.get(0));` then
  `return values.subList(1, values.size());`; `check`: `assertTrue(value > index);`), and has a test
  `@Test void stripsTheHead()` whose last statement is `assertEquals(1, strip(values).size());` after
  `List<String> values = new ArrayList<>(List.of("a", "b"));` and `check(1, 2.0);`.
  - `aMethodTheSplitLeavesWholeIsOfferedAndDescribedToTheOtherTestsOfItsClass`: in the datapoint
    `stripsTheHead_split_0`: `strip` is among the candidates of the step that comes after `assertEquals(1, `; every
    token of the target is offered at its step (use the way the other tests of the file or of the package state that
    a datapoint is complete); a method record with identifier `strip` whose body holds `values.subList` is in the
    contextual information of the datapoint; and a method record with identifier `check` is in the contextual
    information of the datapoint or of the class wherever the helpers of the class are (state where and assert it).
  - `theDatapointOfAMethodLeftWholeNeverMeetsThatMethod`: the datapoint named `strip` (target
    `assertEquals("a", values.get(0));`) exists; no method record of its contextual information has the identifier
    `strip` and a body; no body of any record of its contextual information holds the text of its target; `check`
    (the other method left whole) is described to it if a step lists the helpers of the class. The same for the
    datapoint named `check`.
  - `theDatapointOfAMethodLeftWholeNeverMeetsThatMethodAtInference`: the same through the inference entry point the
    file already uses (`…AtInference` tests), for the method `strip` as the test under generation.
  If the fixture pipeline does not build the datapoint of a method left whole, stop and report (NEEDS_CONTEXT) with
  what it builds.
- [ ] **Step 2:** run them: the first fails on `strip` not offered (the defect of `sel3.jar`); the second and third
  pass today for the wrong reason (the method is hidden from every datapoint). Record in the report which fail.
- [ ] **Step 3:** rule (b) in `TestClassScope.isTestMethodOfTestClass`. Run: the first test passes, the second and
  third now FAIL (the body of `strip` reaches its own datapoint: the defect of before Step 56). Record it: this is
  the evidence that the tests discriminate.
- [ ] **Step 4:** rule (e). All three pass.
- [ ] **Step 5:** the whole suite (`mvn test`, about 4 minutes; the harness may move the command to the background
  after 3 minutes: wait for that one run). Expected: every earlier test still passes, in particular
  `theSplitsOfAnOverriddenTestCaseAreNeverOfferedNorDescribed` and
  `theSplitsOfAnOverriddenTestCaseAreNeverOfferedNorDescribedWhenTheMethodsAreCollectedOneByOne`.
- [ ] **Step 6:** the documents; commit (each file added by name).

### Task 19: The check of the candidates knows the whole of Step 56, the renaming of Task 14, and a class that only one folder has

Found by the first pass of Task 17: `tools/gen/candidates_check.py` stops comparing a file at the first test class
that only one folder has (seven generic test classes that the old renaming could not split are new in three
projects, so most of those projects was not compared); it reports as other differences the test methods of the own
class that Step 56 removes (ffmpeg: the stub and the copy of `testSetFormat`), and the text that differs only in the
form of the name of the own class (Task 14: a string literal keeps the original name, a type argument is renamed).

**Files:**
- Modify: `tools/gen/candidates_check.py`, `tools/gen/CandidateLists.java`, `tools/gen/test_candidates_check.py`,
  `docs/fixes/step-56-own-test-class.md` (the paragraph on what `candidates_check.py` accepts).

**Interfaces:**
- Consumes: the records of a tokens dataset. `testClass.testCases` is a list of method records with `identifier`,
  `annotations` (strings such as `@Override`, `@Test`), `signature`, `parameters` (a list) and
  `returnType.isVoid`; a method record of the contextual information has the same `identifier`, `annotations` and
  `signature` but may differ in `returnType`, `body` and `invokedMethods`. The contextual information of a token step
  is a list of objects with the lists `currentClasses`, `returnClasses` (class records, with `identifier` and a list
  `methods`), `invokedMethods`, `invokedConstructors`, `fields`, `enumConstants`.
- Produces: the command line of `candidates_check.py` is unchanged (`old new [--jar] [--list-other]`).

**The rules to add** (the two allowed changes of today stay as they are):

1. **A test class that only one folder has** no longer stops the comparison of its file. It is reported
   (`only in the old folder` / `only in the new folder`, the class and the number of its datapoints, which count in
   the totals of today), the exit status is 1, and every other class of the file is compared. The classes that both
   folders have must come in the same relative order: another order is a problem of structure, as today. Still one
   stream per file and per folder, read once; what is kept in memory is bounded by the classes between a class and its
   pair (state the bound in the docstring).
2. **The test methods of the own class** (Step 56, rule 2). For a datapoint they are: the records of
   `testClass.testCases` with an annotation named `Override`, `returnType.isVoid` true and no parameter; and the
   records of `testClass.testCases` with the `signature` of the test prefix of the datapoint. A method record of the
   contextual information is one of them when its `identifier` and its `signature` are those of one of them; it is
   looked for in `invokedMethods` of every object of the contextual information of every step, and in `methods` of a
   class record of `currentClasses` and `returnClasses` whose `identifier` is a form of the own test class.
   - `CandidateLists.java` counts these records in every datapoint (`ownTestMethodRecords`) and prints the names of
     the test methods of the datapoint (`ownTestMethods`). With the new option `--drop-own-test-methods` (given for
     the old folder, with `--rename-prefix-class`) it removes them before the md5s are computed.
   - `candidates_check.py`: in the candidates, the old list also loses the names of `ownTestMethods` that the new
     list does not hold. A name of `ownTestMethods` that the new list holds is not a difference (an overload, or a
     method of that name inherited from another class) but is counted and printed: `own test method names still
     offered: <n> in <m> datapoints`. A new datapoint with `ownTestMethodRecords` > 0 is another difference (`field
     ownTestMethodRecords`), whatever the old one.
   - Stated limit, in the docstring: the match is by name and signature, so a method of another class with the same
     signature as a test method of the own class is taken for it.
3. **The form of the name of the own class** (Task 14). `CandidateLists.java` also prints, for a datapoint and for
   the line of a class, a second set of md5s (`formsMd5`, `formsFields`, `formsSteps`, `formsTestClass`,
   `formsFocalClass`) computed after every form of the own test class (a whole identifier: the name followed by a
   generated suffix) is replaced by the original name in every string, after the other replacements. When a
   datapoint or a class record is not equal under the rules above but is equal by these md5s, it is not another
   difference: it is counted and printed (`differ only in the form of the name of their own test class: <n>
   datapoints, <k> class records`), and `--list-other` lists each (`name form: <class file>#<test>` and
   `name form: <class file>`). The exit status stays 0 for them.
   - So that this second comparison cannot hide the prefix class: `CandidateLists.java` counts in every datapoint
     the strings, outside the fields `prefixFilePath`, that hold the name of the prefix class of the own test class
     (`prefixClassNamed`); in a new datapoint a count above 0 is another difference (`field prefixClassNamed`).

4. **Another order** (added on 2026-12-15, after the implementer found it on ffmpeg). The stage lists the methods
   of the test class from a hash map of their names; hiding some of them can change the size of that map and so
   the order of the others, in the candidates and in the method records. The order is not content (the candidates
   are shuffled when a prompt is built) and the module is not changed for it. Only for a datapoint from which own
   test methods were removed (its old datapoint has `ownTestMethodRecords` > 0, or a name of `ownTestMethods` left
   its candidates): when it is not equal under rules 1 to 3 it is compared once more with the candidates of each
   step sorted and with a third set of md5s (`orderMd5`, `orderFields`, `orderSteps`: as the name-form ones, and
   every array inside `contextualInfos` sorted by the canonical JSON text of its elements). Equal this way: status
   "another order", counted (`same content in another order: <n> datapoints in <k> classes`), listed by
   `--list-other`, exit 0. For any other datapoint a reordered list stays another difference.
5. **The statuses are disjoint** and the counts add up: identical, changed as allowed, name form only, another
   order, other differences; a datapoint is counted under the first that holds.

Known limits, stated in the docstring: a class record inside `fields[].clazz` is not searched, and a test method
with a test annotation is not in the set of rule 2 (it matters only for the record of a form of the own test class,
which no datapoint of the corpus holds); both come out as other differences.

- [ ] **Step 1: failing tests** in `test_candidates_check.py`, one per rule and per branch, on small datasets
  written by the tests as the file already does: a class only in the new folder between two common classes (the
  others compared, exit 1, the class named); a class only in the old folder; two common classes in another order
  (problem); the stub and the copy of an overriding test case removed from `invokedMethods` and from the candidates
  (allowed, exit 0); the same record still present in the new folder (other difference); a method left whole
  (`@Override`, a parameter) removed from the context of another datapoint (other difference: it is not a test
  method there); the method of a datapoint left whole removed from its own datapoint (allowed); a name of
  `ownTestMethods` still in the new candidates (counted, exit 0); a string that differs only in the form of the name
  (`"ATestSTARSplitTest.json"` against `"ATest.json"`, and `Consumer<ATest>` against `Consumer<ATestSTARSplitTest>`
  in a signature): name form, exit 0, listed; the same with one more difference elsewhere (other difference); a new
  string that holds `ATestSTARSplitTestPrefix` (other difference).
- [ ] **Step 2:** run them, see them fail for the right reason.
- [ ] **Step 3:** implement. `CandidateLists.java` still holds one datapoint in memory at a time (the test methods of
  the class are read from `testClass`, which comes before `datapoints` in a record; if a record has `datapoints`
  before `testClass`, exit with a message).
- [ ] **Step 4:** `python3 tools/gen/test_candidates_check.py` and `python3 tools/gen/test_selection_check.py`: all
  pass. Then two real runs, output in the report: ffmpeg of the regression corpus
  (`python3 tools/gen/candidates_check.py tmp/ab/dev/corpus/check-before56/ffmpeg/out/raw-tokens-dataset-training/ffmpeg tmp/ab/dev/corpus/check-step56/ffmpeg/out/raw-tokens-dataset-training/ffmpeg --list-other`:
  expected, on these outputs of the jar BEFORE Task 18, other differences only for `removeCommon`, which that jar
  hides) and stargate
  (`tmp/gen/ab/sel2-off/94754612/output/raw-tokens-dataset-training/94754612` against the same path under
  `sel3-off`: one class only in the new folder, `ProviderContentTypeFilterTestSTARSplitTest`, every other class
  compared).
- [ ] **Step 5:** the document; commit (each file added by name).

## Third follow-up round: a risk of leak skips the oracle (2026-12-15)

The author's rule of 2026-12-15 (spec, "Amendments of 2026-12-15 (afternoon)", items 22–24): an oracle with a risk
of leak is skipped, and the reason is recorded. Task 20 is the module, Task 21 the check tool (it needs the field
and the reasons of Task 20), Task 22 runs the checks on the corpus. Jar before this round: `tmp/gen/ab/sel4.jar`
(code of 519a04d8); 741 Java tests; Python `test_selection_check.py` 66.

Values fixed by the spec for this round: the census field `inlinedFrom`; the value `<unknown>`; the reasons
`test-case-left-whole`, `names-own-test-class`, `inlined-from-helper-method`, `origin-unknown`,
`shown-by-method-of-test-class`, and their order (the first that applies is written).

### Task 20: The census records the origin of an oracle and excludes the three cases

**Files:**
- Create: `src/main/java/star/tracto/preprocessing/utils/OracleOrigins.java`,
  `src/test/java/star/tracto/preprocessing/utils/OracleOriginsTest.java`
- Modify: `TestUtils.java` (`inlineAuxiliaryMethod`, `normalizeTest`), `CensusRow.java`, `OracleCensus.java`,
  `OracleSelection.java`, `OracleRanking.java` (only if it builds rows),
  `src/main/java/star/tracto/preprocessing/OraclesDataset.java`, `docs/oracles-dataset-config.md` (the census row,
  the reasons, the statistics)
- Test: `OracleCensusTest.java`, `OracleSelectionTest.java` or where the statistics of the selection are tested,
  `OraclesDatasetSelectionTest.java`, and every test that builds a `CensusRow` or calls `OracleCensus.list` /
  `OracleSelection.of`

**Why:** spec items 22, 23, 24. Measured on the corpus before this task: 21,597 of 74,816 census rows are copies of
a statement of an auxiliary method (the helper stays described, with the oracle in its body); 27 rows are test
cases left whole; 61 of 10,210 full-run datapoints have their text in another method of the class that is shown.

**Interfaces.**
- `OracleOrigins` (final, private constructor; make public only what `OraclesDataset` needs):
  - `static final String UNKNOWN = "<unknown>"`.
  - `static void mark(Node copy, String signature)`: sets a JavaParser data key (a `DataKey<String>` private to
    the class) to `signature` on every `Statement` inside `copy` (at any depth) that has no mark yet. A statement
    already marked keeps its mark (the innermost helper).
  - `static Optional<String> of(Statement statement)`: the mark of the statement itself.
  - `record TestCase(String name, List<String> origins)`: one test case of a normalized class; `origins` has one
    element per row the census builds for it, in the order of the rows (`null` element: written in the test
    case); an empty list for a test case without row; `origins == null` when the splitter refuses the test case.
  - `static List<TestCase> ofClass(TypeDeclaration<?> normalizedClass, OraclesDatasetConfig config)`: for the test
    cases of `TestUtils.distributeMethods(normalizedClass.getMethods()).getValue0()`, in that order, with the
    functions the census uses on each (`TestCaseSplitter.treatmentOf`; `TestCaseSplitter.splitPoints` for a split
    test case; `JavaParserUtils.getLastAssertionInMethodDeclaration` on a clone for a test case left whole; no row
    for an ignored one). The origin of a row is the mark of its statement. It never changes the class (the
    splitter and the clone keep the data of the nodes: check it in a test).
- `TestUtils.inlineAuxiliaryMethod`: once the copied statements are normalized and before they are added to the
  current block, `OracleOrigins.mark(inlinedBlock, signature)` (`signature` is the one the method already has:
  `auxiliaryMethod.getSignature().asString()`, for example `check(Invocation)`).
- `TestUtils`: `normalizeTest(...)` keeps its signature and its result (22 callers). A new
  `public static NormalizedTest normalizeTestClass(<the same parameters>)` does the work and returns
  `record NormalizedTest(Path path, List<TestStats> testStats, List<OracleOrigins.TestCase> origins)`;
  `normalizeTest` calls it and returns the pair. The origins are computed on the class in memory once the
  normalized test cases are its members, BEFORE `refactorCompilationUnitModified` prints it; the normalized file is
  written exactly as before (no mark, no comment, no other byte).
- `CensusRow`: a new component `@JsonProperty("inlinedFrom") String inlinedFrom` right after `excluded` (the line
  reads `…,"excluded":"inlined-from-helper-method","inlinedFrom":"check(Invocation)","key":null,…`); `null` is
  written as `"inlinedFrom":null`.
- `OracleCensus.list` and `OracleSelection.of` take one more argument, `Map<Path, List<OracleOrigins.TestCase>>`
  (by normalized file, the first element of a pair). No overload without it is kept: a caller cannot forget the
  origins. `OraclesDataset` passes the origins of every class it normalized.
- `OracleCensus`, for the test case at ordinal `k` of a class, after its rows are built: the origins of the class
  must exist, have an element `k` with the name of the test case and a non-null `origins` of the size of the rows;
  then row `i` gets `inlinedFrom = origins.get(i)`. Otherwise every row of that test case gets
  `inlinedFrom = OracleOrigins.UNKNOWN` (the other test cases of the class are judged on their own).
- `excluded` of a row, the first that applies:
  1. `test-case-left-whole`: the row of a test case left whole (`index == CensusRow.WHOLE_TEST_CASE`);
  2. `names-own-test-class`: as today (`OwnTestClass`);
  3. `inlined-from-helper-method`: `inlinedFrom` is a signature;
  4. `origin-unknown`: `inlinedFrom` is `<unknown>`;
  5. `shown-by-method-of-test-class`: the text of the assertion is contained in the text of the body of a shown
     method of the class. Shown methods: every `MethodDeclaration` with a body that is a member of the primary
     type of the normalized file or of a type declared inside it (at any depth of member types), for which
     `TestClassScope.isTestMethodOfTestClass(method, Optional.empty())` is false. Text of a body: a clone of the
     method without any comment, `toString()`, all white space removed. Text of the assertion: the statement the
     row prints (after `AssignedAssertions.split`, before the renaming of the test class), without comments,
     `toString()`, all white space removed, and without its final `;`.
  `eligible = <today's rule> && excluded == null`. The statistics `assertionsExcluded` keep their definition and
  now count the five reasons.
- The reason strings are constants in one place (next to `OwnTestClass.REASON` or in `CensusRow`); `OwnTestClass.REASON`
  keeps its value.

- [ ] **Step 1: the failing tests** (JUnit 5, the fixtures of the existing tests: `ConfigBuilder`, `FixtureRepo`,
  the way `OracleCensusTest` writes a class and normalizes it).
  - `OracleOriginsTest`:
    - `aStatementCopiedFromAHelperCarriesItsSignature`: `private void check(int x) { assertEquals(1, x); assertTrue(x > 0); }`
      and `@Test public void t() { int a = 1; assertEquals(1, a); check(a); }`: `normalizeTestClass(...).origins()`
      is one test case `t` with `[null, "check(int)", "check(int)"]`.
    - `aHelperCalledByAHelperGivesTheInnermostOne`: `outer(int x) { inner(x); assertTrue(x > 0); }`,
      `inner(int y) { assertEquals(1, y); }`, a test that calls `outer(a)`: `["inner(int)", "outer(int)"]`.
    - `anAssertionTheNormalizationBuildsInsideAHelperIsMarked`: a helper whose body is a
      `try { call(); fail(); } catch (IllegalStateException e) { assertEquals("m", e.getMessage()); }` that the
      normalization turns into an `assertThrows` and the assertion of the catch clause (use the shape the existing
      normalization tests use for a converted try): every row of the test comes from the helper.
    - `aHelperWithAnEarlyReturnIsMarked`: a helper with `if (x < 0) { return; } assertEquals(1, x);` (inlined as a
      labeled block): the row has the signature.
    - `theOriginsFollowTheTestCasesOfTheCensus`: a class with an ignored test case, a test case left whole with a
      last assertion (`@Override public void onValue(int value) { assertEquals(3, value); }`), two test cases of
      one name (`@Test void t()` and `@ParameterizedTest void t(int a)`) and a test case without assertion: the
      list has the names in the order of `distributeMethods`, an empty list for the ignored one and for the one
      without assertion, one `null` for the one left whole, and each `t` its own list.
    - `computingTheOriginsDoesNotChangeTheClass`: the text of the class (`toString()`) is the same before and
      after `ofClass`, and the normalized file has no `inlined`, no `<` mark of any kind: its text equals the text
      of the same class normalized by `normalizeTest` (one writes, the other is compared).
    - `aMarkSurvivesACopyOfTheMethod`: a marked statement, `method.clone()`, the same statement of the clone has
      the mark (the splitter works on clones).
  - `OracleCensusTest` (update the two tests that today expect these rows to be eligible, add the others):
    - `aTestCaseLeftWholeIsExcluded` (from `aTestCaseLeftWholeHasOneRowForItsLastAssertion`): the row is there,
      `excluded` is `test-case-left-whole`, not eligible, `inlinedFrom` null.
    - `aRowCopiedFromAHelperHasItsOriginAndIsExcluded` (from `theAssertionsOfAnInlinedHelperAreRowsOfTheTest`):
      the rows are all there; those of the helper have `inlinedFrom` `check(int)`, `excluded`
      `inlined-from-helper-method`, not eligible; a row written in the test has `inlinedFrom` null, `excluded`
      null, eligible.
    - `theFirstReasonThatAppliesIsWritten`: a test case left whole whose assertion names its test class:
      `test-case-left-whole`; a row copied from a helper that names its test class: `names-own-test-class`, with
      `inlinedFrom` filled.
    - `originsThatDoNotAgreeExcludeTheRowsOfTheTestCase`, four cases on a class with two test cases: no entry for
      the class in the map; the entry of the first test case has another name; another number of origins; a null
      list. In each, the rows of the test case concerned have `inlinedFrom` `<unknown>` and `excluded`
      `origin-unknown`; with a wrong entry for the first test case only, the rows of the second are judged
      normally.
    - `aRowWhoseTextIsInAShownMethodIsExcluded`: a class with `void testOld() { int[] r = make(); assertEquals(4, r.length); }`
      (no annotation: its `@Test` is commented out) and `@Test public void testNew() { int[] r = make(); assertEquals(4, r.length); assertEquals(5, r.length + 1); }`:
      row 0 of `testNew` is `shown-by-method-of-test-class`, row 1 is eligible.
    - `theShownTextIsComparedWithoutQualifierCommentsAndSpaces`: the shown method writes
      `Assert.assertEquals( 4, /* n */ r.length );` and the test `assertEquals(4, r.length);`: excluded.
    - `aTextInATestMethodOrInACommentDoesNotExclude`: the same assertion only in another method annotated with
      `@Test`, and only inside a comment of a helper: both rows eligible.
    - `aTextInAHookLeftWholeExcludes`: `@Override public void onValue(int value) { assertEquals(3, value); }` and a
      test with `int value = 3; assertEquals(3, value);`: the row of the test is `shown-by-method-of-test-class`
      (and the row of the hook `test-case-left-whole`).
    - `theFileHasTheOriginOfEveryRow` (in `theFileHasOneLinePerRowAndReadsBack` or next to it): the line of a row
      has `"excluded":…,"inlinedFrom":…,"key":…` in this order, `"inlinedFrom":null` for none.
  - The statistics of the selection: `assertionsExcluded` has the number of each reason (a fixture with a row of
    three of the reasons); with a "new tests" file only the excluded rows of the new tests are counted (as today).
  - `OraclesDatasetSelectionTest`: on a fixture with a helper called by a selected test, with the selection: no
    datapoint is written for a row copied from the helper, another row of the test is selected and written, the
    census file has `inlinedFrom` on every line; without the selection the datasets of the fixture are the same as
    before this task (the existing tests of the full run must pass unchanged: do not edit their expected values).
- [ ] **Step 2: run them, they fail** (compilation errors count for the new API; say which fail for which reason).
- [ ] **Step 3: implement** (the interfaces above).
- [ ] **Step 4: the whole suite**: `mvn -q test`: never fewer than 741 tests, 0 failures. Any EXISTING test whose
  expected value you had to change, other than the two named above and the rows they describe: list it in the
  report with the reason (a row that is now excluded is a reason; a changed normalized file or dataset is not: stop
  and report).
- [ ] **Step 5: commit** (`[SYMBOLIC MODULE] The census records the helper method an oracle is copied from, and
  excludes the oracles with a risk of leak (a test case left whole, a copy of a helper, a text shown by a method of
  the class)`).

**Review focus of this task.** (1) Every path between the copy and the print keeps the mark: a helper called
inside a try that is flattened, inside the lambda block of an assertion whose statements are moved out, a helper
with early returns, a helper called by a helper, a recursive call. A statement that the normalization builds anew
after `mark` would lose it: there must be none, or it must be marked. (2) No byte of a normalized file, of a split
file or of a dataset of a full run changes. (3) The census and the origins agree by construction on the order of
the test cases; two test cases of one name. (4) A caller cannot get a census without origins by accident.

**The round changed on the same evening.** Task 20 was built as written above (commits 738d12bd, 0837fe44, with
two rulings of its review: the statements of an argument are not copies; nothing runs without a selection). Its
numbers on the corpus (22,811 of 74,816 oracles are copies of helper statements) made the author choose, on
2026-12-15, to KEEP these oracles and HIDE the bodies that show them (spec item 25). Tasks 21 to 24 below replace
the first Tasks 21 and 22 of this round.

Values fixed by the spec for Tasks 21–24: a hidden body is written `"body": null` and its Javadoc `"javadoc": ""`
(as the records of library methods already are); the reasons of the census are `test-case-left-whole` and
`names-own-test-class` only; `inlinedFrom` and its value `<unknown>` stay; the new statistics
`assertionsFromHelperMethods` and `assertionsOfUnknownOrigin`.

### Task 21: The oracles stage keeps the oracles copied from helpers and hides the bodies that show them

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestClassScope.java` (the two predicates),
  `TestUtils.java` (`processTestClass`, `processInvokedMethods` and the record of a callable), `OracleCensus.java`,
  `CensusRow.java`, `OracleSelection.java` (statistics), `docs/oracles-dataset-config.md`
- Test: `TestClassScopeTest.java`, `OracleCensusTest.java`, `OracleSelectionTest.java`,
  `OraclesDatasetSelectionTest.java`, and a test class for the records of the oracles stage (the existing one that
  checks the class record of a datapoint, or a new `OwnTestClassRecordsTest.java` in
  `src/test/java/star/tracto/preprocessing/utils`)

**Why:** spec item 25. Today the class record of every datapoint lists all the split test cases of the class with
their bodies, target included; the helpers and set-up methods with their bodies; and the `invokedMethods` of a test
prefix hold the full record of every method of the class the prefix calls, another test included.

**Interfaces.**
- `TestClassScope` (package-private statics):
  - `static boolean holdsAssertion(CallableDeclaration<?> callable)`: a `MethodCallExpr` whose name is a JUnit
    assertion name (`JUnitAssertionType.isJUnitAssertion`) or an `AssertStmt`, anywhere inside the declaration
    (lambdas and anonymous classes included).
  - `static boolean bodyIsHidden(CallableDeclaration<?> callableOfTheTestClass)`: for a method,
    `isTestMethodOfTestClass(method, Optional.empty()) || holdsAssertion(method)`; for a constructor,
    `holdsAssertion`. The caller decides that the callable is declared in the test class (or in a type nested in
    it); the predicate does not look at the class.
- A record without body: the record the builders make today, with `body == null` and `javadoc == ""`; every other
  component as today (identifier, annotations, modifiers, signature, thrown exceptions, parameters, return type,
  `invokedMethods`). One helper makes it from a record (or one flag of the builder path), used by every place below
  and by Task 22.
- The class record of a datapoint (`TestUtils.processTestClass`, built from the `_SplitTest` file): every record of
  `testCases` is written without body; a record of `setupTearDownMethods` or `auxiliaryMethods` is written without
  body when `bodyIsHidden` (when it holds an assertion, or is a test method by item 15: the stub the split leaves
  for an overriding test case is one, rule (d), and loses its body too. Corrected on 2026-12-15 by a ruling during
  the task: this line first said the stub keeps its body).
- The `invokedMethods` of the test prefix (`TestUtils.processInvokedMethods`): when the invoked method or
  constructor is declared in a form of the test class being processed (original, normalized, split, prefix: its
  outermost type is in the package of the test class and has a name of `OwnTestClass.forms`) or in a type nested
  in one, and `bodyIsHidden`, its record is written without body. The bodies are hidden after the existing removal
  of duplicates: the number and the order of the records are as today. One function of `TestClassScope` answers
  "declared in the test class", for Task 22 too.
- The census (`OracleCensus`): the reasons `inlined-from-helper-method`, `origin-unknown` and
  `shown-by-method-of-test-class` no longer exist: their constants, the rule of the shown methods and its code are
  removed. `excluded` is `test-case-left-whole` for the row of a test case left whole, else `names-own-test-class`
  when the rule of `OwnTestClass` says so, else `null`. `inlinedFrom` is computed exactly as now (also `<unknown>`).
- Statistics of the selection: `assertionsFromHelperMethods` (rows whose `inlinedFrom` is a signature) and
  `assertionsOfUnknownOrigin` (rows whose `inlinedFrom` is `<unknown>`), both counted like `assertionsExcluded`
  (the rows that today's rule of eligibility concerns: all without a "new tests" file, the rows of the new tests
  with one), always present.
- This task changes the datasets of every run, with or without a selection: it is a rule of the datapoints.

- [ ] **Step 1: the failing tests.**
  - `TestClassScopeTest`: `holdsAssertion` is true for a method with `assertEquals(1, x);`, with
    `Assert.assertTrue(ok);`, with `fail("no");`, with `assert x > 0;`, with an assertion inside a lambda
    (`items.forEach(i -> assertNotNull(i));`), inside an anonymous class and inside a nested block; false for a
    method that only calls another helper (`check(x);`), for one whose only "assert" is in a comment or a string,
    and for an empty body. `bodyIsHidden`: true for a test method without assertion (`@Test void t() { run(); }`),
    for a helper with an assertion, for a constructor with an assertion, for the stub of the split inside a
    split class (`@Override` + `System.out.println("Method Overriding!");`); false for a helper without, and for
    a method with the text of the stub declared outside a split or prefix class.
  - The records of the oracles stage, on a fixture class with: two tests (the second calls the first and a
    helper), a helper with an assertion, a helper without, a set-up method without assertion, a set-up method with
    one, a test whose `@Test` is commented out (it holds an assertion), a nested class with a method that holds an
    assertion and is called by a test: in the class record every `testCases` record has `body == null` and
    `javadoc == ""` and keeps its identifier and signature; the helper with an assertion, the set-up method with
    one and the commented-out test have no body; the helper and the set-up method without assertion have their
    body, as before; in the `invokedMethods` of the prefix of the second test, the first test and the helper with
    an assertion have no body, the helper without has its body, the method of the nested class has none.
    One more assertion: no string of the class record and of the `invokedMethods` of any datapoint of the fixture
    contains the text of the target of that datapoint.
  - `OracleCensusTest`: a row copied from a helper is eligible, `excluded` null, `inlinedFrom` the signature; a row
    whose text is also in a method of the class without test annotation is eligible; a row of unknown origin is
    eligible with `inlinedFrom` `<unknown>`; a test case left whole is excluded as before; the tests of the removed
    reasons are removed or turned into these.
  - Statistics: the two new counts on a fixture with a helper (and with a "new tests" file: only the rows of the
    new tests are counted).
  - `OraclesDatasetSelectionTest`: the fixture with a helper called by a selected test: the row copied from the
    helper CAN be selected and its datapoint is written; in that datapoint the helper has no body in the class
    record.
- [ ] **Step 2: run them, they fail. Step 3: implement. Step 4: the whole suite** (`mvn -q test`: never fewer than
  768 tests minus the tests of the removed reasons that you list in the report; 0 failures). The existing tests
  that compare a class record or `invokedMethods` with expected bodies of test cases or of helpers that hold an
  assertion change their expected value: list each in the report (file, test, what changed). A change of any other
  kind in an existing expected value: stop and report.
- [ ] **Step 5: commit** (`[SYMBOLIC MODULE] The oracles copied from helper methods are kept; the oracles stage
  writes no body of a test method or of a method of the test class that holds an assertion`).

**Review focus.** (1) Nothing but `body` and `javadoc` changes in a record, and only for the callables of the
rule. (2) Every path of the oracles stage that writes a record of a method of the test class is covered (the three
lists, the prefix's invoked methods; say if you find another). (3) The census: `inlinedFrom` untouched, the three
reasons gone without leftovers (docs, constants, tests).

### Task 22: The tokens stage hides the same bodies, and a type nested in the test class is the test class

**Files:**
- Modify: `TokensUtils.java` (the own test class: nested types), `TestUtils.java` (`contextualInfoClass`,
  `processTestClassForContextualInfo`, `processCallable(MethodUsage)`,
  `processCallable(ResolvedConstructorDeclaration)`, the records kept on declarations), `TestClassScope.java`
- Test: `OwnTestClassTokensTest.java` (or the test class that checks Step 56 on token steps),
  `LeakFiltersFailClosedTest.java`, `TestClassScopeTest.java`

**Why:** spec item 25, the context of the token steps (dataset and inference use the same functions). Today the
helpers, set-up methods and hooks of the own test class are written with their bodies in `invokedMethods` and in
the record of the class; constructors are not filtered; a type nested in the test class is not recognised as part
of it (its test methods are offered and described).

**Interfaces.**
- From Task 21 (package-private, reuse them): `TestUtils.withoutBody(Callable)` (the record without body),
  `TestClassScope.holdsAssertion(CallableDeclaration<?>)`, `TestClassScope.bodyIsHidden(CallableDeclaration<?>)`,
  `TestClassScope.isOfTestClass(Node declaration, String testClassName, String testPackage)`.
- "Declared in the own test class": in a form of the test class of the datapoint (`OwnTestClass.forms`) or in a
  type declared inside one, at any depth. One function decides it for a parsed declaration (by its enclosing
  types) and one for a resolved declaration (by its qualified name: equal to an own qualified name, or starting
  with one followed by `.`); every existing check of the own test class in the tokens stage
  (`isTestMethodOfOwnTestClass`, `isDeclaredInOwnTestClass`, `contextClassRecord`, the fallbacks) uses them.
- Item 15 for a nested type: a method with a test annotation (`TestClassScope.isTestMethod`) of a type nested in
  the own test class is left out of the candidates and of the context, as a test method of the class is. Its other
  methods stay candidates and stay described (without body when they hold an assertion). Corrected on 2026-12-15 by
  a ruling during the task: this line first said `isTestMethodOfTestClass`, whose rule (b) would also drop a nested
  `Runnable`'s asserting `run()`. A record that has no body text is left as it is (second ruling of the task).
- Item 25: wherever the tokens stage writes the record of a method or constructor declared in the own test class
  (the methods and constructors of its class record in `returnClasses` / `fields[].clazz` / `currentClasses`,
  `invokedMethods`, `invokedConstructors`), the record is without body (Task 21's helper) when
  `TestClassScope.bodyIsHidden`. Without a parsed declaration (the branches that only have a resolved declaration
  or a `MethodUsage`): a callable declared in the own test class is written without body (fail closed).
- The records kept on declarations (`CALLED_CALLABLE_RECORD`, `CONTEXT_CLASS_RECORD`, `CONTEXT_TEST_CLASS_RECORD`):
  the same declaration is "own" for the datapoints of its test class and "another class" for the others (a test
  class described to the split tests of another test class keeps its bodies, as today). A kept record never carries
  the decision from one to the other.
- Nothing else changes: the candidates of a step are the same but for the test methods of nested types; the order
  of every list is the same; a class that is not the own test class is written as today.

- [ ] **Step 1: the failing tests** (token steps generated on fixtures, the way the Step 56 tests do):
  - a helper of the test class that holds an assertion, called in the prefix: its record in `invokedMethods` of the
    steps has `body == null`, `javadoc == ""`, its signature; it is still among the candidates where it was; a
    helper without assertion keeps its body;
  - the record of the own test class in the context (a field of the type of the test class, or the way the
    existing tests obtain `returnClasses` of the own class): the method with an assertion is there without body;
  - a constructor of the test class that holds an assertion: without body in `invokedConstructors` and in the class
    record;
  - a nested class of the test class with `@Test void inner() { assertEquals(1, 1); }` and a helper `int value()`:
    `inner` is not among the candidates after an instance of the nested class and has no record; `value` is
    offered and described;
  - two test classes in one run, `ATest` and `BTest`, where a test of `BTest` calls `ATest.check(x)` (a static
    helper of `ATest` that holds an assertion) and a test of `ATest` calls it too: in the datapoints of `ATest` the
    record has no body, in those of `BTest` it has its body, whatever the order in which the two classes are
    processed (run both orders);
  - no string of the token steps of any datapoint of these fixtures contains the text of its own target;
  - `LeakFiltersFailClosedTest`: with the parsed declaration made unavailable (the way the existing tests of the
    class do it), a method of the own test class is written without body, a method of another class as today.
- [ ] **Step 2: run, they fail. Step 3: implement. Step 4: the whole suite**, never fewer tests than after
  Task 21, 0 failures; existing expected values that change: only bodies and Javadoc of the rule, and candidates or
  records of test methods of nested types; list each.
- [ ] **Step 5: commit** (`[SYMBOLIC MODULE] The tokens stage writes no body of a method of the own test class
  that holds an assertion; a type nested in the test class is the test class`).

**Review focus.** (1) The kept records and two test classes that describe each other. (2) Every path that writes
a callable record in a token step (list them in the report with the place of the decision). (3) The tokens stage
is the slow one: the decision is computed once per declaration, not per step. (4) The inference path goes through
the same functions.

### Task 23: The tools know the new records

**Files:**
- Modify: `tools/gen/selection_check.py`, `tools/gen/test_selection_check.py`; `tools/gen/CandidateLists.java`,
  `tools/gen/candidates_check.py`, `tools/gen/test_candidates_check.py` only if a test of theirs fails or a rule of
  theirs reads a body that is no longer written (say which)

**Interfaces.**
- `selection_check.py`, line `excluded`: every row must have the key `inlinedFrom` (a census without it is refused
  with one clear line, exit 1). The reason the tool expects from the row alone: `index == -1` →
  `test-case-left-whole`; else the target names the test class (the tool's own rule) → `names-own-test-class`;
  else `None`. Any other value fails. The line reads `… excluded: <n> rows, <k> excluded (<reason>: <count>, …),
  0 with another value, 0 excluded rows eligible, ranked or selected; <h> rows from a helper method, <u> of unknown
  origin`; `u > 0` makes the line `FAIL`.
- `CandidateLists.java` / `candidates_check.py`: they must still tell the own test methods and the stubs of a class
  from its record when the records of `testCases` have no body and the stub has none either: a stub is now a
  record of `auxiliaryMethods` with an annotation named `Override`, a `void` return type, no parameter and no body
  (before: recognised by the text of its body). A new mark per class line, `classRecordBodyWithAssertion`: the number of records of
  `testCases`, `auxiliaryMethods` and `setupTearDownMethods` of the class record that have a body AND (are in
  `testCases` OR whose body holds a call named like a JUnit assertion or an `assert` statement; a text search is
  enough: a name of `JUnitAssertionType` followed by `(`, or the word `assert` followed by a space);
  `candidates_check.py` fails on a class with a count above 0.
- [ ] **Steps: failing tests first** (one per rule above; a census of the first Task 20 with the three old reasons
  fails the line; a class record with a body in `testCases` is counted), implement, run
  `/Users/usi/repositories/tracto/.venv/bin/python -m pytest -q tools/gen` with `JAVA_HOME` set to the JDK 21 (never
  fewer than 128 + 66 + 4 in the three files of the checks), commit (`[SYMBOLIC MODULE] Tools: the check of the
  selection knows the origin of a row; the class record of a datapoint is checked for bodies that hold
  assertions`).

### Task 24: The checks on the corpus again, and their record (controller)

- [ ] **Step 1:** `mvn -q clean package`; the jar to `tmp/gen/ab/sel5.jar`; its sha256 in the ledger.
- [ ] **Step 2: the census.** The 38 projects, firebase-admin-java and druid with the selection (`sel5-on`):
  the same rows as `sel4-on`; `inlinedFrom` equal row by row to the instrumented copy (`probe-origin3`: 22,811);
  `excluded` differs from `sel4-on` only for the 27 rows left whole; key, rank and selection of every row equal to
  `sel4-on` in every project without an eligible row left whole. `selection_check.py` passes.
- [ ] **Step 3: the datasets against `sel4`** (full runs of the 38 projects, selected runs of the 40), with a
  comparison tool written for this (unversioned, as `OrderShape.java`): datapoint by datapoint, every difference
  is (a) the body or Javadoc of a method record that is a test method or holds an assertion, now `null` / `""`;
  (b) a record or a candidate of a test method of a type nested in the test class, now absent; nothing else.
  Counted by place and by kind, for the paper.
- [ ] **Step 4: scans of the new datasets.** No datapoint has the text of its target in a method of its own test
  class (`leakscan.py`); the others are of the kind "a method of another class", listed; every helper named by
  `inlinedFrom` has no body in the class records of its class.
- [ ] **Step 5:** the regression corpus: compared with the same tool, then accepted (`corpus.py accept`), the new
  expected results committed.
- [ ] **Step 6:** the numbers document: section "Leaks through the test class" written for the paper (what was
  measured, the three options and the choice, what is hidden, what is not, the limits); the ledger; commit; push.

## Fourth follow-up round: three rules the author decided (2026-12-16)

The author's answers of 2026-12-16 (spec, "Amendments of 2026-12-16", items 26-28): an oracle that does not start
with a JUnit assertion is excluded in the census; the lists of the context of a token step are in the order of
their names; a set-up or tear-down method is never a test case. Tasks 25-27 are the module, Task 28 the check
tool, Task 29 the checks on the corpus (controller). Jar before this round: `tmp/gen/ab/sel5.jar` (code of
978d7a75 = the code of HEAD, comments apart); 791 Java tests; Python `test_candidates_check.py` 153,
`test_selection_check.py` 88, `test_new_tests.py` 4. The kept clones of the test projects are in
`tmp/gen/corpus-clones` (the folder of the first run was removed on 2026-12-16).

Values fixed by the spec for this round: the reason `not-a-junit-assertion`; the order of the reasons
`test-case-left-whole`, `names-own-test-class`, `not-a-junit-assertion`; the two qualifiers removed whole,
`org.junit.Assert.` and `org.junit.jupiter.api.Assertions.`; the order of the lists: by the name a record shows,
then its signature, with `String.compareTo`; ties in the order of a walk of the maps by key (Ruling 97; the first
text said "on the key of the map").

### Task 25: The census excludes an oracle that does not start with a JUnit assertion; a JUnit assertion written with its package is kept

**Files:**
- Modify: `src/main/java/star/tracto/preprocessing/utils/TestUtils.java` (`withoutAssertionClasses`, the new
  function), `CensusRow.java` (the constant, the Javadoc of `excluded`), `OracleCensus.java` (`excluded(…)` and its
  callers), `TokensUtils.java` (the two checks "Assertion do not start with JUnit api", lines about 431 and 892),
  `docs/oracles-dataset-config.md` (the reasons)
- Test: `OracleCensusTest.java`, `OracleSelectionTest.java` (or where `assertionsExcluded` is tested),
  `TestUtilsNormalizeBehaviourTest.java` or the test class that holds the tests of `withoutAssertionClasses` /
  `targetText`

**Why:** spec item 26. On the corpus 544 of 74,816 rows do not start with a JUnit assertion name; 45 of them were
selected and gave no tokens datapoint; 7 are JUnit assertions written with their package, which the removal of
the class leaves as `org.junit.assertEquals(…)`.

**Interfaces.**
- `CensusRow`: `static final String NOT_A_JUNIT_ASSERTION = "not-a-junit-assertion";`
- `TestUtils`: `static boolean startsWithJUnitAssertion(String target)`: the first token of
  `Antlr4Utils.tokenizeSnippet(target)` is a name of `JUnitAssertionType` (`JUnitAssertionType.isJUnitAssertion`);
  false for a text without token. The two checks of `TokensUtils` call it instead of
  `JUnitAssertionType.fromString(tokens.get(0))` inside a `try`; their message and what they do after it stay.
- `OracleCensus.excluded(…)`: a third reason, after the two it has: the target of the row does not
  `startsWithJUnitAssertion`. The target judged is the text the row writes.
- `TestUtils.withoutAssertionClasses`: the first two replacements also take the package when it is there:
  `org.junit.Assert.` and `org.junit.jupiter.api.Assertions.` go away whole; their look-behind stays as it is.
  The third replacement (Hamcrest) is not touched.

- [ ] **Step 1: the failing tests.**
  - `startsWithJUnitAssertion`: true for `assertEquals(1, x);`, `fail("no");`, `assertThat(x, is(1));`; false for
    `DruidExceptionMatcher.assertThat(e, m);`, `this.assertThat(() -> x, cause);`, `assert bs.head() == E.V2;`,
    `final IllegalStateException e = assertThrows(IllegalStateException.class, () -> f());`,
    `softly.assertThat(x);`, `org.junit.assertEquals(1, x);`, the empty string.
  - `withoutAssertionClasses`: `org.junit.Assert.assertEquals(1, x);` and
    `org.junit.jupiter.api.Assertions.assertEquals(1, x);` give `assertEquals(1, x);`; `Assert.assertEquals(1, x);`
    and `Assertions.assertTrue(b);` as today; `MyAssert.check(x);`, `org.testng.Assert.assertEquals(x, 1);` and
    `org.hamcrest.MatcherAssert.assertThat(x, m);` exactly as today (write today's results as the expected values:
    run the function of HEAD on them first).
  - The census of a fixture class with five test cases: one JUnit oracle; `Helper.assertEquals(1, x);` (a project
    class; the first text said `Helper.assertOk(x);`, which is no oracle for the module: Ruling 92);
    `assert x != null;`; `org.junit.jupiter.api.Assertions.assertEquals(1, x);`; an oracle that names its own test
    class AND does not start with a JUnit assertion. Expected: rows 2 and 3 `excluded = "not-a-junit-assertion"`,
    not eligible for the selection; row 4 has the target `assertEquals(1, x);` and is not excluded; row 5 has
    `names-own-test-class` (the earlier reason wins); `assertionsExcluded` counts `not-a-junit-assertion: 2`.
  - With a selection (`OraclesDatasetSelectionTest` or the nearest): a group whose only rows are excluded by the
    new reason gives no datapoint and is not counted as a group of the selection.
- [ ] **Step 2:** run them; they fail for the right reason.
- [ ] **Step 3:** implement.
- [ ] **Step 4:** the whole suite (`mvn -q test`, JDK 21): no test fewer than 791, 0 failures. Every existing
  expected value that changes is listed in the report with the reason.
- [ ] **Step 5:** `docs/oracles-dataset-config.md`: the third reason, where the reasons are listed; commit.

### Task 26: A set-up or tear-down method is never a test case

**Files:**
- Modify: `TestUtils.java` (`isTestCase`, `distributeMethods`), `docs/oracles-dataset-config.md` or
  `docs/contextual-information.md` where the kinds of methods of a test class are described
- Test: `TestUtilsSplitTest.java` or the test class of `distributeMethods` / `isTestCase`; `TestClassScopeTest.java`

**Why:** spec item 28. druid's `RunAllFullyWidgetTest.tearDown()` is `@AfterEach @Override` with assertions and is
split as a test case.

**Interfaces.** `JUnitAnnotationType.isLifecycleAnnotation(String)`: true for `Before`, `After`, `BeforeClass`,
`AfterClass`, `BeforeEach`, `AfterEach`, `BeforeAll`, `AfterAll` only (NOT the existing `isSetUpTearDownAnnotation`,
which is true for every JUnit annotation that is not a test annotation: corrected on 2026-12-16).
`TestUtils.isTestCase(MethodDeclaration)`: false for a method without a test annotation that has a life-cycle
annotation. `distributeMethods`: such a method goes to the set-up and tear-down methods, whatever its other
annotations; the test annotation is still asked first; the existing branch with `isSetUpTearDownAnnotation` stays.
An overriding test case with another JUnit annotation (`@Override @Tag("slow") void testX()`,
`@Override @DisplayName("x") void testY()`, `@Override @Disabled void testZ()`) is classified as before this task.

- [ ] **Step 1: the failing tests.** A fixture class with: `@Test void a()`; `@AfterEach @Override public void
  tearDown() { assertTrue(closed); }`; `@BeforeEach @Override public void setUpTest() { x = 1; }`; `@Override
  public void testInherited() { assertEquals(1, x); }`; `@Override public void helper() { x = 2; }`;
  `@Test @BeforeEach void odd() { assertTrue(true); }`. Expected: test cases `a`, `testInherited`, `odd`; set-up
  and tear-down `tearDown`, `setUpTest`; auxiliary `helper`. `isTestCase` false for `tearDown` and `setUpTest`.
  In `TestClassScopeTest`: `tearDown` is no test method of its class (offered and described; its body hidden
  because it holds an assertion, item 25); the census of the class has no row for `tearDown`.
- [ ] **Step 2:** run; fail for the right reason. **Step 3:** implement. **Step 4:** the whole suite, as in Task 25.
- [ ] **Step 5:** the document; commit.

### Task 27: The lists of the context of a token step are in the order of their names

**Files:**
- Modify: `TokensUtils.java` (`generateTokenStepContextualInfo`), `docs/contextual-information.md` (the order of
  the lists)
- Test: `IdentifiersOrderTest.java` or `ContextRecordsTest.java` (the nearest to this function)

**Why:** spec item 27. The function walks `HashMap.values()` / `entrySet()` of maps keyed by a name; the order of
the records follows the hashes of the names in the table.

**Interfaces.** `generateTokenStepContextualInfo` keeps its signature. Every loop of the function over a map of the
collector (`currentClasses`, `returnClasses`, `methods`, `constructors`, `fields`, `enums`) walks the entries in
the order of their keys (`String.compareTo`); the elements of one entry in the order of its list. THEN each list is
sorted with a stable sort by what its records say (corrected on 2026-12-16: the keys are qualified names, which a
record does not hold): `invokedMethods` and `invokedConstructors` by `identifier`, then `signature`; `fields` by
`identifier`, then `fullSignature`; `returnClasses` and `currentClasses` by `identifier`, then
`packageIdentifier`; `enumConstants` by the constant; `String.compareTo`, a null value as the empty text. No other
function changes; the maps stay `HashMap` (they are read elsewhere by key).

- [ ] **Step 1: the failing test.** A collector whose maps hold keys in an order where the hash order differs from
  the name order (for example the method names `zeta`, `alpha`, `Beta`, `b1`, and two overloads under `alpha`):
  the records of `invokedMethods` come out as `Beta`, `alpha` (first overload), `alpha` (second), `b1`, `zeta`;
  the same for the fields, the constructors, the enum constants and the two class lists. If a collector cannot be
  built in a unit test, the test goes through the smallest existing fixture that reaches the function, and the
  report says so.
- [ ] **Step 2:** run; fail. **Step 3:** implement. **Step 4:** the whole suite; the expected values that change
  are listed (they must change by the order of these lists only: say how that was checked).
- [ ] **Step 5:** the document; commit. In the report: for each of the six lists, what the key of its map is and
  which field of the written record holds it (the check on the corpus sorts the old lists by that field).

### Task 28: The check tool knows the new reason and takes its reference explicitly

**Files:**
- Modify: `tools/gen/selection_check.py`, `tools/gen/test_selection_check.py`,
  `docs/oracles-dataset-config.md` or the document of the tool if it names the default reference

**Interfaces.**
- `REASONS = (LEFT_WHOLE, OWN_TEST_CLASS, NOT_JUNIT)`, `NOT_JUNIT = 'not-a-junit-assertion'`. The reason a row
  must have, from the row alone: the two of today first; else `not-a-junit-assertion` when the first token of
  `target` (a leading Java identifier, else the first character that is not white space) is not one of the names
  of `JUnitAssertionType`. The names are a tuple of the tool; a test reads
  `src/main/java/star/tracto/data/enums/JUnitAssertionType.java` and fails when the tuple and the enum differ.
- The line `excluded` reports the rows of each reason, and fails on a row with another value, on an excluded row
  that is eligible or selected, on a row whose reason is not the one computed.
- `--reference` has no default any more (the default was the folder of the first run, removed on 2026-12-16;
  `DEFAULT_REFERENCE` goes away). Without `--reference` every check that compares with a reference prints
  `SKIP (no reference)` and is not a failure; the checks that read the generation alone (the census lines, among
  them `excluded` and `origins`) run as today. firebase and druid have no full run to compare with and are
  checked this way. A `--reference` folder that does not exist is an error (exit 2, a message), not a skip.

- [ ] **Step 1:** the failing tests (a census with the three reasons; a row with the wrong reason; a selected
  excluded row; the enum test; a run without `--reference`: the lines of the reference SKIP, exit 0 when the
  others pass; a `--reference` that does not exist: exit 2). **Step 2:** run. **Step 3:** implement.
- [ ] **Step 4:** `test_selection_check.py`, `test_candidates_check.py`, `test_new_tests.py` (project Python
  `/Users/usi/repositories/tracto/.venv/bin/python`, `JAVA_HOME` = JDK 21): all pass. One real run, output in the
  report: `selection_check.py 963617 sel5-on --reference tmp/gen/ab/sel5-off/963617/output` (a census of the code
  before: the line `excluded` must FAIL on its rows that start with `assert` and name them).
- [ ] **Step 5:** commit.

### Task 29: The checks on the corpus again, and their record (controller)

- [ ] **Step 1:** jar `tmp/gen/ab/sel6.jar` of the final code; the whole suite; the Python tests.
- [ ] **Step 2 (census):** the 40 projects with the selection. Against the census of `sel5-on`: the rows that are
  gone are rows of methods with a set-up or tear-down annotation (item 28), listed; the `target` differs only for
  the rows of the qualified JUnit calls (7 expected); `excluded` = `not-a-junit-assertion` for exactly the rows
  whose first token is no JUnit assertion name and that had no reason (537 + what the seven give back, counted);
  every other difference of key, rank or selection is in a group that held such a row, or in a class where the
  ordinal of a test case moved (item 28). `selection_check.py` on every project: the 38 with
  `--reference tmp/gen/ab/sel6-off/<id>/output` (their full run of the same jar), firebase and druid without a
  reference (their reference lines SKIP), all with `--jar tmp/gen/ab/sel6.jar`.
- [ ] **Step 3 (tokens stage and the new reason):** in the tokens logs of the selected runs the message "Assertion
  do not start with JUnit api" appears for no selected row; the selected oracles without tokens datapoint are
  counted again with their cause (84 before; the 45 of this cause must be gone).
- [ ] **Step 4 (full runs, 38 projects):** every datapoint equals the datapoint of `sel5-off` but for the order
  of the lists of item 27 (each list holds the same records the same number of times), and every such list of
  the new datapoint is in the order of item 27 (a streaming driver); the classes of items 26 and 28 are listed
  and read by hand. The oracles datasets and the normalized and split files: equal but for those
  classes.
- [ ] **Step 5:** the permanent one-folder checks (`candidates_check.py` folder against itself) on every dataset,
  two at a time (`xargs -P 2`), druid alone: all at 0. The text scan of the full and the selected runs.
- [ ] **Step 6:** a selected run against the full run of the same jar: equal on the selected oracles. The
  regression corpus: statuses unchanged; the digests change (the order): accepted with the reason once Step 4 is
  clean.
- [ ] **Step 7:** `docs/issta2027-dataset-numbers.md` (the three rules, what each removed or changed, the
  numbers); the ledger; commit.

## Notes for the executor

- The identifiers of the first pass: a datapoint is `(file of the test class, test prefix identifier)`; the test
  prefix identifier is `<test>_split_<index>`; the class of a split file ends with `STARSplitTest`.
- Decisions of this plan that the spec left open: the new classes live in `star.tracto.preprocessing.utils`; the
  targets file is `class#method` per line and reaches the module as `--new-tests=<file>`; two test cases with one
  name are told apart by `testOrdinal`, which is also part of the key (a full run today gives both the same
  `_split_N` names; that is kept); the configuration with the selection is a second committed file; the runner
  (compression of the census, counts in the status, the manifest) is part 4 and is not touched here.
