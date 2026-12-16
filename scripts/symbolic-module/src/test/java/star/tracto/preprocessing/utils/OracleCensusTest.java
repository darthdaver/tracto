package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.body.MethodDeclaration;
import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.data.enums.NumAssertionsMatchStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.SelectionConfig;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the census of a project: one row per assertion of the normalized test classes, its file, the reader of the
 * "new tests" file and the {@code selection} key of the configuration.
 */
class OracleCensusTest {

    private static final String HEADER = """
            package pkg;

            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.Disabled;
            import static org.junit.jupiter.api.Assertions.*;

            """;

    /** The configuration of the normalization: the origins are computed only with a selection. */
    private static final OraclesDatasetConfig SELECTING = new ConfigBuilder()
            .selection(new SelectionConfig(20261211L, 10, "kinds-v1")).build();

    @TempDir
    Path tempDir;

    private FixtureRepo repo;
    /** The origins of the classes normalized by the test, by normalized file. */
    private final Map<Path, List<OracleOrigins.TestCase>> origins = new HashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    /** Writes the class {@code CalcTest} with the given members, normalizes it and returns (normalized, original). */
    private Pair<Path, Path> normalized(String members) throws IOException {
        Path original = repo.writeTestClass("pkg/CalcTest.java", HEADER + "public class CalcTest {\n" + members + "\n}\n");
        repo.refreshParser();
        TestUtils.NormalizedTest result = TestUtils.normalizeTestClass(SELECTING, repo.root, original, repo.output, Optional.empty());
        origins.put(result.path(), result.origins());
        return Pair.with(result.path(), original);
    }

    private OracleCensus.Census list(OraclesDatasetConfig config, Pair<Path, Path> pair, Optional<Set<String>> newTests) {
        return list(config, pair, origins, newTests);
    }

    private OracleCensus.Census list(OraclesDatasetConfig config, Pair<Path, Path> pair,
                                     Map<Path, List<OracleOrigins.TestCase>> origins, Optional<Set<String>> newTests) {
        repo.refreshParser();
        return OracleCensus.list(config, repo.root, List.of(pair), origins, newTests);
    }

    private OracleCensus.Census list(String members) throws IOException {
        return list(FixtureRepo.CONFIG, normalized(members), Optional.empty());
    }

    @Test
    void oneRowPerAssertionOfTheNormalisedTests() throws IOException {
        OracleCensus.Census census = list("""
                @Test
                public void testAdd() {
                    int[] calc = {3};
                    assertEquals(3, calc.add(1, 2));
                    assertTrue(calc.isOk());
                }

                @Test
                public void testLoop() {
                    for (int i = 0; i < 3; i++) {
                        assertEquals(i, i);
                    }
                }
                """);

        List<CensusRow> rows = census.rows();
        assertEquals(3, rows.size());
        assertEquals(List.of(), census.testCasesNotListed());
        assertEquals(List.of(), census.classesNotListed());
        assertEquals(List.of("testAdd", "testAdd", "testLoop"), rows.stream().map(CensusRow::test).toList());
        assertEquals(List.of(0, 1, 0), rows.stream().map(CensusRow::index).toList());
        CensusRow first = rows.get(0);
        assertEquals("pkg.CalcTest", first.clazz());
        assertEquals("/src/test/java/pkg/CalcTest.java", first.file());
        assertEquals("assertEquals(3, calc.add(1, 2));", first.target());
        assertEquals(AssertionKinds.group(StaticJavaParser.parseStatement("assertEquals(3, calc.add(1, 2));")), first.group());
        assertEquals(AssertionKinds.variant(StaticJavaParser.parseStatement("assertEquals(3, calc.add(1, 2));")), first.variant());
        assertTrue(first.eligible());
        assertNull(first.key());
        assertNull(first.rank());
        assertFalse(first.selected());
    }

    /**
     * Design item 25: an oracle copied from a helper method is kept (the datapoints hide the body of the helper, which
     * holds an assertion); its row has the origin. Before, it was excluded (Task 20).
     */
    @Test
    void aRowCopiedFromAHelperHasItsOriginAndIsEligible() throws IOException {
        OracleCensus.Census census = list("""
                private void check(int x) {
                    assertEquals(1, x);
                    assertTrue(x > 0);
                }

                @Test
                public void testTwice() {
                    check(1);
                    check(1);
                    assertNotNull("x");
                }
                """);

        // The rows are all there
        List<CensusRow> rows = census.rows();
        assertEquals(5, rows.size());
        assertTrue(rows.stream().allMatch(r -> r.test().equals("testTwice")));
        assertEquals(List.of(0, 1, 2, 3, 4), rows.stream().map(CensusRow::index).toList());
        // Those of the helper have its signature and are eligible
        for (CensusRow row : rows.subList(0, 4)) {
            assertEquals("check(int)", row.inlinedFrom(), row.toString());
            assertNull(row.excluded(), row.toString());
            assertTrue(row.eligible(), row.toString());
        }
        // The row written in the test case has no origin
        CensusRow written = rows.get(4);
        assertEquals("assertNotNull(\"x\");", written.target());
        assertNull(written.inlinedFrom());
        assertNull(written.excluded());
        assertTrue(written.eligible());
        assertEquals(Map.of(), census.assertionsExcluded());
        assertEquals(4, census.assertionsFromHelperMethods());
        assertEquals(0, census.assertionsOfUnknownOrigin());
    }

    @Test
    void theFirstReasonThatAppliesIsWritten() throws IOException {
        List<CensusRow> rows = list("""
                static int three() {
                    return 3;
                }

                private void check() {
                    assertEquals(3, CalcTest.three());
                }

                @Override
                public void onValue(int value) {
                    assertEquals(3, CalcTest.three());
                }

                @Test
                public void t() {
                    check();
                }
                """).rows();

        assertEquals(2, rows.size(), rows.toString());
        CensusRow whole = rows.get(0);
        assertEquals("onValue", whole.test());
        assertEquals(CensusRow.TEST_CASE_LEFT_WHOLE, whole.excluded());
        assertNull(whole.inlinedFrom());
        CensusRow copied = rows.get(1);
        assertEquals("t", copied.test());
        assertEquals(CensusRow.NAMES_OWN_TEST_CLASS, copied.excluded());
        assertEquals("check()", copied.inlinedFrom());
        assertFalse(whole.eligible());
        assertFalse(copied.eligible());
    }

    /**
     * The rows of a test case on which the origins and the census do not agree have an unknown origin; since design item
     * 25 they are not excluded for it (before, they were: Task 20).
     */
    @Test
    void originsThatDoNotAgreeGiveTheRowsOfTheTestCaseAnUnknownOrigin() throws IOException {
        Pair<Path, Path> pair = normalized("""
                @Test
                public void first() {
                    assertEquals(1, 1);
                    assertTrue(true);
                }

                @Test
                public void second() {
                    assertEquals(2, 2);
                }
                """);
        Path file = pair.getValue0();
        assertEquals(List.of(new OracleOrigins.TestCase("first", Arrays.asList(null, null)),
                new OracleOrigins.TestCase("second", Arrays.asList((String) null))), origins.get(file));
        OracleOrigins.TestCase second = origins.get(file).get(1);

        // No entry for the class: every row
        assertJudged(list(FixtureRepo.CONFIG, pair, Map.of(), Optional.empty()).rows(), true, true);
        // No element for the second test case
        assertJudged(list(FixtureRepo.CONFIG, pair, Map.of(file, List.of(origins.get(file).get(0))), Optional.empty()).rows(),
                false, true);
        // The entry of the first test case has another name, another number of origins, a null list
        for (OracleOrigins.TestCase wrong : List.of(new OracleOrigins.TestCase("other", Arrays.asList(null, null)),
                new OracleOrigins.TestCase("first", Arrays.asList((String) null)),
                new OracleOrigins.TestCase("first", Arrays.asList(null, null, null)),
                new OracleOrigins.TestCase("first", null))) {
            assertJudged(list(FixtureRepo.CONFIG, pair, Map.of(file, List.of(wrong, second)), Optional.empty()).rows(),
                    true, false);
        }
        // The real origins: every row is judged normally
        assertJudged(list(FixtureRepo.CONFIG, pair, Optional.empty()).rows(), false, false);
    }

    /** Asserts the three rows of first (two) and second (one): unknown origin or none, every row eligible. */
    private static void assertJudged(List<CensusRow> rows, boolean firstUnknown, boolean secondUnknown) {
        assertEquals(List.of("first", "first", "second"), rows.stream().map(CensusRow::test).toList());
        List<Boolean> unknown = List.of(firstUnknown, firstUnknown, secondUnknown);
        for (int i = 0; i < rows.size(); i++) {
            CensusRow row = rows.get(i);
            if (unknown.get(i)) {
                assertEquals(OracleOrigins.UNKNOWN, row.inlinedFrom(), row.toString());
                assertEquals("<unknown>", row.inlinedFrom());
            } else {
                assertNull(row.inlinedFrom(), row.toString());
            }
            assertNull(row.excluded(), row.toString());
            assertTrue(row.eligible(), row.toString());
        }
    }

    /**
     * Design item 25: a row whose text is also in a method of the class that is not a test method (a test whose test
     * annotation is commented out, a helper, a hook left whole) is eligible: the datapoints hide the bodies of those
     * methods, which hold an assertion. Before, it was excluded (Task 20).
     */
    @Test
    void aRowWhoseTextIsInAMethodOfTheClassWithoutTestAnnotationIsEligible() throws IOException {
        List<CensusRow> rows = list("""
                static int[] make() {
                    return new int[4];
                }

                // @Test
                public void testOld() {
                    int[] r = make();
                    assertEquals(4, r.length);
                }

                private void old(int[] r) {
                    Assert.assertEquals( 4, /* n */ r.length );
                }

                @Override
                public void onValue(int value) {
                    assertEquals(3, value);
                }

                @Test
                public void testNew() {
                    int[] r = make();
                    assertEquals(4, r.length);
                    int value = 3;
                    assertEquals(3, value);
                }
                """).rows();

        assertEquals(List.of("onValue", "testNew", "testNew"), rows.stream().map(CensusRow::test).toList());
        assertEquals(List.of("assertEquals(3, value);", "assertEquals(4, r.length);", "assertEquals(3, value);"),
                rows.stream().map(CensusRow::target).toList());
        assertEquals(CensusRow.TEST_CASE_LEFT_WHOLE, rows.get(0).excluded());
        for (CensusRow row : rows.subList(1, 3)) {
            assertNull(row.excluded(), row.toString());
            assertNull(row.inlinedFrom(), row.toString());
            assertTrue(row.eligible(), row.toString());
        }
    }

    @Test
    void aTestCaseLeftWholeWithOriginsThatDoNotAgreeKeepsItsReasonAndAnUnknownOrigin() throws IOException {
        Pair<Path, Path> pair = normalized("""
                @Override
                public void onValue(int value) {
                    assertEquals(3, value);
                }
                """);
        Path file = pair.getValue0();
        assertEquals(List.of(new OracleOrigins.TestCase("onValue", Arrays.asList((String) null))), origins.get(file));

        for (OracleOrigins.TestCase wrong : List.of(new OracleOrigins.TestCase("other", Arrays.asList((String) null)),
                new OracleOrigins.TestCase("onValue", List.of()),
                new OracleOrigins.TestCase("onValue", Arrays.asList(null, null)))) {
            List<CensusRow> rows = list(FixtureRepo.CONFIG, pair, Map.of(file, List.of(wrong)), Optional.empty()).rows();

            assertEquals(1, rows.size(), wrong.toString());
            assertEquals(CensusRow.WHOLE_TEST_CASE, rows.get(0).index());
            assertEquals(CensusRow.TEST_CASE_LEFT_WHOLE, rows.get(0).excluded(), wrong.toString());
            assertEquals(OracleOrigins.UNKNOWN, rows.get(0).inlinedFrom(), wrong.toString());
            assertFalse(rows.get(0).eligible());
        }
    }

    @Test
    void anAssignedAssertionIsListedByItsAssertion() throws IOException {
        OracleCensus.Census census = list("""
                @Test
                public void testRead() {
                    java.io.IOException e = assertThrows(java.io.IOException.class, () -> read());
                }
                """);

        assertEquals(1, census.rows().size());
        CensusRow row = census.rows().get(0);
        assertTrue(row.target().startsWith("assertThrows("), row.target());
        assertEquals("assertThrows(<classLiteral>, <lambda>)", row.group());
    }

    @Test
    void anIgnoredTestCaseIsNotListed() throws IOException {
        OracleCensus.Census census = list("""
                @Test
                @Disabled
                public void off() {
                    assertEquals(1, 1);
                }

                @Test
                public void on() {
                    assertEquals(2, 2);
                }
                """);

        assertEquals(List.of("on"), census.rows().stream().map(CensusRow::test).toList());
        // The ordinal counts the ignored test case too
        assertEquals(1, census.rows().get(0).testOrdinal());
    }

    /**
     * Design item 28: a set-up or tear-down method annotated with {@code @Override} is no test case, so it has no row,
     * also when it holds an assertion ({@code tearDown}), and the test cases after it have their ordinals among the test
     * cases alone. Before, {@code tearDown} had the row of its assertion, with the ordinal 1.
     */
    @Test
    void aSetUpOrTearDownMethodWithOverrideHasNoRow() throws IOException {
        OracleCensus.Census census = list(TestUtilsSplitTest.LIFECYCLE_MEMBERS);

        assertEquals(List.of("a", "testInherited", "odd"), census.rows().stream().map(CensusRow::test).toList());
        assertEquals(List.of(0, 1, 2), census.rows().stream().map(CensusRow::testOrdinal).toList());
        assertEquals(List.of("assertEquals(1, x);", "assertEquals(1, x);", "assertTrue(true);"),
                census.rows().stream().map(CensusRow::target).toList());
        assertEquals(List.of(), census.testCasesNotListed());
        assertEquals(List.of(), census.classesNotListed());
    }

    /**
     * Design item 28 concerns the eight life-cycle annotations only: overriding test cases with another JUnit annotation
     * that is not a test annotation are listed as before: {@code testTagged} and {@code testNamed} have their rows; the
     * ignored {@code testOff} has none (as any ignored test case).
     */
    @Test
    void anOverridingTestCaseWithAnotherJUnitAnnotationIsListedAsBefore() throws IOException {
        OracleCensus.Census census = list(TestUtilsSplitTest.OVERRIDE_WITH_OTHER_JUNIT_ANNOTATIONS);

        assertEquals(List.of("testTagged", "testNamed"), census.rows().stream().map(CensusRow::test).toList());
        assertEquals(List.of(0, 1), census.rows().stream().map(CensusRow::testOrdinal).toList());
        assertEquals(List.of(), census.testCasesNotListed());
        assertEquals(List.of(), census.classesNotListed());
    }

    @Test
    void aTestCaseTheSplitterRefusesIsSkippedAndCounted() throws IOException {
        Pair<Path, Path> pair = normalized("""
                @Test
                public void refused() {
                    int x = 1;
                    assertThat(x).isEqualTo(1);
                }

                @Test
                public void fine() {
                    assertEquals(1, 1);
                }
                """);
        OraclesDatasetConfig strict = new ConfigBuilder().numAssertionsMatch(NumAssertionsMatchStrategyType.STRICT).build();

        OracleCensus.Census census = list(strict, pair, Optional.empty());

        assertEquals(List.of("/src/test/java/pkg/CalcTest.java#refused"), census.testCasesNotListed());
        assertEquals(List.of("fine"), census.rows().stream().map(CensusRow::test).toList());
    }

    @Test
    void aClassTheCensusCannotReadIsNamedAndTheOthersAreListed() throws IOException {
        Pair<Path, Path> good = normalized("""
                @Test
                public void fine() {
                    assertEquals(1, 1);
                }
                """);
        Path brokenOriginal = repo.writeTestClass("pkg/BrokenTest.java", HEADER + "public class BrokenTest {}\n");
        Path brokenNormalized = repo.writeTestClass("pkg/BrokenTest_NormalizedTest.java", "this is { not java");
        repo.refreshParser();

        OracleCensus.Census census = OracleCensus.list(FixtureRepo.CONFIG, repo.root,
                List.of(Pair.with(brokenNormalized, brokenOriginal), good), origins, Optional.empty());

        assertEquals(List.of("fine"), census.rows().stream().map(CensusRow::test).toList());
        assertEquals(List.of("/src/test/java/pkg/BrokenTest.java"), census.classesNotListed());
        assertEquals(List.of(), census.testCasesNotListed());
    }

    @Test
    void twoTestCasesWithOneNameHaveTheirOwnRows() throws IOException {
        OracleCensus.Census census = list("""
                @Test
                public void t() {
                    assertEquals(1, 1);
                }

                @Test
                public void t(int a) {
                    assertEquals(2, 2);
                }
                """);

        assertEquals(List.of(0, 1), census.rows().stream().map(CensusRow::testOrdinal).toList());
        assertEquals(List.of("t", "t"), census.rows().stream().map(CensusRow::test).toList());
    }

    @Test
    void withNewTestsOnlyTheirRowsAreEligible() throws IOException {
        Pair<Path, Path> pair = normalized("""
                @Test
                public void testAdd() {
                    assertEquals(1, 1);
                }

                @Test
                public void testSub() {
                    assertEquals(2, 2);
                }
                """);

        OracleCensus.Census census = list(FixtureRepo.CONFIG, pair,
                Optional.of(Set.of("pkg.CalcTest#testAdd", "pkg.CalcTest#gone")));

        assertEquals(List.of(true, false), census.rows().stream().map(CensusRow::eligible).toList());
        assertEquals(Set.of("pkg.CalcTest#gone"), census.newTestsNotListed());
    }

    @Test
    void theFileHasOneLinePerRowAndReadsBack() throws IOException {
        List<CensusRow> rows = List.of(
                new CensusRow("pkg.A", "/src/test/java/pkg/A.java", "t", 0, 0,
                        "assertEquals(\"a\\nb é \\\"q\\\"\", x);", "g", "v", true, null, null, null, null, false),
                new CensusRow("pkg.A", "/src/test/java/pkg/A.java", "t", 0, 1,
                        "assertEquals(\"a\nb\", x);", "g", "v", true, null, null, "abc", 1, true),
                new CensusRow("pkg.A", "/src/test/java/pkg/A.java", "t", 0, 2,
                        "assertEquals(3, A.three());", "g", "v", false, OwnTestClass.REASON, null, null, null, false),
                new CensusRow("pkg.A", "/src/test/java/pkg/A.java", "t", 0, 3,
                        "check(x);", "g", "v", true, null, "check(Invocation)", "def", 2, true));
        Path file = tempDir.resolve("census/census-x.jsonl");

        OracleCensus.write(file, rows);

        List<String> lines = Files.readAllLines(file);
        assertEquals(rows.size(), lines.size());
        ObjectMapper mapper = new ObjectMapper();
        for (int i = 0; i < rows.size(); i++) {
            assertEquals(rows.get(i), mapper.readValue(lines.get(i), CensusRow.class));
        }
        assertFalse(Files.readString(file).contains("\r"));
        assertTrue(lines.get(2).contains("\"eligible\":false,\"excluded\":\"names-own-test-class\",\"inlinedFrom\":null,"
                + "\"key\":null,\"rank\":null,\"selected\":false"), lines.get(2));
        assertTrue(lines.get(0).contains("\"excluded\":null,\"inlinedFrom\":null,\"key\":null,"), lines.get(0));
        assertTrue(lines.get(3).contains("\"eligible\":true,\"excluded\":null,\"inlinedFrom\":\"check(Invocation)\","
                + "\"key\":\"def\","), lines.get(3));
    }

    @Test
    void theFileHasTheOriginOfEveryRow() throws IOException {
        OracleCensus.Census census = list("""
                private void check(int x) {
                    assertEquals(1, x);
                }

                @Test
                public void t() {
                    check(1);
                    assertNotNull("x");
                }
                """);
        Path file = tempDir.resolve("census/census-y.jsonl");

        OracleCensus.write(file, census.rows());

        List<String> lines = Files.readAllLines(file);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).contains(",\"eligible\":true,\"excluded\":null,\"inlinedFrom\":\"check(int)\",\"key\":null,"),
                lines.get(0));
        assertTrue(lines.get(1).contains(",\"excluded\":null,\"inlinedFrom\":null,\"key\":null,"), lines.get(1));
    }

    @Test
    void aSelectedRowWithoutDatapointIsNamedByItsFileAsManyTimesAsItIsMissing() {
        // Two files hold the class pkg.A; the second file has two test cases named t
        CensusRow first0 = row("pkg.A", "/m1/pkg/A.java", "t", 0, 0, true);
        CensusRow first1 = row("pkg.A", "/m1/pkg/A.java", "t", 0, 1, false);
        CensusRow second0 = row("pkg.A", "/m2/pkg/A.java", "t", 0, 0, true);
        CensusRow second1 = row("pkg.A", "/m2/pkg/A.java", "t", 1, 0, true);
        CensusRow whole = row("pkg.A", "/m2/pkg/A.java", "w", 2, CensusRow.WHOLE_TEST_CASE, true);
        List<CensusRow> rows = List.of(second1, whole, first1, second0, first0);

        // The first file has its datapoint: the name of the class alone would hide that the second has none
        assertEquals(List.of("/m2/pkg/A.java#t_split_0", "/m2/pkg/A.java#t_split_0", "/m2/pkg/A.java#w"),
                OracleCensus.withoutDatapoint(rows, Map.of("/m1/pkg/A.java#t_split_0", 1)));
        // One of the two test cases named t has its datapoint
        assertEquals(List.of("/m2/pkg/A.java#t_split_0"), OracleCensus.withoutDatapoint(rows,
                Map.of("/m1/pkg/A.java#t_split_0", 1, "/m2/pkg/A.java#t_split_0", 1, "/m2/pkg/A.java#w", 1)));
        assertEquals(List.of(), OracleCensus.withoutDatapoint(rows,
                Map.of("/m1/pkg/A.java#t_split_0", 1, "/m2/pkg/A.java#t_split_0", 2, "/m2/pkg/A.java#w", 1)));
    }

    @Test
    void theNameOfARowIsTheNameOfItsDatapoint() {
        assertEquals("t_split_3", row("pkg.A", "/f/A.java", "t", 0, 3, true).identifier());
        assertEquals("/f/A.java#t_split_3", row("pkg.A", "/f/A.java", "t", 0, 3, true).name());
        assertEquals("w", row("pkg.A", "/f/A.java", "w", 0, CensusRow.WHOLE_TEST_CASE, true).identifier());
        assertEquals("/f/A.java#w", row("pkg.A", "/f/A.java", "w", 0, CensusRow.WHOLE_TEST_CASE, true).name());
    }

    @Test
    void targetNamesTheSplitClassWhenTheAssertionNamesItsOwnTestClass() throws IOException {
        OracleCensus.Census census = list("""
                static int three() {
                    return 3;
                }

                @Test
                public void testThree() {
                    assertEquals(3, CalcTest.three());
                    assertTrue(CalcTest.three() > 0);
                    assertNotNull(new Object());
                }

                @Override
                public void onValue(int value) {
                    assertEquals(3, CalcTest.three());
                }
                """);

        // the test cases follow the order of the class: testThree, then the one left whole (index -1)
        List<CensusRow> rows = census.rows();
        assertEquals(List.of(), census.testCasesNotListed());
        assertEquals(4, rows.size(), rows.toString());
        assertEquals("assertEquals(3, CalcTest_SplitTest.three());", rows.get(0).target());
        assertEquals("assertTrue(CalcTest_SplitTest.three() > 0);", rows.get(1).target());
        assertEquals("assertNotNull(new Object());", rows.get(2).target());
        assertEquals("onValue", rows.get(3).test());
        assertEquals(CensusRow.WHOLE_TEST_CASE, rows.get(3).index());
        assertEquals("assertEquals(3, CalcTest_SplitTest.three());", rows.get(3).target());
    }

    @Test
    void aRowThatNamesItsOwnTestClassIsExcluded() throws IOException {
        String members = """
                static int three() {
                    return 3;
                }

                @Test
                public void testThree() {
                    assertEquals(3, CalcTest.three());
                    assertTrue(CalcTest.three() > 0);
                    assertNotNull(new Object());
                }

                @Override
                public void onValue(int value) {
                    assertEquals(3, CalcTest.three());
                }
                """;
        Pair<Path, Path> pair = normalized(members);

        List<CensusRow> rows = list(FixtureRepo.CONFIG, pair, Optional.empty()).rows();

        assertEquals(4, rows.size(), rows.toString());
        // Every row that names the class (the first, the second) is excluded; the third is not; the one left whole is
        // excluded for that first (Task 20: a test case left whole is excluded before the name of the class is checked)
        assertEquals(List.of(OwnTestClass.REASON, OwnTestClass.REASON, "-", CensusRow.TEST_CASE_LEFT_WHOLE),
                rows.stream().map(r -> r.excluded() == null ? "-" : r.excluded()).toList());
        assertEquals(List.of(false, false, true, false), rows.stream().map(CensusRow::eligible).toList());

        OracleCensus.Census withNewTests = list(FixtureRepo.CONFIG, pair,
                Optional.of(Set.of("pkg.CalcTest#testThree", "pkg.CalcTest#onValue")));
        assertEquals(List.of(false, false, true, false), withNewTests.rows().stream().map(CensusRow::eligible).toList());
        assertEquals(Map.of(OwnTestClass.REASON, 2, CensusRow.TEST_CASE_LEFT_WHOLE, 1), withNewTests.assertionsExcluded());
        assertEquals(Map.of(OwnTestClass.REASON, 2, CensusRow.TEST_CASE_LEFT_WHOLE, 1), list(members).assertionsExcluded());
        assertEquals(Map.of(), list(FixtureRepo.CONFIG, pair, Optional.of(Set.of("pkg.CalcTest#other"))).assertionsExcluded());
    }

    /**
     * Design item 26: a row whose target does not start with the name of a JUnit assertion is excluded (the tokens stage
     * builds no datapoint for it), after the two other reasons; a JUnit assertion written with its package is a JUnit
     * assertion. The call of a project class has the name of a JUnit assertion (as {@code TestEvent.assertEquals(…)} in
     * the corpus): a call of another name is no assertion for the module and has no row.
     */
    @Test
    void aRowWhoseTargetDoesNotStartWithAJUnitAssertionIsExcluded() throws IOException {
        repo.writeSourceClass("pkg/Helper.java", """
                package pkg;

                public class Helper {
                    public static void assertEquals(int expected, Integer actual) {
                    }
                }
                """);
        OracleCensus.Census census = list("""
                static int three() {
                    return 3;
                }

                @Test
                public void testJUnit() {
                    Integer x = 1;
                    assertEquals(1, x);
                }

                @Test
                public void testHelper() {
                    Integer x = 1;
                    Helper.assertEquals(1, x);
                }

                @Test
                public void testJavaAssert() {
                    Integer x = 1;
                    assert x != null;
                }

                @Test
                public void testQualified() {
                    Integer x = 1;
                    org.junit.jupiter.api.Assertions.assertEquals(1, x);
                }

                @Test
                public void testOwnClass() {
                    Integer x = 1;
                    assert CalcTest.three() == x;
                }
                """);

        List<CensusRow> rows = census.rows();
        assertEquals(List.of(), census.testCasesNotListed());
        assertEquals(List.of("testJUnit", "testHelper", "testJavaAssert", "testQualified", "testOwnClass"),
                rows.stream().map(CensusRow::test).toList(), rows.toString());
        assertEquals(Arrays.asList(null, CensusRow.NOT_A_JUNIT_ASSERTION, CensusRow.NOT_A_JUNIT_ASSERTION, null,
                CensusRow.NAMES_OWN_TEST_CLASS), rows.stream().map(CensusRow::excluded).toList());
        assertEquals(List.of(true, false, false, true, false), rows.stream().map(CensusRow::eligible).toList());
        assertEquals("Helper.assertEquals(1, x);", rows.get(1).target());
        assertEquals("assert x != null;", rows.get(2).target());
        assertEquals("assertEquals(1, x);", rows.get(3).target());
        assertEquals(Map.of(CensusRow.NOT_A_JUNIT_ASSERTION, 2, CensusRow.NAMES_OWN_TEST_CLASS, 1), census.assertionsExcluded());
    }

    @Test
    void aNameInsideAStringDoesNotExclude() throws IOException {
        List<CensusRow> rows = list("""
                static String name() {
                    return "x";
                }

                @Test
                public void testName() {
                    assertEquals("CalcTest", name());
                }
                """).rows();

        assertEquals(1, rows.size());
        assertNull(rows.get(0).excluded());
        assertTrue(rows.get(0).eligible());
    }

    @Test
    void renamingTheTargetChangesNoOtherField() throws IOException {
        OracleCensus.Census census = list("""
                static int three() {
                    return 3;
                }

                @Test
                public void testThree() {
                    assertEquals(3, CalcTest.three());
                }
                """);

        // The row names its own test class, so it is excluded (and has no key); the renaming changed nothing else
        CensusRow row = OracleRanking.rank(census.rows(), 7L, "p", 10).get(0);
        assertEquals("assertEquals(3, CalcTest_SplitTest.three());", row.target());
        assertEquals("assertEquals(<number>, <obj>.<call>)", row.group());
        assertEquals("assertEquals(<number>, <name>.three())", row.variant());
        assertEquals("names-own-test-class", row.excluded());
        assertNull(row.key());
        assertNull(row.rank());
        assertFalse(row.selected());
        assertFalse(row.eligible());
    }

    @Test
    void theFileOfAClassIsItsPathInTheRepository() {
        Path root = tempDir.resolve("repo");
        assertEquals("/m/src/test/java/pkg/A.java", OracleCensus.fileOf(root, root.resolve("m/src/test/java/pkg/A.java")));
        assertThrows(IllegalArgumentException.class, () -> OracleCensus.fileOf(root, Path.of("relative/A.java")));
    }

    @Test
    void aTestCaseLeftWholeIsExcluded() throws IOException {
        OracleCensus.Census census = list("""
                @Override
                public void setValue(int value) {
                    // the first assertion is not a datapoint of a full run
                    assertTrue(value > 0);
                    /* only the last one */ assertEquals(1, value, "one");
                }

                @Override
                public int noAssertion(int value) {
                    return value;
                }

                @Override
                @Disabled
                public int ignored(int value) {
                    assertEquals(2, value);
                    return value;
                }

                @Test
                public void testOne() {
                    assertEquals(1, 1);
                    assertTrue(true);
                }
                """);

        assertEquals(List.of("setValue", "testOne", "testOne"), census.rows().stream().map(CensusRow::test).toList());
        CensusRow whole = census.rows().get(0);
        assertEquals(CensusRow.WHOLE_TEST_CASE, whole.index());
        assertEquals(-1, whole.index());
        assertEquals(0, whole.testOrdinal());
        assertEquals("assertEquals(1, value, \"one\");", whole.target());
        assertEquals("assertEquals(<number>, <name>, <string>)", whole.group());
        assertEquals(CensusRow.TEST_CASE_LEFT_WHOLE, whole.excluded());
        assertEquals("test-case-left-whole", whole.excluded());
        assertFalse(whole.eligible());
        assertNull(whole.inlinedFrom());
        assertEquals(List.of(0, 1), census.rows().subList(1, 3).stream().map(CensusRow::index).toList());
        assertEquals(List.of(true, true), census.rows().subList(1, 3).stream().map(CensusRow::eligible).toList());
        assertEquals(List.of(), census.testCasesNotListed());
        assertEquals(Map.of("test-case-left-whole", 1), census.assertionsExcluded());
    }

    @Test
    void aTestCaseLeftWholeWhoseLastStatementIsNotAnAssertionHasNoRow() throws IOException {
        Pair<Path, Path> pair = normalized("""
                @Override
                public Object setValue(int value) {
                    Exception e = assertThrows(Exception.class, () -> check(value));
                    return e;
                }
                """);

        OracleCensus.Census census = list(FixtureRepo.CONFIG, pair, Optional.empty());

        // the last statement is not an assertion: a full run gives no datapoint, the census no row
        assertEquals(List.of(), census.rows());
        MethodDeclaration method = StaticJavaParser.parse(pair.getValue0()).findFirst(MethodDeclaration.class).orElseThrow();
        assertTrue(JavaParserUtils.getLastAssertionInMethodDeclaration(method).isEmpty());
    }

    @Test
    void theSelectionKeyIsOptionalAndChecked() throws IOException {
        assertNull(FixtureRepo.committedConfig().selection());
        assertThrows(IllegalArgumentException.class, () -> new SelectionConfig(1L, 0, "kinds-v1"));
        assertThrows(IllegalArgumentException.class, () -> new SelectionConfig(1L, 10, "x"));
        assertEquals(new SelectionConfig(20261211L, 10, "kinds-v1"),
                new ObjectMapper().readValue("{\"seed\":20261211,\"max-rank\":10,\"rules\":\"kinds-v1\"}", SelectionConfig.class));
    }

    @Test
    void theSeedOfTheSelectionIsRequired() {
        ObjectMapper mapper = new ObjectMapper();
        for (String json : List.of("{\"max-rank\":10,\"rules\":\"kinds-v1\"}",
                "{\"seed\":null,\"max-rank\":10,\"rules\":\"kinds-v1\"}")) {
            Exception e = assertThrows(Exception.class, () -> mapper.readValue(json, SelectionConfig.class), json);
            assertTrue(e.getMessage().contains("Key \"seed\" of the selection is required"), e.getMessage());
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new SelectionConfig(null, 10, "kinds-v1"));
        assertTrue(e.getMessage().contains("\"seed\""), e.getMessage());
    }

    @Test
    void theNewTestsFileIsReadAndChecked() throws IOException {
        Path file = tempDir.resolve("new-tests.txt");
        Files.writeString(file, "pkg.A#t1\n\n  \npkg.B#t2\n");
        assertEquals(Set.of("pkg.A#t1", "pkg.B#t2"), NewTests.read(file));

        Files.writeString(file, "pkg.A#t1\n\nbad\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> NewTests.read(file));
        assertTrue(e.getMessage().contains("Line 3"), e.getMessage());
    }

    private static CensusRow row(String clazz, String file, String test, int ordinal, int index, boolean selected) {
        return new CensusRow(clazz, file, test, ordinal, index, "t", "g", "v", true, null, null, "k", 1, selected);
    }
}
