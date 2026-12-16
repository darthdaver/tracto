package star.tracto.javaparser;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.reflectionmodel.ReflectionInterfaceDeclaration;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.lang.reflect.Modifier;
import java.net.URI;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the functional method that FunctionalInterfaceLogic.getFunctionalMethod finds. In JavaParser 3.28.2 the
 * answer depended on the order of a HashSet of MethodUsage (identity hash): for java.util.List it threw an
 * UnsupportedOperationException in a few runs of a thousand. The module carries a corrected copy of the class
 * under src/main/java. Each question builds a new declaration, so new MethodUsage objects with new identity hashes.
 */
class FunctionalMethodTest {

    private static final ReflectionTypeSolver SOLVER = new ReflectionTypeSolver();

    private static ResolvedReferenceTypeDeclaration declaration(Class<?> type) {
        return new ReflectionInterfaceDeclaration(type, SOLVER);
    }

    /** The interface of the given name in the source, resolved by the symbol solver. */
    private static ResolvedReferenceTypeDeclaration declaration(String source, String name) {
        ParserConfiguration configuration = new ParserConfiguration()
                .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver()));
        CompilationUnit unit = new JavaParser(configuration).parse(source).getResult().orElseThrow();
        return unit.getInterfaceByName(name).orElseThrow().resolve();
    }

    /**
     * The answer as text: "functional" and the qualified signature of the declaration of the method, "not
     * functional", or "exception" and the exception.
     */
    private static String answer(ResolvedReferenceTypeDeclaration declaration) {
        try {
            return FunctionalInterfaceLogic.getFunctionalMethod(declaration)
                    .map(method -> "functional " + method.getDeclaration().getQualifiedSignature())
                    .orElse("not functional");
        } catch (RuntimeException e) {
            return "exception " + e;
        }
    }

    /** The answers to the same question asked the given number of times, each with a new declaration. */
    private static Map<String, Integer> answers(Supplier<ResolvedReferenceTypeDeclaration> declaration,
                                                int questions) {
        Map<String, Integer> answers = new TreeMap<>();
        for (int i = 0; i < questions; i++) {
            answers.merge(answer(declaration.get()), 1, Integer::sum);
        }
        return answers;
    }

    private static String functionalMethodName(ResolvedReferenceTypeDeclaration declaration) {
        Optional<MethodUsage> method = FunctionalInterfaceLogic.getFunctionalMethod(declaration);
        return method.map(MethodUsage::getName).orElse("(not functional)");
    }

    /** Five interfaces of java.util on which 3.28.2 threw in a few of 2,000 questions under the default hash. */
    @Test
    void theAnswerIsTheSameEveryTime() {
        List<Executable> checks = new ArrayList<>();
        for (Class<?> type : List.of(List.class, Collection.class, Deque.class, SortedSet.class,
                BlockingQueue.class)) {
            Map<String, Integer> answers = answers(() -> declaration(type), 2000);
            checks.add(() -> assertEquals(Map.of("not functional", 2000), answers, type.getName()));
        }
        assertAll(checks);
    }

    @Test
    void theFunctionalInterfacesOfTheJdk() {
        assertAll(
                () -> assertEquals("run", functionalMethodName(declaration(Runnable.class))),
                () -> assertEquals("compare", functionalMethodName(declaration(Comparator.class))),
                () -> assertEquals("apply", functionalMethodName(declaration(Function.class))),
                () -> assertEquals("call", functionalMethodName(declaration(Callable.class))));
    }

    /** The symbol solver keeps one of two inherited declarations of the same method and return type. */
    @Test
    void anAbstractMethodInheritedTwiceIsOne() {
        String sizes = """
                interface Sized { int size(); }
                interface Counted { int size(); }
                interface Both extends Sized, Counted { }
                """;
        String names = """
                interface Named { String name(); }
                interface Labelled { String name(); }
                interface Both extends Named, Labelled { }
                """;
        assertAll(
                () -> assertEquals("size", functionalMethodName(declaration(sizes, "Both"))),
                () -> assertEquals("name", functionalMethodName(declaration(names, "Both"))));
    }

    @Test
    void twoDifferentAbstractMethodsAreNotFunctional() {
        String source = """
                interface Sized { int size(); }
                interface Named { String name(); }
                interface Both extends Sized, Named { }
                """;
        assertEquals("not functional", answer(declaration(source, "Both")));
    }

    /**
     * Base.value() and Derived.value() return Object and String: 3.28.2 cannot compare them and throws. In the
     * orders where Derived.zero() comes first, or right after the first method, 3.28.2 answers "not functional"
     * without comparing return types; in the others it throws (one question in three). The answer is "not
     * functional" every time, whatever the names (here the two value() methods come first in the order of the
     * qualified signatures).
     */
    @Test
    void aMethodOfAnotherSignatureAnswersBeforeTheReturnTypesAreCompared() {
        String source = """
                interface Base { Object value(); }
                interface Derived extends Base { String value(); void zero(); }
                """;
        assertEquals(Map.of("not functional", 200), answers(() -> declaration(source, "Derived"), 200));
    }

    /**
     * Text.get() returns String and qualifies; Supplier.get() returns T and does not (3.28.2 does not substitute
     * T). 3.28.2 answered "functional Text.get()" when Text.get() came first in the set and "not functional"
     * otherwise, without an exception. The answer is Text.get() every time, whatever the names (here Supplier.get()
     * comes first in the order of the qualified signatures).
     */
    @Test
    void aMethodRedeclaredWithTheTypeArgumentIsTheFunctionalMethod() {
        String source = """
                package org.example;
                import java.util.function.Supplier;
                interface Text extends Supplier<String> { String get(); }
                """;
        assertEquals(Map.of("functional org.example.Text.get()", 200),
                answers(() -> declaration(source, "Text"), 200));
    }

    /**
     * The correction answers only what 3.28.2 answered in some order: here 3.28.2 throws in every order (it cannot
     * compare the return types Object and String of the only two methods), so the copy throws too. javac would
     * find Derived.value(): answering it is not part of this correction.
     */
    @Test
    void whatThe3282CodeNeverAnswersStillThrows() {
        String source = """
                interface Base { Object value(); }
                interface Derived extends Base { String value(); }
                """;
        Map<String, Integer> answers = answers(() -> declaration(source, "Derived"), 20);
        assertEquals(1, answers.size(), answers.toString());
        String answer = answers.keySet().iterator().next();
        assertTrue(answer.startsWith("exception java.lang.UnsupportedOperationException: Return-Type-Substituable"),
                answer);
    }

    /** The loop of the investigation over the public interfaces of java.base, 20 questions each. */
    @Test
    void everyPublicInterfaceOfJavaBase() throws Exception {
        List<String> names = new ArrayList<>();
        Path root = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules/java.base/java");
        try (Stream<Path> paths = Files.walk(root)) {
            paths.map(Path::toString)
                    .filter(path -> path.endsWith(".class") && !path.contains("$"))
                    .forEach(path -> names.add(path.substring("/modules/java.base/".length())
                            .replace(".class", "").replace('/', '.')));
        }
        Collections.sort(names);
        int interfaces = 0;
        List<String> failures = new ArrayList<>();
        for (String name : names) {
            Class<?> type;
            try {
                type = Class.forName(name, false, FunctionalMethodTest.class.getClassLoader());
            } catch (Throwable t) {
                continue;
            }
            if (!type.isInterface() || type.isAnnotation() || !Modifier.isPublic(type.getModifiers())) {
                continue;
            }
            interfaces++;
            Map<String, Integer> answers = answers(() -> declaration(type), 20);
            if (answers.size() != 1 || answers.keySet().iterator().next().startsWith("exception")) {
                failures.add(name + " " + answers);
            }
        }
        assertTrue(interfaces > 0, "no public interface found in java.base");
        assertEquals(List.of(), failures, failures.size() + " of " + interfaces + " interfaces");
    }

    /** The class under test is the module's copy (it declares the field the correction added). */
    @Test
    void theCopyOfFunctionalInterfaceLogicIsTheClassUnderTest() {
        assertDoesNotThrow(() -> FunctionalInterfaceLogic.class.getDeclaredField("ABSTRACT_METHODS_ORDER"),
                "the tests are not running against the module's copy of FunctionalInterfaceLogic");
    }
}
