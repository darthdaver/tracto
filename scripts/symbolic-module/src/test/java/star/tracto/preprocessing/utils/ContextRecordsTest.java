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

        Callable method = TestUtils.processCallable(new MethodUsage(call.resolve()));
        Callable constructor = TestUtils.processCallable(creation.resolve());

        assertSame(method, TestUtils.processCallable(new MethodUsage(call.resolve())));
        assertSame(constructor, TestUtils.processCallable(creation.resolve()));
        assertEquals("public int sides()", method.signature());
        assertEquals("public Shape(int sides)", constructor.signature());
    }

    @Test
    void theRecordOfACalledMethodIsBuiltAtEveryCallWhenTheParsedFilesAreNotShared() throws IOException {
        MethodCallExpr call = JavaParserUtils.getCompilationUnit(file).findFirst(MethodCallExpr.class).orElseThrow();

        Callable first = TestUtils.processCallable(new MethodUsage(call.resolve()));
        Callable second = TestUtils.processCallable(new MethodUsage(call.resolve()));

        assertNotSame(first, second);
        assertEquals(first, second);
    }
}
