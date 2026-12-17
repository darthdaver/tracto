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
import java.util.Map;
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

    /**
     * Design item A3 of the JavaParser corrections: in the class lists of a token step, the record of a class declared
     * without a {@code package} (the default package) has the empty package and the name of the class. Before, the record
     * took the package as the qualified name of the class up to its last dot, which the name does not have
     * ({@code substring(0, -1)}): the exception left the contextual information, and the token step was lost.
     */
    @Test
    void inTheClassListsTheRecordOfAClassWithoutAPackageHasTheEmptyPackage() throws Exception {
        Path part = writeClassWithoutPackage("Part", """
                public class Part {
                    public int size() {
                        return 1;
                    }
                }
                """);
        HashMap<String, List<Path>> returnClasses = new HashMap<>(Map.of("Part", List.of(part)));

        TokenStep.ContextualInfo info = contextualInfo(referencesCollector(new HashMap<>(returnClasses), returnClasses,
                new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>()), false);

        for (List<Clazz> classes : List.of(info.currentClasses(), info.returnClasses())) {
            assertEquals(1, classes.size(), classes.toString());
            assertEquals("", classes.get(0).packageIdentifier());
            assertEquals("Part", classes.get(0).identifier());
            assertEquals(List.of("size"), classes.get(0).methods().stream().map(Callable::identifier).toList());
        }
    }

    /**
     * Design item A3 of the JavaParser corrections: a field whose type is a class declared without a {@code package} has
     * its record in the fields list of a token step, with the record of that class (the empty package, the name of the
     * class). Before, building the record of the class threw ({@code substring(0, -1)}), the exception was caught and the
     * field was left out of the list without a word in the dataset.
     */
    @Test
    void aFieldWhoseTypeIsAClassWithoutAPackageHasItsRecord() throws Exception {
        writeClassWithoutPackage("Part", """
                public class Part {
                }
                """);
        Path holder = writeClassWithoutPackage("Holder", """
                public class Holder {
                    public Part part;
                }
                """);
        VariableDeclarator part = JavaParserUtils.getCompilationUnit(holder).getType(0).getFieldByName("part").orElseThrow().getVariable(0);
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fields = new HashMap<>(Map.of("Part.part", List.of(new Pair<>(part, part.getType()))));

        TokenStep.ContextualInfo info = contextualInfo(referencesCollector(new HashMap<>(), new HashMap<>(), fields,
                new HashMap<>(), new HashMap<>(), new HashMap<>()), true);

        assertEquals(1, info.fields().size(), info.fields().toString());
        TokenStep.FieldContextualInfo field = info.fields().get(0);
        assertEquals("part", field.identifier());
        assertEquals("public Part part;", field.fullSignature());
        assertEquals("", field.clazz().packageIdentifier());
        assertEquals("Part", field.clazz().identifier());
    }

    /** Writes a class without a {@code package} in {@code src/main/java} of the repository and configures the parser on it again. */
    private Path writeClassWithoutPackage(String className, String source) throws IOException {
        Path repoRoot = tempDir.resolve("repo");
        Path classFile = Files.writeString(Files.createDirectories(repoRoot.resolve("src/main/java")).resolve(className + ".java"), source);
        JavaParserUtils.setRepoJavaParser(repoRoot, tempDir.resolve("no-libs").toString());
        return classFile;
    }

    /**
     * The names of the members of the first fixture of the order of the lists, in the order in which they are put in the
     * maps, each with the package of the classes that declare it (or of its class, its type, its enum).
     */
    private static final List<List<String>> NAMES = List.of(List.of("zeta", "a"), List.of("alpha", "d"), List.of("Beta", "c"), List.of("b1", "b"));

    /**
     * Design item 27: every list of the contextual information of a token step is in the order of what its records say
     * ({@code String.compareTo}, the upper case before the lower case): the called methods and constructors by name, then
     * by signature; the fields by name, then by signature; the classes by simple name, then by package; the enum
     * constants by themselves. The maps of the collector are walked in the order of their keys first, which keeps the
     * order of the records these values do not tell apart. The keys are the ones the tokens stage builds (the
     * declaring class and the name of a method, the class of a constructor and its name, the type and the name of a
     * field, the enum and the name of a constant, the qualified name of a class), in four packages, so that for each of
     * the six maps the order of the {@code HashMap}, the order of the keys and the order of the names all differ
     * (checked first). Under one key: the two overloads {@code alpha} and the two constructors of the class
     * {@code alpha} (in the order of the source, {@code int} first; by signature {@code T} comes first), the two fields
     * {@code alpha} of the type {@code T} ({@code public} first; by signature {@code protected} comes first), the two
     * member classes {@code alpha} of {@code Outer} (the one nested in {@code Inner} first, as the file lists them; by
     * package {@code com.acme.c.Outer} comes first). The current classes are written only when the contextual
     * information is not light; the two calls of the tokens stage ask for the light one.
     */
    @Test
    void theListsOfTheContextualInformationAreInTheOrderOfWhatTheirRecordsSay() throws Exception {
        OrderFixture fixture = new OrderFixture();
        HashMap<String, List<Path>> currentClasses = new HashMap<>();
        HashMap<String, List<Path>> returnClasses = new HashMap<>();
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fields = new HashMap<>();
        HashMap<String, List<MethodUsage>> methods = new HashMap<>();
        HashMap<String, List<ResolvedConstructorDeclaration>> constructors = new HashMap<>();
        HashMap<String, List<EnumConstantDeclaration>> enums = new HashMap<>();
        for (List<String> member : NAMES) {
            String name = member.get(0);
            String packageName = member.get(1);
            String classKey = name.equals("alpha") ? "com.acme.c.Outer.alpha" : "com.acme." + packageName + "." + name;
            Path classFile = name.equals("alpha") ? fixture.file("c", "Outer") : fixture.file(packageName, name);
            currentClasses.put(classKey, List.of(classFile));
            returnClasses.put(classKey, List.of(classFile));
            List<Pair<VariableDeclarator, Type>> fieldsOfName = new ArrayList<>(List.of(fixture.field(packageName, "K", name)));
            if (name.equals("alpha")) {
                fieldsOfName.add(fixture.field(packageName, "K2", name));
            }
            fields.put("com.acme." + packageName + ".T." + name, fieldsOfName);
            List<MethodUsage> overloads = fixture.methods(packageName, "K", name);
            methods.put(overloads.get(0).declaringType().getQualifiedName() + "." + name, overloads);
            List<ResolvedConstructorDeclaration> constructorsOfClass = fixture.constructors(packageName, name);
            constructors.put(constructorsOfClass.get(0).getQualifiedName(), constructorsOfClass);
            enums.put("com.acme." + packageName + ".E." + name, List.of(fixture.enumConstant(packageName, "E", name)));
        }
        assertEquals(List.of("com.acme.a.K.zeta", "com.acme.b.K.b1", "com.acme.c.K.Beta", "com.acme.d.K.alpha"),
                new ArrayList<>(new TreeMap<>(methods).keySet()));
        assertEquals(List.of("com.acme.a.zeta.zeta", "com.acme.b.b1.b1", "com.acme.c.Beta.Beta", "com.acme.d.alpha.alpha"),
                new ArrayList<>(new TreeMap<>(constructors).keySet()));
        Map<String, HashMap<String, ? extends List<?>>> maps = Map.of("currentClasses", currentClasses, "returnClasses", returnClasses,
                "fields", fields, "invokedMethods", methods, "invokedConstructors", constructors, "enumConstants", enums);
        Map<String, Map<String, List<?>>> before = new TreeMap<>();
        maps.forEach((list, map) -> {
            assertHashKeyAndNameOrdersDiffer(map, list);
            before.put(list, deepCopy(map));
        });
        Object collector = referencesCollector(currentClasses, returnClasses, fields, methods, constructors, enums);

        TokenStep.ContextualInfo info = contextualInfo(collector, false);

        List<String> classes = List.of("com.acme.c.Beta", "com.acme.c.Outer.alpha", "com.acme.c.Outer.Inner.alpha", "com.acme.b.b1", "com.acme.a.zeta");
        assertAll(
                () -> assertEquals(classes, info.currentClasses().stream().map(c -> c.packageIdentifier() + "." + c.identifier()).toList(),
                        "currentClasses"),
                () -> assertEquals(classes, info.returnClasses().stream().map(c -> c.packageIdentifier() + "." + c.identifier()).toList(),
                        "returnClasses"),
                () -> assertEquals(List.of("public void Beta()", "public void alpha(T a)", "public void alpha(int a)", "public void b1()",
                        "public void zeta()"), info.invokedMethods().stream().map(Callable::signature).toList(), "invokedMethods"),
                () -> assertEquals(List.of("public Beta()", "public alpha(T a)", "public alpha(int a)", "public b1()", "public zeta()"),
                        info.invokedConstructors().stream().map(Callable::signature).toList(), "invokedConstructors"),
                () -> assertEquals(List.of("public T Beta;", "protected T alpha;", "public T alpha;", "public T b1;", "public T zeta;"),
                        info.fields().stream().map(TokenStep.FieldContextualInfo::fullSignature).toList(), "fields"),
                () -> assertEquals(List.of("Beta", "alpha", "b1", "zeta"), info.enumConstants(), "enumConstants"));
        // Light: the same lists, without the current classes
        TokenStep.ContextualInfo light = contextualInfo(collector, true);
        assertEquals(List.of(), light.currentClasses());
        assertEquals(new TokenStep.ContextualInfo(info.infoType(), List.of(), info.returnClasses(), info.invokedMethods(),
                info.invokedConstructors(), info.fields(), info.enumConstants()), light);
        // The maps of the collector and their lists are not changed
        maps.forEach((list, map) -> assertEquals(before.get(list), deepCopy(map), list));
    }

    /**
     * Design item 27: records that their name and their signature (or package) do not tell apart keep the order of the
     * keys of their map: the methods {@code size()} of {@code Base} and of {@code Kid} (two records, their bodies
     * differ), the fields {@code public Tag alpha;} whose types are the classes {@code Tag} of two packages, the
     * constructors {@code public omega()} of the classes {@code omega} of two packages; in each map the {@code HashMap}
     * gives the other order. Across classes the name decides, not the key: the method {@code alpha} of {@code Kid} comes
     * before the method {@code zeta} of {@code Base} (key {@code com.acme.order.Base.zeta} first), the field {@code alpha}
     * of the type {@code Piece} before the field {@code zeta} of the type {@code Part}, the class
     * {@code com.acme.other.alpha} before {@code com.acme.order.zeta}.
     */
    @Test
    void recordsThatTheirValuesDoNotTellApartKeepTheOrderOfTheKeys() throws Exception {
        OrderFixture fixture = new OrderFixture();
        HashMap<String, List<MethodUsage>> methods = new HashMap<>();
        methods.put("com.acme.order.Kid.size", fixture.methods("order", "Kid", "size"));
        methods.put("com.acme.order.Base.size", fixture.methods("order", "Base", "size"));
        methods.put("com.acme.order.Base.zeta", fixture.methods("order", "Base", "zeta"));
        methods.put("com.acme.order.Kid.alpha", fixture.methods("order", "Kid", "alpha"));
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fields = new HashMap<>();
        fields.put("com.acme.other.Tag.alpha", List.of(fixture.field("other", "Holder", "alpha")));
        fields.put("com.acme.order.Tag.alpha", List.of(fixture.field("order", "Holder", "alpha")));
        fields.put("com.acme.order.Part.zeta", List.of(fixture.field("order", "Kid", "zeta")));
        fields.put("com.acme.order.Piece.alpha", List.of(fixture.field("order", "Base", "alpha")));
        HashMap<String, List<ResolvedConstructorDeclaration>> constructors = new HashMap<>();
        constructors.put("com.acme.other.omega.omega", fixture.constructors("other", "omega"));
        constructors.put("com.acme.order.omega.omega", fixture.constructors("order", "omega"));
        HashMap<String, List<Path>> returnClasses = new HashMap<>();
        returnClasses.put("com.acme.other.alpha", List.of(fixture.file("other", "alpha")));
        returnClasses.put("com.acme.order.zeta", List.of(fixture.file("order", "zeta")));
        List<String> methodsInTheMap = new ArrayList<>(methods.keySet());
        assertTrue(methodsInTheMap.indexOf("com.acme.order.Kid.size") < methodsInTheMap.indexOf("com.acme.order.Base.size"), methodsInTheMap.toString());
        List<String> fieldsInTheMap = new ArrayList<>(fields.keySet());
        assertTrue(fieldsInTheMap.indexOf("com.acme.other.Tag.alpha") < fieldsInTheMap.indexOf("com.acme.order.Tag.alpha"), fieldsInTheMap.toString());
        assertEquals(List.of("com.acme.other.omega.omega", "com.acme.order.omega.omega"), new ArrayList<>(constructors.keySet()));

        TokenStep.ContextualInfo info = contextualInfo(referencesCollector(new HashMap<>(), returnClasses, fields, methods,
                constructors, new HashMap<>()), true);

        assertAll(
                () -> assertEquals(List.of("public void alpha(int a)", "public int size() in Base", "public int size() in Kid", "public void zeta()"),
                        info.invokedMethods().stream().map(m -> m.signature() + (m.body().contains("return 1;") ? " in Base"
                                : m.body().contains("return 2;") ? " in Kid" : "")).toList(), "invokedMethods"),
                () -> assertEquals(List.of("public omega() of com.acme.order", "public omega() of com.acme.other"),
                        info.invokedConstructors().stream().map(c -> c.signature() + (c.body().contains("int order") ? " of com.acme.order"
                                : c.body().contains("int other") ? " of com.acme.other" : "")).toList(), "invokedConstructors"),
                () -> assertEquals(List.of("public Piece alpha; com.acme.order.Piece", "public Tag alpha; com.acme.order.Tag",
                                "public Tag alpha; com.acme.other.Tag", "public Part zeta; com.acme.order.Part"),
                        info.fields().stream().map(f -> f.fullSignature() + " " + f.clazz().packageIdentifier() + "." + f.clazz().identifier()).toList(),
                        "fields"),
                () -> assertEquals(List.of("com.acme.other.alpha", "com.acme.order.zeta"),
                        info.returnClasses().stream().map(c -> c.packageIdentifier() + "." + c.identifier()).toList(), "returnClasses"));
    }

    /** Checks that the order of the keys of a map in the map, their order and the order of their names all differ. */
    private static void assertHashKeyAndNameOrdersDiffer(HashMap<String, ?> map, String list) {
        List<String> inTheMap = map.keySet().stream().map(key -> key.substring(key.lastIndexOf('.') + 1)).toList();
        List<String> byKey = new TreeMap<>(map).keySet().stream().map(key -> key.substring(key.lastIndexOf('.') + 1)).toList();
        List<String> byName = inTheMap.stream().sorted().toList();
        assertNotEquals(byKey, inTheMap, list + ": the order of the HashMap is the order of the keys");
        assertNotEquals(byName, inTheMap, list + ": the order of the HashMap is the order of the names");
        assertNotEquals(byName, byKey, list + ": the order of the keys is the order of the names");
    }

    /** A copy of a map of the collector and of its lists. */
    private static Map<String, List<?>> deepCopy(HashMap<String, ? extends List<?>> map) {
        Map<String, List<?>> copy = new TreeMap<>();
        map.forEach((key, value) -> copy.put(key, new ArrayList<>(value)));
        return copy;
    }

    /**
     * A repository whose classes hold the members of the maps of the references of a token step, with the symbol solver
     * set on it: in the packages {@code com.acme.a} to {@code com.acme.d}, the members named {@code zeta}, {@code b1},
     * {@code Beta} and {@code alpha} (first test); in {@code com.acme.order} and {@code com.acme.other}, the members whose
     * values tie (second test).
     */
    private final class OrderFixture {

        private final Path sources;

        OrderFixture() throws IOException {
            Path repoRoot = tempDir.resolve("repo");
            sources = repoRoot.resolve("src/main/java/com/acme");
            for (List<String> member : NAMES) {
                String name = member.get(0);
                String packageName = member.get(1);
                write(packageName, "T", "public class T {\n}\n");
                write(packageName, "E", "public enum E {\n    " + name + "\n}\n");
                String overloads = name.equals("alpha")
                        ? "    public void alpha(int a) {\n    }\n\n    public void alpha(T a) {\n    }\n"
                        : "    public void " + name + "() {\n    }\n";
                write(packageName, "K", "public class K {\n    public T " + name + ";\n\n" + overloads + "}\n");
                String constructors = name.equals("alpha")
                        ? "    public alpha(int a) {\n    }\n\n    public alpha(T a) {\n    }\n"
                        : "    public " + name + "() {\n    }\n";
                write(packageName, name, "public class " + name + " {\n" + constructors + "}\n");
            }
            write("d", "K2", "public class K2 {\n    protected T alpha;\n}\n");
            write("c", "Outer", """
                    public class Outer {
                        public static class Inner {
                            public static class alpha {
                            }
                        }

                        public static class alpha {
                        }
                    }
                    """);
            for (String packageName : List.of("order", "other")) {
                write(packageName, "Tag", "public class Tag {\n}\n");
                write(packageName, "Holder", "public class Holder {\n    public Tag alpha;\n}\n");
                write(packageName, "omega", "public class omega {\n    public omega() {\n        int " + packageName + " = 1;\n    }\n}\n");
            }
            write("order", "Part", "public class Part {\n}\n");
            write("order", "Piece", "public class Piece {\n}\n");
            write("order", "zeta", "public class zeta {\n}\n");
            write("other", "alpha", "public class alpha {\n}\n");
            write("order", "Base", """
                    public class Base {
                        public Piece alpha;

                        public void zeta() {
                        }

                        public int size() {
                            return 1;
                        }
                    }
                    """);
            write("order", "Kid", """
                    public class Kid extends Base {
                        public Part zeta;

                        public void alpha(int a) {
                        }

                        public int size() {
                            return 2;
                        }
                    }
                    """);
            JavaParserUtils.setRepoJavaParser(repoRoot, Files.createDirectories(tempDir.resolve("no-libs")).toString());
        }

        private void write(String packageName, String className, String body) throws IOException {
            Path classFile = Files.createDirectories(sources.resolve(packageName)).resolve(className + ".java");
            Files.writeString(classFile, "package com.acme." + packageName + ";\n\n" + body);
        }

        Path file(String packageName, String className) {
            return sources.resolve(packageName).resolve(className + ".java");
        }

        private TypeDeclaration<?> type(String packageName, String className) throws IOException {
            return JavaParserUtils.getCompilationUnit(file(packageName, className)).getType(0);
        }

        Pair<VariableDeclarator, Type> field(String packageName, String className, String name) throws IOException {
            VariableDeclarator variable = type(packageName, className).getFieldByName(name).orElseThrow().getVariable(0);
            return new Pair<>(variable, variable.getType());
        }

        List<MethodUsage> methods(String packageName, String className, String name) throws IOException {
            return type(packageName, className).getMethodsByName(name).stream().map(method -> new MethodUsage(method.resolve())).toList();
        }

        List<ResolvedConstructorDeclaration> constructors(String packageName, String className) throws IOException {
            return type(packageName, className).getConstructors().stream().map(ConstructorDeclaration::resolve).toList();
        }

        EnumConstantDeclaration enumConstant(String packageName, String enumName, String name) throws IOException {
            return type(packageName, enumName).asEnumDeclaration().getEntries().stream()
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
