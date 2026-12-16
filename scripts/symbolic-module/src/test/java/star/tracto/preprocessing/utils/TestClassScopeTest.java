package star.tracto.preprocessing.utils;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.preprocessing.components.Callable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the members visible within a test class ({@link TestClassScope}): the fields and methods inherited from its
 * ancestors following the access rules of Java, the methods collected one by one when the test class cannot be
 * resolved as a whole, and the methods of the test class whose bodies the datasets hide (design item 25).
 */
class TestClassScopeTest {

    @TempDir
    Path sources;

    private void write(String relativePath, String source) throws IOException {
        Path file = sources.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    /**
     * Parses a class of the sources with a symbol solver on the sources and the JDK (by reflection). As in the pipeline
     * ({@code JavaParserUtils.setRepoJavaParser}), the type solver of the sources parses with the same configuration,
     * on which the symbol solver is set: the ancestors reached through the symbol solver can be resolved in turn.
     */
    private TypeDeclaration<?> parse(String relativePath) throws IOException {
        ParserConfiguration configuration = new ParserConfiguration();
        CombinedTypeSolver typeSolver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(sources, configuration));
        configuration.setSymbolResolver(new JavaSymbolSolver(typeSolver));
        return new JavaParser(configuration).parse(sources.resolve(relativePath)).getResult().orElseThrow().getType(0);
    }

    private static List<String> names(List<VariableDeclarator> variables) {
        return variables.stream().map(VariableDeclarator::getNameAsString).toList();
    }

    private static List<String> methodNames(List<TestClassScope.Method> methods) {
        return methods.stream().map(TestClassScope.Method::name).toList();
    }

    @Test
    void thePackagePrivateMembersOfAnAncestorAreInheritedOnlyWithinTheSamePackage() throws IOException {
        write("base/Base.java", """
                package base;
                public class Base {
                    public int publicField;
                    protected int protectedField;
                    int packageField;
                    private int privateField;
                    protected void protectedMethod() {}
                    void packageMethod() {}
                    private void privateMethod() {}
                }
                """);
        write("tests/FooTest.java", """
                package tests;
                public class FooTest extends base.Base {
                    Object unresolved() { return new Missing(); }
                }
                """);
        TypeDeclaration<?> testClass = parse("tests/FooTest.java");

        assertEquals(List.of("publicField", "protectedField"), names(TestClassScope.inheritedFields(testClass)));
        List<String> methods = methodNames(TestClassScope.methodsOneByOne(testClass, Optional.empty()));
        assertTrue(methods.containsAll(List.of("unresolved", "protectedMethod")), methods.toString());
        assertFalse(methods.contains("packageMethod"), methods.toString());
        assertFalse(methods.contains("privateMethod"), methods.toString());
    }

    @Test
    void theFieldsOfTheAncestorsAreCollectedTransitivelyClosestFirstWithTheConstantsOfTheInterfaces() throws IOException {
        write("tests/Constants.java", """
                package tests;
                public interface Constants {
                    int LIMIT = 3;
                }
                """);
        write("tests/Base.java", """
                package tests;
                public class Base {
                    int base;
                }
                """);
        write("tests/Middle.java", """
                package tests;
                public class Middle extends Base implements Constants {
                    protected int middle;
                }
                """);
        write("tests/FooTest.java", """
                package tests;
                public class FooTest extends Middle implements Constants {
                    int own;
                }
                """);

        // The fields declared in the test class are not included; the interface is visited once
        assertEquals(List.of("middle", "LIMIT", "base"), names(TestClassScope.inheritedFields(parse("tests/FooTest.java"))));
    }

    @Test
    void anAncestorThatCannotBeResolvedIsSkipped() throws IOException {
        write("tests/FooTest.java", """
                package tests;
                public class FooTest extends missing.MissingBase {
                    private int helper() { return 1; }
                    @org.junit.jupiter.api.Test
                    void testSomething() {}
                }
                """);
        TypeDeclaration<?> testClass = parse("tests/FooTest.java");

        assertEquals(List.of(), TestClassScope.inheritedFields(testClass));
        // The test methods are excluded; the private methods of the test class itself are callable within it
        List<TestClassScope.Method> methods = TestClassScope.methodsOneByOne(testClass, Optional.empty());
        assertTrue(methodNames(methods).contains("helper"), methods.toString());
        assertFalse(methodNames(methods).contains("testSomething"), methods.toString());
    }

    @Test
    void aMethodWhoseSignatureCannotBeResolvedIsOfferedByItsName() throws IOException {
        write("tests/FooTest.java", """
                package tests;
                public class FooTest {
                    static java.util.stream.Stream<missing.Arguments> provider(missing.Info info) { return null; }
                    private int twice(int x) { return 2 * x; }
                }
                """);

        List<TestClassScope.Method> methods = TestClassScope.methodsOneByOne(parse("tests/FooTest.java"), Optional.empty());

        TestClassScope.Method provider = methods.stream().filter(m -> m.name().equals("provider")).findFirst().orElseThrow();
        TestClassScope.Method twice = methods.stream().filter(m -> m.name().equals("twice")).findFirst().orElseThrow();
        assertTrue(provider.usage().isEmpty());
        assertTrue(twice.usage().isPresent());
        // The methods of Object come from the JDK (here by reflection, without a declaration)
        assertTrue(methodNames(methods).contains("toString"), methods.toString());
        assertFalse(methodNames(methods).contains("registerNatives"), methods.toString());
    }

    /**
     * Step 56, rules (b) and (e) of {@code isTestMethodOfTestClass}, when the methods are collected one by one: a method
     * the split leaves whole ({@code @Override} only, not {@code void} or with parameters) is a helper of the class, left
     * out only for the datapoint made from it; a test case overriding one of the superclass and a split name are left out
     * for every datapoint.
     */
    @Test
    void aMethodTheSplitLeavesWholeIsLeftOutOfTheMethodsOfTheClassForItsOwnDatapointOnly() throws IOException {
        write("tests/FooTest_SplitTestPrefix.java", """
                package tests;
                public class FooTest_SplitTestPrefix extends missing.MissingBase {
                    @Override
                    protected java.util.List<String> strip(java.util.List<String> values) {
                        assertEquals("a", values.get(0));
                        return values.subList(1, values.size());
                    }
                    @Override
                    protected void check(int index, double value) {
                        assertTrue(value > index);
                    }
                    @Override
                    public void testAdd() {
                        System.out.println("Method Overriding!");
                    }
                    @Override
                    public void testAdd_split_0() {
                    }
                }
                """);
        TypeDeclaration<?> testClass = parse("tests/FooTest_SplitTestPrefix.java");
        MethodDeclaration check = testClass.getMethodsByName("check").get(0);
        MethodDeclaration split = testClass.getMethodsByName("testAdd_split_0").get(0);

        // The methods declared in the class among the methods collected (the others come from Object)
        List<String> declared = List.of("strip", "check", "testAdd", "testAdd_split_0");
        assertEquals(List.of("strip", "check"), methodNames(TestClassScope.methodsOneByOne(testClass, Optional.empty()))
                .stream().filter(declared::contains).toList());
        assertEquals(List.of("strip"), methodNames(TestClassScope.methodsOneByOne(testClass,
                Optional.of(TestClassScope.DatapointMethod.of(check)))).stream().filter(declared::contains).toList());
        assertEquals(List.of("strip", "check"), methodNames(TestClassScope.methodsOneByOne(testClass,
                Optional.of(TestClassScope.DatapointMethod.of(split)))).stream().filter(declared::contains).toList());
    }

    /**
     * Step 56, rule (d), fix wave 2: the stub the split leaves with the name of an overriding test case is recognised by
     * what it is ({@code @Override}, the one statement of the split as its body), also without copies of its test case
     * in the class (a test case without split point, or not selected) and without {@code test} in its name. An
     * {@code @Override} method with another body, without copies, is a helper of the class; and the statement of the
     * stub makes no test method of a method without {@code @Override}, nor of a method of a class that is not a split or
     * prefix class.
     */
    @Test
    void theStubOfAnOverridingTestCaseIsLeftOutWithoutCopies() throws IOException {
        write("tests/FooTest_SplitTestPrefix.java", """
                package tests;
                public class FooTest_SplitTestPrefix extends missing.MissingBase {
                    @Override
                    public void shouldSub() {
                        System.out.println("Method Overriding!");
                    }
                    @Override
                    public void reset() {
                        System.out.println("Reset");
                    }
                    public void print() {
                        System.out.println("Method Overriding!");
                    }
                }
                """);
        write("tests/FooTest.java", """
                package tests;
                public class FooTest extends missing.MissingBase {
                    @Override
                    public void shouldSub() {
                        System.out.println("Method Overriding!");
                    }
                }
                """);
        TypeDeclaration<?> testClass = parse("tests/FooTest_SplitTestPrefix.java");

        List<String> declared = List.of("shouldSub", "reset", "print");
        assertEquals(List.of("reset", "print"), methodNames(TestClassScope.methodsOneByOne(testClass, Optional.empty()))
                .stream().filter(declared::contains).toList());
        MethodDeclaration original = parse("tests/FooTest.java").getMethodsByName("shouldSub").get(0);
        assertFalse(TestClassScope.isTestMethodOfTestClass(original, Optional.empty()), "a method of the original class");
    }

    /**
     * The method of a datapoint (rule (e)) is the method with the name and the parameter types of its test prefix in
     * every form of the test class: a parameter of the class itself is written with the name of the prefix class in the
     * prefix class and with the original name in the original class. An overload is another method.
     */
    @Test
    void theMethodOfADatapointIsFoundInEveryFormOfTheTestClass() throws IOException {
        write("tests/FooTest_SplitTestPrefix.java", """
                package tests;
                public class FooTest_SplitTestPrefix {
                    protected void check(FooTest_SplitTestPrefix other, java.util.List<String> values) {
                    }
                }
                """);
        write("tests/FooTest.java", """
                package tests;
                public class FooTest {
                    protected void check(FooTest other, java.util.List<String> values) {
                    }
                    protected void check(FooTest other) {
                    }
                    protected void check(Object other, java.util.List<String> values) {
                    }
                }
                """);
        TestClassScope.DatapointMethod datapointMethod = TestClassScope.DatapointMethod.of(
                parse("tests/FooTest_SplitTestPrefix.java").getMethodsByName("check").get(0));
        List<MethodDeclaration> original = parse("tests/FooTest.java").getMethodsByName("check");

        assertTrue(datapointMethod.isDeclaredBy(original.get(0)), "the same method in the original class");
        assertFalse(datapointMethod.isDeclaredBy(original.get(1)), "an overload with other parameters");
        assertFalse(datapointMethod.isDeclaredBy(original.get(2)), "an overload with another parameter type");
    }

    // ------------------------------------------------------------------------------------------- hidden bodies (item 25)

    /** The method of the given name of a class of one file, parsed without a symbol solver. */
    private static MethodDeclaration method(String classSource, String name) {
        return StaticJavaParser.parse(classSource).findAll(MethodDeclaration.class).stream()
                .filter(m -> m.getNameAsString().equals(name)).findFirst().orElseThrow();
    }

    /** The one method of a class {@code FooTest} with the given member. */
    private static MethodDeclaration member(String member) {
        return StaticJavaParser.parse("class FooTest {\n" + member + "\n}").findAll(MethodDeclaration.class).get(0);
    }

    @Test
    void anAssertionAnywhereInsideACallableIsHeld() {
        assertTrue(TestClassScope.holdsAssertion(member("void check(int x) { assertEquals(1, x); }")), "a JUnit assertion");
        assertTrue(TestClassScope.holdsAssertion(member("void check(boolean ok) { Assert.assertTrue(ok); }")), "a qualified assertion");
        assertTrue(TestClassScope.holdsAssertion(member("void check() { fail(\"no\"); }")), "fail");
        assertTrue(TestClassScope.holdsAssertion(member("void check(int x) { assert x > 0; }")), "an assert statement");
        assertTrue(TestClassScope.holdsAssertion(member(
                "void check(java.util.List<Object> items) { items.forEach(i -> assertNotNull(i)); }")), "inside a lambda");
        assertTrue(TestClassScope.holdsAssertion(member("""
                void check(int x) {
                    Runnable r = new Runnable() {
                        public void run() {
                            assertEquals(2, x);
                        }
                    };
                    r.run();
                }""")), "inside an anonymous class");
        assertTrue(TestClassScope.holdsAssertion(member("""
                void check(int x) {
                    if (x > 0) {
                        for (int i = 0; i < x; i++) {
                            { assertTrue(i < x); }
                        }
                    }
                }""")), "inside a nested block");
        ConstructorDeclaration constructor = StaticJavaParser.parse("class FooTest { FooTest() { assertTrue(true); } }")
                .findAll(ConstructorDeclaration.class).get(0);
        assertTrue(TestClassScope.holdsAssertion(constructor), "a constructor");

        assertFalse(TestClassScope.holdsAssertion(member("void check2(int x) { check(x); }")), "a call to another helper");
        assertFalse(TestClassScope.holdsAssertion(member("""
                /** assertEquals(1, x); */
                void check(int x) {
                    // assertEquals(1, x);
                    String s = "assertEquals(1, x);"; /* assert x > 0; */
                }""")), "only in a comment or a string");
        assertFalse(TestClassScope.holdsAssertion(member("void empty() {}")), "an empty body");
        assertFalse(TestClassScope.holdsAssertion(member("abstract void none();")), "no body");
    }

    @Test
    void theBodyOfATestMethodOrOfACallableWithAnAssertionIsHidden() {
        assertTrue(TestClassScope.bodyIsHidden(member("@Test void t() { run(); }")), "a test method without assertion");
        assertTrue(TestClassScope.bodyIsHidden(member("void check(int x) { assertEquals(1, x); }")), "a helper with an assertion");
        assertTrue(TestClassScope.bodyIsHidden(member("@BeforeEach void setUp() { assertNotNull(calc); }")),
                "a set-up method with an assertion");
        assertTrue(TestClassScope.bodyIsHidden(member("public void testOld() { assertEquals(9, calc.add(4, 5)); }")),
                "a test whose test annotation is commented out (it holds an assertion)");
        CallableDeclaration<?> constructor = StaticJavaParser.parse("class FooTest { FooTest() { assertTrue(true); } }")
                .findAll(ConstructorDeclaration.class).get(0);
        assertTrue(TestClassScope.bodyIsHidden(constructor), "a constructor with an assertion");

        assertFalse(TestClassScope.bodyIsHidden(member("int twice(int x) { return x * 2; }")), "a helper without assertion");
        assertFalse(TestClassScope.bodyIsHidden(member("@BeforeEach void setUp() { calc = new Calc(); }")),
                "a set-up method without assertion");
        assertFalse(TestClassScope.bodyIsHidden(StaticJavaParser.parse("class FooTest { FooTest() { calc = new Calc(); } }")
                .findAll(ConstructorDeclaration.class).get(0)), "a constructor without assertion");
        String stub = """
                @Override
                public void shouldSub() {
                    System.out.println("Method Overriding!");
                }""";
        // The stub of the split is a test method of a split or prefix class (rule (d) of isTestMethodOfTestClass), and
        // only there
        assertFalse(TestClassScope.bodyIsHidden(member(stub)), "the statement of the stub outside a split or prefix class");
        assertTrue(TestClassScope.bodyIsHidden(method("class FooTest_SplitTest {\n" + stub + "\n}", "shouldSub")),
                "the stub in the split class");
        assertTrue(TestClassScope.bodyIsHidden(method("class FooTest_SplitTestPrefix {\n" + stub + "\n}", "shouldSub")),
                "the stub in the prefix class");
    }

    @Test
    void aCallableOfAFormOfTheTestClassOrOfATypeNestedInItIsOfTheTestClass() {
        String source = """
                package tests;
                public class %1$s {
                    void helper() {}
                    %1$s() {}
                    static class Inner {
                        Inner() {}
                        class Deeper {
                            void probe() {}
                        }
                    }
                    void withLocal() {
                        Object o = new Object() {
                            void anonymous() {}
                        };
                        class Local {
                            void local() {}
                        }
                    }
                }
                """;
        for (String form : List.of("FooTest", "FooTest_NormalizedTest", "FooTest_SplitTest", "FooTest_SplitTestPrefix")) {
            CompilationUnit cu = StaticJavaParser.parse(source.formatted(form));
            for (CallableDeclaration<?> callable : cu.findAll(CallableDeclaration.class)) {
                assertTrue(TestClassScope.isOfTestClass(callable, "FooTest_SplitTest", "tests"),
                        callable.getNameAsString() + " of " + form);
            }
        }
        // Another class, another package, a class whose name only contains the name, a callable without a declaring type
        for (String other : List.of("package tests; class OtherTest { void helper() {} }",
                "package elsewhere; class FooTest_SplitTest { void helper() {} }",
                "package tests; class FooTestHelper { void helper() {} }",
                "package tests; class FooTest_SplitTestX { void helper() {} }")) {
            MethodDeclaration helper = method(other, "helper");
            assertFalse(TestClassScope.isOfTestClass(helper, "FooTest_SplitTest", "tests"), other);
        }
        assertFalse(TestClassScope.isOfTestClass(new ConstructorDeclaration("FooTest_SplitTest"), "FooTest_SplitTest", "tests"),
                "a declaration that is not in a class (the default constructor the module builds)");
        assertTrue(TestClassScope.isOfTestClass(method("class FooTest { void helper() {} }", "helper"), "FooTest_SplitTest", ""),
                "the default package");
    }

    /**
     * The same decision with the declaration of the test class instead of its name and package: the package is read
     * from the declaration as the other functions of the class read it (the default package included, where the
     * package taken from the qualified name of a class did not exist).
     */
    @Test
    void aCallableIsOfTheTestClassGivenByItsDeclaration() {
        for (String packageDeclaration : List.of("package tests;", "")) {
            TypeDeclaration<?> splitClass = StaticJavaParser.parse(packageDeclaration + " class FooTest_SplitTest { void probe() {} }").getType(0);
            CompilationUnit original = StaticJavaParser.parse(packageDeclaration
                    + " class FooTest { void helper() {} static class Inner { void inner() {} } }");
            for (CallableDeclaration<?> callable : original.findAll(CallableDeclaration.class)) {
                assertTrue(TestClassScope.isOfTestClass(callable, splitClass), callable.getNameAsString() + " in " + packageDeclaration);
            }
            assertTrue(TestClassScope.isOfTestClass(method(packageDeclaration + " class FooTest_SplitTest { void probe() {} }", "probe"),
                    splitClass), "the test class itself in " + packageDeclaration);
        }
        TypeDeclaration<?> splitClass = StaticJavaParser.parse("package tests; class FooTest_SplitTest {}").getType(0);
        assertFalse(TestClassScope.isOfTestClass(method("package elsewhere; class FooTest { void helper() {} }", "helper"), splitClass),
                "another package");
        assertFalse(TestClassScope.isOfTestClass(method("class FooTest { void helper() {} }", "helper"), splitClass),
                "the default package for a test class of a package");
        assertFalse(TestClassScope.isOfTestClass(method("package tests; class OtherTest { void helper() {} }", "helper"), splitClass),
                "another class");
    }

    /**
     * A method of a type nested in the test class, or of an anonymous class inside it, is never split by the oracles
     * stage ({@code TestUtils.distributeMethods} reads the methods of the primary type only): it is a test method of the
     * class by its test annotation only, whatever rules (b) to (e) say of a member of the primary type (controller's
     * ruling A on Task 22). Its body is hidden when it is one or when it holds an assertion, like any helper of the class.
     * A name that holds {@code test} only in another case ({@code runTest}) was never a test case for rule (b).
     */
    @Test
    void aMethodOfATypeNestedInTheTestClassIsATestMethodByItsAnnotationOnly() {
        CompilationUnit cu = StaticJavaParser.parse("""
                package tests;
                class FooTest_SplitTest {
                    interface Check {
                        void runTest();

                        void testStep();
                    }

                    static class Steps implements Runnable, Check {
                        int counter;

                        @Override
                        public void runTest() {
                            counter++;
                        }

                        @Override
                        public void testStep() {
                            counter++;
                        }

                        @Override
                        public void run() {
                            assertEquals(1, counter);
                        }

                        @Test
                        void inner() {
                            assertEquals(1, 1);
                        }

                        @Override
                        public void shouldSub() {
                            System.out.println("Method Overriding!");
                        }

                        public void testAdd_split_0() {
                            counter++;
                        }
                    }

                    void withAnonymous() {
                        Check check = new Check() {
                            @Override
                            public void runTest() {
                            }

                            @Override
                            public void testStep() {
                            }
                        };
                    }
                }
                """);
        Map<String, MethodDeclaration> steps = new TreeMap<>();
        cu.getClassByName("FooTest_SplitTest").orElseThrow().getMembers().stream()
                .filter(member -> member instanceof TypeDeclaration<?> type && type.getNameAsString().equals("Steps"))
                .findFirst().orElseThrow().findAll(MethodDeclaration.class).forEach(method -> steps.put(method.getNameAsString(), method));
        MethodDeclaration anonymous = cu.findAll(MethodDeclaration.class).stream()
                .filter(method -> method.getNameAsString().equals("testStep") && TestClassScope.declaringType(method).isEmpty())
                .findFirst().orElseThrow();

        assertTrue(TestClassScope.isTestMethodOfTestClass(steps.get("inner"), Optional.empty()), "an annotated test method");
        for (String helper : List.of("runTest", "testStep", "run", "shouldSub", "testAdd_split_0")) {
            assertFalse(TestClassScope.isTestMethodOfTestClass(steps.get(helper), Optional.empty()), helper);
            assertFalse(TestClassScope.isTestMethodOfTestClass(steps.get(helper),
                    Optional.of(TestClassScope.DatapointMethod.of(steps.get(helper)))), helper + " with a datapoint of its name");
        }
        assertFalse(TestClassScope.isTestMethodOfTestClass(anonymous, Optional.empty()), "testStep of an anonymous class");
        // Its body is hidden when it is a test method or holds an assertion
        assertTrue(TestClassScope.bodyIsHidden(steps.get("inner")), "inner");
        assertTrue(TestClassScope.bodyIsHidden(steps.get("run")), "run, which holds an assertion");
        for (String helper : List.of("runTest", "testStep", "shouldSub", "testAdd_split_0")) {
            assertFalse(TestClassScope.bodyIsHidden(steps.get(helper)), helper);
        }
        assertFalse(TestClassScope.bodyIsHidden(anonymous), "testStep of an anonymous class");
        // The same method as a member of the primary type is a test case (rule (b)): its body is hidden
        assertTrue(TestClassScope.isTestMethodOfTestClass(member("@Override public void testStep() { counter++; }"), Optional.empty()));
        assertTrue(TestClassScope.bodyIsHidden(member("@Override public void testStep() { counter++; }")));
    }

    /**
     * Design item 28: a set-up or tear-down method annotated with {@code @Override} is no test method of its class (rule
     * (b) asks {@code TestUtils.isTestCase}): the tokens stage offers it and describes it, without its body and its
     * Javadoc when it holds an assertion (item 25: {@code tearDown}), with them otherwise ({@code setUpTest}). Before,
     * {@code tearDown} was a test case (it holds an assertion): neither offered nor described. The test cases (with a
     * test annotation, even with a second, set-up annotation, or overriding without one) are still test methods.
     */
    @Test
    void aSetUpOrTearDownMethodWithOverrideIsNoTestMethodOfItsClass() throws IOException {
        write("tests/FooTest.java", """
                package tests;
                public class FooTest extends missing.MissingBase {
                %s
                }
                """.formatted(TestUtilsSplitTest.LIFECYCLE_MEMBERS));
        TypeDeclaration<?> testClass = parse("tests/FooTest.java");
        Map<String, MethodDeclaration> methods = new TreeMap<>();
        testClass.getMethods().forEach(method -> methods.put(method.getNameAsString(), method));

        Map<String, Boolean> testMethods = new TreeMap<>();
        methods.forEach((name, method) -> testMethods.put(name, TestClassScope.isTestMethodOfTestClass(method, Optional.empty())));
        assertEquals(Map.of("a", true, "tearDown", false, "setUpTest", false, "testInherited", true, "helper", false,
                "odd", true), testMethods);
        assertTrue(TestClassScope.bodyIsHidden(methods.get("tearDown")), "tearDown holds an assertion");
        assertFalse(TestClassScope.bodyIsHidden(methods.get("setUpTest")), "setUpTest holds no assertion");
        // Offered: among the methods collected (the others come from Object)
        assertEquals(List.of("tearDown", "setUpTest", "helper"), methodNames(TestClassScope.methodsOneByOne(testClass,
                Optional.empty())).stream().filter(methods::containsKey).toList());
        // Described: in the record of the class for its own token steps
        Map<String, Callable> described = new TreeMap<>();
        TestUtils.processTestClassForContextualInfo(testClass, Optional.empty()).methods()
                .forEach(record -> described.put(record.identifier(), record));
        assertEquals(Set.of("tearDown", "setUpTest", "helper"), described.keySet());
        assertNull(described.get("tearDown").body());
        assertEquals("", described.get("tearDown").javadoc());
        assertNotNull(described.get("setUpTest").body());
    }

    /**
     * Design item 28 concerns the eight life-cycle annotations only: an overriding test case with another JUnit
     * annotation that is not a test annotation ({@code @Tag}, {@code @DisplayName}, {@code @Disabled}) is a test method of
     * its class as before (rule (b); the ignored {@code testOff} too: the split does not leave it whole): neither offered
     * nor described.
     */
    @Test
    void anOverridingTestCaseWithAnotherJUnitAnnotationIsATestMethodOfItsClassAsBefore() throws IOException {
        write("tests/FooTest.java", """
                package tests;
                public class FooTest extends missing.MissingBase {
                %s
                }
                """.formatted(TestUtilsSplitTest.OVERRIDE_WITH_OTHER_JUNIT_ANNOTATIONS));
        TypeDeclaration<?> testClass = parse("tests/FooTest.java");
        Map<String, Boolean> testMethods = new TreeMap<>();
        testClass.getMethods().forEach(method -> testMethods.put(method.getNameAsString(),
                TestClassScope.isTestMethodOfTestClass(method, Optional.empty())));

        assertEquals(Map.of("testTagged", true, "testNamed", true, "testOff", true), testMethods);
        assertEquals(List.of(), methodNames(TestClassScope.methodsOneByOne(testClass, Optional.empty())).stream()
                .filter(testMethods::containsKey).toList());
        assertEquals(List.of(), TestUtils.processTestClassForContextualInfo(testClass, Optional.empty()).methods());
    }

    /**
     * The same decision given the names of the forms of the test class, as the tokens stage gives them (computed once
     * for the datapoints of a test class).
     */
    @Test
    void aCallableIsOfTheTestClassGivenTheFormsOfItsName() {
        Set<String> forms = OwnTestClass.forms("FooTest_SplitTest");
        CompilationUnit cu = StaticJavaParser.parse("""
                package tests;
                class FooTest_SplitTestPrefix {
                    void helper() {}
                    static class Inner {
                        void inner() {}
                    }
                }
                """);
        for (CallableDeclaration<?> callable : cu.findAll(CallableDeclaration.class)) {
            assertTrue(TestClassScope.isOfTestClass(callable, forms, "tests"), callable.getNameAsString());
            assertFalse(TestClassScope.isOfTestClass(callable, forms, "elsewhere"), callable.getNameAsString() + " in another package");
            assertFalse(TestClassScope.isOfTestClass(callable, OwnTestClass.forms("OtherTest_SplitTest"), "tests"),
                    callable.getNameAsString() + " of another test class");
        }
    }

    /**
     * The declaration of a resolved method or constructor in a parsed file, from which the records of the contextual
     * information are built: the node of a method of the sources; none for a method read by reflection or for the
     * default constructor of a class.
     */
    @Test
    void theDeclarationOfAResolvedCallableIsItsNodeInAParsedFile() throws IOException {
        write("tests/FooTest.java", """
                package tests;
                public class FooTest {
                    int helper() {
                        return "a".length();
                    }

                    Object make() {
                        return new FooTest();
                    }
                }
                """);
        TypeDeclaration<?> testClass = parse("tests/FooTest.java");
        MethodDeclaration helper = testClass.getMethodsByName("helper").get(0);

        assertSame(helper, TestClassScope.declarationOf(helper.resolve()).orElseThrow());
        assertTrue(TestClassScope.declarationOf(helper.findFirst(MethodCallExpr.class).orElseThrow().resolve()).isEmpty(),
                "a method read by reflection");
        assertTrue(TestClassScope.declarationOf(testClass.findFirst(ObjectCreationExpr.class).orElseThrow().resolve()).isEmpty(),
                "a default constructor");
    }
}
