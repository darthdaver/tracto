package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.StaticJavaParser;
import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.data.enums.NumAssertionsMatchStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.SelectionConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

    @TempDir
    Path tempDir;

    private FixtureRepo repo;

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    /** Writes the class {@code CalcTest} with the given members, normalizes it and returns (normalized, original). */
    private Pair<Path, Path> normalized(String members) throws IOException {
        Path original = repo.writeTestClass("pkg/CalcTest.java", HEADER + "public class CalcTest {\n" + members + "\n}\n");
        repo.refreshParser();
        Pair<Path, ?> result = TestUtils.normalizeTest(FixtureRepo.CONFIG, repo.root, original, repo.output, Optional.empty());
        return Pair.with(result.getValue0(), original);
    }

    private OracleCensus.Census list(OraclesDatasetConfig config, Pair<Path, Path> pair, Optional<Set<String>> newTests) {
        repo.refreshParser();
        return OracleCensus.list(config, repo.root, List.of(pair), newTests);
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
        assertEquals(0, census.testCasesNotListed());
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

    @Test
    void theAssertionsOfAnInlinedHelperAreRowsOfTheTest() throws IOException {
        OracleCensus.Census census = list("""
                private void check(int x) {
                    assertEquals(1, x);
                    assertTrue(x > 0);
                }

                @Test
                public void testTwice() {
                    check(1);
                    check(1);
                }
                """);

        assertEquals(4, census.rows().size());
        assertTrue(census.rows().stream().allMatch(r -> r.test().equals("testTwice")));
        assertEquals(List.of(0, 1, 2, 3), census.rows().stream().map(CensusRow::index).toList());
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

        assertEquals(1, census.testCasesNotListed());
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
        Path brokenNormalized = repo.writeTestClass("pkg/BrokenTestSTARNormalizedTest.java", "this is { not java");
        repo.refreshParser();

        OracleCensus.Census census = OracleCensus.list(FixtureRepo.CONFIG, repo.root,
                List.of(Pair.with(brokenNormalized, brokenOriginal), good), Optional.empty());

        assertEquals(List.of("fine"), census.rows().stream().map(CensusRow::test).toList());
        assertEquals(List.of("/src/test/java/pkg/BrokenTest.java"), census.classesNotListed());
        assertEquals(0, census.testCasesNotListed());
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
                        "assertEquals(\"a\\nb é \\\"q\\\"\", x);", "g", "v", true, null, null, false),
                new CensusRow("pkg.A", "/src/test/java/pkg/A.java", "t", 0, 1,
                        "assertEquals(\"a\nb\", x);", "g", "v", true, "abc", 1, true));
        Path file = tempDir.resolve("census/census-x.jsonl");

        OracleCensus.write(file, rows);

        List<String> lines = Files.readAllLines(file);
        assertEquals(rows.size(), lines.size());
        ObjectMapper mapper = new ObjectMapper();
        for (int i = 0; i < rows.size(); i++) {
            assertEquals(rows.get(i), mapper.readValue(lines.get(i), CensusRow.class));
        }
        assertFalse(Files.readString(file).contains("\r"));
    }

    @Test
    void aSelectedRowWithoutDatapointIsNamed() {
        CensusRow a0 = row("A", "t", 0, true);
        CensusRow a1 = row("A", "t", 1, false);
        CensusRow a2 = row("A", "t", 2, true);

        assertEquals(List.of("A#t_split_2"), OracleCensus.withoutDatapoint(List.of(a2, a1, a0), Set.of("A#t_split_0")));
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
    void theNewTestsFileIsReadAndChecked() throws IOException {
        Path file = tempDir.resolve("new-tests.txt");
        Files.writeString(file, "pkg.A#t1\n\n  \npkg.B#t2\n");
        assertEquals(Set.of("pkg.A#t1", "pkg.B#t2"), NewTests.read(file));

        Files.writeString(file, "pkg.A#t1\n\nbad\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> NewTests.read(file));
        assertTrue(e.getMessage().contains("Line 3"), e.getMessage());
    }

    private static CensusRow row(String clazz, String test, int index, boolean selected) {
        return new CensusRow(clazz, "/f", test, 0, index, "t", "g", "v", true, "k", 1, selected);
    }
}
