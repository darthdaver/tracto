package star.tracto.preprocessing.utils;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.utils.LineSeparator;
import org.javatuples.Pair;
import org.javatuples.Triplet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import star.tracto.data.enums.NamingConvention;
import star.tracto.data.enums.NumAssertionsMatchStrategyType;
import star.tracto.data.enums.SplitStrategyType;
import star.tracto.data.enums.TryCatchFinallyStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the splitting of the normalized test cases into split test cases ({@code TestUtils.splitTest}). Each split
 * test case ends at a split point (an assertion, or any statement), and the corresponding split test prefix is the same
 * code without the split point.
 */
class TestUtilsSplitTest {

    @TempDir
    Path tempDir;

    private FixtureRepo repo;

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    @Test
    void assertionsWithinLabeledBlockAreSplitPoints() throws IOException {
        Path normalizedFile = repo.writeTestClass("com/acme/LabeledTest_NormalizedTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class LabeledTest_NormalizedTest {
                    @Test
                    public void testLabeled() {
                        int x = 1;
                        check: {
                            if (x < 0) {
                                break check;
                            }
                            assertTrue(x > 0);
                            assertEquals(1, x);
                        }
                        assertNotNull("done");
                    }
                }
                """);

        Pair<Path, Path> result = assertDoesNotThrow(
                () -> TestUtils.splitTest(FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output));

        assertEquals(Map.of(
                "testLabeled_split_0", StaticJavaParser.parseBlock("""
                        {
                            int x = 1;
                            check: {
                                if (x < 0) {
                                    break check;
                                }
                                assertTrue(x > 0);
                            }
                        }
                        """),
                "testLabeled_split_1", StaticJavaParser.parseBlock("""
                        {
                            int x = 1;
                            check: {
                                if (x < 0) {
                                    break check;
                                }
                                assertTrue(x > 0);
                                assertEquals(1, x);
                            }
                        }
                        """),
                "testLabeled_split_2", StaticJavaParser.parseBlock("""
                        {
                            int x = 1;
                            check: {
                                if (x < 0) {
                                    break check;
                                }
                                assertTrue(x > 0);
                                assertEquals(1, x);
                            }
                            assertNotNull("done");
                        }
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void eachAssertionEndsASplitTestCaseAndTheStatementsAfterTheLastAssertionAreDropped() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testFlat() {
                    int x = 1;
                    assertEquals(1, x);
                    x++;
                    assertEquals(2, x);
                    x++;
                }
                """);

        assertEquals(Map.of(
                "testFlat_split_0", block("int x = 1; assertEquals(1, x);"),
                "testFlat_split_1", block("int x = 1; assertEquals(1, x); x++; assertEquals(2, x);")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void splitTestPrefixIsTheSplitTestCaseWithoutItsSplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testFlat() {
                    int x = 1;
                    assertEquals(1, x);
                    x++;
                    assertEquals(2, x);
                }
                """);

        assertEquals(Map.of(
                "testFlat_split_0", block("int x = 1;"),
                "testFlat_split_1", block("int x = 1; assertEquals(1, x); x++;")
        ), methodBodies(result.getValue1()));
    }

    @Test
    void statementsAfterTheLastAssertionFormOneMoreSplitTestCaseWhenKept() throws IOException {
        Pair<Path, Path> result = split(new ConfigBuilder().keepStatementsAfterLastAssertion(true).build(), """
                @Test
                public void testFlat() {
                    int x = 1;
                    assertEquals(1, x);
                    x++;
                }
                """);

        assertEquals(Map.of(
                "testFlat_split_0", block("int x = 1; assertEquals(1, x);"),
                "testFlat_split_1", block("int x = 1; assertEquals(1, x); x++;")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void eachStatementEndsASplitTestCaseWithStatementSplitStrategy() throws IOException {
        Pair<Path, Path> result = split(new ConfigBuilder().split(SplitStrategyType.STATEMENT).build(), """
                @Test
                public void testFlat() {
                    int x = 1;
                    x++;
                    assertEquals(2, x);
                }
                """);

        assertEquals(Map.of(
                "testFlat_split_0", block("int x = 1;"),
                "testFlat_split_1", block("int x = 1; x++;"),
                "testFlat_split_2", block("int x = 1; x++; assertEquals(2, x);")
        ), methodBodies(result.getValue0()));
    }

    /**
     * An assertion within the body of a loop is a split point: the split test case keeps the loop, with the body up to
     * the assertion.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "for (int i = 0; i < 2; i++) {        | }",
            "for (int v : new int[] {1, 2}) {     | }",
            "while (s < 2) {                      | }",
            "do {                                 | } while (s < 2);"
    })
    void assertionWithinTheBodyOfACompoundStatementIsASplitPoint(String header, String footer) throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testCompound() {
                    int s = 0;
                    %s
                        s++;
                        assertTrue(s > 0);
                    %s
                    assertNotNull("done");
                }
                """.formatted(header, footer));

        assertEquals(Map.of(
                "testCompound_split_0", block("int s = 0; %s s++; assertTrue(s > 0); %s".formatted(header, footer)),
                "testCompound_split_1", block("int s = 0; %s s++; assertTrue(s > 0); %s assertNotNull(\"done\");".formatted(header, footer))
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertionsWithinTheBranchesOfAnIfChainAreSplitPoints() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testIfChain() {
                    int x = 1;
                    if (x > 0) {
                        assertTrue(x > 0);
                    } else if (x < 0) {
                        assertTrue(x < 0);
                    } else {
                        assertEquals(0, x);
                    }
                    assertNotNull("done");
                }
                """);

        assertEquals(Map.of(
                "testIfChain_split_0", block("""
                        int x = 1;
                        if (x > 0) { assertTrue(x > 0); }
                        """),
                "testIfChain_split_1", block("""
                        int x = 1;
                        if (x > 0) { assertTrue(x > 0); } else if (x < 0) { assertTrue(x < 0); }
                        """),
                "testIfChain_split_2", block("""
                        int x = 1;
                        if (x > 0) { assertTrue(x > 0); } else if (x < 0) { assertTrue(x < 0); } else { assertEquals(0, x); }
                        """),
                "testIfChain_split_3", block("""
                        int x = 1;
                        if (x > 0) { assertTrue(x > 0); } else if (x < 0) { assertTrue(x < 0); } else { assertEquals(0, x); }
                        assertNotNull("done");
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertionWithinTheBlockOfALambdaArgumentIsASplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testLambda() {
                    int[] values = {1, 2};
                    java.util.Arrays.stream(values).forEach(v -> {
                        assertTrue(v > 0);
                    });
                    assertNotNull("done");
                }
                """);

        assertEquals(Map.of(
                "testLambda_split_0", block("""
                        int[] values = {1, 2};
                        java.util.Arrays.stream(values).forEach(v -> { assertTrue(v > 0); });
                        """),
                "testLambda_split_1", block("""
                        int[] values = {1, 2};
                        java.util.Arrays.stream(values).forEach(v -> { assertTrue(v > 0); });
                        assertNotNull("done");
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void statementsAfterTheSplitPointWithinALambdaBlockAreRemoved() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testLambda() {
                    int[] values = {1, 2};
                    java.util.Arrays.stream(values).forEach(v -> {
                        int w = v * 2;
                        assertTrue(w > 0);
                        System.out.println(w);
                        assertEquals(0, w % 2);
                    });
                }
                """);

        assertEquals(Map.of(
                "testLambda_split_0", block("int[] values = {1, 2}; java.util.Arrays.stream(values).forEach(v -> { int w = v * 2; assertTrue(w > 0); });"),
                "testLambda_split_1", block("int[] values = {1, 2}; java.util.Arrays.stream(values).forEach(v -> { int w = v * 2; assertTrue(w > 0); System.out.println(w); assertEquals(0, w % 2); });")
        ), methodBodies(result.getValue0()));
        assertEquals(Map.of(
                "testLambda_split_0", block("int[] values = {1, 2}; java.util.Arrays.stream(values).forEach(v -> { int w = v * 2; });"),
                "testLambda_split_1", block("int[] values = {1, 2}; java.util.Arrays.stream(values).forEach(v -> { int w = v * 2; assertTrue(w > 0); System.out.println(w); });")
        ), methodBodies(result.getValue1()));
    }

    @Test
    void assertionWithinANestedLambdaBlockIsASplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testNested() {
                    java.util.List<int[]> rows = java.util.List.of(new int[] {1});
                    rows.forEach(row -> {
                        java.util.Arrays.stream(row).forEach(v -> {
                            assertTrue(v > 0);
                            System.out.println(v);
                        });
                        System.out.println(row.length);
                    });
                }
                """);

        assertEquals(Map.of(
                "testNested_split_0", block("java.util.List<int[]> rows = java.util.List.of(new int[] {1}); rows.forEach(row -> { java.util.Arrays.stream(row).forEach(v -> { assertTrue(v > 0); }); });")
        ), methodBodies(result.getValue0()));
        assertEquals(Map.of(
                "testNested_split_0", block("java.util.List<int[]> rows = java.util.List.of(new int[] {1}); rows.forEach(row -> { java.util.Arrays.stream(row).forEach(v -> { }); });")
        ), methodBodies(result.getValue1()));
    }

    @Test
    void assertionsWithinTwoLambdaBlocksOfTheSameStatementAreNotSplitPoints() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testTwoLambdas() {
                    java.util.concurrent.CompletableFuture.runAsync(() -> { assertTrue(true); }).thenRun(() -> { assertFalse(false); });
                    assertNotNull("done");
                }
                """);

        assertEquals(Map.of(
                "testTwoLambdas_split_0", block("java.util.concurrent.CompletableFuture.runAsync(() -> { assertTrue(true); }).thenRun(() -> { assertFalse(false); }); assertNotNull(\"done\");")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertionWithinAnAnonymousClassIsNotASplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testAnonymous() {
                    Runnable check = new Runnable() {
                        public void run() {
                            assertTrue(true);
                        }
                    };
                    check.run();
                    assertNotNull(check);
                }
                """);

        assertEquals(Map.of(
                "testAnonymous_split_0", block("Runnable check = new Runnable() { public void run() { assertTrue(true); } }; check.run(); assertNotNull(check);")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertThrowsIsASplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testThrows() {
                    String s = "x";
                    NumberFormatException e = assertThrows(NumberFormatException.class, () -> Integer.parseInt(s));
                    assertNotNull(e.getMessage());
                }
                """);

        assertEquals(Map.of(
                "testThrows_split_0", block("""
                        String s = "x";
                        NumberFormatException e = assertThrows(NumberFormatException.class, () -> Integer.parseInt(s));
                        """),
                "testThrows_split_1", block("""
                        String s = "x";
                        NumberFormatException e = assertThrows(NumberFormatException.class, () -> Integer.parseInt(s));
                        assertNotNull(e.getMessage());
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void disabledTestCaseIsKeptUnchanged() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                @Disabled
                public void testDisabled() {
                    assertEquals(1, 1);
                    assertEquals(2, 2);
                }
                """);

        assertEquals(Map.of("testDisabled", block("assertEquals(1, 1); assertEquals(2, 2);")), methodBodies(result.getValue0()));
    }

    /**
     * An AssertJ chain contains an assertion ({@code assertThat}), but it is not a split point, so the number of split
     * test cases differs from the number of assertions.
     */
    @ParameterizedTest
    @CsvSource({"STRICT, 0", "LOOSE, 1"})
    void mismatchBetweenAssertionsAndSplitTestCasesDropsTheTestCaseOnlyWithStrictMatch(NumAssertionsMatchStrategyType numAssertionsMatch, int expectedSplitTestCases) throws IOException {
        Pair<Path, Path> result = split(new ConfigBuilder().numAssertionsMatch(numAssertionsMatch).build(), """
                @Test
                public void testChain() {
                    int x = 1;
                    assertThat(x).isEqualTo(1);
                    assertEquals(1, x);
                }

                private static Chain assertThat(int actual) {
                    return new Chain();
                }

                private static class Chain {
                    void isEqualTo(int expected) {}
                }
                """);

        assertEquals(expectedSplitTestCases, methodBodies(result.getValue0()).keySet().stream().filter(name -> name.startsWith("testChain_split_")).count());
    }

    @Test
    void statementAfterAnInnerLoopStaysInTheOuterLoop() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testNested() {
                    int s = 0;
                    for (int i = 0; i < 2; i++) {
                        for (int j = 0; j < 2; j++) {
                            s += j;
                        }
                        assertTrue(s >= 0);
                    }
                    assertEquals(2, s);
                }
                """);

        assertEquals(Map.of(
                "testNested_split_0", block("""
                        int s = 0;
                        for (int i = 0; i < 2; i++) { for (int j = 0; j < 2; j++) { s += j; } assertTrue(s >= 0); }
                        """),
                "testNested_split_1", block("""
                        int s = 0;
                        for (int i = 0; i < 2; i++) { for (int j = 0; j < 2; j++) { s += j; } assertTrue(s >= 0); }
                        assertEquals(2, s);
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertionWithinASynchronizedStatementIsASplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testSynchronized() {
                    int s = 0;
                    synchronized (this) {
                        s++;
                        assertTrue(s > 0);
                    }
                    assertNotNull("done");
                }
                """);

        assertEquals(Map.of(
                "testSynchronized_split_0", block("int s = 0; synchronized (this) { s++; assertTrue(s > 0); }"),
                "testSynchronized_split_1", block("int s = 0; synchronized (this) { s++; assertTrue(s > 0); } assertNotNull(\"done\");")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void disabledTestCaseWithFullyQualifiedAnnotationIsKeptUnchanged() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                @org.junit.jupiter.api.Disabled
                public void testDisabled() {
                    assertEquals(1, 1);
                    assertEquals(2, 2);
                }
                """);

        assertEquals(Map.of("testDisabled", block("assertEquals(1, 1); assertEquals(2, 2);")), methodBodies(result.getValue0()));
    }

    @Test
    void elseBranchStaysOnItsIfWhenTheThenBranchContainsAnotherIf() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testIfElse() {
                    int x = 1;
                    if (x > 0) {
                        if (x > 5) {
                            assertTrue(x > 5);
                        }
                    } else {
                        assertTrue(x <= 0);
                    }
                }
                """);

        assertEquals(Map.of(
                "testIfElse_split_0", block("int x = 1; if (x > 0) { if (x > 5) { assertTrue(x > 5); } }"),
                "testIfElse_split_1", block("int x = 1; if (x > 0) { if (x > 5) { assertTrue(x > 5); } } else { assertTrue(x <= 0); }")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void generatedAssertThrowsDeclarationIsASplitPointWithTheCommittedConfiguration() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.committedConfig(), """
                @Test
                public void testThrows() {
                    String s = "x";
                    NumberFormatException e = assertThrows(NumberFormatException.class, () -> Integer.parseInt(s), "should throw");
                    assertNotNull(e.getMessage());
                }
                """);

        assertEquals(List.of("testThrows_split_0", "testThrows_split_1"), List.copyOf(methodBodies(result.getValue0()).keySet()));
    }

    /**
     * A test case overriding a test case of the superclass keeps a stub with its name in the split test class (the
     * superclass test case is not run, and an abstract one is implemented); its split test cases, with other names,
     * override nothing (D33). The call to the superclass test case stays in the split test cases (D16: the branch
     * meant to handle it never ran).
     */
    @Test
    void overridingTestCaseIsSplitAndKeepsAStubWithItsName() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Override
                @Test
                public void testInherited() {
                    int x = 1;
                    super.testInherited();
                    assertEquals(1, x);
                    assertTrue(x > 0);
                }
                """);

        assertEquals(Map.of(
                "testInherited", block("System.out.println(\"Method Overriding!\");"),
                "testInherited_split_0", block("int x = 1; super.testInherited(); assertEquals(1, x);"),
                "testInherited_split_1", block("int x = 1; super.testInherited(); assertEquals(1, x); assertTrue(x > 0);")
        ), methodBodies(result.getValue0()));
        assertEquals(Map.of(
                "testInherited", List.of("Override", "Test"),
                "testInherited_split_0", List.of("Test"),
                "testInherited_split_1", List.of("Test")
        ), methodAnnotations(result.getValue0()));
        assertEquals(Map.of(
                "testInherited", List.of("Override", "Test"),
                "testInherited_split_0", List.of("Test"),
                "testInherited_split_1", List.of("Test")
        ), methodAnnotations(result.getValue1()));
    }

    /**
     * The stub the split writes (from {@code TestCaseSplitter.overrideStubBody}, the one statement written once) is the
     * stub {@code TestCaseSplitter.isOverrideStub} recognises (Step 56, rule (d), fix wave 2), in the split class and in
     * the prefix class, with the text it has always had; the split test cases are not stubs.
     */
    @Test
    void theStubTheSplitWritesIsTheStubTheTokensStageRecognises() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Override
                public void shouldInherit() {
                    int x = 1;
                    assertEquals(1, x);
                }
                """);

        for (Path file : List.of(result.getValue0(), result.getValue1())) {
            assertTrue(Files.readString(file).contains("""
                    public void shouldInherit() {
                            System.out.println("Method Overriding!");
                        }"""), Files.readString(file));
            CompilationUnit cu = StaticJavaParser.parse(file);
            assertTrue(TestCaseSplitter.isOverrideStub(cu.findFirst(MethodDeclaration.class,
                    method -> method.getNameAsString().equals("shouldInherit")).orElseThrow()), file.toString());
            assertFalse(TestCaseSplitter.isOverrideStub(cu.findFirst(MethodDeclaration.class,
                    method -> method.getNameAsString().equals("shouldInherit_split_0")).orElseThrow()), file.toString());
        }
    }

    /**
     * A test case annotated with {@code @Override} that is not {@code void} or has parameters is kept whole, in both
     * classes, with its name and its annotations; the other test cases are split as always.
     */
    @Test
    void anOverridingTestCaseThatIsNotVoidOrHasParametersIsKeptWhole() throws IOException {
        String setX = """
                @Override
                public void setX(int x) {
                    assertTrue(x > 0);
                    assertEquals(1, x);
                }
                """;
        String testValue = """
                @Override
                public int testValue() {
                    assertTrue(true);
                    return 1;
                }
                """;
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, setX + "\n" + testValue + """

                @Test
                public void t() {
                    assertEquals(1, 1);
                }
                """);

        for (Path file : List.of(result.getValue0(), result.getValue1())) {
            assertEquals(List.of("setX", "testValue", "t_split_0"), StaticJavaParser.parse(file)
                    .findAll(MethodDeclaration.class).stream().map(MethodDeclaration::getNameAsString).toList());
            assertEquals(StaticJavaParser.parseMethodDeclaration(setX).toString(), methodSource(file, "setX"));
            assertEquals(StaticJavaParser.parseMethodDeclaration(testValue).toString(), methodSource(file, "testValue"));
        }
    }

    @Test
    void testCaseWithFullyQualifiedTestAnnotationIsSplit() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @org.junit.jupiter.api.Test
                public void testQualified() {
                    assertEquals(1, 1);
                    assertEquals(2, 2);
                }
                """);

        assertEquals(List.of("testQualified_split_0", "testQualified_split_1"), List.copyOf(methodBodies(result.getValue0()).keySet()));
    }

    @Test
    void statementContainingAnAnonymousClassIsKeptAsItIs() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testAnonymous() {
                    Runnable task = new Runnable() {
                        @Override
                        public void run() {
                            System.out.println("run");
                        }
                    };
                    task.run();
                    assertNotNull(task);
                }
                """);

        assertEquals(Map.of(
                "testAnonymous_split_0", block("""
                        Runnable task = new Runnable() {
                            @Override
                            public void run() {
                                System.out.println("run");
                            }
                        };
                        task.run();
                        assertNotNull(task);
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void failAndAssertionsWithinATryStatementAreSplitPointsWithKeepTryCatch() throws IOException {
        Pair<Path, Path> result = split(new ConfigBuilder().tryCatchFinally(TryCatchFinallyStrategyType.KEEP_TRY_CATCH).build(), """
                @Test
                public void testKeep() {
                    String s = "x";
                    try {
                        Integer.parseInt(s);
                        fail("should throw");
                    } catch (NumberFormatException e) {
                        assertNotNull(e);
                    }
                }
                """);

        assertEquals(Map.of(
                "testKeep_split_0", block("""
                        String s = "x";
                        try { Integer.parseInt(s); fail("should throw"); } catch (NumberFormatException e) { }
                        """),
                "testKeep_split_1", block("""
                        String s = "x";
                        try { Integer.parseInt(s); fail("should throw"); } catch (NumberFormatException e) { assertNotNull(e); }
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void splitTestPrefixWithinALoopEndsBeforeTheSplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testLoop() {
                    int s = 0;
                    for (int i = 0; i < 2; i++) {
                        s++;
                        assertTrue(s > 0);
                        s++;
                    }
                    assertEquals(4, s);
                }
                """);

        assertEquals(Map.of(
                "testLoop_split_0", block("int s = 0; for (int i = 0; i < 2; i++) { s++; }"),
                "testLoop_split_1", block("int s = 0; for (int i = 0; i < 2; i++) { s++; assertTrue(s > 0); s++; }")
        ), methodBodies(result.getValue1()));
    }

    @Test
    void bodyOfACompoundStatementIsWrappedInABlock() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testNoBraces() {
                    int x = 1;
                    if (x > 0) assertTrue(x > 0);
                    for (int i = 0; i < 2; i++) x++;
                    assertEquals(3, x);
                }
                """);

        assertEquals(Map.of(
                "testNoBraces_split_0", block("int x = 1; if (x > 0) { assertTrue(x > 0); }"),
                "testNoBraces_split_1", block("int x = 1; if (x > 0) { assertTrue(x > 0); } for (int i = 0; i < 2; i++) { x++; } assertEquals(3, x);")
        ), methodBodies(result.getValue0()));
    }

    /**
     * Only the {@code then} branches are wrapped in blocks (the {@code else} branches are already a block and an
     * {@code else if}): the split test cases still follow the order of the source code.
     */
    @Test
    void singleStatementThenBranchFollowedByAnElseIsSplitInTheOrderOfTheSourceCode() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testNoBraces() {
                    int x = 1;
                    if (x > 0) assertTrue(x > 0); else { assertTrue(x <= 0); }
                    if (x > 5) assertTrue(x > 5); else if (x > 2) assertTrue(x > 2);
                    assertEquals(1, x);
                }
                """);

        String first = "int x = 1; if (x > 0) { assertTrue(x > 0); } else { assertTrue(x <= 0); }";
        assertEquals(Map.of(
                "testNoBraces_split_0", block("int x = 1; if (x > 0) { assertTrue(x > 0); }"),
                "testNoBraces_split_1", block(first),
                "testNoBraces_split_2", block(first + " if (x > 5) { assertTrue(x > 5); }"),
                "testNoBraces_split_3", block(first + " if (x > 5) { assertTrue(x > 5); } else if (x > 2) { assertTrue(x > 2); }"),
                "testNoBraces_split_4", block(first + " if (x > 5) { assertTrue(x > 5); } else if (x > 2) { assertTrue(x > 2); } assertEquals(1, x);")
        ), methodBodies(result.getValue0()));
        assertEquals(block("int x = 1; if (x > 0) { assertTrue(x > 0); } else { }"),
                methodBodies(result.getValue1()).get("testNoBraces_split_1"));
    }

    @Test
    void eachStatementWithinALoopEndsASplitTestCaseWithStatementSplitStrategy() throws IOException {
        Pair<Path, Path> result = split(new ConfigBuilder().split(SplitStrategyType.STATEMENT).build(), """
                @Test
                public void testLoop() {
                    int s = 0;
                    for (int i = 0; i < 2; i++) {
                        s += i;
                    }
                    assertEquals(1, s);
                }
                """);

        assertEquals(Map.of(
                "testLoop_split_0", block("int s = 0;"),
                "testLoop_split_1", block("int s = 0; for (int i = 0; i < 2; i++) { s += i; }"),
                "testLoop_split_2", block("int s = 0; for (int i = 0; i < 2; i++) { s += i; } assertEquals(1, s);")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void labelOfALoopStaysOnTheLoop() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testLabeledLoop() {
                    int s = 0;
                    outer:
                    for (int i = 0; i < 2; i++) {
                        for (int j = 0; j < 2; j++) {
                            if (j == 1) {
                                continue outer;
                            }
                            s++;
                        }
                    }
                    assertEquals(2, s);
                }
                """);

        assertEquals(Map.of(
                "testLabeledLoop_split_0", block("""
                        int s = 0;
                        outer:
                        for (int i = 0; i < 2; i++) {
                            for (int j = 0; j < 2; j++) {
                                if (j == 1) {
                                    continue outer;
                                }
                                s++;
                            }
                        }
                        assertEquals(2, s);
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertionsWithinTheEntriesOfASwitchAreSplitPoints() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testSwitch() {
                    int x = 1;
                    switch (x) {
                        case 1:
                            assertEquals(1, x);
                            break;
                        default:
                            fail("unexpected");
                    }
                    assertNotNull("done");
                }
                """);

        assertEquals(Map.of(
                "testSwitch_split_0", block("int x = 1; switch (x) { case 1: assertEquals(1, x); }"),
                "testSwitch_split_1", block("int x = 1; switch (x) { case 1: assertEquals(1, x); break; default: fail(\"unexpected\"); }"),
                "testSwitch_split_2", block("int x = 1; switch (x) { case 1: assertEquals(1, x); break; default: fail(\"unexpected\"); } assertNotNull(\"done\");")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void assertionThatIsTheBodyOfAnArrowSwitchEntryLeavesAnEmptyBlockInItsSplitTestPrefix() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testArrow() {
                    int x = 1;
                    switch (x) {
                        case 1 -> assertEquals(1, x);
                        default -> fail("unexpected");
                    }
                    assertNotNull("done");
                }
                """);

        assertEquals(Map.of(
                "testArrow_split_0", block("int x = 1; switch (x) { case 1 -> assertEquals(1, x); }"),
                "testArrow_split_1", block("int x = 1; switch (x) { case 1 -> assertEquals(1, x); default -> fail(\"unexpected\"); }"),
                "testArrow_split_2", block("int x = 1; switch (x) { case 1 -> assertEquals(1, x); default -> fail(\"unexpected\"); } assertNotNull(\"done\");")
        ), methodBodies(result.getValue0()));
        // An arrow entry without a body is not valid Java (the class of the split test prefixes could not be parsed
        // again, large run of December 2026): the entry is kept, with an empty block where the split point was
        assertEquals(Map.of(
                "testArrow_split_0", block("int x = 1; switch (x) { case 1 -> { } }"),
                "testArrow_split_1", block("int x = 1; switch (x) { case 1 -> assertEquals(1, x); default -> { } }"),
                "testArrow_split_2", block("int x = 1; switch (x) { case 1 -> assertEquals(1, x); default -> fail(\"unexpected\"); }")
        ), methodBodies(result.getValue1()));
    }

    @Test
    void assertionWithinTheBlockOfALambdaAssignedToAVariableIsASplitPoint() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testLambdaVariable() {
                    Runnable check = () -> {
                        assertTrue(true);
                    };
                    check.run();
                    assertNotNull(check);
                }
                """);

        assertEquals(Map.of(
                "testLambdaVariable_split_0", block("Runnable check = () -> { assertTrue(true); };"),
                "testLambdaVariable_split_1", block("Runnable check = () -> { assertTrue(true); }; check.run(); assertNotNull(check);")
        ), methodBodies(result.getValue0()));
    }

    @Test
    void splitWithinTheTryBlockOfATryFinallyKeepsAnEmptyFinallyBlockWithKeepTryCatch() throws IOException {
        Pair<Path, Path> result = split(new ConfigBuilder().tryCatchFinally(TryCatchFinallyStrategyType.KEEP_TRY_CATCH).build(), """
                @Test
                public void testKeep() {
                    StringBuilder sb = new StringBuilder();
                    try {
                        sb.append("a");
                        assertEquals("a", sb.toString());
                    } finally {
                        sb.setLength(0);
                    }
                }
                """);

        assertEquals(Map.of(
                "testKeep_split_0", block("""
                        StringBuilder sb = new StringBuilder();
                        try { sb.append("a"); assertEquals("a", sb.toString()); } finally { }
                        """)
        ), methodBodies(result.getValue0()));
    }

    @Test
    void testCaseThatCannotBeSplitIsSavedInTheErrorReport() throws IOException {
        split(new ConfigBuilder().numAssertionsMatch(NumAssertionsMatchStrategyType.STRICT).build(), """
                @Test
                public void testChain() {
                    int x = 1;
                    assertThat(x).isEqualTo(1);
                    assertEquals(1, x);
                }

                @Test
                public void testSplit() {
                    assertEquals(1, 1);
                }

                private static Chain assertThat(int actual) {
                    return new Chain();
                }

                private static class Chain {
                    void isEqualTo(int expected) {}
                }
                """);

        Path errorFile = repo.output.resolve("error/split/repo/src/test/java/com/acme/ShapesTest_SplitTest.java");
        assertTrue(Files.exists(errorFile), "Expected error file " + errorFile);
        assertEquals(List.of("testChain"), StaticJavaParser.parse(errorFile).findAll(MethodDeclaration.class).stream()
                .filter(method -> method.getAnnotationByName("Test").isPresent())
                .map(MethodDeclaration::getNameAsString)
                .toList());
    }

    /**
     * The comments not attached to a statement (followed by an empty line) are kept only if they precede the split
     * point: the following ones belong to the code removed after it.
     */
    @Test
    void commentsAfterTheSplitPointAreRemoved() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, """
                @Test
                public void testComments() {
                    int x = 1;
                    // before the first assertion

                    assertEquals(1, x);
                    // after the first assertion

                    x++;
                    assertEquals(2, x);
                }
                """);

        String splitTestCase = methodSource(result.getValue0(), "testComments_split_0");
        assertTrue(splitTestCase.contains("// before the first assertion"), splitTestCase);
        assertFalse(splitTestCase.contains("// after the first assertion"), splitTestCase);
        String prefix = methodSource(result.getValue1(), "testComments_split_0");
        assertTrue(prefix.contains("// before the first assertion"), prefix);
        assertFalse(prefix.contains("// after the first assertion"), prefix);
        assertTrue(methodSource(result.getValue0(), "testComments_split_1").contains("// after the first assertion"));
    }

    /**
     * The members of a test class with set-up and tear-down methods that also carry {@code @Override} (design item 28):
     * {@code tearDown} holds an assertion; {@code setUpTest} has neither an assertion nor {@code test} in its name (the
     * check of the name is the case-sensitive {@code contains("test")}: its {@code Test} never counted), so before item 28
     * it was an auxiliary method, not a test case; an overriding test case without test annotation, an overriding helper,
     * and a test case with a second, set-up annotation.
     */
    static final String LIFECYCLE_MEMBERS = """
            boolean closed;
            int x;

            @Test
            void a() {
                assertEquals(1, x);
            }

            /** Checks that the resource is closed. */
            @AfterEach
            @Override
            public void tearDown() {
                assertTrue(closed);
            }

            @BeforeEach
            @Override
            public void setUpTest() {
                x = 1;
            }

            @Override
            public void testInherited() {
                assertEquals(1, x);
            }

            @Override
            public void helper() {
                x = 2;
            }

            @Test
            @BeforeEach
            void odd() {
                assertTrue(true);
            }
            """;

    /**
     * Design item 28: a method with a life-cycle annotation ({@code @BeforeEach}, {@code @AfterEach}, …) and no test
     * annotation is a set-up or tear-down method, whatever its other annotations ({@code @Override}), its name and its
     * body; a test annotation is still asked first. Before, {@code @Override} was asked before the set-up and tear-down
     * annotations: {@code tearDown}, which holds an assertion, was a test case, and {@code setUpTest} an auxiliary method.
     */
    @Test
    void aSetUpOrTearDownMethodIsNeverATestCase() {
        List<MethodDeclaration> methods = StaticJavaParser.parse("class ShapesTest {\n" + LIFECYCLE_MEMBERS + "\n}")
                .findAll(MethodDeclaration.class);

        Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> distribution =
                TestUtils.distributeMethods(methods);

        assertEquals(List.of("a", "testInherited", "odd"),
                distribution.getValue0().stream().map(MethodDeclaration::getNameAsString).toList());
        assertEquals(Set.of("tearDown()", "setUpTest()"), distribution.getValue1().keySet());
        assertEquals(Set.of("helper()"), distribution.getValue2().keySet());
        Map<String, Boolean> isTestCase = new TreeMap<>();
        for (MethodDeclaration method : methods) {
            isTestCase.put(method.getNameAsString(), TestUtils.isTestCase(method));
        }
        assertEquals(Map.of("a", true, "tearDown", false, "setUpTest", false, "testInherited", true, "helper", false,
                "odd", true), isTestCase);
    }

    /**
     * Design item 28 with the life-cycle annotations of JUnit 4: {@code @Before @Override setUp()} and
     * {@code @After @Override tearDown()}, which holds an assertion, are a set-up and a tear-down method, not test cases.
     * Before item 28, {@code @Override} was asked first: {@code tearDown} was a test case (by its assertion) and
     * {@code setUp} an auxiliary method.
     */
    @Test
    void aJUnit4SetUpOrTearDownMethodWithOverrideIsNeverATestCase() {
        List<MethodDeclaration> methods = StaticJavaParser.parse("""
                import org.junit.After;
                import org.junit.Before;
                import org.junit.Test;

                import static org.junit.Assert.*;

                public class ShapesTest extends BaseTest {
                    boolean closed;
                    int x;

                    @Before
                    @Override
                    public void setUp() {
                        x = 1;
                    }

                    @After
                    @Override
                    public void tearDown() {
                        assertTrue(closed);
                    }

                    @Test
                    public void value() {
                        assertEquals(1, x);
                    }
                }
                """).findAll(MethodDeclaration.class);

        Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> distribution =
                TestUtils.distributeMethods(methods);

        assertEquals(List.of("value"), distribution.getValue0().stream().map(MethodDeclaration::getNameAsString).toList());
        assertEquals(Set.of("setUp()", "tearDown()"), distribution.getValue1().keySet());
        assertEquals(Set.of(), distribution.getValue2().keySet());
        Map<String, Boolean> isTestCase = new TreeMap<>();
        for (MethodDeclaration method : methods) {
            isTestCase.put(method.getNameAsString(), TestUtils.isTestCase(method));
        }
        assertEquals(Map.of("setUp", false, "tearDown", false, "value", true), isTestCase);
    }

    /**
     * Design item 28: {@code @BeforeEach @Override testSetup()} has the lower-case {@code test} in its name, so before
     * item 28 it was taken for an overriding test case by its name, although it holds no assertion; it is a set-up method
     * now.
     */
    @Test
    void aSetUpMethodWithTestInItsNameIsNoTestCase() {
        List<MethodDeclaration> methods = StaticJavaParser.parse("""
                class ShapesTest {
                    int x;

                    @BeforeEach
                    @Override
                    public void testSetup() {
                        x = 1;
                    }

                    @Test
                    void a() {
                        assertEquals(1, x);
                    }
                }
                """).findAll(MethodDeclaration.class);

        Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> distribution =
                TestUtils.distributeMethods(methods);

        assertEquals(List.of("a"), distribution.getValue0().stream().map(MethodDeclaration::getNameAsString).toList());
        assertEquals(Set.of("testSetup()"), distribution.getValue1().keySet());
        assertEquals(Set.of(), distribution.getValue2().keySet());
        Map<String, Boolean> isTestCase = new TreeMap<>();
        for (MethodDeclaration method : methods) {
            isTestCase.put(method.getNameAsString(), TestUtils.isTestCase(method));
        }
        assertEquals(Map.of("testSetup", false, "a", true), isTestCase);
    }

    /**
     * Design item 28, in the split: a set-up or tear-down method annotated with {@code @Override} is kept as it is in the
     * split class and in the prefix class (no split copy, no stub); the test cases are split as always. Before,
     * {@code tearDown} was split as a test case (druid's {@code RunAllFullyWidgetTest.tearDown()}).
     */
    @Test
    void aSetUpOrTearDownMethodWithOverrideIsNotSplit() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, LIFECYCLE_MEMBERS);

        CompilationUnit members = StaticJavaParser.parse("class ShapesTest {\n" + LIFECYCLE_MEMBERS + "\n}");
        String tearDown = methodSource(members, "tearDown");
        String setUpTest = methodSource(members, "setUpTest");
        for (Path file : List.of(result.getValue0(), result.getValue1())) {
            assertEquals(List.of("tearDown", "setUpTest", "helper", "a_split_0", "testInherited", "testInherited_split_0",
                    "odd_split_0"), StaticJavaParser.parse(file).findAll(MethodDeclaration.class).stream()
                    .map(MethodDeclaration::getNameAsString).toList(), file.toString());
            assertEquals(tearDown, methodSource(file, "tearDown"), file.toString());
            assertEquals(setUpTest, methodSource(file, "setUpTest"), file.toString());
        }
    }

    /**
     * The members of a test class with overriding test cases (no test annotation) that carry another JUnit annotation,
     * which is not a life-cycle annotation (design item 28, ruling on Task 26): they are classified as before item 28.
     */
    static final String OVERRIDE_WITH_OTHER_JUNIT_ANNOTATIONS = """
            int x;

            @Override
            @Tag("slow")
            public void testTagged() {
                assertEquals(1, x);
            }

            @Override
            @DisplayName("named")
            public void testNamed() {
                assertEquals(1, x);
            }

            @Override
            @Disabled
            public void testOff() {
                assertEquals(1, x);
            }
            """;

    /**
     * Design item 28 concerns the eight life-cycle annotations only: an overriding method with another JUnit annotation
     * that is not a test annotation ({@code @Tag}, {@code @DisplayName}, {@code @Disabled}) is classified as before
     * (commit 100ac696): a test case by {@code @Override} and its name. {@code testOff} is an ignored test case: a test
     * case that the split keeps as it is and the census does not list. With the first version of item 28 (every JUnit
     * annotation that is not a test annotation), the three were set-up or tear-down methods.
     */
    @Test
    void anOverridingTestCaseWithAnotherJUnitAnnotationIsATestCaseAsBefore() {
        List<MethodDeclaration> methods = StaticJavaParser.parse("class ShapesTest {\n" + OVERRIDE_WITH_OTHER_JUNIT_ANNOTATIONS + "\n}")
                .findAll(MethodDeclaration.class);

        Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> distribution =
                TestUtils.distributeMethods(methods);

        assertEquals(List.of("testTagged", "testNamed", "testOff"),
                distribution.getValue0().stream().map(MethodDeclaration::getNameAsString).toList());
        assertEquals(Set.of(), distribution.getValue1().keySet());
        assertEquals(Set.of(), distribution.getValue2().keySet());
        Map<String, Boolean> isTestCase = new TreeMap<>();
        Map<String, TestCaseSplitter.Treatment> treatments = new TreeMap<>();
        for (MethodDeclaration method : methods) {
            isTestCase.put(method.getNameAsString(), TestUtils.isTestCase(method));
            treatments.put(method.getNameAsString(), TestCaseSplitter.treatmentOf(method));
        }
        assertEquals(Map.of("testTagged", true, "testNamed", true, "testOff", true), isTestCase);
        assertEquals(Map.of("testTagged", TestCaseSplitter.Treatment.SPLIT, "testNamed", TestCaseSplitter.Treatment.SPLIT,
                "testOff", TestCaseSplitter.Treatment.IGNORED), treatments);
    }

    /**
     * The same in the split, as before item 28: {@code testTagged} and {@code testNamed} are split, each with the stub of
     * an overriding test case; the ignored {@code testOff} is kept as it is.
     */
    @Test
    void anOverridingTestCaseWithAnotherJUnitAnnotationIsSplitAsBefore() throws IOException {
        Pair<Path, Path> result = split(FixtureRepo.CONFIG, OVERRIDE_WITH_OTHER_JUNIT_ANNOTATIONS);

        String testOff = methodSource(StaticJavaParser.parse("class ShapesTest {\n" + OVERRIDE_WITH_OTHER_JUNIT_ANNOTATIONS + "\n}"),
                "testOff");
        for (Path file : List.of(result.getValue0(), result.getValue1())) {
            CompilationUnit cu = StaticJavaParser.parse(file);
            assertEquals(List.of("testTagged", "testTagged_split_0", "testNamed", "testNamed_split_0", "testOff"),
                    cu.findAll(MethodDeclaration.class).stream().map(MethodDeclaration::getNameAsString).toList(), file.toString());
            assertTrue(TestCaseSplitter.isOverrideStub(cu.findFirst(MethodDeclaration.class,
                    method -> method.getNameAsString().equals("testTagged")).orElseThrow()), file.toString());
            assertTrue(TestCaseSplitter.isOverrideStub(cu.findFirst(MethodDeclaration.class,
                    method -> method.getNameAsString().equals("testNamed")).orElseThrow()), file.toString());
            assertEquals(testOff, methodSource(file, "testOff"), file.toString());
        }
    }

    /** The source of a method of a parsed class. */
    private static String methodSource(CompilationUnit cu, String methodName) {
        return cu.findFirst(MethodDeclaration.class, m -> m.getNameAsString().equals(methodName)).orElseThrow().toString();
    }

    /**
     * Splits a normalized JUnit 5 test class {@code com.acme.ShapesTest_NormalizedTest} whose members are the given
     * source, and returns the paths to the split test class and to the split test prefix class.
     */
    private Pair<Path, Path> split(OraclesDatasetConfig config, String members) throws IOException {
        Path normalizedFile = repo.writeTestClass("com/acme/ShapesTest_NormalizedTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class ShapesTest_NormalizedTest {
                %s
                }
                """.formatted(members));
        return assertDoesNotThrow(() -> TestUtils.splitTest(config, repo.root, normalizedFile, repo.output));
    }

    private static BlockStmt block(String statements) {
        return StaticJavaParser.parseBlock("{" + statements + "}");
    }

    /** Returns the source code of a method of the class in the given file. */
    private static String methodSource(Path javaFile, String methodName) throws IOException {
        return StaticJavaParser.parse(javaFile).findFirst(MethodDeclaration.class, m -> m.getNameAsString().equals(methodName))
                .orElseThrow(() -> new AssertionError("Method " + methodName + " not found in " + javaFile))
                .toString();
    }

    /** Returns the bodies of the methods of the test class in the given file (auxiliary methods excluded). */
    private static Map<String, BlockStmt> methodBodies(Path javaFile) throws IOException {
        assertTrue(Files.exists(javaFile), "Expected split file " + javaFile);
        CompilationUnit cu = StaticJavaParser.parse(javaFile);
        Map<String, BlockStmt> bodies = new LinkedHashMap<>();
        for (MethodDeclaration method : cu.findAll(MethodDeclaration.class)) {
            if (isTestMethod(method)) {
                bodies.put(method.getNameAsString(), method.getBody().orElseThrow());
            }
        }
        return bodies;
    }

    /** Returns the simple names of the annotations of the test methods of the class in the given file. */
    private static Map<String, List<String>> methodAnnotations(Path javaFile) throws IOException {
        Map<String, List<String>> annotations = new LinkedHashMap<>();
        for (MethodDeclaration method : StaticJavaParser.parse(javaFile).findAll(MethodDeclaration.class)) {
            if (isTestMethod(method)) {
                annotations.put(method.getNameAsString(), method.getAnnotations().stream().map(a -> a.getName().getIdentifier()).toList());
            }
        }
        return annotations;
    }

    private static boolean isTestMethod(MethodDeclaration method) {
        return method.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals("Test"));
    }

    @Test
    void renameTestClassIsTheRenamingOfTheSplit() {
        String name = "CalcTest_NormalizedTest";
        NamingConvention split = NamingConvention.TEST_SPLIT_CLASS;

        assertEquals("CalcTest_SplitTest.three()", TestUtils.renameTestClass("CalcTest_NormalizedTest.three()", name, split));
        assertEquals("new CalcTest_SplitTest()", TestUtils.renameTestClass("new CalcTest_NormalizedTest()", name, split));
        assertEquals("OtherCalcTest_NormalizedTest.x()", TestUtils.renameTestClass("OtherCalcTest_NormalizedTest.x()", name, split));
        // the name after a dot is not renamed: the behaviour of the split
        assertEquals("com.acme.CalcTest_NormalizedTest.x()", TestUtils.renameTestClass("com.acme.CalcTest_NormalizedTest.x()", name, split));
    }

    private static final String NORMALIZED = "CalcTest_NormalizedTest";

    private static String rename(String text) {
        return TestUtils.renameTestClass(text, NORMALIZED, NamingConvention.TEST_SPLIT_CLASS);
    }

    @Test
    void aNameInsideAStringLiteralIsNotRenamed() {
        assertEquals("load(\"CalcTest_NormalizedTest.json\"); CalcTest_SplitTest.x();",
                rename("load(\"CalcTest_NormalizedTest.json\"); CalcTest_NormalizedTest.x();"));
        assertEquals("load(\"\"\"\n CalcTest_NormalizedTest.json\n\"\"\"); CalcTest_SplitTest.x();",
                rename("load(\"\"\"\n CalcTest_NormalizedTest.json\n\"\"\"); CalcTest_NormalizedTest.x();"));
        assertEquals("f('\"'); load(\"CalcTest_NormalizedTest\"); CalcTest_SplitTest.x();",
                rename("f('\"'); load(\"CalcTest_NormalizedTest\"); CalcTest_NormalizedTest.x();"));
    }

    @Test
    void aNameInsideACommentIsNotRenamed() {
        assertEquals("a(); // CalcTest_NormalizedTest\nCalcTest_SplitTest.x();",
                rename("a(); // CalcTest_NormalizedTest\nCalcTest_NormalizedTest.x();"));
        assertEquals("a(/* CalcTest_NormalizedTest */); CalcTest_SplitTest.x();",
                rename("a(/* CalcTest_NormalizedTest */); CalcTest_NormalizedTest.x();"));
        assertEquals("/** See {@link CalcTest_NormalizedTest} */\nCalcTest_SplitTest.x();",
                rename("/** See {@link CalcTest_NormalizedTest} */\nCalcTest_NormalizedTest.x();"));
    }

    @Test
    void aNameIsRenamedWhateverFollowsIt() {
        for (String shape : new String[]{"Consumer<%s> c", "%s[] a", "%s<T> g", "(%s) o", "%s::m",
                "x instanceof %s", "y = %s"}) {
            assertEquals(shape.formatted("CalcTest_SplitTest"), rename(shape.formatted(NORMALIZED)), shape);
        }
    }

    @Test
    void onlyAWholeIdentifierIsRenamed() {
        for (String text : new String[]{"OtherCalcTest_NormalizedTest.x()", "My_CalcTest_NormalizedTest.x()",
                "CalcTest_NormalizedTestHelper.x()", "com.acme.CalcTest_NormalizedTest.x()"}) {
            assertEquals(text, rename(text), text);
        }
    }

    @Test
    void aNameWithADollarIsRenamedLiterally() {
        assertEquals("Calc$Test_SplitTest.x(); Calc$Test_SplitTest y;",
                TestUtils.renameTestClass("Calc$Test_NormalizedTest.x(); Calc$Test_NormalizedTest y;",
                        "Calc$Test_NormalizedTest", NamingConvention.TEST_SPLIT_CLASS));
    }

    @Test
    void theNormalizedSplitAndPrefixClassesKeepTheNameInAStringAndRenameItInAGenericType() throws IOException {
        Path original = repo.writeTestClass("com/acme/CalcTest.java", """
                package com.acme;

                import java.util.function.Consumer;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    @Test
                    public void testLoad() {
                        Consumer<CalcTest> c = null;
                        String s = "CalcTest.json";
                        assertEquals("CalcTest.json", s);
                    }
                }
                """);
        repo.refreshParser();

        Path normalizedFile = TestUtils.normalizeTest(FixtureRepo.CONFIG, repo.root, original, repo.output,
                java.util.Optional.empty()).getValue0();
        Pair<Path, Path> result = assertDoesNotThrow(
                () -> TestUtils.splitTest(FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output));

        String normalized = Files.readString(normalizedFile);
        String split = Files.readString(result.getValue0());
        String prefix = Files.readString(result.getValue1());
        for (String text : List.of(normalized, split, prefix)) {
            assertTrue(text.contains("\"CalcTest.json\""), text);
            for (String renamed : List.of("CalcTest_NormalizedTest.json", "CalcTest_SplitTest.json",
                    "CalcTest_SplitTestPrefix.json")) {
                assertFalse(text.contains(renamed), text);
            }
        }
        assertTrue(normalized.contains("Consumer<CalcTest_NormalizedTest>"), normalized);
        assertTrue(split.contains("Consumer<CalcTest_SplitTest>"), split);
        assertTrue(prefix.contains("Consumer<CalcTest_SplitTestPrefix>"), prefix);
    }

    /**
     * A test class with every text whose line endings the printer writes: the Javadoc of the class and of a method, a
     * block comment, a line comment, a text block, two test cases (the normalization inlines the helper).
     */
    private static final String LINE_ENDINGS_TEST = """
            package com.acme;

            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.*;

            /**
             * The tests of the line endings.
             */
            public class EndingsTest {
                /**
                 * Doubles a value.
                 */
                private int twice(int v) {
                    /* a block
                       comment */
                    return 2 * v;
                }

                @Test
                public void testTwice() {
                    // a line comment
                    int value = twice(2);
                    assertEquals(4, value);
                    assertTrue(value > 0);
                }

                @Test
                public void testText() {
                    String text = \"""
                            first
                              second
                            \""";
                    assertNotNull(text);
                    assertEquals(2, text.lines().count());
                }
            }
            """;

    /**
     * The number of characters JavaParser 3.28.2 asks first from the reader that counts the line endings
     * ({@code LineEndingProcessingProvider.read}, called by {@code AbstractCharStream.fillBuff} with the size of its
     * buffer, {@code AbstractCharStream.DEFAULT_BUF_SIZE}, at the start of every parse). The reader forgets the previous
     * character at each call, so a CRLF whose CR is its last character is counted as a CR and a LF, not as a CRLF.
     */
    private static final int FIRST_READ = 4096;

    /**
     * The files generated from a source with CRLF line endings (design item A1 of 2026-12-16): the normalized class,
     * the split class and the prefix class hold no carriage return, and they are, byte for byte, the files generated
     * from the same source with LF line endings; so is every other Java file the stages write (the reports). Before,
     * they had the line endings JavaParser detected in the text it read, CRLF for this source.
     */
    @Test
    void theFilesGeneratedFromASourceWithCrlfLineEndingsHaveLfLineEndings() throws IOException {
        String crlf = LINE_ENDINGS_TEST.replace("\n", "\r\n");
        assertTrue(crlf.length() < FIRST_READ, "the source is read at once: " + crlf.length());

        GeneratedFiles fromLf = generatedFiles(tempDir.resolve("lf"), LINE_ENDINGS_TEST, LineSeparator.LF);
        GeneratedFiles fromCrlf = generatedFiles(tempDir.resolve("crlf"), crlf, LineSeparator.CRLF);

        fromCrlf.assertNoCarriageReturn();
        assertEquals(fromLf.texts(), fromCrlf.texts());
    }

    /**
     * The same for a source whose text puts a CR at the last character of the first read of JavaParser
     * ({@link #FIRST_READ}): JavaParser takes its line endings as mixed (checked first, so that the fixture keeps
     * hitting the boundary), and the generated files are again the files of the source with LF line endings. Before,
     * the printer then wrote the line separator of the platform, so the line endings of a generated file depended on
     * where the reads fell in the text.
     */
    @Test
    void theFilesGeneratedFromASourceWithCrlfLineEndingsDoNotDependOnWhereJavaParserReadsTheText() throws IOException {
        String crlf = withCarriageReturnAtTheEndOfTheFirstRead();
        assertEquals('\r', crlf.charAt(FIRST_READ - 1));
        assertEquals('\n', crlf.charAt(FIRST_READ));

        GeneratedFiles fromLf = generatedFiles(tempDir.resolve("lf"), crlf.replace("\r\n", "\n"), LineSeparator.LF);
        GeneratedFiles fromCrlf = generatedFiles(tempDir.resolve("crlf"), crlf, LineSeparator.MIXED);

        fromCrlf.assertNoCarriageReturn();
        assertEquals(fromLf.texts(), fromCrlf.texts());
    }

    /**
     * {@link #LINE_ENDINGS_TEST} with CRLF line endings and a field whose line ends with a CR at index
     * {@code FIRST_READ - 1}, followed by its LF at index {@code FIRST_READ}.
     */
    private static String withCarriageReturnAtTheEndOfTheFirstRead() {
        String classLine = "public class EndingsTest {\n";
        int fieldStart = LINE_ENDINGS_TEST.indexOf(classLine) + classLine.length();
        String head = LINE_ENDINGS_TEST.substring(0, fieldStart).replace("\n", "\r\n");
        String declaration = "    private static final String PADDING = \"";
        String end = "\";";
        int padding = FIRST_READ - 1 - head.length() - declaration.length() - end.length();
        return head + declaration + "x".repeat(padding) + end + "\r\n"
                + LINE_ENDINGS_TEST.substring(fieldStart).replace("\n", "\r\n");
    }

    /**
     * The texts of the Java files generated by the normalization and the split of a test class: the normalized, split
     * and prefix classes written into the repository, then every Java file written into the output folder (the
     * copies and the reports), by path relative to it.
     */
    private record GeneratedFiles(Map<String, String> texts) {
        void assertNoCarriageReturn() {
            assertTrue(texts.size() >= 5, texts.keySet().toString());
            texts.forEach((name, text) -> assertEquals(-1, text.indexOf('\r'), name));
        }
    }

    /**
     * Normalizes and splits the test class {@code com.acme.EndingsTest} with the given source in a repository of its
     * own under the given folder; the line endings JavaParser detects in the source are checked first.
     */
    private static GeneratedFiles generatedFiles(Path folder, String source, LineSeparator detected) throws IOException {
        FixtureRepo own = new FixtureRepo(folder);
        Path original = own.writeTestClass("com/acme/EndingsTest.java", source);
        own.refreshParser();
        assertEquals(detected, JavaParserUtils.getCompilationUnit(original).getData(Node.LINE_SEPARATOR_KEY));

        Path normalizedFile = TestUtils.normalizeTest(FixtureRepo.CONFIG, own.root, original, own.output, Optional.empty()).getValue0();
        own.refreshParser();
        Pair<Path, Path> split = TestUtils.splitTest(FixtureRepo.CONFIG, own.root, normalizedFile, own.output);

        Map<String, String> texts = new LinkedHashMap<>();
        for (Path file : List.of(normalizedFile, split.getValue0(), split.getValue1())) {
            texts.put(own.root.relativize(file).toString(), Files.readString(file));
        }
        try (Stream<Path> files = Files.walk(own.output)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                texts.put(own.output.relativize(file).toString(), Files.readString(file));
            }
        }
        return new GeneratedFiles(texts);
    }
}
