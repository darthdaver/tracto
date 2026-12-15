package star.tracto.preprocessing.utils;

import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.data.enums.NumAssertionsMatchStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.SelectionConfig;
import star.tracto.preprocessing.components.Callable;
import star.tracto.preprocessing.components.OracleDatapoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the selection of a project: the datapoints of a class kept or dropped by the census rows of its file, the
 * comparison of their targets, and the numbers of the statistics.
 */
class OracleSelectionTest {

    private static final String FILE = "/src/test/java/pkg/A.java";
    private static final SelectionConfig SELECTION = new SelectionConfig(20261211L, 10, "kinds-v1");

    @TempDir
    Path tempDir;

    private FixtureRepo repo;
    /** The origins of the classes normalized by the test, by normalized file. */
    private final Map<Path, List<OracleOrigins.TestCase>> origins = new HashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    // ------------------------------------------------------------------------------------------- the datapoints

    @Test
    void aDatapointOfASelectedRowIsKeptAndAnyOtherIsDropped() {
        List<CensusRow> rows = List.of(
                row("t", 0, 0, "assertTrue(a);", true),
                row("t", 0, 1, "assertTrue(b);", false),
                row("w", 1, CensusRow.WHOLE_TEST_CASE, "assertTrue(c);", false),
                row("v", 2, CensusRow.WHOLE_TEST_CASE, "assertTrue(d);", true));
        OracleDatapoint t0 = datapoint("t_split_0", "assertTrue(a);");
        OracleDatapoint w = datapoint("w", "assertTrue(c);");
        OracleDatapoint v = datapoint("v", "assertTrue(d);");
        OracleDatapoint stray = datapoint("x_split_0", "assertTrue(e);");

        OracleSelection.Matched matched = OracleSelection.match(FILE, rows, List.of(t0, w, v, stray));

        assertEquals(List.of(t0, v), matched.kept());
        assertEquals(List.of(FILE + "#w", FILE + "#x_split_0"), matched.notSelected());
        assertEquals(List.of(), matched.targetMismatches());
    }

    @Test
    void aTargetThatIsNotTheTargetOfItsRowIsNamedAndTheDatapointKept() {
        List<CensusRow> rows = List.of(row("t", 0, 0, "assertTrue(a);", true));
        OracleDatapoint other = datapoint("t_split_0", "assertTrue(b);");

        OracleSelection.Matched matched = OracleSelection.match(FILE, rows, List.of(other));

        assertEquals(List.of(other), matched.kept());
        assertEquals(List.of(FILE + "#t_split_0"), matched.targetMismatches());
        assertEquals(List.of(), matched.notSelected());
    }

    @Test
    void twoTestCasesWithOneNameAreMatchedByTargetThenInTheOrderOfTheClass() {
        // Two test cases named w left whole, the second selected: both are in the split class
        List<CensusRow> rows = List.of(
                row("w", 0, CensusRow.WHOLE_TEST_CASE, "assertTrue(a);", false),
                row("w", 1, CensusRow.WHOLE_TEST_CASE, "assertTrue(b);", true));
        OracleDatapoint first = datapoint("w", "assertTrue(a);");
        OracleDatapoint second = datapoint("w", "assertTrue(b);");

        assertEquals(List.of(second), OracleSelection.match(FILE, rows, List.of(first, second)).kept());
        assertEquals(List.of(second), OracleSelection.match(FILE, rows, List.of(second, first)).kept());
        assertEquals(List.of(FILE + "#w"), OracleSelection.match(FILE, rows, List.of(first, second)).notSelected());
        // Two test cases named t: only the selected ones are split, so a datapoint is matched to a selected row
        List<CensusRow> split = List.of(row("t", 0, 0, "assertTrue(a);", false), row("t", 1, 0, "assertTrue(a);", true));
        OracleDatapoint t0 = datapoint("t_split_0", "assertTrue(a);");
        OracleSelection.Matched matched = OracleSelection.match(FILE, split, List.of(t0));
        assertEquals(List.of(t0), matched.kept());
        assertEquals(List.of(), matched.targetMismatches());
    }

    // ------------------------------------------------------------------------------------------- the stage's view

    @Test
    void theStatisticsOfTheDatapointsAreCountedByFile() throws IOException {
        Pair<Path, Path> pair = normalized("pkg/ATest.java", """
                @Test
                public void t() {
                    assertEquals(1, 1);
                    assertEquals(2, 2);
                }
                """);
        OracleSelection selection = OracleSelection.of(new ConfigBuilder().selection(SELECTION).build(), repo.root, List.of(pair),
                origins, Optional.empty(), "p");
        List<OracleDatapoint> datapoints = List.of(datapoint("t_split_0", "assertEquals(1, 1);"),
                datapoint("t_split_1", "assertEquals(3, 3);"), datapoint("u", "assertTrue(true);"));

        List<OracleDatapoint> kept = selection.keep(pair.getValue0(), datapoints);
        selection.classFailed(pair.getValue0(), "java.lang.IllegalStateException: boom");

        assertEquals(datapoints.subList(0, 2), kept);
        Map<String, Object> statistics = selection.datapointStatistics();
        String file = "/src/test/java/pkg/ATest.java";
        assertEquals(List.of("selectedWithoutDatapoint", "datapointsNotSelected", "targetMismatches", "classFailures"),
                List.copyOf(statistics.keySet()));
        assertEquals(List.of(), statistics.get("selectedWithoutDatapoint"));
        assertEquals(List.of(file + "#u"), statistics.get("datapointsNotSelected"));
        assertEquals(List.of(file + "#t_split_1"), statistics.get("targetMismatches"));
        assertEquals(Map.of(file, "java.lang.IllegalStateException: boom"), statistics.get("classFailures"));
    }

    @Test
    void aSelectedRowWhoseClassGaveNoDatapointIsNamed() throws IOException {
        Pair<Path, Path> pair = normalized("pkg/ATest.java", """
                @Test
                public void t() {
                    assertEquals(1, 1);
                }
                """);
        OracleSelection selection = OracleSelection.of(new ConfigBuilder().selection(SELECTION).build(), repo.root, List.of(pair),
                origins, Optional.empty(), "p");

        assertEquals(List.of("/src/test/java/pkg/ATest.java#t_split_0"),
                selection.datapointStatistics().get("selectedWithoutDatapoint"));
    }

    @Test
    void theNamesOfTheTestCasesNotListedAndTheNumberOfNewTestsAreInTheStatistics() throws IOException {
        Pair<Path, Path> pair = normalized("pkg/ATest.java", """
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
        OraclesDatasetConfig strict = new ConfigBuilder().numAssertionsMatch(NumAssertionsMatchStrategyType.STRICT).selection(SELECTION).build();
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "pkg.ATest#fine\n\npkg.ATest#gone\npkg.ATest#fine\n");

        Map<String, Object> withNewTests = OracleSelection.of(strict, repo.root, List.of(pair), origins, Optional.of(newTests), "p").statistics();
        Map<String, Object> without = OracleSelection.of(strict, repo.root, List.of(pair), origins, Optional.empty(), "p").statistics();

        assertEquals(1, withNewTests.get("testCasesNotListed"));
        assertEquals(List.of("/src/test/java/pkg/ATest.java#refused"), withNewTests.get("testCasesNotListedNames"));
        assertEquals(2, withNewTests.get("newTestsGiven"));
        assertEquals(1, withNewTests.get("newTestsNotListed"));
        assertFalse(without.containsKey("newTestsGiven"));
    }

    @Test
    void aClassWhoseFileCannotBeComputedIsNotListedNorSplitAndTheOthersAre() throws IOException {
        Pair<Path, Path> good = normalized("pkg/ATest.java", """
                @Test
                public void t() {
                    assertEquals(1, 1);
                }
                """);
        // A relative original path cannot be made relative to the root of the repository
        Pair<Path, Path> outside = Pair.with(tempDir.resolve("BTest_NormalizedTest.java"), Path.of("relative/BTest.java"));

        OracleSelection selection = OracleSelection.of(new ConfigBuilder().selection(SELECTION).build(), repo.root,
                List.of(outside, good), origins, Optional.empty(), "p");

        assertEquals(List.of("relative/BTest.java"), selection.statistics().get("classesNotListed"));
        assertEquals(Map.of(0, java.util.Set.of(0)), selection.selectedOf(good.getValue0()));
        assertEquals(Map.of(), selection.selectedOf(outside.getValue0()));
    }

    @Test
    void theExcludedRowsAreCountedByReason() throws IOException {
        Pair<Path, Path> pair = normalized("pkg/ATest.java", """
                static int three() {
                    return 3;
                }

                private void check(int x) {
                    assertEquals(1, x);
                }

                @Override
                public void onValue(int value) {
                    assertEquals(3, value);
                }

                @Test
                public void t() {
                    int a = 1;
                    check(a);
                    assertEquals(3, ATest.three());
                    assertTrue(a > 0);
                }

                @Test
                public void u() {
                    int b = 1;
                    check(b);
                }
                """);
        OraclesDatasetConfig config = new ConfigBuilder().selection(SELECTION).build();
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "pkg.ATest#t\n");

        Map<String, Object> statistics = OracleSelection.of(config, repo.root, List.of(pair), origins, Optional.empty(), "p")
                .statistics();
        Map<String, Object> withNewTests = OracleSelection.of(config, repo.root, List.of(pair), origins, Optional.of(newTests), "p")
                .statistics();

        assertEquals(5, statistics.get("assertionsListed"));
        // The two rows copied from the helper are eligible (design item 25)
        assertEquals(3, statistics.get("assertionsEligible"));
        assertEquals(Map.of(CensusRow.NAMES_OWN_TEST_CLASS, 1, CensusRow.TEST_CASE_LEFT_WHOLE, 1), statistics.get("assertionsExcluded"));
        // With new tests only the excluded rows of the new tests are counted
        assertEquals(Map.of(CensusRow.NAMES_OWN_TEST_CLASS, 1), withNewTests.get("assertionsExcluded"));
    }

    @Test
    void theRowsCopiedFromAHelperAndTheRowsOfUnknownOriginAreCounted() throws IOException {
        Pair<Path, Path> pair = normalized("pkg/ATest.java", """
                private void check(int x) {
                    assertEquals(1, x);
                    assertTrue(x > 0);
                }

                @Override
                public void onValue(int value) {
                    check(value);
                    assertEquals(3, value);
                }

                @Test
                public void t() {
                    int a = 1;
                    check(a);
                    assertTrue(a > 0);
                }

                @Test
                public void u() {
                    int b = 1;
                    check(b);
                }
                """);
        OraclesDatasetConfig config = new ConfigBuilder().selection(SELECTION).build();
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "pkg.ATest#t\n");
        Map<Path, List<OracleOrigins.TestCase>> noOrigins = Map.of();

        Map<String, Object> statistics = OracleSelection.of(config, repo.root, List.of(pair), origins, Optional.empty(), "p")
                .statistics();
        Map<String, Object> withNewTests = OracleSelection.of(config, repo.root, List.of(pair), origins, Optional.of(newTests), "p")
                .statistics();
        Map<String, Object> unknown = OracleSelection.of(config, repo.root, List.of(pair), noOrigins, Optional.empty(), "p")
                .statistics();
        Map<String, Object> unknownWithNewTests = OracleSelection.of(config, repo.root, List.of(pair), noOrigins, Optional.of(newTests), "p")
                .statistics();

        // onValue (left whole: one row, its last assertion, written in the method), t (two copies and its own), u (two
        // copies)
        assertEquals(6, statistics.get("assertionsListed"));
        assertEquals(4, statistics.get("assertionsFromHelperMethods"));
        assertEquals(0, statistics.get("assertionsOfUnknownOrigin"));
        // With new tests only the rows of the new tests are counted
        assertEquals(2, withNewTests.get("assertionsFromHelperMethods"));
        assertEquals(0, withNewTests.get("assertionsOfUnknownOrigin"));
        // Without the origins of the class every row has an unknown origin, excluded or not
        assertEquals(0, unknown.get("assertionsFromHelperMethods"));
        assertEquals(6, unknown.get("assertionsOfUnknownOrigin"));
        assertEquals(0, unknownWithNewTests.get("assertionsFromHelperMethods"));
        assertEquals(3, unknownWithNewTests.get("assertionsOfUnknownOrigin"));
        // The keys follow the excluded rows and are always present
        List<String> keys = List.copyOf(statistics.keySet());
        assertEquals(keys.indexOf("assertionsExcluded") + 1, keys.indexOf("assertionsFromHelperMethods"));
        assertEquals(keys.indexOf("assertionsExcluded") + 2, keys.indexOf("assertionsOfUnknownOrigin"));
    }

    // ------------------------------------------------------------------------------------------- helpers

    private Pair<Path, Path> normalized(String relativePath, String members) throws IOException {
        String simpleName = Path.of(relativePath).getFileName().toString().replace(".java", "");
        Path original = repo.writeTestClass(relativePath, """
                package pkg;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class %s {
                %s
                }
                """.formatted(simpleName, members));
        repo.refreshParser();
        TestUtils.NormalizedTest result = TestUtils.normalizeTestClass(new ConfigBuilder().selection(SELECTION).build(), repo.root,
                original, repo.output, Optional.empty());
        origins.put(result.path(), result.origins());
        repo.refreshParser();
        return Pair.with(result.path(), original);
    }

    private static CensusRow row(String test, int ordinal, int index, String target, boolean selected) {
        return new CensusRow("pkg.A", FILE, test, ordinal, index, target, "g", "v", true, null, null, "k", 1, selected);
    }

    private static OracleDatapoint datapoint(String identifier, String target) {
        Callable prefix = new Callable(identifier, List.of(), List.of(), "public void " + identifier + "()", List.of(),
                List.of(), null, null, "{}", null);
        return new OracleDatapoint(prefix, target, null);
    }
}
