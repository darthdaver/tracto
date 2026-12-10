package star.tracto.utils.javaParser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the source roots {@link JavaParserUtils#setRepoJavaParser} gives to the symbol solver when a repository holds a
 * regular file with the name of a source folder (a script named {@code test}, a wrapper named {@code java}): in the
 * large run of December 2026 such a file became a source root and the solver refused it ("SrcDir does not exist or is
 * not a directory"), which failed the whole repository (sparql.anything, cloud-sdk-java, crate, jqf, citrus).
 */
class SourceRootsTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"src/main/java", "src/java/main", "src/java", "src/source", "src", "code", "source", "java",
            "src/test/java", "src/tests/java", "src/java/test", "src/test", "test/java", "test", "unittest"})
    void aRegularFileNamedLikeASourceFolderIsNotASourceRoot(String name) throws IOException {
        Path repoRoot = Files.createDirectories(tempDir.resolve("repo"));
        Path file = repoRoot.resolve("module").resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n");

        JavaParserUtils.setRepoJavaParser(repoRoot, emptyClasspath());

        List<Path> roots = JavaParserUtils.sourceRoots();
        assertFalse(roots.contains(file), "the regular file " + file + " is a source root: " + roots);
        for (Path root : roots) {
            assertTrue(Files.isDirectory(root), "the source root " + root + " is not a folder");
        }
    }

    @Test
    void aFolderIsStillFoundNextToARegularFileNamedLikeAnEarlierSourceFolder() throws IOException {
        Path repoRoot = Files.createDirectories(tempDir.resolve("repo"));
        Path module = Files.createDirectories(repoRoot.resolve("module"));
        // "src" comes before "test" in the names tried for a folder: the file must not hide the folder
        Files.writeString(module.resolve("src"), "not a folder\n");
        Path test = Files.createDirectories(module.resolve("test"));

        JavaParserUtils.setRepoJavaParser(repoRoot, emptyClasspath());

        List<Path> roots = JavaParserUtils.sourceRoots();
        assertTrue(roots.contains(test), "the folder " + test + " is not a source root: " + roots);
        assertFalse(roots.contains(module.resolve("src")), "the regular file src is a source root: " + roots);
    }

    private String emptyClasspath() throws IOException {
        return Files.createDirectories(tempDir.resolve("no-libs")).toString();
    }
}
