package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.github.javaparser.StaticJavaParser;
import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import star.tracto.data.enums.AssertionStrategyType;
import star.tracto.data.enums.SplitStrategyType;
import star.tracto.data.enums.TargetStrategyType;
import star.tracto.data.enums.TryCatchFinallyStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.lsp.antlr4.Antlr4Utils;
import star.tracto.preprocessing.components.Assignment;
import star.tracto.preprocessing.components.Callable;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the generation of the oracles datapoints ({@code TestUtils.processSplitTestClass}). Each test runs the three
 * phases of the dataset generation (normalization, splitting, datapoints) on a test class of the focal class
 * {@code com.acme.Calc}.
 */
class TestUtilsDatapointsTest {

    private static final String FOCAL_CLASS = """
            package com.acme;

            public class Calc {
                private int total;

                public int add(int a, int b) {
                    return a + b;
                }

                public void accumulate(int value) {
                    total += value;
                }

                public int total() {
                    return total;
                }
            }
            """;

    private static final String LISTENER = """
            package com.acme;

            public interface Listener {
                void on(int value);
            }
            """;

    private static final String TEST_ADD = """
            @Test
            public void testAdd() {
                Calc calc = new Calc();
                int sum = calc.add(1, 2);
                assertEquals(3, sum);
                calc.accumulate(sum);
                Assertions.assertEquals(3, calc.total());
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
    void eachAssertionIsATargetMaskedInItsTestPrefix() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, TEST_ADD);

        assertEquals(List.of("testAdd_split_0", "testAdd_split_1"), datapoints.stream().map(d -> d.testPrefix().identifier()).toList());
        assertEquals("assertEquals(3, sum);", datapoints.get(0).target());
        assertEquals("{ Calc calc = new Calc(); int sum = calc.add(1, 2); /*<MASK_PLACEHOLDER>*/ }", prefixBody(datapoints.get(0)));
        // The qualifier of the assertion is removed from the target
        assertEquals("assertEquals(3, calc.total());", datapoints.get(1).target());
        assertEquals("{ Calc calc = new Calc(); int sum = calc.add(1, 2); assertEquals(3, sum); calc.accumulate(sum); /*<MASK_PLACEHOLDER>*/ }",
                prefixBody(datapoints.get(1)));
    }

    @Test
    void keptAssertionStaysInTheTestPrefix() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(new ConfigBuilder().assertion(AssertionStrategyType.KEEP).build(), TEST_ADD);

        assertEquals("assertEquals(3, sum);", datapoints.get(0).target());
        assertEquals("{ Calc calc = new Calc(); int sum = calc.add(1, 2); assertEquals(3, sum); }", prefixBody(datapoints.get(0)));
    }

    @Test
    void removedAssertionLeavesNoPlaceholderInTheTestPrefix() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(new ConfigBuilder().assertion(AssertionStrategyType.REMOVE).build(), TEST_ADD);

        assertEquals("assertEquals(3, sum);", datapoints.get(0).target());
        assertEquals("{ Calc calc = new Calc(); int sum = calc.add(1, 2); }", prefixBody(datapoints.get(0)));
    }

    @Test
    void assertionWithinALoopIsMaskedWithinTheLoop() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testLoop() {
                    Calc calc = new Calc();
                    for (int i = 0; i < 2; i++) {
                        calc.accumulate(i);
                        assertTrue(calc.total() >= 0);
                    }
                }
                """);

        assertEquals(1, datapoints.size());
        assertEquals("assertTrue(calc.total() >= 0);", datapoints.get(0).target());
        assertEquals("{ Calc calc = new Calc(); for (int i = 0; i < 2; i++) { calc.accumulate(i); /*<MASK_PLACEHOLDER>*/ } }", prefixBody(datapoints.get(0)));
    }

    @Test
    void statementsThatAreNotAssertionsGetTheNoAssertionTargetWithStatementSplit() throws IOException {
        OraclesDatasetConfig config = new ConfigBuilder().split(SplitStrategyType.STATEMENT).build();

        List<OracleDatapoint> datapoints = datapoints(config, """
                @Test
                public void testAccumulate() {
                    Calc calc = new Calc();
                    calc.accumulate(1);
                    assertEquals(1, calc.total());
                }
                """);

        assertEquals(List.of("<NO_ASSERTION>", "<NO_ASSERTION>", "assertEquals(1, calc.total());"),
                datapoints.stream().map(OracleDatapoint::target).toList());
    }

    @Test
    void eachStatementIsATargetWithStatementSplitAndStatementTarget() throws IOException {
        OraclesDatasetConfig config = new ConfigBuilder().split(SplitStrategyType.STATEMENT).target(TargetStrategyType.STATEMENT).build();

        List<OracleDatapoint> datapoints = datapoints(config, """
                @Test
                public void testAccumulate() {
                    Calc calc = new Calc();
                    calc.accumulate(1);
                    assertEquals(1, calc.total());
                }
                """);

        assertEquals(List.of("Calc calc = new Calc();", "calc.accumulate(1);", "assertEquals(1, calc.total());"),
                datapoints.stream().map(OracleDatapoint::target).toList());
    }

    /**
     * A compound statement without statements within it is one split point: its target is the statement, not its
     * empty body.
     */
    @Test
    void emptyLoopIsATargetWithStatementSplitAndStatementTarget() throws IOException {
        OraclesDatasetConfig config = new ConfigBuilder().split(SplitStrategyType.STATEMENT).target(TargetStrategyType.STATEMENT).build();

        List<OracleDatapoint> datapoints = datapoints(config, """
                @Test
                public void testLoop() {
                    Calc calc = new Calc();
                    for (int i = 0; i < calc.total(); i++) {
                    }
                }
                """);

        assertEquals(List.of("Calc calc = new Calc();", "for (int i = 0; i < calc.total(); i++) {\n}"),
                datapoints.stream().map(OracleDatapoint::target).toList());
    }

    @Test
    void testPrefixListsTheMethodsOfTheFocalClassInvokedBeforeTheTarget() throws IOException {
        TestClazzDatapoints<OracleDatapoint> testClassDatapoints = testClassDatapoints(FixtureRepo.CONFIG, TEST_ADD);

        assertEquals("Calc", testClassDatapoints.focalClass().identifier());
        assertEquals("CalcTest_SplitTest", testClassDatapoints.testClass().identifier());
        List<OracleDatapoint> datapoints = testClassDatapoints.datapoints();
        assertEquals(List.of("Calc", "add"), invokedMethodNames(datapoints.get(0)));
        assertEquals(List.of("Calc", "add", "accumulate"), invokedMethodNames(datapoints.get(1)));
    }

    @Test
    void testPrefixListsTheMethodsOfGenericProjectClassesThatUseTheirTypeParameters() throws IOException {
        repo.writeSourceClass("com/acme/Box.java", """
                package com.acme;

                public class Box<T> {
                    private T content;

                    public void put(T content) {
                        this.content = content;
                    }

                    public T get() {
                        return content;
                    }
                }
                """);

        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testBox() {
                    Calc calc = new Calc();
                    Box<Calc> box = new Box<>();
                    box.put(calc);
                    assertEquals(3, box.get().add(1, 2));
                }
                """);

        assertEquals(List.of("Calc", "Box", "put"), invokedMethodNames(datapoints.get(0)));
        assertEquals("T", datapoints.get(0).testPrefix().invokedMethods().get(2).parameters().get(0).type().identifier());
    }

    @Test
    void callWithAPrimitiveArrayArgumentToAnOverloadedMethodIsAnInvokedMethod() throws IOException {
        // JavaParser 3.28.x finds the call of count ambiguous (JavaParser issue 4991): before the workaround, the
        // MethodAmbiguityException stopped the matching of the whole test prefix
        repo.writeSourceClass("com/acme/Bytes.java", """
                package com.acme;

                public class Bytes {
                    public static int count(byte[] values) { return values.length; }
                    public static int count(int[] values) { return values.length; }
                    public static int count(long[] values) { return values.length; }
                }
                """);

        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testCount() {
                    Calc calc = new Calc();
                    byte[] data = {1, 2};
                    int count = Bytes.count(data);
                    calc.accumulate(count);
                    assertEquals(2, calc.total());
                }
                """);

        assertEquals(List.of("Calc", "count", "accumulate"), invokedMethodNames(datapoints.get(0)));
        assertEquals("public static int count(byte[] values)", datapoints.get(0).testPrefix().invokedMethods().get(1).signature());
    }

    @Test
    void constructorOfAnAnonymousClassOfAnInterfaceIsNamedAfterTheInterface() throws IOException {
        // An interface has no constructor: JavaParser gives the anonymous class a default one, named after the class,
        // which it names Anonymous-<UUID.randomUUID()>, a new name each time it builds the class (Step 52); named after
        // the qualified name of the interface (Step 53)
        repo.writeSourceClass("com/acme/Listener.java", LISTENER);

        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testListener() {
                    Calc calc = new Calc();
                    Listener listener = new Listener() {
                        public void on(int value) {
                        }
                    };
                    listener.on(1);
                    assertEquals(0, calc.total());
                }
                """);

        Callable constructor = datapoints.get(0).testPrefix().invokedMethods().get(1);
        assertEquals(List.of("Calc", "Anonymous-com.acme.Listener", "on"), invokedMethodNames(datapoints.get(0)));
        assertEquals("Anonymous-com.acme.Listener()", constructor.signature());
        assertEquals(List.of(), constructor.parameters());
    }

    @Test
    void constructorOfAnAnonymousClassOfANestedGenericInterfaceIsNamedAfterItsQualifiedName() throws IOException {
        // the canonical name, as Java accepts it in the source (dots, not the $ of the binary name), without the type
        // arguments, whatever the source writes (Events.Handler<String>)
        repo.writeSourceClass("com/acme/Events.java", """
                package com.acme;

                public class Events {
                    public interface Handler<T> {
                        void handle(T event);
                    }
                }
                """);

        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testHandler() {
                    Calc calc = new Calc();
                    Events.Handler<String> handler = new Events.Handler<String>() {
                        public void handle(String event) {
                        }
                    };
                    calc.accumulate(1);
                    assertEquals(1, calc.total());
                }
                """);

        assertEquals(List.of("Calc", "Anonymous-com.acme.Events.Handler", "accumulate"), invokedMethodNames(datapoints.get(0)));
        assertEquals("Anonymous-com.acme.Events.Handler()", datapoints.get(0).testPrefix().invokedMethods().get(1).signature());
    }

    @Test
    void constructorsOfAnonymousClassesOfTwoInterfacesWithTheSameSimpleNameAreTwoInvokedMethods() throws IOException {
        // the qualified names tell them apart (with the simple name they were one entry)
        repo.writeSourceClass("com/acme/Events.java", """
                package com.acme;

                public class Events {
                    public interface Handler {
                        void handle(String event);
                    }
                }
                """);
        repo.writeSourceClass("com/acme/Jobs.java", """
                package com.acme;

                public class Jobs {
                    public interface Handler {
                        void handle(int job);
                    }
                }
                """);

        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testHandlers() {
                    Calc calc = new Calc();
                    Events.Handler events = new Events.Handler() {
                        public void handle(String event) {
                        }
                    };
                    Jobs.Handler jobs = new Jobs.Handler() {
                        public void handle(int job) {
                        }
                    };
                    calc.accumulate(1);
                    assertEquals(1, calc.total());
                }
                """);

        assertEquals(List.of("Calc", "Anonymous-com.acme.Events.Handler", "Anonymous-com.acme.Jobs.Handler", "accumulate"),
                invokedMethodNames(datapoints.get(0)));
    }

    @Test
    void constructorOfAnAnonymousClassOfALocalInterfaceIsNamedAsWritten() throws IOException {
        // a local interface (or one nested in a local class) has no qualified name in Java: the name as written, the
        // only one Java accepts (JavaParser's qualified name com.acme.CalcTest.Local is not valid Java)
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testLocal() {
                    interface Local {
                        void on(int value);
                    }
                    class Holder {
                        interface Nested {
                            void on(int value);
                        }
                    }
                    Calc calc = new Calc();
                    Local local = new Local() {
                        public void on(int value) {
                        }
                    };
                    Holder.Nested nested = new Holder.Nested() {
                        public void on(int value) {
                        }
                    };
                    calc.accumulate(1);
                    assertEquals(1, calc.total());
                }
                """);

        assertEquals(List.of("Calc", "Anonymous-Local", "Anonymous-Holder.Nested", "accumulate"), invokedMethodNames(datapoints.get(0)));
    }

    @Test
    void constructorsOfTwoAnonymousClassesOfTheSameInterfaceAreOneInvokedMethod() throws IOException {
        // the two entries are equal, and the invoked methods of a prefix are listed once
        repo.writeSourceClass("com/acme/Listener.java", LISTENER);

        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testListeners() {
                    Calc calc = new Calc();
                    Listener first = new Listener() {
                        public void on(int value) {
                        }
                    };
                    Listener second = new Listener() {
                        int count;

                        public void on(int value) {
                        }
                    };
                    second.on(1);
                    assertEquals(0, calc.total());
                }
                """);

        assertEquals(List.of("Calc", "Anonymous-com.acme.Listener", "on"), invokedMethodNames(datapoints.get(0)));
    }

    @Test
    void constructorOfAnAnonymousSubclassIsTheConstructorOfTheClass() throws IOException {
        // JavaParser resolves the creation of an anonymous subclass to the constructor of the class: kept as it is
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testSubclass() {
                    Calc calc = new Calc() {
                        public int total() {
                            return 0;
                        }
                    };
                    calc.accumulate(1);
                    assertEquals(0, calc.total());
                }
                """);

        assertEquals(List.of("Calc", "accumulate"), invokedMethodNames(datapoints.get(0)));
        assertEquals("Calc()", datapoints.get(0).testPrefix().invokedMethods().get(0).signature());
    }

    @Test
    void testCaseWithARecordPatternProducesItsDatapoint() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                record Pair(int a, int b) {}

                @Test
                public void testPair() {
                    Calc calc = new Calc();
                    Object pair = new Pair(1, 2);
                    if (pair instanceof Pair(int a, int b)) {
                        assertEquals(3, calc.add(a, b));
                    }
                }
                """);

        assertEquals(List.of("assertEquals(3, calc.add(a, b));"), datapoints.stream().map(OracleDatapoint::target).toList());
        assertEquals("{ Calc calc = new Calc(); Object pair = new Pair(1, 2); if (pair instanceof Pair(int a, int b)) { /*<MASK_PLACEHOLDER>*/ } }",
                prefixBody(datapoints.get(0)));
    }

    @Test
    void assertAllIsTheTargetAsAWhole() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Test
                public void testAll() {
                    Calc calc = new Calc();
                    assertAll(() -> assertEquals(3, calc.add(1, 2)), () -> assertEquals(0, calc.total()));
                }
                """);

        assertEquals(1, datapoints.size());
        assertEquals("assertAll(() -> assertEquals(3, calc.add(1, 2)), () -> assertEquals(0, calc.total()));", datapoints.get(0).target());
        assertEquals("{ Calc calc = new Calc(); /*<MASK_PLACEHOLDER>*/ }", prefixBody(datapoints.get(0)));
    }

    @Test
    void assertThrowsIsTheTargetWithTheCommittedConfiguration() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.committedConfig(), """
                @Test
                public void testThrows() {
                    Calc calc = new Calc();
                    assertThrows(NumberFormatException.class, () -> Integer.parseInt("x"));
                    assertEquals(0, calc.total());
                }
                """);

        assertEquals(List.of("assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"));", "assertEquals(0, calc.total());"),
                datapoints.stream().map(OracleDatapoint::target).toList());
        assertEquals("{ Calc calc = new Calc(); /*<MASK_PLACEHOLDER>*/ }", prefixBody(datapoints.get(0)));
        assertEquals("{ Calc calc = new Calc(); assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\")); /*<MASK_PLACEHOLDER>*/ }",
                prefixBody(datapoints.get(1)));
    }

    @Test
    void assertThrowsGeneratedFromATryStatementIsTheTargetWithTheCommittedConfiguration() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.committedConfig(), """
                @Test
                public void testThrows() {
                    Calc calc = new Calc();
                    try {
                        Integer.parseInt("x");
                        fail("should throw");
                    } catch (NumberFormatException e) {
                        assertNotNull(e.getMessage());
                    }
                }
                """);

        // The assertion is the target, the declaration of its variable is kept apart (Step 27)
        assertEquals(List.of(
                "assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"), \"should throw\");",
                "assertNotNull(e.getMessage());"
        ), datapoints.stream().map(OracleDatapoint::target).toList());
        assertEquals(new Assignment(List.of(), "NumberFormatException", "e"), datapoints.get(0).assignment());
        assertNull(datapoints.get(1).assignment());
        assertEquals("NumberFormatException e = assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"), \"should throw\");",
                datapoints.get(0).statement(datapoints.get(0).target()));
        // The later oracles see the variable: the prefix keeps the whole statement
        assertEquals("{ Calc calc = new Calc(); NumberFormatException e = assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"), \"should throw\"); /*<MASK_PLACEHOLDER>*/ }",
                prefixBody(datapoints.get(1)));
    }

    /**
     * An assertion assigned to a variable (Step 27): the target is the assertion, the declaration is kept as written
     * (modifiers, declared type, name), and joined with the target it gives back the statement of the test.
     */
    @Test
    void assignedAssertionIsTheTargetWithItsDeclarationApart() throws IOException {
        List<String> statements = List.of(
                "final RuntimeException ex = Assertions.assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"));",
                "Integer sum = assertDoesNotThrow(() -> calc.add(1, 2));",
                // A block of one statement is written as an expression by the normalization (Step 29)
                """
                IllegalStateException e = assertThrows(IllegalStateException.class, () -> {
                    calc.accumulate(Integer.parseInt("x"));
                });""");
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.committedConfig(), """
                @Test
                public void testAssigned() {
                    Calc calc = new Calc();
                    %s
                    assertEquals(3, sum);
                }
                """.formatted(String.join("\n", statements)));

        assertEquals(4, datapoints.size(), datapoints.stream().map(OracleDatapoint::target).toList().toString());
        assertEquals("assertThrows(NumberFormatException.class, () -> Integer.parseInt(\"x\"));", datapoints.get(0).target());
        assertEquals(new Assignment(List.of("final"), "RuntimeException", "ex"), datapoints.get(0).assignment());
        assertEquals("assertDoesNotThrow(() -> calc.add(1, 2));", datapoints.get(1).target());
        assertEquals(new Assignment(List.of(), "Integer", "sum"), datapoints.get(1).assignment());
        assertEquals("assertThrows(IllegalStateException.class, () -> calc.accumulate(Integer.parseInt(\"x\")));", datapoints.get(2).target());
        assertEquals(new Assignment(List.of(), "IllegalStateException", "e"), datapoints.get(2).assignment());
        assertEquals("assertEquals(3, sum);", datapoints.get(3).target());
        assertNull(datapoints.get(3).assignment());
        // Joined with its declaration, the target gives back the statement of the test (the JUnit class qualifier removed)
        for (int i = 0; i < 2; i++) {
            String original = StaticJavaParser.parseStatement(statements.get(i)).toString().replace("Assertions.", "");
            assertEquals(original, datapoints.get(i).statement(datapoints.get(i).target()));
        }
        assertEquals("IllegalStateException e = assertThrows(IllegalStateException.class, () -> calc.accumulate(Integer.parseInt(\"x\")));",
                datapoints.get(2).statement(datapoints.get(2).target()));
    }

    /**
     * The {@code assertThat} of Hamcrest is a target like the JUnit assertions (Step 30): without the class
     * {@code MatcherAssert} (as {@code Assertions.}), and on one line even when its arguments end with line comments.
     */
    @Test
    void hamcrestAssertThatIsATargetWithoutItsClassOnOneLine() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.committedConfig(), """
                @Test
                public void testMatchers() {
                    Calc calc = new Calc();
                    MatcherAssert.assertThat(calc.add(1, 2), is(3));
                    org.hamcrest.MatcherAssert.assertThat("total", calc.total(), is(0));
                    assertThat(java.util.List.of(calc.add(1, 1), calc.total()),
                            contains( //
                                    2, //
                                    0));
                }
                """);

        assertEquals(List.of(
                "assertThat(calc.add(1, 2), is(3));",
                "assertThat(\"total\", calc.total(), is(0));",
                "assertThat(java.util.List.of(calc.add(1, 1), calc.total()), contains(2, 0));"
        ), datapoints.stream().map(OracleDatapoint::target).toList());
        // The model input is unqualified as well
        assertEquals("{ Calc calc = new Calc(); assertThat(calc.add(1, 2), is(3)); /*<MASK_PLACEHOLDER>*/ }",
                prefixBody(datapoints.get(1)));
        assertFalse(prefixBody(datapoints.get(2)).contains("MatcherAssert"), prefixBody(datapoints.get(2)));
    }

    /**
     * Design item 26: a JUnit assertion written with its package is a target without its qualifier, in the target and
     * in the test prefix (before, the removal of the class left {@code org.junit.jupiter.api.assertEquals(…)}).
     */
    @Test
    void aJUnitAssertionWrittenWithItsPackageIsATargetWithoutItsQualifier() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.committedConfig(), """
                @Test
                public void testQualified() {
                    Calc calc = new Calc();
                    org.junit.jupiter.api.Assertions.assertEquals(3, calc.add(1, 2));
                    org.junit.Assert.assertTrue(calc.total() == 0);
                }
                """);

        assertEquals(List.of("assertEquals(3, calc.add(1, 2));", "assertTrue(calc.total() == 0);"),
                datapoints.stream().map(OracleDatapoint::target).toList());
        assertEquals("{ Calc calc = new Calc(); assertEquals(3, calc.add(1, 2)); /*<MASK_PLACEHOLDER>*/ }",
                prefixBody(datapoints.get(1)));
    }

    /**
     * Design item 26: the classes {@code org.junit.Assert} and {@code org.junit.jupiter.api.Assertions} are removed with
     * their package.
     */
    @Test
    void theClassOfAJUnitAssertionIsRemovedWithItsPackage() {
        assertEquals("assertEquals(1, x);", TestUtils.withoutAssertionClasses("org.junit.Assert.assertEquals(1, x);"));
        assertEquals("assertEquals(1, x);", TestUtils.withoutAssertionClasses("org.junit.jupiter.api.Assertions.assertEquals(1, x);"));
    }

    /**
     * The other texts are changed as before design item 26 (the expected values are the results of the function before
     * it): the classes without package, a class whose name ends with {@code Assert}, the {@code Assert} of another
     * package (only the class goes away), the {@code MatcherAssert} of Hamcrest with its package.
     */
    @Test
    void theOtherClassesOfAssertionsAreRemovedAsBefore() {
        assertEquals("assertEquals(1, x);", TestUtils.withoutAssertionClasses("Assert.assertEquals(1, x);"));
        assertEquals("assertTrue(b);", TestUtils.withoutAssertionClasses("Assertions.assertTrue(b);"));
        assertEquals("MyAssert.check(x);", TestUtils.withoutAssertionClasses("MyAssert.check(x);"));
        assertEquals("org.testng.assertEquals(x, 1);", TestUtils.withoutAssertionClasses("org.testng.Assert.assertEquals(x, 1);"));
        assertEquals("assertThat(x, m);", TestUtils.withoutAssertionClasses("org.hamcrest.MatcherAssert.assertThat(x, m);"));
    }

    /**
     * Design item 26: a target starts with a JUnit assertion when its first token (as the tokens stage splits it) is the
     * name of a {@code JUnitAssertionType}; the census excludes the other targets, the tokens stage refuses them.
     */
    @Test
    void aTargetStartsWithAJUnitAssertionWhenItsFirstTokenIsTheNameOfOne() {
        for (String target : List.of("assertEquals(1, x);", "fail(\"no\");", "assertThat(x, is(1));")) {
            assertTrue(TestUtils.startsWithJUnitAssertion(target), target);
        }
        for (String target : List.of("DruidExceptionMatcher.assertThat(e, m);", "this.assertThat(() -> x, cause);",
                "assert bs.head() == E.V2;",
                "final IllegalStateException e = assertThrows(IllegalStateException.class, () -> f());",
                "softly.assertThat(x);", "org.junit.assertEquals(1, x);", "", " ")) {
            assertFalse(TestUtils.startsWithJUnitAssertion(target), "\"" + target + "\"");
        }
    }

    /**
     * The same judgement on the tokens of a target, which the two checks of the tokens stage already have (they lex the
     * target once): for every target, the function on its text answers as the function on its tokens.
     */
    @Test
    void aTargetStartsWithAJUnitAssertionWhenItsTokensDo() {
        for (String target : List.of("assertEquals(1, x);", "fail(\"no\");", "assertThat(x, is(1));",
                "DruidExceptionMatcher.assertThat(e, m);", "this.assertThat(() -> x, cause);", "assert bs.head() == E.V2;",
                "final IllegalStateException e = assertThrows(IllegalStateException.class, () -> f());",
                "softly.assertThat(x);", "org.junit.assertEquals(1, x);", "", " ")) {
            assertEquals(TestUtils.startsWithJUnitAssertion(target),
                    TestUtils.startsWithJUnitAssertion(Antlr4Utils.tokenizeSnippet(target)), "\"" + target + "\"");
        }
        assertTrue(TestUtils.startsWithJUnitAssertion(List.of("assertEquals", "(")));
        assertFalse(TestUtils.startsWithJUnitAssertion(List.of("this", ".", "assertThat")));
        assertFalse(TestUtils.startsWithJUnitAssertion(List.of()));
    }

    @Test
    void failIsTheTargetAsItIsWritten() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.committedConfig(), """
                @Test
                public void testPositive() {
                    Calc calc = new Calc();
                    if (calc.add(1, 1) < 0) {
                        Assertions.fail("negative sum");
                    }
                    assertEquals(2, calc.add(1, 1));
                }
                """);

        assertEquals(List.of("fail(\"negative sum\");", "assertEquals(2, calc.add(1, 1));"),
                datapoints.stream().map(OracleDatapoint::target).toList());
        assertEquals("{ Calc calc = new Calc(); if (calc.add(1, 1) < 0) { /*<MASK_PLACEHOLDER>*/ } }", prefixBody(datapoints.get(0)));
    }

    @Test
    void failAndAssertionsWithinATryStatementAreTargetsWithKeepTryCatch() throws IOException {
        OraclesDatasetConfig keepTryCatch = new ConfigBuilder().tryCatchFinally(TryCatchFinallyStrategyType.KEEP_TRY_CATCH).build();
        List<OracleDatapoint> datapoints = datapoints(keepTryCatch, """
                @Test
                public void testThrows() {
                    try {
                        Integer.parseInt("x");
                        fail("should throw");
                    } catch (NumberFormatException e) {
                        assertNotNull(e.getMessage());
                    }
                }
                """);

        assertEquals(List.of("fail(\"should throw\");", "assertNotNull(e.getMessage());"),
                datapoints.stream().map(OracleDatapoint::target).toList());
    }

    /**
     * No input is known to make the processing of a split test case fail: the failure is injected, on the first split
     * test case, in the search of its target.
     */
    @Test
    void failureOfASplitTestCaseDoesNotDropTheOtherSplitTestCasesOfTheClass() throws IOException {
        List<OracleDatapoint> datapoints;
        try (MockedStatic<JavaParserUtils> javaParserUtils = Mockito.mockStatic(JavaParserUtils.class, Mockito.CALLS_REAL_METHODS)) {
            javaParserUtils.when(() -> JavaParserUtils.getLastAssertionInMethodDeclaration(Mockito.argThat(method -> method != null && method.getNameAsString().equals("testAdd_split_0"))))
                    .thenThrow(new IllegalStateException("injected failure"));
            datapoints = datapoints(FixtureRepo.CONFIG, TEST_ADD);
        }

        assertEquals(List.of("testAdd_split_1"), datapoints.stream().map(d -> d.testPrefix().identifier()).toList());
    }

    @Test
    void unexpectedErrorWhileMatchingAStatementDropsOnlyItsInvokedMethods() throws IOException {
        // As the UnsupportedOperationException of JavaParser 3.28.2 on a lambda of eec ("Return-Type-Substituable must
        // be implemented on reference type"), injected for the call of add
        List<OracleDatapoint> datapoints;
        try (MockedStatic<JavaParserUtils> javaParserUtils = Mockito.mockStatic(JavaParserUtils.class, Mockito.CALLS_REAL_METHODS)) {
            javaParserUtils.when(() -> JavaParserUtils.resolveCallExpression(Mockito.any(),
                            Mockito.argThat(call -> call != null && call.isMethodCallExpr() && call.asMethodCallExpr().getNameAsString().equals("add")),
                            Mockito.any()))
                    .thenThrow(new UnsupportedOperationException("injected failure"));
            datapoints = datapoints(FixtureRepo.CONFIG, TEST_ADD);
        }

        assertEquals(List.of("Calc", "accumulate"), invokedMethodNames(datapoints.get(1)));
    }

    /**
     * A test case overriding a test case of the superclass without its own test annotation is recognized as a test case
     * by {@code @Override} (and its name): its split test cases keep the annotation.
     */
    @Test
    void overridingTestCaseWithoutTestAnnotationProducesDatapoints() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, """
                @Override
                public void testOverride() {
                    Calc calc = new Calc();
                    assertEquals(3, calc.add(1, 2));
                }
                """);

        assertEquals(List.of("testOverride_split_0"), datapoints.stream().map(d -> d.testPrefix().identifier()).toList());
    }

    @Test
    void testCaseDisabledWithAFullyQualifiedAnnotationProducesNoDatapoints() throws IOException {
        List<OracleDatapoint> datapoints = datapoints(FixtureRepo.CONFIG, TEST_ADD + """
                @Test
                @org.junit.jupiter.api.Disabled
                public void testDisabled() {
                    assertEquals(1, 1);
                }
                """);

        assertEquals(List.of("testAdd_split_0", "testAdd_split_1"), datapoints.stream().map(d -> d.testPrefix().identifier()).toList());
    }

    /** A focal class with the texts whose line endings matter: a Javadoc (class, method), a block comment, a text block. */
    private static final String LINE_ENDINGS_FOCAL_CLASS = """
            package com.acme;

            /**
             * A calculator.
             */
            public class Calc {
                /**
                 * Adds two values.
                 *
                 * @param a the first value
                 * @param b the second value
                 * @return the sum
                 */
                public int add(int a, int b) {
                    return a + b;
                }

                public String describe(int value) {
                    /* the description
                       of a value */
                    String text = \"""
                            value:
                              %d
                            \""";
                    return text.formatted(value);
                }
            }
            """;

    /** A test class calling the two methods, with a helper that has a Javadoc. */
    private static final String LINE_ENDINGS_TEST_CLASS = """
            package com.acme;

            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.*;

            public class CalcTest {
                /**
                 * Describes a sum.
                 */
                private String sumOf(Calc calc) {
                    return calc.describe(calc.add(1, 2));
                }

                @Test
                public void testDescribe() {
                    Calc calc = new Calc();
                    int sum = calc.add(1, 2);
                    String text = calc.describe(sum);
                    assertNotNull(text);
                    assertEquals(text, sumOf(calc));
                }
            }
            """;

    /**
     * The Javadoc in the records of a source with CRLF line endings (design item A2 of 2026-12-16): the Javadoc of a
     * method of the focal class, in the record of the focal class and in the invoked methods of a test prefix, and the
     * Javadoc of a helper of the test class hold no carriage return and are the texts of the same source with LF line
     * endings. Before, the raw text of the comment kept its CRLF.
     */
    @Test
    void theJavadocOfARecordOfASourceWithCrlfLineEndingsHasNoCarriageReturn() throws IOException {
        TestClazzDatapoints<OracleDatapoint> fromLf = lineEndingsDatapoints(tempDir.resolve("lf"), "\n");
        TestClazzDatapoints<OracleDatapoint> fromCrlf = lineEndingsDatapoints(tempDir.resolve("crlf"), "\r\n");

        Map<String, String> javadocs = new LinkedHashMap<>();
        javadocs.put("focal class: add", callable(fromCrlf.focalClass().methods(), "add").javadoc());
        javadocs.put("invoked: add", callable(fromCrlf.datapoints().get(0).testPrefix().invokedMethods(), "add").javadoc());
        javadocs.put("test class: sumOf", callable(fromCrlf.testClass().auxiliaryMethods(), "sumOf").javadoc());
        Map<String, String> lfJavadocs = new LinkedHashMap<>();
        lfJavadocs.put("focal class: add", callable(fromLf.focalClass().methods(), "add").javadoc());
        lfJavadocs.put("invoked: add", callable(fromLf.datapoints().get(0).testPrefix().invokedMethods(), "add").javadoc());
        lfJavadocs.put("test class: sumOf", callable(fromLf.testClass().auxiliaryMethods(), "sumOf").javadoc());

        javadocs.forEach((where, javadoc) -> assertEquals(-1, javadoc.indexOf('\r'), where + ": " + javadoc));
        assertEquals(lfJavadocs, javadocs);
        assertTrue(javadocs.get("focal class: add").contains("Adds two values."), javadocs.toString());
        assertTrue(javadocs.get("test class: sumOf").contains("Describes a sum."), javadocs.toString());
    }

    /**
     * The body in the records of a source with CRLF line endings: a method whose body holds a block comment and a text
     * block, in the record of the focal class and in the invoked methods of a test prefix, holds no carriage return
     * and is the body of the same source with LF line endings (the body is printed by the module, the printer writes
     * the line endings of the comment and of the text block).
     */
    @Test
    void theBodyOfARecordOfASourceWithCrlfLineEndingsHasNoCarriageReturn() throws IOException {
        TestClazzDatapoints<OracleDatapoint> fromLf = lineEndingsDatapoints(tempDir.resolve("lf"), "\n");
        TestClazzDatapoints<OracleDatapoint> fromCrlf = lineEndingsDatapoints(tempDir.resolve("crlf"), "\r\n");

        for (Callable describe : List.of(callable(fromCrlf.focalClass().methods(), "describe"),
                callable(fromCrlf.datapoints().get(0).testPrefix().invokedMethods(), "describe"))) {
            assertEquals(-1, describe.body().indexOf('\r'), describe.body());
            assertTrue(describe.body().contains("/* the description"), describe.body());
            assertTrue(describe.body().contains("value:"), describe.body());
            assertEquals(callable(fromLf.focalClass().methods(), "describe").body(), describe.body());
        }
    }

    /**
     * The whole datapoints of a source with CRLF line endings (the test class and the focal class): written as JSON,
     * as the oracles stage writes them, they hold no escaped carriage return, and they equal the datapoints of the same
     * source with LF line endings, every text of every record included.
     */
    @Test
    void theDatapointsOfASourceWithCrlfLineEndingsAreThoseOfTheSourceWithLfLineEndings() throws IOException {
        TestClazzDatapoints<OracleDatapoint> fromLf = lineEndingsDatapoints(tempDir.resolve("lf"), "\n");
        TestClazzDatapoints<OracleDatapoint> fromCrlf = lineEndingsDatapoints(tempDir.resolve("crlf"), "\r\n");

        String json = new ObjectMapper().registerModule(new Jdk8Module()).writeValueAsString(fromCrlf);
        assertFalse(json.contains("\\r"), json);
        assertEquals(fromLf, fromCrlf);
    }

    /**
     * Writes {@link #LINE_ENDINGS_FOCAL_CLASS} and {@link #LINE_ENDINGS_TEST_CLASS} with the given line ending into a
     * repository of its own under the given folder, and builds the datapoints of the test class.
     */
    private static TestClazzDatapoints<OracleDatapoint> lineEndingsDatapoints(Path folder, String lineEnding) throws IOException {
        FixtureRepo own = new FixtureRepo(folder);
        Path focalFile = own.writeSourceClass("com/acme/Calc.java", LINE_ENDINGS_FOCAL_CLASS.replace("\n", lineEnding));
        Path testFile = own.writeTestClass("com/acme/CalcTest.java", LINE_ENDINGS_TEST_CLASS.replace("\n", lineEnding));
        own.refreshParser();
        Path normalizedFile = TestUtils.normalizeTest(FixtureRepo.CONFIG, own.root, testFile, own.output, Optional.empty()).getValue0();
        own.refreshParser();
        Pair<Path, Path> splitFiles = TestUtils.splitTest(FixtureRepo.CONFIG, own.root, normalizedFile, own.output);
        own.refreshParser();
        TestClazzDatapoints<OracleDatapoint> datapoints = TestUtils.processSplitTestClass(FixtureRepo.CONFIG, splitFiles.getValue0(),
                splitFiles.getValue1(), focalFile, own.root).getValue0();
        assertFalse(datapoints.datapoints().isEmpty(), "no datapoint");
        return datapoints;
    }

    /** The record of the method or constructor with the given name in a list of records. */
    private static Callable callable(List<Callable> records, String identifier) {
        List<Callable> found = records.stream().filter(record -> record.identifier().equals(identifier)).toList();
        assertEquals(1, found.size(), identifier + " in " + records.stream().map(Callable::identifier).toList());
        return found.get(0);
    }

    private List<OracleDatapoint> datapoints(OraclesDatasetConfig config, String testMembers) throws IOException {
        return testClassDatapoints(config, testMembers).datapoints();
    }

    /**
     * Writes the focal class {@code com.acme.Calc} and a JUnit 5 test class {@code com.acme.CalcTest} whose members are
     * the given source, then normalizes, splits and processes the test class as the dataset generation does.
     */
    private TestClazzDatapoints<OracleDatapoint> testClassDatapoints(OraclesDatasetConfig config, String testMembers) throws IOException {
        Path focalFile = repo.writeSourceClass("com/acme/Calc.java", FOCAL_CLASS);
        Path testFile = repo.writeTestClass("com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Assertions;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                %s
                }
                """.formatted(testMembers));
        Path normalizedFile = TestUtils.normalizeTest(config, repo.root, testFile, repo.output, Optional.empty()).getValue0();
        repo.refreshParser();
        Pair<Path, Path> splitFiles = TestUtils.splitTest(config, repo.root, normalizedFile, repo.output);
        repo.refreshParser();
        return TestUtils.processSplitTestClass(config, splitFiles.getValue0(), splitFiles.getValue1(), focalFile, repo.root).getValue0();
    }

    /** Returns the body of the test prefix of a datapoint, with the whitespace collapsed. */
    private static String prefixBody(OracleDatapoint datapoint) {
        String source = datapoint.testPrefix().body();
        return source.substring(source.indexOf('{')).replaceAll("\\s+", " ").trim();
    }

    private static List<String> invokedMethodNames(OracleDatapoint datapoint) {
        return datapoint.testPrefix().invokedMethods().stream().map(Callable::identifier).toList();
    }
}
