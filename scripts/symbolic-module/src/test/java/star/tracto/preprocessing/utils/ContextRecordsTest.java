package star.tracto.preprocessing.utils;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import org.javatuples.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.data.enums.ContextualInfoType;
import star.tracto.preprocessing.components.Callable;
import star.tracto.preprocessing.components.Clazz;
import star.tracto.preprocessing.components.TokenStep;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the records of the classes and of the called methods given as context to a token step
 * ({@code TokenStep.ContextualInfo}). The tokens stage built them again for every token step (every method of the
 * class printed again) and kept every copy until the test class was written: on paladincloud/ce the heap of 12 GiB was
 * full of them after 26 oracles (large run of December 2026). While the parsed files are shared (the tokens stage),
 * the record of a declaration is built once and the same record is given to every step; the JSON written is the same.
 */
class ContextRecordsTest {

    @TempDir
    Path tempDir;

    private Path file;

    @BeforeEach
    void setUp() throws IOException {
        Path repoRoot = Files.createDirectories(tempDir.resolve("repo"));
        file = Files.createDirectories(repoRoot.resolve("src/main/java/com/acme")).resolve("Shape.java");
        Files.writeString(file, """
                package com.acme;

                public class Shape {
                    private int sides;

                    public Shape(int sides) {
                        this.sides = sides;
                    }

                    /** The number of sides. */
                    public int sides() {
                        return sides;
                    }

                    public Shape twice() {
                        return new Shape(2 * sides());
                    }
                }
                """);
        JavaParserUtils.setRepoJavaParser(repoRoot, Files.createDirectories(tempDir.resolve("no-libs")).toString());
    }

    @Test
    void theRecordOfAClassIsBuiltOnceWhileTheParsedFilesAreShared() throws IOException {
        JavaParserUtils.shareParsedFiles(true);
        TypeDeclaration<?> type = JavaParserUtils.sharedCompilationUnit(file).getType(0);

        Clazz first = TestUtils.processTypeDeclarationForContextualInfo(type);

        assertSame(first, TestUtils.processTypeDeclarationForContextualInfo(type));
        assertEquals("Shape", first.identifier());
        assertEquals(List.of("sides", "twice"), first.methods().stream().map(Callable::identifier).toList());
    }

    @Test
    void theRecordOfAClassIsBuiltAtEveryCallWhenTheParsedFilesAreNotShared() throws IOException {
        TypeDeclaration<?> type = JavaParserUtils.getCompilationUnit(file).getType(0);

        Clazz first = TestUtils.processTypeDeclarationForContextualInfo(type);
        Clazz second = TestUtils.processTypeDeclarationForContextualInfo(type);

        assertNotSame(first, second);
        assertEquals(first, second);
    }

    @Test
    void theRecordsOfACalledMethodAndOfACalledConstructorAreBuiltOnceWhileTheParsedFilesAreShared() throws IOException {
        JavaParserUtils.shareParsedFiles(true);
        CompilationUnit cu = JavaParserUtils.getCompilationUnit(file);
        MethodCallExpr call = cu.findFirst(MethodCallExpr.class).orElseThrow();
        ObjectCreationExpr creation = cu.findFirst(ObjectCreationExpr.class).orElseThrow();

        Callable method = TestUtils.processCallable(new MethodUsage(call.resolve()), false);
        Callable constructor = TestUtils.processCallable(creation.resolve(), false);

        assertSame(method, TestUtils.processCallable(new MethodUsage(call.resolve()), false));
        assertSame(constructor, TestUtils.processCallable(creation.resolve(), false));
        assertEquals("public int sides()", method.signature());
        assertEquals("public Shape(int sides)", constructor.signature());
    }

    /**
     * Design item 25: a called method and a constructor of a test class that hold an assertion have two records, the one
     * written to the datapoints of that test class (without body and Javadoc) and the one written to the datapoints of
     * another class (with them, as before). Both are kept on the declaration and neither is ever served for the other,
     * whichever is built first; a method without assertion has one record for both.
     */
    @Test
    void theRecordsOfACalledCallableForItsOwnTestClassAndForAnotherClassAreKeptApart() throws IOException {
        Path repoRoot = tempDir.resolve("repo");
        Path testFile = Files.createDirectories(repoRoot.resolve("src/test/java/com/acme")).resolve("ShapeTest.java");
        Files.writeString(testFile, """
                package com.acme;

                public class ShapeTest {
                    /** Creates the test. */
                    ShapeTest() {
                        assert true;
                    }

                    /** Checks the sides. */
                    static int checked(int sides) {
                        assert sides > 0;
                        return sides;
                    }

                    int plain(int sides) {
                        return sides;
                    }

                    Object make() {
                        return new ShapeTest().plain(checked(1));
                    }
                }
                """);
        JavaParserUtils.setRepoJavaParser(repoRoot, tempDir.resolve("no-libs").toString());
        JavaParserUtils.shareParsedFiles(true);
        for (boolean ownFirst : List.of(true, false)) {
            CompilationUnit cu = JavaParserUtils.getCompilationUnit(testFile);
            MethodCallExpr checked = cu.findFirst(MethodCallExpr.class, call -> call.getNameAsString().equals("checked")).orElseThrow();
            MethodCallExpr plain = cu.findFirst(MethodCallExpr.class, call -> call.getNameAsString().equals("plain")).orElseThrow();
            ObjectCreationExpr creation = cu.findFirst(ObjectCreationExpr.class).orElseThrow();

            Callable ownMethod = ownFirst ? TestUtils.processCallable(new MethodUsage(checked.resolve()), true) : null;
            Callable ownConstructor = ownFirst ? TestUtils.processCallable(creation.resolve(), true) : null;
            Callable otherMethod = TestUtils.processCallable(new MethodUsage(checked.resolve()), false);
            Callable otherConstructor = TestUtils.processCallable(creation.resolve(), false);
            if (!ownFirst) {
                ownMethod = TestUtils.processCallable(new MethodUsage(checked.resolve()), true);
                ownConstructor = TestUtils.processCallable(creation.resolve(), true);
            }

            String order = ownFirst ? " (own record first)" : " (other record first)";
            assertTrue(otherMethod.body().contains("assert sides > 0;"), otherMethod.body() + order);
            assertTrue(otherMethod.javadoc().contains("Checks the sides."), otherMethod.javadoc() + order);
            assertEquals(TestUtils.withoutBody(otherMethod), ownMethod, order);
            assertTrue(otherConstructor.body().contains("assert true;"), otherConstructor.body() + order);
            assertEquals(TestUtils.withoutBody(otherConstructor), ownConstructor, order);
            assertSame(ownMethod, TestUtils.processCallable(new MethodUsage(checked.resolve()), true), order);
            assertSame(otherMethod, TestUtils.processCallable(new MethodUsage(checked.resolve()), false), order);
            assertSame(ownConstructor, TestUtils.processCallable(creation.resolve(), true), order);
            assertSame(otherConstructor, TestUtils.processCallable(creation.resolve(), false), order);
            // Without assertion: one record, with its body, for both
            Callable plainOther = TestUtils.processCallable(new MethodUsage(plain.resolve()), false);
            assertSame(plainOther, TestUtils.processCallable(new MethodUsage(plain.resolve()), true), order);
            assertTrue(plainOther.body().contains("return sides;"), plainOther.body() + order);
        }
    }

    @Test
    void theRecordOfACalledMethodIsBuiltAtEveryCallWhenTheParsedFilesAreNotShared() throws IOException {
        MethodCallExpr call = JavaParserUtils.getCompilationUnit(file).findFirst(MethodCallExpr.class).orElseThrow();

        Callable first = TestUtils.processCallable(new MethodUsage(call.resolve()), false);
        Callable second = TestUtils.processCallable(new MethodUsage(call.resolve()), false);

        assertNotSame(first, second);
        assertEquals(first, second);
    }

    /** The names of the members of the fixture of the order of the lists, in the order in which they are put in the maps. */
    private static final List<String> NAMES = List.of("zeta", "alpha", "Beta", "b1");

    /**
     * Design item 27: every list of the contextual information of a token step is written in the order of the keys of the
     * map of the collector it is filled from ({@code String.compareTo}: the upper case before the lower case), and the
     * records of one key in the order of its list. Before, in the order of a {@code HashMap}: for each of the six maps
     * below, the order of its keys in the map is not the order of the names (checked first). The keys are the ones the
     * tokens stage writes: the declaring class and the name of a method, the qualified name of the class of a constructor,
     * the class of the type and the name of a field, the enum and the name of a constant, the qualified name of a returned
     * class; the simple name of a class at the root of the oracle. Under one key: the two overloads {@code alpha}, the two
     * constructors of the class {@code alpha}, the two fields {@code alpha} of the type {@code Part} (of two classes), the
     * two classes {@code alpha} (of two packages). The current classes are written only when the contextual information
     * is not light; the two calls of the tokens stage ask for the light one.
     */
    @Test
    void theListsOfTheContextualInformationAreInTheOrderOfTheKeys() throws Exception {
        OrderFixture fixture = new OrderFixture();
        HashMap<String, List<Path>> currentClasses = new HashMap<>();
        HashMap<String, List<Path>> returnClasses = new HashMap<>();
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fields = new HashMap<>();
        HashMap<String, List<MethodUsage>> methods = new HashMap<>();
        HashMap<String, List<ResolvedConstructorDeclaration>> constructors = new HashMap<>();
        HashMap<String, List<EnumConstantDeclaration>> enums = new HashMap<>();
        for (String name : NAMES) {
            List<Path> classPaths = new ArrayList<>(List.of(fixture.file("order", name)));
            if (name.equals("alpha")) {
                classPaths.add(fixture.file("other", name));
            }
            currentClasses.put(name, classPaths);
            returnClasses.put("com.acme.order." + name, List.of(fixture.file("order", name)));
            List<Pair<VariableDeclarator, Type>> fieldsOfName = new ArrayList<>(List.of(fixture.field("Holder", name)));
            if (name.equals("alpha")) {
                fieldsOfName.add(fixture.field("Other", name));
            }
            fields.put("com.acme.order.Part." + name, fieldsOfName);
            List<MethodUsage> overloads = fixture.methods("Holder", name);
            methods.put(overloads.get(0).declaringType().getQualifiedName() + "." + name, overloads);
            List<ResolvedConstructorDeclaration> constructorsOfClass = fixture.constructors(name);
            constructors.put(constructorsOfClass.get(0).getQualifiedName(), constructorsOfClass);
            enums.put("com.acme.order.Mode." + name, List.of(fixture.enumConstant("Mode", name)));
        }
        for (HashMap<String, ?> map : List.of(currentClasses, returnClasses, fields, methods, constructors, enums)) {
            assertNotEquals(new ArrayList<>(new TreeMap<>(map).keySet()), new ArrayList<>(map.keySet()), "the order of the HashMap");
        }
        assertEquals(List.of("com.acme.order.Holder.Beta", "com.acme.order.Holder.alpha", "com.acme.order.Holder.b1", "com.acme.order.Holder.zeta"),
                new ArrayList<>(new TreeMap<>(methods).keySet()));
        assertEquals(List.of("com.acme.order.Beta.Beta", "com.acme.order.alpha.alpha", "com.acme.order.b1.b1", "com.acme.order.zeta.zeta"),
                new ArrayList<>(new TreeMap<>(constructors).keySet()));
        Object collector = referencesCollector(currentClasses, returnClasses, fields, methods, constructors, enums);

        TokenStep.ContextualInfo info = contextualInfo(collector, false);

        assertAll(
                () -> assertEquals(List.of("com.acme.order.Beta", "com.acme.order.alpha", "com.acme.other.alpha", "com.acme.order.b1",
                        "com.acme.order.zeta"), info.currentClasses().stream().map(c -> c.packageIdentifier() + "." + c.identifier()).toList(),
                        "currentClasses"),
                () -> assertEquals(List.of("Beta", "alpha", "b1", "zeta"), info.returnClasses().stream().map(Clazz::identifier).toList(),
                        "returnClasses"),
                () -> assertEquals(List.of("public void Beta()", "public void alpha(int a)", "public void alpha(Part a)", "public void b1()",
                        "public void zeta()"), info.invokedMethods().stream().map(Callable::signature).toList(), "invokedMethods"),
                () -> assertEquals(List.of("public Beta()", "public alpha(int a)", "public alpha(Part a)", "public b1()", "public zeta()"),
                        info.invokedConstructors().stream().map(Callable::signature).toList(), "invokedConstructors"),
                () -> assertEquals(List.of("Beta", "alpha = null", "alpha", "b1", "zeta"),
                        info.fields().stream().map(TokenStep.FieldContextualInfo::declarator).toList(), "fields"),
                () -> assertEquals(List.of("Beta", "alpha", "b1", "zeta"), info.enumConstants(), "enumConstants"));
        // Light: the same lists, without the current classes
        TokenStep.ContextualInfo light = contextualInfo(collector, true);
        assertEquals(List.of(), light.currentClasses());
        assertEquals(new TokenStep.ContextualInfo(info.infoType(), List.of(), info.returnClasses(), info.invokedMethods(),
                info.invokedConstructors(), info.fields(), info.enumConstants()), light);
        // The maps of the collector are not changed
        assertEquals(List.of("zeta", "alpha", "Beta", "b1"), new ArrayList<>(currentClasses.keySet()));
    }

    /**
     * Design item 27: the order is the one of the whole keys, not the one of the names of the records alone: a method
     * {@code zeta} declared in {@code Base} comes before a method {@code alpha} declared in {@code Holder}, a field
     * {@code zeta} of the type {@code Part} before a field {@code alpha} of the type {@code Piece}, a returned class
     * {@code zeta} of the package {@code com.acme.order} before a class {@code alpha} of {@code com.acme.other}.
     */
    @Test
    void theOrderIsTheOneOfTheWholeKeys() throws Exception {
        OrderFixture fixture = new OrderFixture();
        HashMap<String, List<MethodUsage>> methods = new HashMap<>();
        methods.put("com.acme.order.Holder.alpha", fixture.methods("Holder", "alpha").subList(0, 1));
        methods.put("com.acme.order.Base.zeta", fixture.methods("Base", "zeta"));
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fields = new HashMap<>();
        fields.put("com.acme.order.Piece.alpha", List.of(fixture.field("Base", "alpha")));
        fields.put("com.acme.order.Part.zeta", List.of(fixture.field("Holder", "zeta")));
        HashMap<String, List<Path>> returnClasses = new HashMap<>();
        returnClasses.put("com.acme.other.alpha", List.of(fixture.file("other", "alpha")));
        returnClasses.put("com.acme.order.zeta", List.of(fixture.file("order", "zeta")));

        TokenStep.ContextualInfo info = contextualInfo(referencesCollector(new HashMap<>(), returnClasses, fields, methods,
                new HashMap<>(), new HashMap<>()), true);

        assertAll(
                () -> assertEquals(List.of("public void zeta()", "public void alpha(int a)"),
                        info.invokedMethods().stream().map(Callable::signature).toList(), "invokedMethods"),
                () -> assertEquals(List.of("zeta", "alpha"), info.fields().stream().map(TokenStep.FieldContextualInfo::identifier).toList(),
                        "fields"),
                () -> assertEquals(List.of("com.acme.order.zeta", "com.acme.other.alpha"),
                        info.returnClasses().stream().map(c -> c.packageIdentifier() + "." + c.identifier()).toList(), "returnClasses"));
    }

    /**
     * A repository of classes whose members are named {@code zeta}, {@code alpha}, {@code Beta} and {@code b1}, with the
     * symbol solver set on it: the members of the maps of the references of a token step.
     */
    private final class OrderFixture {

        private final Path sources;

        OrderFixture() throws IOException {
            Path repoRoot = tempDir.resolve("repo");
            sources = repoRoot.resolve("src/main/java/com/acme");
            write("order", "Part", "public class Part {\n}\n");
            write("order", "Piece", "public class Piece {\n}\n");
            write("order", "Base", """
                    public class Base {
                        public Piece alpha;

                        public void zeta() {
                        }
                    }
                    """);
            write("order", "Holder", """
                    public class Holder extends Base {
                        public Part zeta;
                        public Part alpha = null;
                        public Part Beta;
                        public Part b1;

                        public void zeta() {
                        }

                        public void alpha(int a) {
                        }

                        public void alpha(Part a) {
                        }

                        public void Beta() {
                        }

                        public void b1() {
                        }
                    }
                    """);
            write("order", "Other", """
                    public class Other {
                        public Part alpha;
                    }
                    """);
            write("order", "Mode", """
                    public enum Mode {
                        zeta, alpha, Beta, b1
                    }
                    """);
            for (String name : NAMES) {
                String constructors = name.equals("alpha")
                        ? "    public alpha(int a) {\n    }\n\n    public alpha(Part a) {\n    }\n"
                        : "    public " + name + "() {\n    }\n";
                write("order", name, "public class " + name + " {\n" + constructors + "}\n");
            }
            write("other", "alpha", "public class alpha {\n}\n");
            JavaParserUtils.setRepoJavaParser(repoRoot, Files.createDirectories(tempDir.resolve("no-libs")).toString());
        }

        private void write(String packageName, String className, String body) throws IOException {
            Path classFile = Files.createDirectories(sources.resolve(packageName)).resolve(className + ".java");
            Files.writeString(classFile, "package com.acme." + packageName + ";\n\n" + body);
        }

        Path file(String packageName, String className) {
            return sources.resolve(packageName).resolve(className + ".java");
        }

        private TypeDeclaration<?> type(String className) throws IOException {
            return JavaParserUtils.getCompilationUnit(file("order", className)).getType(0);
        }

        Pair<VariableDeclarator, Type> field(String className, String name) throws IOException {
            VariableDeclarator variable = type(className).getFieldByName(name).orElseThrow().getVariable(0);
            return new Pair<>(variable, variable.getType());
        }

        List<MethodUsage> methods(String className, String name) throws IOException {
            return type(className).getMethodsByName(name).stream().map(method -> new MethodUsage(method.resolve())).toList();
        }

        List<ResolvedConstructorDeclaration> constructors(String className) throws IOException {
            return type(className).getConstructors().stream().map(ConstructorDeclaration::resolve).toList();
        }

        EnumConstantDeclaration enumConstant(String enumName, String name) throws IOException {
            return type(enumName).asEnumDeclaration().getEntries().stream()
                    .filter(entry -> entry.getNameAsString().equals(name)).findFirst().orElseThrow();
        }
    }

    /**
     * A collector of the references of a token step (the private {@code TokensUtils.TokenReferencesCollector}, built by
     * reflection: it cannot be named outside {@code TokensUtils}), with the given maps.
     */
    private static Object referencesCollector(HashMap<String, List<Path>> currentClasses, HashMap<String, List<Path>> returnClasses,
                                              HashMap<String, List<Pair<VariableDeclarator, Type>>> fields,
                                              HashMap<String, List<MethodUsage>> methods,
                                              HashMap<String, List<ResolvedConstructorDeclaration>> constructors,
                                              HashMap<String, List<EnumConstantDeclaration>> enums) throws ReflectiveOperationException {
        Class<?> collectorClass = Class.forName(TokensUtils.class.getName() + "$TokenReferencesCollector");
        Constructor<?> constructor = collectorClass.getDeclaredConstructor(ContextualInfoType.class, HashMap.class, HashMap.class,
                HashMap.class, HashMap.class, HashMap.class, HashMap.class, HashMap.class, HashMap.class, HashMap.class);
        constructor.setAccessible(true);
        return constructor.newInstance(ContextualInfoType.FIELD_RETURN, new HashMap<>(), new HashMap<>(), new HashMap<>(),
                currentClasses, returnClasses, fields, methods, constructors, enums);
    }

    /** The contextual information of a token step from a collector of its references ({@code generateTokenStepContextualInfo}). */
    private static TokenStep.ContextualInfo contextualInfo(Object collector, boolean light) throws ReflectiveOperationException {
        Method generate = TokensUtils.class.getMethod("generateTokenStepContextualInfo", collector.getClass(), boolean.class);
        return (TokenStep.ContextualInfo) generate.invoke(null, collector, light);
    }
}
