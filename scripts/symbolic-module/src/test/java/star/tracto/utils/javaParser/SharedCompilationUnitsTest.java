package star.tracto.utils.javaParser;

import com.github.javaparser.ast.CompilationUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the parsed files shared by the lookups that only read them ({@link JavaParserUtils#sharedCompilationUnit}).
 * In the tokens stage the same source files were parsed again at every oracle and at every token to list their types
 * (85% of the time of the stage on ffmpeg-cli-wrapper, large run of December 2026). A stage that writes source files
 * (the oracles stage) does not share them, and the code that modifies a tree keeps getting a tree of its own.
 */
class SharedCompilationUnitsTest {

    @TempDir
    Path tempDir;

    private Path repoRoot;
    private Path file;

    @BeforeEach
    void setUp() throws IOException {
        repoRoot = Files.createDirectories(tempDir.resolve("repo"));
        file = Files.createDirectories(repoRoot.resolve("src/main/java/com/acme")).resolve("Shape.java");
        Files.writeString(file, "package com.acme;\n\npublic class Shape {\n}\n");
        setParser();
    }

    private void setParser() throws IOException {
        JavaParserUtils.setRepoJavaParser(repoRoot, Files.createDirectories(tempDir.resolve("no-libs")).toString());
    }

    @Test
    void aFileIsParsedOnceWhileTheParsedFilesAreShared() throws IOException {
        JavaParserUtils.shareParsedFiles(true);

        CompilationUnit first = JavaParserUtils.sharedCompilationUnit(file);

        assertSame(first, JavaParserUtils.sharedCompilationUnit(file));
        assertSame(first, JavaParserUtils.sharedCompilationUnit(repoRoot.resolve("src/main/java/com/acme/../acme/Shape.java")));
        assertEquals("Shape", first.getPrimaryTypeName().orElseThrow());
    }

    @Test
    void everyCallParsesTheFileAgainWhenTheParsedFilesAreNotShared() throws IOException {
        // The default of a new parser: the oracles stage writes source files between two lookups
        assertFalse(JavaParserUtils.parsedFilesShared());

        assertNotSame(JavaParserUtils.sharedCompilationUnit(file), JavaParserUtils.sharedCompilationUnit(file));
    }

    @Test
    void aNewParserForgetsTheParsedFilesAndStopsSharingThem() throws IOException {
        JavaParserUtils.shareParsedFiles(true);
        CompilationUnit before = JavaParserUtils.sharedCompilationUnit(file);
        Files.writeString(file, "package com.acme;\n\npublic class Shape {\n    int sides;\n}\n");

        setParser();

        assertFalse(JavaParserUtils.parsedFilesShared());
        JavaParserUtils.shareParsedFiles(true);
        CompilationUnit after = JavaParserUtils.sharedCompilationUnit(file);
        assertNotSame(before, after);
        assertEquals(1, after.getPrimaryType().orElseThrow().getFields().size());
    }

    @Test
    void theCodeThatModifiesATreeGetsATreeOfItsOwn() throws IOException {
        JavaParserUtils.shareParsedFiles(true);
        CompilationUnit shared = JavaParserUtils.sharedCompilationUnit(file);

        CompilationUnit own = JavaParserUtils.getCompilationUnit(file);
        own.getPrimaryType().orElseThrow().setName("Renamed");

        assertNotSame(shared, own);
        assertNotSame(own, JavaParserUtils.getCompilationUnit(file));
        assertEquals("Shape", JavaParserUtils.sharedCompilationUnit(file).getPrimaryType().orElseThrow().getNameAsString());
    }
}
