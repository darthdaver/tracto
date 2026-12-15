package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import org.javatuples.Pair;
import org.javatuples.Triplet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.preprocessing.components.Callable;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazz;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the records the oracles stage writes about the methods of the test class of a datapoint (design item 25): the
 * class record ({@code testCases}, {@code setupTearDownMethods}, {@code auxiliaryMethods}) and the {@code invokedMethods}
 * of the test prefix. A test method, and a method or constructor of the test class (or of a type nested in it) that
 * holds an assertion, is written without its body and without its Javadoc; every other component of its record is the
 * one of before. Each test runs the three phases of the dataset generation (normalization, splitting, datapoints) on
 * the test class {@code com.acme.CalcTest}, without a selection: the rule is one of the datapoints.
 */
class OwnTestClassRecordsTest {

    private static final String FOCAL_CLASS = """
            package com.acme;

            public class Calc {
                public int add(int a, int b) {
                    return a + b;
                }
            }
            """;

    private static final String LISTENER = """
            package com.acme;

            public interface Listener {
                void onValue(int v);

                void shouldSub();
            }
            """;

    /**
     * Two tests, the second calling the first (absent from the split class: only its split copies are there), a disabled
     * test (kept whole by the split), the hook left whole and three helpers; two helpers and a set-up method with an
     * assertion, a helper and a set-up method without; a test whose test annotation is commented out; two nested classes
     * with a method {@code probe(int)} each that holds an assertion (records that differ only by their bodies), one with
     * a constructor that holds an assertion; an overriding test case without {@code test} in its name, whose stub the
     * split leaves in the split class. The helper {@code check} is called as a statement: the normalization copies its
     * body, and the copy is an oracle of the second test.
     */
    private static final String TEST_CLASS = """
            package com.acme;

            import org.junit.jupiter.api.BeforeEach;
            import org.junit.jupiter.api.Disabled;
            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.*;

            public class CalcTest implements Listener {
                private Calc calc;

                /** Creates the calculator. */
                @BeforeEach
                public void setUp() {
                    calc = new Calc();
                }

                /** Checks the calculator. */
                @BeforeEach
                public void checkSetUp() {
                    assertNotNull(calc);
                }

                /** Doubles a value. */
                private int twice(int x) {
                    return x * 2;
                }

                /** Checks a sum. */
                private void check(int y) {
                    assertEquals(4, y);
                }

                /** Verifies a value. */
                private boolean verify(int x) {
                    assertTrue(x > 0);
                    return true;
                }

                /** The old version of the first test. */
                // @Test
                public void testOld() {
                    int r = calc.add(1, 2);
                    assertEquals(3, r);
                }

                /** The hook of the listener. */
                @Override
                public void onValue(int v) {
                    assertEquals(5, v);
                }

                /** Subtracts. */
                @Override
                public void shouldSub() {
                    int z = calc.add(1, 1);
                    assertEquals(2, z);
                }

                static class Small {
                    /** Creates a small one. */
                    Small() {
                        assertNotNull(this);
                    }

                    boolean probe(int v) {
                        assertTrue(v > 1);
                        return true;
                    }
                }

                static class Large {
                    boolean probe(int v) {
                        assertTrue(v < 100);
                        return true;
                    }
                }

                /** Adds two numbers. */
                @Test
                public void testFirst() {
                    int r = calc.add(1, 2);
                    assertEquals(3, r);
                }

                /** Disabled. */
                @Test
                @Disabled
                public void testOff() {
                    assertEquals(7, calc.add(3, 4));
                }

                /** Adds with the helpers. */
                @Test
                public void testSecond() {
                    testFirst();
                    testOff();
                    onValue(5);
                    int y = twice(2);
                    check(y);
                    boolean ok = verify(y);
                    boolean small = new Small().probe(y);
                    boolean large = new Large().probe(y);
                    int sum = calc.add(2, 2);
                    assertEquals(4, sum);
                }
            }
            """;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private FixtureRepo repo;
    /** The split class file of the fixture, once generated. */
    private Path splitFile;

    @BeforeEach
    void setUp() throws IOException {
        repo = new FixtureRepo(tempDir);
    }

    @Test
    void everyTestCaseOfTheClassRecordHasNoBodyAndNoJavadocAndKeepsTheRest() throws IOException {
        TestClazz testClass = generate().testClass();

        List<Callable> testCases = testClass.testCases();
        assertEquals(List.of("onValue", "shouldSub_split_0", "testFirst_split_0", "testOff", "testSecond_split_0", "testSecond_split_1"),
                testCases.stream().map(Callable::identifier).toList());
        assertEquals(List.of("public void onValue(int v)", "public void shouldSub_split_0()", "public void testFirst_split_0()",
                        "public void testOff()", "public void testSecond_split_0()", "public void testSecond_split_1()"),
                testCases.stream().map(Callable::signature).toList());
        for (Callable record : testCases) {
            assertNull(record.body(), record.identifier());
            assertEquals("", record.javadoc(), record.identifier());
        }
        // Nothing else changes: each record is the full record of its method without its body and its Javadoc
        Map<String, Callable> full = fullRecords(TestUtils.distributeMethods(splitClass().getMethods()).getValue0());
        for (Callable record : testCases) {
            Callable before = full.get(record.signature());
            assertNotNull(before.body(), record.identifier());
            assertEquals(TestUtils.withoutBody(before), record, record.identifier());
        }
        assertFalse(full.get("public void testFirst_split_0()").javadoc().isEmpty(), "the Javadoc existed");
    }

    @Test
    void theHelpersAndTheSetUpMethodsThatHoldAnAssertionHaveNoBody() throws IOException {
        TestClazz testClass = generate().testClass();

        Map<String, Callable> setUp = byIdentifier(testClass.setupTearDownMethods());
        Map<String, Callable> auxiliary = byIdentifier(testClass.auxiliaryMethods());
        assertEquals(List.of("checkSetUp", "setUp"), setUp.keySet().stream().sorted().toList());
        assertEquals(List.of("check", "shouldSub", "testOld", "twice", "verify"), auxiliary.keySet().stream().sorted().toList());
        // Without body and Javadoc: the set-up method and the helpers with an assertion, the test whose test annotation is
        // commented out, the stub the split leaves for the overriding test case (a test method of the split class)
        for (Callable record : List.of(setUp.get("checkSetUp"), auxiliary.get("check"), auxiliary.get("verify"),
                auxiliary.get("testOld"), auxiliary.get("shouldSub"))) {
            assertNull(record.body(), record.identifier());
            assertEquals("", record.javadoc(), record.identifier());
        }
        // The stub is recognised by its record: @Override, void, no parameter, no body
        Callable stub = auxiliary.get("shouldSub");
        assertEquals(List.of("@Override"), stub.annotations());
        assertTrue(stub.returnType().isVoid());
        assertEquals(List.of(), stub.parameters());
        // With body and Javadoc, as before: the set-up method and the helper without assertion
        assertEquals("public void setUp(){\n    calc = new Calc();\n}", setUp.get("setUp").body());
        assertTrue(setUp.get("setUp").javadoc().contains("Creates the calculator."), setUp.get("setUp").javadoc());
        assertEquals("private int twice(int x){\n    return x * 2;\n}", auxiliary.get("twice").body());
        assertTrue(auxiliary.get("twice").javadoc().contains("Doubles a value."), auxiliary.get("twice").javadoc());
        // Nothing else changes
        Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> methods =
                TestUtils.distributeMethods(splitClass().getMethods());
        List<MethodDeclaration> others = new ArrayList<>(methods.getValue1().values());
        others.addAll(methods.getValue2().values());
        Map<String, Callable> full = fullRecords(others);
        for (Callable record : testClass.setupTearDownMethods().stream().collect(() -> new ArrayList<Callable>(testClass.auxiliaryMethods()),
                ArrayList::add, ArrayList::addAll)) {
            Callable before = full.get(record.signature());
            assertNotNull(before.body(), record.identifier());
            assertEquals(record.body() == null ? TestUtils.withoutBody(before) : before, record, record.identifier());
        }
    }

    @Test
    void theInvokedMethodsOfTheTestClassThatAreTestsOrHoldAnAssertionHaveNoBody() throws IOException {
        OracleDatapoint second = datapoint(generate(), "testSecond_split_1");

        List<Callable> invoked = second.testPrefix().invokedMethods();
        // The first test is not in the split class (its split copies are): the call is not resolved, as before
        assertTrue(invoked.stream().noneMatch(r -> r.identifier().startsWith("testFirst")), invoked.toString());
        Map<String, List<Callable>> byName = invoked.stream().collect(Collectors.groupingBy(Callable::identifier));
        // Without body and Javadoc: the disabled test, the hook left whole, the helper with an assertion, the methods and
        // the constructor of the nested classes that hold an assertion
        for (String name : List.of("testOff", "onValue", "verify", "probe", "Small")) {
            assertTrue(byName.containsKey(name), name + " in " + invoked);
            for (Callable record : byName.get(name)) {
                assertNull(record.body(), name);
                assertEquals("", record.javadoc(), name);
            }
        }
        assertEquals("public void testOff()", byName.get("testOff").get(0).signature());
        assertEquals("private boolean verify(int x)", byName.get("verify").get(0).signature());
        assertEquals("Small()", byName.get("Small").get(0).signature());
        // With body, as before: the helper without assertion, the method of the focal class
        assertEquals("private int twice(int x){\n    return x * 2;\n}", byName.get("twice").get(0).body());
        assertTrue(byName.get("twice").get(0).javadoc().contains("Doubles a value."));
        assertEquals("public int add(int a, int b){\n    return a + b;\n}", byName.get("add").get(0).body());
        // The bodies are hidden after the removal of the duplicates: the two methods probe(int) of the nested classes,
        // which differed only by their bodies, stay two records, in the order of before
        assertEquals(2, byName.get("probe").size(), invoked.toString());
        assertEquals(byName.get("probe").get(0), byName.get("probe").get(1));
        assertEquals(List.of("testOff", "onValue", "twice", "verify", "probe", "Small", "probe", "Large", "add"),
                invoked.stream().map(Callable::identifier).toList());
    }

    /**
     * A call qualified with the name of the package reaches the original test class (the split renames no name after a
     * dot): {@code new com.acme.CalcTest().testFirst()} resolves to the test method of the original class, a node of the
     * tree of the original class (the split class has only the split copies of {@code testFirst}), which the set of the
     * hidden bodies of the split class does not hold: it is judged there ({@code TestClassScope.bodyIsHidden}). Its
     * record has no body and no Javadoc. The focal method that {@code processInvokedMethods} returns (the last method
     * resolved in the test class or the focal class, here that test method) is the record after the hiding: nothing
     * writes it today, a later writer would show the body.
     */
    @Test
    void aMethodOfAnotherFormOfTheTestClassIsJudgedInItsOwnTreeAndTheFocalMethodIsTheRecordAfterTheHiding() throws IOException {
        Path focalFile = repo.root.resolve("src/main/java/com/acme/Calc.java");
        OracleDatapoint second = datapoint(generate(TEST_CLASS.replace("int sum = calc.add(2, 2);",
                "int sum = calc.add(2, 2);\n        new com.acme.CalcTest().testFirst();")), "testSecond_split_1");

        List<Callable> testFirst = second.testPrefix().invokedMethods().stream().filter(r -> r.identifier().equals("testFirst")).toList();
        assertEquals(1, testFirst.size(), second.testPrefix().invokedMethods().toString());
        assertEquals("public void testFirst()", testFirst.get(0).signature());
        assertNull(testFirst.get(0).body());
        assertEquals("", testFirst.get(0).javadoc());
        // The focal method returned with the invoked methods of the test prefix
        TypeDeclaration<?> splitClass = splitClass();
        MethodDeclaration testCase = splitClass.getMethodsByName("testSecond_split_1").get(0);
        TypeDeclaration<?> focalClass = JavaParserUtils.getCompilationUnit(focalFile).getPrimaryType().orElseThrow();
        Pair<Callable, List<Callable>> invoked = TestUtils.processInvokedMethods(repo.root.resolve("src/main/java"), focalClass,
                splitClass, testCase, new HashMap<>(), FixtureRepo.CONFIG, TestUtils.hiddenBodies(splitClass));
        assertEquals("testFirst", invoked.getValue0().identifier(), invoked.toString());
        assertNull(invoked.getValue0().body());
        assertEquals("", invoked.getValue0().javadoc());
        assertTrue(invoked.getValue1().contains(invoked.getValue0()), invoked.toString());
    }

    /**
     * The methods of a type nested in the test class called by a test prefix (controller's ruling A on Task 22): the
     * oracles stage never splits them, so a method that overrides with {@code @Override} only and has {@code test} in its
     * name ({@code testStep}, {@code runTest}) is a helper, written with its body; one that holds an assertion
     * ({@code run}) is written without body; an annotated test method ({@code inner}) is written without body, as every
     * invoked test method.
     */
    @Test
    void theMethodsOfANestedTypeAreHiddenOnlyWhenTheyAreAnnotatedTestsOrHoldAnAssertion() throws IOException {
        OracleDatapoint second = datapoint(generate(TEST_CLASS
                .replace("    /** Adds two numbers. */", NESTED_STEPS + "    /** Adds two numbers. */")
                .replace("int sum = calc.add(2, 2);", "Steps steps = new Steps();\n        steps.runTest();\n        steps.testStep();\n"
                        + "        steps.run();\n        steps.inner();\n        int sum = calc.add(2, 2);")), "testSecond_split_1");

        Map<String, List<Callable>> byName = second.testPrefix().invokedMethods().stream().collect(Collectors.groupingBy(Callable::identifier));
        for (String helper : List.of("runTest", "testStep")) {
            assertEquals(1, byName.getOrDefault(helper, List.of()).size(), helper + " in " + byName.keySet());
            assertEquals("public void " + helper + "(){\n    counter++;\n}", byName.get(helper).get(0).body(), helper);
            assertTrue(byName.get(helper).get(0).javadoc().contains("Counts."), helper);
        }
        for (String hidden : List.of("run", "inner")) {
            assertEquals(1, byName.getOrDefault(hidden, List.of()).size(), hidden + " in " + byName.keySet());
            assertNull(byName.get(hidden).get(0).body(), hidden);
            assertEquals("", byName.get(hidden).get(0).javadoc(), hidden);
        }
    }

    /** A nested class with methods that override ({@code runTest}, {@code testStep}, {@code run}) and a test method. */
    private static final String NESTED_STEPS = """
                interface Check {
                    void runTest();

                    void testStep();
                }

                static class Steps implements Runnable, Check {
                    int counter;

                    /** Counts. */
                    @Override
                    public void runTest() {
                        counter++;
                    }

                    /** Counts. */
                    @Override
                    public void testStep() {
                        counter++;
                    }

                    /** Checks the count. */
                    @Override
                    public void run() {
                        assertEquals(1, counter);
                    }

                    /** A test inside. */
                    @Test
                    void inner() {
                        assertEquals(1, 1);
                    }
                }

            """;

    @Test
    void noDatapointShowsTheTextOfItsTargetInTheRecordsOfItsTestClass() throws IOException {
        TestClazzDatapoints<OracleDatapoint> generated = generate();

        assertEquals(List.of("onValue", "shouldSub_split_0", "testFirst_split_0", "testSecond_split_0", "testSecond_split_1"),
                generated.datapoints().stream().map(d -> d.testPrefix().identifier()).toList());
        // The copy of the helper check is the target of the first datapoint of the second test
        assertEquals("assertEquals(4, y);", datapoint(generated, "testSecond_split_0").target());
        List<String> classRecordTexts = texts(MAPPER.valueToTree(generated.testClass()));
        for (OracleDatapoint datapoint : generated.datapoints()) {
            String target = withoutWhiteSpace(datapoint.target());
            String assertion = target.endsWith(";") ? target.substring(0, target.length() - 1) : target;
            List<String> shown = new ArrayList<>(classRecordTexts);
            shown.addAll(texts(MAPPER.valueToTree(datapoint.testPrefix().invokedMethods())));
            for (String text : shown) {
                assertFalse(withoutWhiteSpace(text).contains(assertion),
                        datapoint.testPrefix().identifier() + ": the target " + datapoint.target() + " is in " + text);
            }
        }
    }

    @Test
    void aRecordWithoutBodyKeepsEveryOtherComponent() {
        Callable invoked = new Callable("inner", List.of(), List.of(), "void inner()", List.of(), List.of(), null, "", null, null);
        Callable record = new Callable("check", List.of("@Deprecated"), List.of("private"), "private void check(int x) throws E",
                List.of("E"), List.of(new Callable.Parameter("x", null)), null, "/** Checks. */", "private void check(int x){}",
                List.of(invoked));

        Callable hidden = TestUtils.withoutBody(record);

        assertEquals(new Callable("check", List.of("@Deprecated"), List.of("private"), "private void check(int x) throws E",
                List.of("E"), List.of(new Callable.Parameter("x", null)), null, "", null, List.of(invoked)), hidden);
    }

    /**
     * A record without body text (a default constructor, an implicit member of a record or an enum: its body is empty or
     * null) is left as it is, its Javadoc included: the hiding applies to a body that exists (controller's ruling B on
     * Task 22).
     */
    @Test
    void aRecordWithoutBodyTextIsLeftAsItIs() {
        Callable empty = new Callable("Large", List.of(), List.of(), "Large()", List.of(), List.of(), null, "/** A text. */", "", List.of());
        Callable none = new Callable("left", List.of(), List.of(), "public int left()", List.of(), List.of(), null, "/** A text. */", null, List.of());

        assertSame(empty, TestUtils.withoutBody(empty));
        assertSame(none, TestUtils.withoutBody(none));
    }

    // ------------------------------------------------------------------------------------------- helpers

    /**
     * Writes the focal class, the listener and the test class, then normalizes, splits and processes the test class as
     * the dataset generation does (without a selection).
     */
    private TestClazzDatapoints<OracleDatapoint> generate() throws IOException {
        return generate(TEST_CLASS);
    }

    /** The same with the given test class {@code com.acme.CalcTest}. */
    private TestClazzDatapoints<OracleDatapoint> generate(String testClassSource) throws IOException {
        Path focalFile = repo.writeSourceClass("com/acme/Calc.java", FOCAL_CLASS);
        repo.writeSourceClass("com/acme/Listener.java", LISTENER);
        Path testFile = repo.writeTestClass("com/acme/CalcTest.java", testClassSource);
        repo.refreshParser();
        Path normalizedFile = TestUtils.normalizeTest(FixtureRepo.CONFIG, repo.root, testFile, repo.output, Optional.empty()).getValue0();
        repo.refreshParser();
        Pair<Path, Path> splitFiles = TestUtils.splitTest(FixtureRepo.CONFIG, repo.root, normalizedFile, repo.output);
        repo.refreshParser();
        splitFile = splitFiles.getValue0();
        return TestUtils.processSplitTestClass(FixtureRepo.CONFIG, splitFiles.getValue0(), splitFiles.getValue1(), focalFile, repo.root)
                .getValue0();
    }

    /** The split class of the fixture, parsed again from its file. */
    private TypeDeclaration<?> splitClass() throws IOException {
        return JavaParserUtils.getCompilationUnit(splitFile).getPrimaryType().orElseThrow();
    }

    /** The records the builder makes of the given methods of the split class, with their bodies, by signature. */
    private Map<String, Callable> fullRecords(List<MethodDeclaration> methods) throws IOException {
        TypeDeclaration<?> splitClass = splitClass();
        Map<String, Callable> records = new HashMap<>();
        for (MethodDeclaration method : methods) {
            Callable record = TestUtils.processCallable(splitClass, method, null);
            records.put(record.signature(), record);
        }
        return records;
    }

    private static Map<String, Callable> byIdentifier(List<Callable> records) {
        return records.stream().collect(Collectors.toMap(Callable::identifier, Function.identity()));
    }

    private static OracleDatapoint datapoint(TestClazzDatapoints<OracleDatapoint> generated, String identifier) {
        return generated.datapoints().stream().filter(d -> d.testPrefix().identifier().equals(identifier)).findFirst()
                .orElseThrow(() -> new AssertionError("No datapoint " + identifier));
    }

    /** Every string of a JSON tree. */
    private static List<String> texts(JsonNode node) {
        List<String> texts = new ArrayList<>();
        if (node.isTextual()) {
            texts.add(node.asText());
        }
        node.elements().forEachRemaining(child -> texts.addAll(texts(child)));
        return texts;
    }

    private static String withoutWhiteSpace(String text) {
        return text.replaceAll("\\s+", "");
    }
}
