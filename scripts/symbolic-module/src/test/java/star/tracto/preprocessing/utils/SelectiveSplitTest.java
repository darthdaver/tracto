package star.tracto.preprocessing.utils;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.stmt.Statement;
import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the splitter that exposes its split points and copies only the selected ones: the copies keep the names
 * (and the content) they have in the full split.
 */
class SelectiveSplitTest {

    private static final String FOUR_ASSERTIONS = """
            @Test
            public void t() {
                int x = 1;
                assertEquals(1, x);
                x++;
                assertEquals(2, x);
                x++;
                assertEquals(3, x);
                x++;
                assertEquals(4, x);
            }
            """;

    @TempDir
    Path tempDir;

    private FixtureRepo repo;

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    @Test
    void theSplitPointsAreTheAssertionsInSourceOrder() {
        MethodDeclaration testCase = StaticJavaParser.parseMethodDeclaration("""
                @Test
                public void t() {
                    int x = 1;
                    assertEquals(1, x);
                    for (int i = 0; i < 2; i++) {
                        assertTrue(i >= 0);
                    }
                    if (x > 0) {
                        assertEquals(1, x);
                    } else {
                        assertEquals(2, x);
                    }
                    try {
                        assertNotNull(x);
                    } catch (RuntimeException e) {
                        assertNull(e);
                    }
                }
                """);
        String before = testCase.toString();

        List<Statement> splitPoints = TestCaseSplitter.splitPoints(testCase, FixtureRepo.CONFIG);
        List<TestCaseSplitter.SplitTestCase> split = TestCaseSplitter.split(testCase, FixtureRepo.CONFIG);

        assertEquals(6, split.size());
        assertEquals(split.size(), splitPoints.size());
        for (int n = 0; n < split.size(); n++) {
            // The split point is the last assertion of the split test case
            assertEquals(splitPoints.get(n).toString(), lastAssertion(split.get(n).testCase()).toString());
        }
        assertEquals(before, testCase.toString());
    }

    @Test
    void theSplitPointsThrowWhenTheSplitThrows() {
        MethodDeclaration testCase = StaticJavaParser.parseMethodDeclaration("""
                @Test
                public void t() {
                    assertThat(1).isEqualTo(1);
                }
                """);
        var strict = new ConfigBuilder().numAssertionsMatch(star.tracto.data.enums.NumAssertionsMatchStrategyType.STRICT).build();
        assertThrows(IllegalStateException.class, () -> TestCaseSplitter.split(testCase, strict));
        assertThrows(IllegalStateException.class, () -> TestCaseSplitter.splitPoints(testCase, strict));
        assertThrows(IllegalStateException.class, () -> TestCaseSplitter.split(testCase, strict, Set.of()));
    }

    @Test
    void onlyTheSelectedSplitTestCasesAreGenerated() {
        MethodDeclaration testCase = StaticJavaParser.parseMethodDeclaration(FOUR_ASSERTIONS);
        List<TestCaseSplitter.SplitTestCase> all = TestCaseSplitter.split(testCase, FixtureRepo.CONFIG);

        List<TestCaseSplitter.SplitTestCase> selected = TestCaseSplitter.split(testCase, FixtureRepo.CONFIG, Set.of(1, 3));

        assertEquals(List.of("t_split_1", "t_split_3"), selected.stream().map(s -> s.testCase().getNameAsString()).toList());
        assertEquals(all.get(1).testCase().toString(), selected.get(0).testCase().toString());
        assertEquals(all.get(1).prefix().toString(), selected.get(0).prefix().toString());
        assertEquals(all.get(3).testCase().toString(), selected.get(1).testCase().toString());
        assertEquals(all.get(3).prefix().toString(), selected.get(1).prefix().toString());
    }

    @Test
    void anEmptySelectionGeneratesNothing() {
        MethodDeclaration testCase = StaticJavaParser.parseMethodDeclaration(FOUR_ASSERTIONS);
        assertEquals(List.of(), TestCaseSplitter.split(testCase, FixtureRepo.CONFIG, Set.of()));
        assertEquals(List.of(), TestCaseSplitter.split(
                testCase, new ConfigBuilder().keepStatementsAfterLastAssertion(true).build(), Set.of()));
    }

    @Test
    void splitTestWritesOnlyTheSelectedTestCases() throws IOException {
        Path normalizedFile = writeClass("""
                @Test
                public void a() {
                    assertEquals(1, 1);
                    assertEquals(2, 2);
                }

                @Test
                public void b() {
                    assertEquals(3, 3);
                }
                """);

        Pair<Path, Path> result = TestUtils.splitTest(
                FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output, Map.of(0, Set.of(1)));

        assertEquals(List.of("a_split_1"), methodNames(result.getValue0()));
        assertEquals(List.of("a_split_1"), methodNames(result.getValue1()));
    }

    @Test
    void twoTestCasesWithOneNameAreSelectedByTheirOrdinal() throws IOException {
        Path normalizedFile = writeClass("""
                @Test
                public void t() {
                    assertEquals(1, 1);
                }

                @ParameterizedTest
                public void t(int x) {
                    assertEquals(x, x);
                }
                """);

        Pair<Path, Path> result = TestUtils.splitTest(
                FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output, Map.of(1, Set.of(0)));

        assertEquals(List.of("t_split_0"), methodNames(result.getValue0()));
        MethodDeclaration split = StaticJavaParser.parse(result.getValue0()).findAll(MethodDeclaration.class).get(0);
        assertEquals(1, split.getParameters().size());
        assertEquals("x", split.getParameter(0).getNameAsString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "@Test @Disabled public void t() { assertTrue(true); }|IGNORED",
            "@Test @Ignore public void t() { assertTrue(true); }|IGNORED",
            "@Override @Disabled public int t(int x) { assertTrue(true); return 1; }|IGNORED",
            "@Override public void setX(int x) { assertTrue(x > 0); }|LEFT_WHOLE",
            "@Override public int testValue() { assertTrue(true); return 1; }|LEFT_WHOLE",
            "@Override @Test public void testInherited() { assertTrue(true); }|SPLIT",
            "@Test public void t(int x) { assertTrue(x > 0); }|SPLIT",
            "@Test public void t() { assertTrue(true); }|SPLIT"
    })
    void theTreatmentOfATestCase(String method, TestCaseSplitter.Treatment expected) {
        assertEquals(expected, TestCaseSplitter.treatmentOf(StaticJavaParser.parseMethodDeclaration(method)));
    }

    @Test
    void aClassIsSplitWithTheSharedTreatmentAndKeepsATestCaseLeftWholeInAnySelection() throws IOException {
        Path normalizedFile = writeClass("""
                @Override
                public void setX(int x) {
                    assertTrue(x > 0);
                    assertEquals(1, x);
                }

                @Test
                public void t() {
                    assertEquals(1, 1);
                }
                """);

        Pair<Path, Path> result = TestUtils.splitTest(
                FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output, Map.of(1, Set.of(0)));

        assertEquals(List.of("setX", "t_split_0"), methodNames(result.getValue0()));
        assertEquals(List.of("setX", "t_split_0"), methodNames(result.getValue1()));
    }

    @Test
    void withoutASelectionTheSplitIsTheOneOfToday() throws IOException {
        Path normalizedFile = writeClass(FOUR_ASSERTIONS);

        Pair<Path, Path> today = TestUtils.splitTest(FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output);
        String splitToday = Files.readString(today.getValue0());
        String prefixToday = Files.readString(today.getValue1());
        Pair<Path, Path> none = TestUtils.splitTest(FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output, null);

        assertEquals(today, none);
        assertEquals(splitToday, Files.readString(none.getValue0()));
        assertEquals(prefixToday, Files.readString(none.getValue1()));
        assertEquals(List.of("t_split_0", "t_split_1", "t_split_2", "t_split_3"), methodNames(none.getValue0()));
    }

    /** The last statement of a split test case that is an assertion, in pre-order. */
    private static Statement lastAssertion(MethodDeclaration splitTestCase) {
        List<Statement> assertions = new ArrayList<>(splitTestCase.getBody().orElseThrow().findAll(Statement.class,
                s -> s.isExpressionStmt() && s.toString().startsWith("assert")));
        return assertions.get(assertions.size() - 1);
    }

    private Path writeClass(String members) throws IOException {
        return repo.writeTestClass("com/acme/ShapesTestSTARNormalizedTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import static org.junit.jupiter.api.Assertions.*;

                public class ShapesTestSTARNormalizedTest {
                %s
                }
                """.formatted(members));
    }

    private static List<String> methodNames(Path javaFile) throws IOException {
        CompilationUnit cu = StaticJavaParser.parse(javaFile);
        return cu.findAll(MethodDeclaration.class).stream().map(MethodDeclaration::getNameAsString).toList();
    }
}
