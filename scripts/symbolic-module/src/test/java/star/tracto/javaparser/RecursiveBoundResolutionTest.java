package star.tracto.javaparser;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins what javac resolves for the generic shapes on which JavaParser 3.28.2 recursed without end in
 * ResolvedReferenceType.compareConsideringVariableTypeParameters (upstream issue 3433). The module carries a
 * corrected copy of that class under src/main/java.
 */
class RecursiveBoundResolutionTest {

    private static String firstCallSignature(String source) {
        ParserConfiguration configuration = new ParserConfiguration()
                .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver()));
        CompilationUnit unit = new JavaParser(configuration).parse(source).getResult().orElseThrow();
        MethodCallExpr call = unit.findFirst(MethodCallExpr.class).orElseThrow();
        return call.resolve().getQualifiedSignature();
    }

    /** Shape 1: {@code <T extends Collection<String>> m(Collection<T>)} called with a {@code List<List<String>>}. */
    @Test
    void aMethodWhoseParameterHoldsItsBoundedTypeVariableIsResolved() {
        String source = """
                import java.util.Collection; import java.util.List;
                class Sample {
                    static <T extends Collection<String>> void m(Collection<T> c) { }
                    void test(List<List<String>> lists) { m(lists); }
                }
                """;
        assertEquals("Sample.m(java.util.Collection<T>)", firstCallSignature(source));
    }

    /** Shape 2: an argument whose type is a type variable {@code T extends Comparable<T>}; javac picks n(Object). */
    @Test
    void aSelfBoundedTypeVariableChoosesTheOverloadJavacChooses() {
        String source = """
                class SampleFBound<T extends Comparable<T>> {
                    static void n(Comparable<String> c) { }  static void n(Object o) { }
                    void test(T t) { n(t); }
                }
                """;
        assertEquals("SampleFBound.n(java.lang.Object)", firstCallSignature(source));
    }

    /** The sample of upstream issue 3433. */
    @Test
    void theSampleOfTheUpstreamIssueIsResolved() {
        String source = """
                import java.util.Collection;
                import java.util.LinkedList;

                public class SampleIssue3433 {
                    public <T extends Collection<?>> void method1(Collection<T> options) { }

                    public void init() {
                        Collection<Collection<Object>> collections = new LinkedList<>();
                        method1(collections);
                    }
                }
                """;
        assertEquals("SampleIssue3433.method1(java.util.Collection<T>)", firstCallSignature(source));
    }

    /** The case the method was written for (E extends Enum<E>), named in its own comment: it ended before. */
    @Test
    void theCaseTheMethodWasWrittenForStillResolves() {
        String source = """
                import java.util.EnumSet;
                import java.util.concurrent.TimeUnit;

                class SampleEnumSet {
                    void test() {
                        EnumSet.noneOf(TimeUnit.class);
                    }
                }
                """;
        assertEquals("java.util.EnumSet.noneOf(java.lang.Class<E>)", firstCallSignature(source));
    }

    /** The class JavaParser's resolver uses is the module's copy (it declares the field the correction added). */
    @Test
    void theCopyOfResolvedReferenceTypeIsTheClassUnderTest() {
        assertDoesNotThrow(
                () -> com.github.javaparser.resolution.types.ResolvedReferenceType.class
                        .getDeclaredField("BOUND_COMPARISONS_IN_PROGRESS"),
                "the tests are not running against the module's copy of ResolvedReferenceType");
    }
}
