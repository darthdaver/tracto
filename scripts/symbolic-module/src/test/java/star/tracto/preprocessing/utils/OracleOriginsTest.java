package star.tracto.preprocessing.utils;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.stmt.Statement;
import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.data.enums.TryCatchFinallyStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.SelectionConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the origins of the oracles: the mark the normalization sets on the statements it copies from a helper method,
 * kept on every path between the copy and the print, and the origins of the rows of a normalized class, computed with
 * the functions of the census.
 */
class OracleOriginsTest {

    private static final String HEADER = """
            package pkg;

            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.api.Disabled;
            import org.junit.jupiter.params.ParameterizedTest;
            import static org.junit.jupiter.api.Assertions.*;

            """;

    private static final SelectionConfig SELECTION = new SelectionConfig(20261211L, 10, "kinds-v1");
    /** The configuration of the tests: the origins are computed only with a selection. */
    private static final OraclesDatasetConfig SELECTING = new ConfigBuilder().selection(SELECTION).build();

    @TempDir
    Path tempDir;

    private FixtureRepo repo;

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    /** Writes the class {@code CalcTest} with the given members and normalizes it, with a selection. */
    private TestUtils.NormalizedTest normalized(String members) throws IOException {
        return normalized(SELECTING, members);
    }

    private TestUtils.NormalizedTest normalized(OraclesDatasetConfig config, String members) throws IOException {
        Path original = repo.writeTestClass("pkg/CalcTest.java", HEADER + "public class CalcTest {\n" + members + "\n}\n");
        repo.refreshParser();
        return TestUtils.normalizeTestClass(config, repo.root, original, repo.output, Optional.empty());
    }

    private static OracleOrigins.TestCase testCase(String name, String... origins) {
        return new OracleOrigins.TestCase(name, Arrays.asList(origins));
    }

    private static String bodyOf(Path normalizedFile, String method) throws IOException {
        return StaticJavaParser.parse(normalizedFile).findAll(MethodDeclaration.class).stream()
                .filter(m -> m.getNameAsString().equals(method)).findFirst().orElseThrow()
                .getBody().orElseThrow().toString();
    }

    @Test
    void aStatementCopiedFromAHelperCarriesItsSignature() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check(int x) {
                    assertEquals(1, x);
                    assertTrue(x > 0);
                }

                @Test
                public void t() {
                    int a = 1;
                    assertEquals(1, a);
                    check(a);
                }
                """);

        assertEquals(List.of(testCase("t", null, "check(int)", "check(int)")), normalized.origins());
    }

    @Test
    void aHelperCalledByAHelperGivesTheInnermostOne() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void outer(int x) {
                    inner(x);
                    assertTrue(x > 0);
                }

                private void inner(int y) {
                    assertEquals(1, y);
                }

                @Test
                public void t() {
                    int a = 1;
                    outer(a);
                }
                """);

        assertEquals(List.of(testCase("t", "inner(int)", "outer(int)")), normalized.origins());
    }

    @Test
    void anAssertionTheNormalizationBuildsInsideAHelperIsMarked() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check() {
                    try {
                        Integer.parseInt("x");
                        fail();
                    } catch (NumberFormatException e) {
                        assertEquals("m", e.getMessage());
                    }
                }

                @Test
                public void t() {
                    check();
                }
                """);

        // The try statement of the helper became an assertThrows, followed by the assertion of the catch clause
        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("assertThrows(NumberFormatException.class"), body);
        assertFalse(body.contains("try"), body);
        assertEquals(List.of(testCase("t", "check()", "check()")), normalized.origins());
    }

    @Test
    void aHelperWithAnEarlyReturnIsMarked() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check(int x) {
                    if (x < 0) {
                        return;
                    }
                    assertEquals(1, x);
                }

                @Test
                public void t() {
                    int a = 1;
                    check(a);
                }
                """);

        // The helper is inlined as a labeled block: the return became a break
        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("break "), body);
        assertEquals(List.of(testCase("t", "check(int)")), normalized.origins());
    }

    private static final String HELPER_CALLED_IN_A_TRY = """
            private void check(int x) {
                assertEquals(1, x);
            }

            @Test
            public void t() {
                int a = 1;
                try {
                    check(a);
                } finally {
                    assertTrue(a > 0);
                }
            }
            """;

    /**
     * A call within a try statement that the normalization flattens is not inlined (as before the origins): the
     * statements of the try block are moved to a new block, out of the compilation unit, and the call is no longer
     * resolved. Nothing is copied, so nothing is marked.
     */
    @Test
    void aHelperCalledInsideAFlattenedTryStaysACall() throws IOException {
        TestUtils.NormalizedTest normalized = normalized(HELPER_CALLED_IN_A_TRY);

        String body = bodyOf(normalized.path(), "t");
        assertFalse(body.contains("try"), body);
        assertTrue(body.contains("check(a);"), body);
        assertEquals(List.of(testCase("t", (String) null)), normalized.origins());
    }

    @Test
    void aHelperCalledInsideAKeptTryIsMarked() throws IOException {
        OraclesDatasetConfig keepTryCatch = new ConfigBuilder().tryCatchFinally(TryCatchFinallyStrategyType.KEEP_TRY_CATCH)
                .selection(SELECTION).build();

        TestUtils.NormalizedTest normalized = normalized(keepTryCatch, HELPER_CALLED_IN_A_TRY);

        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("try"), body);
        assertFalse(body.contains("check("), body);
        assertEquals(List.of(testCase("t", "check(int)", null)), normalized.origins());
    }

    @Test
    void aHelperCalledInTheLambdaBlockOfAnAssertionIsMarked() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check(int x) {
                    assertEquals(1, x);
                }

                @Test
                public void t() {
                    int a = 1;
                    assertThrows(NumberFormatException.class, () -> {
                        check(a);
                        Integer.parseInt("x");
                    });
                }
                """);

        // The statements before the last one moved out of the lambda expression, the helper was inlined there
        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"))"), body);
        assertEquals(List.of(testCase("t", "check(int)", null)), normalized.origins());
    }

    @Test
    void aRecursiveHelperIsInlinedOnceAndMarked() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check(int x) {
                    assertEquals(1, x);
                    if (x > 5) {
                        check(x - 1);
                    }
                }

                @Test
                public void t() {
                    int a = 1;
                    check(a);
                }
                """);

        // The recursive call stays a call: one copy of the body
        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("check("), body);
        assertEquals(List.of(testCase("t", "check(int)")), normalized.origins());
    }

    @Test
    void anAssertionInALoopOfAHelperIsMarked() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check(int n) {
                    for (int i = 0; i < n; i++) {
                        assertTrue(i >= 0);
                    }
                }

                @Test
                public void t() {
                    int a = 2;
                    check(a);
                    assertEquals(2, a);
                }
                """);

        assertEquals(List.of(testCase("t", "check(int)", null)), normalized.origins());
    }

    @Test
    void anAssertionOfALambdaPassedToAHelperIsNotCopiedFromIt() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void run(Runnable r) {
                    r.run();
                }

                @Test
                public void t() {
                    run(() -> {
                        int x = 1;
                        assertEquals(1, x);
                    });
                }
                """);

        // The argument is bound to a variable before the copy of the body: the lambda is the test's own text
        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("Runnable r = () -> {"), body);
        assertEquals(List.of(testCase("t", (String) null)), normalized.origins());
    }

    @Test
    void aHelperThatRunsItsParameterAndAssertsGivesItsSignatureToItsOwnAssertionOnly() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private boolean done = true;

                private void run(Runnable r) {
                    r.run();
                    assertTrue(done);
                }

                @Test
                public void t() {
                    run(() -> {
                        int x = 1;
                        assertEquals(1, x);
                    });
                }
                """);

        assertEquals(List.of(testCase("t", null, "run(Runnable)")), normalized.origins());
        // The census: the row of the lambda has no origin, the row of the helper has its signature; both are eligible
        repo.refreshParser();
        Pair<Path, Path> pair = Pair.with(normalized.path(), repo.root.resolve("src/test/java/pkg/CalcTest.java"));
        List<CensusRow> rows = OracleCensus.list(SELECTING, repo.root, List.of(pair),
                Map.of(normalized.path(), normalized.origins()), Optional.empty()).rows();
        assertEquals(List.of("assertEquals(1, x);", "assertTrue(done);"), rows.stream().map(CensusRow::target).toList());
        assertNull(rows.get(0).inlinedFrom());
        assertNull(rows.get(0).excluded());
        assertTrue(rows.get(0).eligible());
        assertEquals("run(Runnable)", rows.get(1).inlinedFrom());
        assertNull(rows.get(1).excluded());
        assertTrue(rows.get(1).eligible());
    }

    /**
     * A helper called within the lambda passed to another helper is not inlined: the binding of the argument is not
     * normalized (as before the origins), so the call stays and its assertions are not rows of the test.
     */
    @Test
    void aHelperCalledInALambdaPassedToAHelperStaysACall() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void check(int y) {
                    assertEquals(1, y);
                }

                private void run(Runnable r) {
                    r.run();
                }

                @Test
                public void t() {
                    run(() -> {
                        int a = 1;
                        check(a);
                        assertTrue(a > 0);
                    });
                }
                """);

        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("Runnable r = () -> {"), body);
        assertTrue(body.contains("check(a);"), body);
        assertEquals(List.of(testCase("t", (String) null)), normalized.origins());
    }

    /** A lambda written in a helper and passed to another helper is the text of the first helper: its origin. */
    @Test
    void aLambdaWrittenInAHelperAndPassedToAnotherIsCopiedFromTheFirst() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                private void run(Runnable r) {
                    r.run();
                }

                private void outer() {
                    run(() -> {
                        assertTrue(true);
                    });
                }

                @Test
                public void t() {
                    outer();
                }
                """);

        String body = bodyOf(normalized.path(), "t");
        assertTrue(body.contains("Runnable r = () -> {"), body);
        assertEquals(List.of(testCase("t", "outer()")), normalized.origins());
    }

    @Test
    void withoutASelectionNoOriginIsComputed() throws IOException {
        String members = """
                private void check(int x) {
                    assertEquals(1, x);
                }

                @Test
                public void t() {
                    int a = 1;
                    check(a);
                    assertTrue(a > 0);
                }
                """;
        TestUtils.NormalizedTest selecting = normalized(members);
        String withSelection = Files.readString(selecting.path());
        Files.delete(selecting.path());

        TestUtils.NormalizedTest plain = normalized(FixtureRepo.CONFIG, members);

        assertEquals(List.of(testCase("t", "check(int)", null)), selecting.origins());
        assertEquals(List.of(), plain.origins());
        // The normalized file is the same with and without the selection
        assertEquals(selecting.path(), plain.path());
        assertEquals(withSelection, Files.readString(plain.path()));
    }

    @Test
    void theOriginsFollowTheTestCasesOfTheCensus() throws IOException {
        TestUtils.NormalizedTest normalized = normalized("""
                @Test
                @Disabled
                public void off() {
                    assertEquals(1, 1);
                }

                @Override
                public void onValue(int value) {
                    assertEquals(3, value);
                }

                @Test
                void t() {
                    assertEquals(1, 1);
                }

                @ParameterizedTest
                void t(int a) {
                    assertEquals(2, a);
                    assertTrue(a > 0);
                }

                @Test
                public void none() {
                    int x = 1;
                }
                """);

        assertEquals(List.of(testCase("off"), testCase("onValue", (String) null), testCase("t", (String) null),
                testCase("t", null, null), testCase("none")), normalized.origins());
        // The census lists the same test cases at the same ordinals, with as many rows as origins
        repo.refreshParser();
        Pair<Path, Path> pair = Pair.with(normalized.path(), repo.root.resolve("src/test/java/pkg/CalcTest.java"));
        List<CensusRow> rows = OracleCensus.list(FixtureRepo.CONFIG, repo.root, List.of(pair),
                Map.of(normalized.path(), normalized.origins()), Optional.empty()).rows();
        for (int ordinal = 0; ordinal < normalized.origins().size(); ordinal++) {
            int k = ordinal;
            List<CensusRow> ofTestCase = rows.stream().filter(row -> row.testOrdinal() == k).toList();
            assertEquals(normalized.origins().get(k).origins().size(), ofTestCase.size(), "test case " + k);
            ofTestCase.forEach(row -> assertEquals(normalized.origins().get(k).name(), row.test()));
            ofTestCase.forEach(row -> assertNotEquals(OracleOrigins.UNKNOWN, row.inlinedFrom()));
        }
    }

    @Test
    void computingTheOriginsDoesNotChangeTheClass() throws IOException {
        String members = """
                private void check(int x) {
                    assertEquals(1, x);
                }

                @Test
                public void t() {
                    int a = 1;
                    // a comment
                    check(a);
                    for (int i = 0; a > i; i++) assertTrue(i >= 0);
                }
                """;
        TestUtils.NormalizedTest normalized = normalized(members);
        String written = Files.readString(normalized.path());

        // The normalized file has no mark of any kind
        assertFalse(written.contains("inlined"), written);
        assertFalse(written.contains("<"), written);
        assertFalse(written.contains("check(int)"), written);

        // On a class in memory: the text and the marks of the class are the same after the origins are computed
        CompilationUnit cu = StaticJavaParser.parse(written);
        TypeDeclaration<?> type = cu.getType(0);
        MethodDeclaration t = type.getMethodsByName("t").get(0);
        Statement marked = t.getBody().orElseThrow().getStatements().stream()
                .filter(statement -> statement.toString().startsWith("assertEquals(")).findFirst().orElseThrow();
        OracleOrigins.mark(marked, "check(int)");
        String before = cu.toString();

        List<OracleOrigins.TestCase> origins = OracleOrigins.ofClass(type, FixtureRepo.CONFIG);

        assertEquals(before, cu.toString());
        assertEquals(Optional.of("check(int)"), OracleOrigins.of(marked));
        assertEquals(List.of(testCase("t", "check(int)", null)), origins);
    }

    @Test
    void aMarkSurvivesACopyOfTheMethod() {
        MethodDeclaration method = StaticJavaParser.parseMethodDeclaration("""
                void t() {
                    int a = 1;
                    if (a > 0) {
                        assertEquals(1, a);
                    }
                }
                """);
        Statement assertion = method.findAll(Statement.class).get(4);
        assertEquals("assertEquals(1, a);", assertion.toString());
        OracleOrigins.mark(method.getBody().orElseThrow().getStatement(1), "check(int)");
        // A statement already marked keeps its mark
        OracleOrigins.mark(method.getBody().orElseThrow(), "outer(int)");

        MethodDeclaration copy = method.clone();

        Statement copied = copy.findAll(Statement.class).get(4);
        assertEquals("assertEquals(1, a);", copied.toString());
        assertNotSame(assertion, copied);
        assertEquals(Optional.of("check(int)"), OracleOrigins.of(copied));
        assertEquals(Optional.of("outer(int)"), OracleOrigins.of(copy.getBody().orElseThrow().getStatement(0)));
        assertEquals(Optional.empty(), OracleOrigins.of(StaticJavaParser.parseStatement("assertEquals(1, a);")));
    }
}
