package star.tracto.preprocessing.utils;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the members visible within a test class ({@link TestClassScope}): the fields and methods inherited from its
 * ancestors following the access rules of Java, and the methods collected one by one when the test class cannot be
 * resolved as a whole.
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
        write("tests/FooTestSTARSplitTestPrefix.java", """
                package tests;
                public class FooTestSTARSplitTestPrefix extends missing.MissingBase {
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
        TypeDeclaration<?> testClass = parse("tests/FooTestSTARSplitTestPrefix.java");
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
        write("tests/FooTestSTARSplitTestPrefix.java", """
                package tests;
                public class FooTestSTARSplitTestPrefix extends missing.MissingBase {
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
        TypeDeclaration<?> testClass = parse("tests/FooTestSTARSplitTestPrefix.java");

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
        write("tests/FooTestSTARSplitTestPrefix.java", """
                package tests;
                public class FooTestSTARSplitTestPrefix {
                    protected void check(FooTestSTARSplitTestPrefix other, java.util.List<String> values) {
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
                parse("tests/FooTestSTARSplitTestPrefix.java").getMethodsByName("check").get(0));
        List<MethodDeclaration> original = parse("tests/FooTest.java").getMethodsByName("check");

        assertTrue(datapointMethod.isDeclaredBy(original.get(0)), "the same method in the original class");
        assertFalse(datapointMethod.isDeclaredBy(original.get(1)), "an overload with other parameters");
        assertFalse(datapointMethod.isDeclaredBy(original.get(2)), "an overload with another parameter type");
    }
}
