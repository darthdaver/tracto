package star.tracto.preprocessing.utils;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.stmt.BlockStmt;
import org.javatuples.Pair;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        Path normalizedFile = repo.writeTestClass("com/acme/LabeledTestSTARNormalizedTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class LabeledTestSTARNormalizedTest {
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

        Path errorFile = repo.output.resolve("error/split/repo/src/test/java/com/acme/ShapesTestSTARSplitTest.java");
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
     * Splits a normalized JUnit 5 test class {@code com.acme.ShapesTestSTARNormalizedTest} whose members are the given
     * source, and returns the paths to the split test class and to the split test prefix class.
     */
    private Pair<Path, Path> split(OraclesDatasetConfig config, String members) throws IOException {
        Path normalizedFile = repo.writeTestClass("com/acme/ShapesTestSTARNormalizedTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Disabled;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class ShapesTestSTARNormalizedTest {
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
        String name = "CalcTestSTARNormalizedTest";
        NamingConvention split = NamingConvention.TEST_SPLIT_CLASS;

        assertEquals("CalcTestSTARSplitTest.three()", TestUtils.renameTestClass("CalcTestSTARNormalizedTest.three()", name, split));
        assertEquals("new CalcTestSTARSplitTest()", TestUtils.renameTestClass("new CalcTestSTARNormalizedTest()", name, split));
        assertEquals("OtherCalcTestSTARNormalizedTest.x()", TestUtils.renameTestClass("OtherCalcTestSTARNormalizedTest.x()", name, split));
        // the name after a dot is not renamed: the behaviour of the split
        assertEquals("com.acme.CalcTestSTARNormalizedTest.x()", TestUtils.renameTestClass("com.acme.CalcTestSTARNormalizedTest.x()", name, split));
    }

    private static final String NORMALIZED = "CalcTestSTARNormalizedTest";

    private static String rename(String text) {
        return TestUtils.renameTestClass(text, NORMALIZED, NamingConvention.TEST_SPLIT_CLASS);
    }

    @Test
    void aNameInsideAStringLiteralIsNotRenamed() {
        assertEquals("load(\"CalcTestSTARNormalizedTest.json\"); CalcTestSTARSplitTest.x();",
                rename("load(\"CalcTestSTARNormalizedTest.json\"); CalcTestSTARNormalizedTest.x();"));
        assertEquals("load(\"\"\"\n CalcTestSTARNormalizedTest.json\n\"\"\"); CalcTestSTARSplitTest.x();",
                rename("load(\"\"\"\n CalcTestSTARNormalizedTest.json\n\"\"\"); CalcTestSTARNormalizedTest.x();"));
        assertEquals("f('\"'); load(\"CalcTestSTARNormalizedTest\"); CalcTestSTARSplitTest.x();",
                rename("f('\"'); load(\"CalcTestSTARNormalizedTest\"); CalcTestSTARNormalizedTest.x();"));
    }

    @Test
    void aNameInsideACommentIsNotRenamed() {
        assertEquals("a(); // CalcTestSTARNormalizedTest\nCalcTestSTARSplitTest.x();",
                rename("a(); // CalcTestSTARNormalizedTest\nCalcTestSTARNormalizedTest.x();"));
        assertEquals("a(/* CalcTestSTARNormalizedTest */); CalcTestSTARSplitTest.x();",
                rename("a(/* CalcTestSTARNormalizedTest */); CalcTestSTARNormalizedTest.x();"));
        assertEquals("/** See {@link CalcTestSTARNormalizedTest} */\nCalcTestSTARSplitTest.x();",
                rename("/** See {@link CalcTestSTARNormalizedTest} */\nCalcTestSTARNormalizedTest.x();"));
    }

    @Test
    void aNameIsRenamedWhateverFollowsIt() {
        for (String shape : new String[]{"Consumer<%s> c", "%s[] a", "%s<T> g", "(%s) o", "%s::m",
                "x instanceof %s", "y = %s"}) {
            assertEquals(shape.formatted("CalcTestSTARSplitTest"), rename(shape.formatted(NORMALIZED)), shape);
        }
    }

    @Test
    void onlyAWholeIdentifierIsRenamed() {
        for (String text : new String[]{"OtherCalcTestSTARNormalizedTest.x()", "My_CalcTestSTARNormalizedTest.x()",
                "CalcTestSTARNormalizedTestHelper.x()", "com.acme.CalcTestSTARNormalizedTest.x()"}) {
            assertEquals(text, rename(text), text);
        }
    }

    @Test
    void aNameWithADollarIsRenamedLiterally() {
        assertEquals("Calc$TestSTARSplitTest.x(); Calc$TestSTARSplitTest y;",
                TestUtils.renameTestClass("Calc$TestSTARNormalizedTest.x(); Calc$TestSTARNormalizedTest y;",
                        "Calc$TestSTARNormalizedTest", NamingConvention.TEST_SPLIT_CLASS));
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
            for (String renamed : List.of("CalcTestSTARNormalizedTest.json", "CalcTestSTARSplitTest.json",
                    "CalcTestSTARSplitTestPrefix.json")) {
                assertFalse(text.contains(renamed), text);
            }
        }
        assertTrue(normalized.contains("Consumer<CalcTestSTARNormalizedTest>"), normalized);
        assertTrue(split.contains("Consumer<CalcTestSTARSplitTest>"), split);
        assertTrue(prefix.contains("Consumer<CalcTestSTARSplitTestPrefix>"), prefix);
    }
}
