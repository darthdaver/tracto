package star.tracto.javaparser;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.reflectionmodel.ReflectionInterfaceDeclaration;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import star.tracto.StartupChecks;

import java.lang.constant.ClassDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.TypeVariable;
import java.net.URI;
import java.nio.channels.AsynchronousByteChannel;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Pins the functional method that FunctionalInterfaceLogic.getFunctionalMethod finds. In JavaParser 3.28.2 the
 * answer depended on the order of a HashSet of MethodUsage (identity hash): for java.util.List it threw an
 * UnsupportedOperationException in a few runs of a thousand. The module carries a corrected copy of the class
 * under src/main/java. Each question builds a new declaration, so new MethodUsage objects with new identity hashes.
 * The tests named knownLimit pin answers that javac would not give: the copy keeps them (they are not caused by the
 * order of a hash set).
 */
class FunctionalMethodTest {

    private static final ReflectionTypeSolver SOLVER = new ReflectionTypeSolver();

    /** A sub-interface redeclaring the method of Function, and one that only inherits it, in a package after java. */
    private static final String UNARY_OP_AFTER_JAVA = """
            package org.example;
            import java.util.function.Function;
            interface UnaryOp<T> extends Function<T, T> { T apply(T t); }
            interface Sub2 extends UnaryOp<String> { }
            """;

    /** The same in a package that sorts before java. */
    private static final String UNARY_OP_BEFORE_JAVA = """
            package com.example;
            import java.util.function.Function;
            interface UnaryOp<T> extends Function<T, T> { T apply(T t); }
            """;

    private static final String SUB = """
            package org.example;
            import java.util.function.Supplier;
            interface Sub<E> extends Supplier<E> { E get(); }
            """;

    /** A generic method overridden with another name for its type parameter; G sorts before H. */
    private static final String GENERIC_METHOD = """
            interface G { <T> T m(T t); }
            interface H extends G { <U> U m(U u); }
            """;

    private static final String ANOTHER_SIGNATURE = """
            interface Base { Object value(); }
            interface Derived extends Base { String value(); void zero(); }
            """;

    private static final String TEXT = """
            package org.example;
            import java.util.function.Supplier;
            interface Text extends Supplier<String> { String get(); }
            """;

    private static final String COVARIANT = """
            interface Base { Object value(); }
            interface Derived extends Base { String value(); }
            """;

    private static final String X1 = """
            interface A<T> { T get(); }
            interface B { Object get(); }
            interface C extends A<String>, B { String get(); }
            """;

    private static final String X2 = """
            interface A { Object get(); }
            interface B<T> { T get(); }
            interface C extends A, B<String> { }
            """;

    private static final String X3 = """
            interface A<T> { T apply(T t); }
            interface B { Object apply(String s); }
            interface C extends A<String>, B { String apply(String s); }
            """;

    private static final String X4 = """
            interface A<T extends Number> { void f(T t); }
            interface B<T extends CharSequence> { void f(T t); }
            interface C extends A<Integer>, B<String> { }
            """;

    private static ResolvedReferenceTypeDeclaration declaration(Class<?> type) {
        return new ReflectionInterfaceDeclaration(type, SOLVER);
    }

    private static CompilationUnit parse(String source) {
        ParserConfiguration configuration = new ParserConfiguration()
                .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver()));
        return new JavaParser(configuration).parse(source).getResult().orElseThrow();
    }

    /** The interface of the given name in the source, resolved by the symbol solver. */
    private static ResolvedReferenceTypeDeclaration declaration(String source, String name) {
        return parse(source).getInterfaceByName(name).orElseThrow().resolve();
    }

    /**
     * The answer as text: "functional" and the qualified signature of the declaration of the method, "not
     * functional", or "exception" and the exception.
     */
    private static String answer(ResolvedReferenceTypeDeclaration declaration) {
        try {
            return describe(FunctionalInterfaceLogic.getFunctionalMethod(declaration));
        } catch (RuntimeException e) {
            return "exception " + e;
        }
    }

    private static String describe(Optional<MethodUsage> method) {
        return method.map(m -> "functional " + m.getDeclaration().getQualifiedSignature()).orElse("not functional");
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

    /** The qualified name of the type that declares the functional method, asked 20 times. */
    private static Map<String, Integer> declaringTypes(String source, String name) {
        Map<String, Integer> declaringTypes = new TreeMap<>();
        for (int i = 0; i < 20; i++) {
            String declaringType;
            try {
                declaringType = FunctionalInterfaceLogic.getFunctionalMethod(declaration(source, name))
                        .map(m -> m.declaringType().getQualifiedName()).orElse("not functional");
            } catch (RuntimeException e) {
                declaringType = "exception " + e;
            }
            declaringTypes.merge(declaringType, 1, Integer::sum);
        }
        return declaringTypes;
    }

    private static String functionalMethodName(ResolvedReferenceTypeDeclaration declaration) {
        Optional<MethodUsage> method = FunctionalInterfaceLogic.getFunctionalMethod(declaration);
        return method.map(MethodUsage::getName).orElse("(not functional)");
    }

    /** The public interfaces of java.base (the loop of the investigation), by name. */
    private static List<Class<?>> publicInterfacesOfJavaBase() throws Exception {
        List<String> names = new ArrayList<>();
        Path root = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules/java.base/java");
        try (Stream<Path> paths = Files.walk(root)) {
            paths.map(Path::toString)
                    .filter(path -> path.endsWith(".class") && !path.contains("$"))
                    .forEach(path -> names.add(path.substring("/modules/java.base/".length())
                            .replace(".class", "").replace('/', '.')));
        }
        Collections.sort(names);
        List<Class<?>> interfaces = new ArrayList<>();
        for (String name : names) {
            Class<?> type;
            try {
                type = Class.forName(name, false, FunctionalMethodTest.class.getClassLoader());
            } catch (Throwable t) {
                continue;
            }
            if (type.isInterface() && !type.isAnnotation() && Modifier.isPublic(type.getModifiers())) {
                interfaces.add(type);
            }
        }
        return interfaces;
    }

    /** The answers of 20 questions for every public interface of java.base, by name. */
    private static Map<String, Map<String, Integer>> answersOfJavaBase() throws Exception {
        Map<String, Map<String, Integer>> answers = new TreeMap<>();
        for (Class<?> type : publicInterfacesOfJavaBase()) {
            answers.put(type.getName(), answers(() -> declaration(type), 20));
        }
        return answers;
    }

    private static <T> List<List<T>> permutations(List<T> elements) {
        if (elements.isEmpty()) {
            return List.of(List.of());
        }
        List<List<T>> permutations = new ArrayList<>();
        for (int i = 0; i < elements.size(); i++) {
            List<T> rest = new ArrayList<>(elements);
            T first = rest.remove(i);
            for (List<T> tail : permutations(rest)) {
                List<T> permutation = new ArrayList<>();
                permutation.add(first);
                permutation.addAll(tail);
                permutations.add(permutation);
            }
        }
        return permutations;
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
        assertEquals(Map.of("not functional", 200), answers(() -> declaration(ANOTHER_SIGNATURE, "Derived"), 200));
    }

    /**
     * Text.get() returns String and qualifies; Supplier.get() returns T and does not (3.28.2 does not substitute
     * T). 3.28.2 answered "functional Text.get()" when Text.get() came first in the set and "not functional"
     * otherwise, without an exception. The answer is Text.get() every time, whatever the names (here Supplier.get()
     * comes first in the order of the qualified signatures).
     */
    @Test
    void aMethodRedeclaredWithTheTypeArgumentIsTheFunctionalMethod() {
        assertEquals(Map.of("functional org.example.Text.get()", 200),
                answers(() -> declaration(TEXT, "Text"), 200));
    }

    /**
     * UnaryOp.apply(T) and Function.apply(T) both qualify (their return types are type variables). The method of
     * the interface itself is the functional method, not the one it overrides, whatever the package: org.example
     * sorts after java.util.function, com.example before it.
     */
    @Test
    void theMethodOfTheInterfaceItselfIsChosenOverTheMethodItOverrides() {
        assertAll(
                () -> assertEquals(Map.of("org.example.UnaryOp", 20),
                        declaringTypes(UNARY_OP_AFTER_JAVA, "UnaryOp"), "package after java"),
                () -> assertEquals(Map.of("com.example.UnaryOp", 20),
                        declaringTypes(UNARY_OP_BEFORE_JAVA, "UnaryOp"), "package before java"),
                () -> assertEquals(Map.of("org.example.Sub", 20), declaringTypes(SUB, "Sub"), "Sub"));
    }

    /** H.m(U) overrides G.m(T): H's method is the functional method of H, although G sorts first. */
    @Test
    void aGenericMethodOverriddenWithAnotherTypeParameterNameIsTheOverridingOne() {
        assertEquals(Map.of("H", 20), declaringTypes(GENERIC_METHOD, "H"));
    }

    /** Sub2 declares nothing: the method of the nearer ancestor UnaryOp is chosen over Function's. */
    @Test
    void anInterfaceThatOnlyInheritsGetsTheMethodOfTheNearestAncestor() {
        assertEquals(Map.of("org.example.UnaryOp", 20), declaringTypes(UNARY_OP_AFTER_JAVA, "Sub2"));
    }

    /**
     * I extends both Zed and Bee, and Zed extends Bee: Zed.get() overrides Bee.get(). Both are direct supertypes of
     * I (shortest distance 1 for both), but the longest chain puts Bee at depth 2 (I, Zed, Bee): Zed's method is
     * chosen, in both orders of the extends clause (Bee sorts before Zed).
     */
    @Test
    void theLongestChainPutsAnOverridingAncestorBeforeTheOneItOverrides() {
        String zedFirst = """
                interface Bee<T> { T get(); }
                interface Zed<U> extends Bee<U> { U get(); }
                interface I extends Zed<String>, Bee<String> { }
                """;
        String beeFirst = """
                interface Bee<T> { T get(); }
                interface Zed<U> extends Bee<U> { U get(); }
                interface I extends Bee<String>, Zed<String> { }
                """;
        assertAll(
                () -> assertEquals(Map.of("Zed", 20), declaringTypes(zedFirst, "I"), "I extends Zed, Bee"),
                () -> assertEquals(Map.of("Zed", 20), declaringTypes(beeFirst, "I"), "I extends Bee, Zed"));
    }

    /** The body of a lambda whose target type redeclares the functional method is resolved (20 times). */
    @Test
    void aLambdaWhoseTargetRedeclaresTheFunctionalMethodIsResolved() {
        String source = UNARY_OP_AFTER_JAVA + """
                class Use { void use() { UnaryOp<String> op = s -> s.trim(); } }
                """;
        Map<String, Integer> results = new TreeMap<>();
        for (int i = 0; i < 20; i++) {
            MethodCallExpr trim = parse(source)
                    .findFirst(MethodCallExpr.class, call -> call.getNameAsString().equals("trim")).orElseThrow();
            String result;
            try {
                result = trim.resolve().getQualifiedSignature();
            } catch (RuntimeException e) {
                result = "exception " + e;
            }
            results.merge(result, 1, Integer::sum);
        }
        assertEquals(Map.of("java.lang.String.trim()", 20), results);
    }

    /**
     * Known limit. javac: C is functional, its method C.get() (String is substitutable for T = String and for
     * Object). The copy: not functional, because 3.28.2 compares the return type T of A.get() without substituting
     * String. 3.28.2 threw or answered "not functional", depending on the order (it threw under the constant hash).
     */
    @Test
    void knownLimitARedeclarationOverATypeVariableAndObjectIsNotFunctional() {
        assertEquals(Map.of("not functional", 20), answers(() -> declaration(X1, "C"), 20));
    }

    /**
     * Known limit. javac: C is functional, and its function type returns String (B<String>.get()). The copy:
     * functional A.get(), which returns Object (3.28.2 cannot express B<String>.get()); 3.28.2 answered that or
     * "not functional", depending on the order.
     */
    @Test
    void knownLimitTheFunctionalMethodReturnsObjectWhereJavacHasString() {
        assertEquals(Map.of("functional A.get()", 20), answers(() -> declaration(X2, "C"), 20));
    }

    /**
     * Known limit. Two unrelated ancestors at the same depth both qualify, and the tie is decided by the name of the
     * declaring type (the fixed order). javac: I is functional and its function type returns String (Bee<String>).
     * The copy: Ay.get() (T = Object), because Ay sorts before Bee; with Ay renamed Zy, Bee.get() (U = String).
     * Choosing by the type arguments would need the substitution 3.28.2 does not do (the X2 limit).
     */
    @Test
    void knownLimitATieBetweenUnrelatedAncestorsIsDecidedByTheName() {
        String ay = """
                interface Ay<T> { T get(); }
                interface Bee<U> { U get(); }
                interface I extends Ay<Object>, Bee<String> { }
                """;
        String zy = """
                interface Zy<T> { T get(); }
                interface Bee<U> { U get(); }
                interface I extends Zy<Object>, Bee<String> { }
                """;
        assertAll(
                () -> assertEquals(Map.of("Ay", 20), declaringTypes(ay, "I"), "Ay<Object>, Bee<String>"),
                () -> assertEquals(Map.of("Bee", 20), declaringTypes(zy, "I"), "Zy<Object>, Bee<String>"));
    }

    /**
     * Known limit. javac: C is functional, its method C.apply(String). The copy: not functional, because the
     * parameter of A<String>.apply is kept as T, which does not match String. 3.28.2 threw or answered "not
     * functional", depending on the order.
     */
    @Test
    void knownLimitAParameterOfATypeArgumentDoesNotMatch() {
        assertEquals(Map.of("not functional", 20), answers(() -> declaration(X3, "C"), 20));
    }

    /**
     * Known limit. javac: C is not functional (f(Integer) and f(String) are two methods that do not override each
     * other). The copy: functional A.f(T), because both signatures print as f(T). 3.28.2 answered A.f(T) or B.f(T),
     * depending on the order.
     */
    @Test
    void knownLimitTwoMethodsOnTypeVariablesOfTheSameNameAreOne() {
        assertEquals(Map.of("functional A.f(T)", 20), answers(() -> declaration(X4, "C"), 20));
    }

    /**
     * Known limit. javac: Derived is functional, its method Derived.value() (String is a subtype of Object). The
     * copy throws, as 3.28.2 does in every order: the comparison of the return types Object and String is not
     * implemented (Return-Type-Substituable must be implemented on reference type). Answering it is not part of
     * this correction.
     */
    @Test
    void knownLimitAnOverrideWithACovariantReturnTypeThrows() {
        Map<String, Integer> answers = answers(() -> declaration(COVARIANT, "Derived"), 20);
        assertEquals(1, answers.size(), answers.toString());
        String answer = answers.keySet().iterator().next();
        assertTrue(answer.startsWith("exception java.lang.UnsupportedOperationException: Return-Type-Substituable"),
                answer);
    }

    /**
     * The part of the corrected method that takes the methods of getAllMethods() (a private method of the copy,
     * called by reflection) is given every order of the abstract methods: one answer per interface, the answer of
     * getFunctionalMethod. Independent of the identity hash and of chance.
     */
    @Test
    void everyOrderOfTheAbstractMethodsGivesOneAnswer() throws Exception {
        Method functionalMethod = FunctionalInterfaceLogic.class.getDeclaredMethod(
                "functionalMethod", ResolvedReferenceTypeDeclaration.class, Collection.class);
        functionalMethod.setAccessible(true);
        Map<String, Supplier<ResolvedReferenceTypeDeclaration>> inputs = new LinkedHashMap<>();
        inputs.put("MethodHandleDesc", () -> declaration(MethodHandleDesc.class));
        inputs.put("ClassDesc", () -> declaration(ClassDesc.class));
        inputs.put("AsynchronousByteChannel", () -> declaration(AsynchronousByteChannel.class));
        inputs.put("TypeVariable", () -> declaration(TypeVariable.class));
        inputs.put("UnaryOp after java", () -> declaration(UNARY_OP_AFTER_JAVA, "UnaryOp"));
        inputs.put("Sub2", () -> declaration(UNARY_OP_AFTER_JAVA, "Sub2"));
        inputs.put("UnaryOp before java", () -> declaration(UNARY_OP_BEFORE_JAVA, "UnaryOp"));
        inputs.put("Sub", () -> declaration(SUB, "Sub"));
        inputs.put("generic method", () -> declaration(GENERIC_METHOD, "H"));
        inputs.put("another signature", () -> declaration(ANOTHER_SIGNATURE, "Derived"));
        inputs.put("Text", () -> declaration(TEXT, "Text"));
        inputs.put("covariant", () -> declaration(COVARIANT, "Derived"));
        inputs.put("X1", () -> declaration(X1, "C"));
        inputs.put("X2", () -> declaration(X2, "C"));
        inputs.put("X3", () -> declaration(X3, "C"));
        inputs.put("X4", () -> declaration(X4, "C"));
        List<String> failures = new ArrayList<>();
        int orders = 0;
        for (Map.Entry<String, Supplier<ResolvedReferenceTypeDeclaration>> input : inputs.entrySet()) {
            ResolvedReferenceTypeDeclaration declaration = input.getValue().get();
            List<MethodUsage> abstractMethods = declaration.getAllMethods().stream()
                    .filter(m -> m.getDeclaration().isAbstract())
                    .collect(Collectors.toList());
            assertTrue(abstractMethods.size() >= 2 && abstractMethods.size() <= 7,
                    input.getKey() + ": " + abstractMethods.size() + " abstract methods");
            Set<String> answers = new TreeSet<>();
            for (List<MethodUsage> order : permutations(abstractMethods)) {
                orders++;
                try {
                    @SuppressWarnings("unchecked")
                    Optional<MethodUsage> method =
                            (Optional<MethodUsage>) functionalMethod.invoke(null, declaration, order);
                    answers.add(describe(method));
                } catch (InvocationTargetException e) {
                    answers.add("exception " + e.getCause());
                }
            }
            if (!answers.equals(Set.of(answer(declaration)))) {
                failures.add(input.getKey() + ": " + answers + ", getFunctionalMethod: " + answer(declaration));
            }
        }
        assertTrue(orders > 6000, orders + " orders");
        assertEquals(List.of(), failures);
    }

    /**
     * The loop of the investigation over the public interfaces of java.base, 20 questions each: one answer per
     * interface, never an exception, and the answers of a few interfaces that do not change between JDKs.
     */
    @Test
    void everyPublicInterfaceOfJavaBase() throws Exception {
        Map<String, Map<String, Integer>> answers = answersOfJavaBase();
        List<String> failures = new ArrayList<>();
        answers.forEach((name, counts) -> {
            if (counts.size() != 1 || counts.keySet().iterator().next().startsWith("exception")) {
                failures.add(name + " " + counts);
            }
        });
        assertTrue(answers.size() > 0, "no public interface found in java.base");
        assertEquals(List.of(), failures, failures.size() + " of " + answers.size() + " interfaces");
        Map<String, String> expected = new TreeMap<>(Map.of(
                "java.lang.Runnable", "functional java.lang.Runnable.run()",
                "java.lang.Iterable", "functional java.lang.Iterable.iterator()",
                "java.lang.Comparable", "functional java.lang.Comparable.compareTo(T)",
                "java.util.Comparator", "functional java.util.Comparator.compare(T, T)",
                "java.util.function.Function", "functional java.util.function.Function.apply(T)",
                "java.util.concurrent.Callable", "functional java.util.concurrent.Callable.call()",
                "java.util.Iterator", "not functional",
                "java.util.List", "not functional",
                "java.util.Map", "not functional"));
        Map<String, String> actual = new TreeMap<>();
        expected.keySet().forEach(name -> actual.put(name, String.join(", ", answers.get(name).keySet())));
        assertEquals(expected, actual);
    }

    /**
     * The numbers of functional and not functional public interfaces of java.base, pinned for JDK 21, the JDK of the
     * project (the copy and 3.28.2 under the constant hash agree on every one of the 272). Not checked on another JDK.
     */
    @Test
    void theNumbersOfJavaBaseOnJdk21() throws Exception {
        int feature = Runtime.version().feature();
        assumeTrue(feature == 21, "the numbers of java.base are pinned for JDK 21: not checked on this JDK ("
                + Runtime.version() + ")");
        Map<String, Map<String, Integer>> answers = answersOfJavaBase();
        long functional = answers.values().stream()
                .filter(counts -> counts.keySet().iterator().next().startsWith("functional")).count();
        long notFunctional = answers.values().stream()
                .filter(counts -> counts.keySet().iterator().next().equals("not functional")).count();
        assertEquals("272 interfaces, 105 functional, 167 not functional",
                answers.size() + " interfaces, " + functional + " functional, " + notFunctional + " not functional");
    }

    /** The class under test is the module's copy (it declares the field the correction added). */
    @Test
    void theCopyOfFunctionalInterfaceLogicIsTheClassUnderTest() {
        assertDoesNotThrow(() -> FunctionalInterfaceLogic.class.getDeclaredField(StartupChecks.FUNCTIONAL_INTERFACE_LOGIC_FIELD),
                "the tests are not running against the module's copy of FunctionalInterfaceLogic");
    }
}
