package star.tracto.preprocessing.utils;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.resolution.MethodUsage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.preprocessing.components.Callable;
import star.tracto.preprocessing.components.Clazz;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
}
