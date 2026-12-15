package star.tracto.preprocessing.utils;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * Tests the files of a repository that have the name of a generated class ({@link JavaFileCollector#collectGeneratedNamePaths}):
 * they are the files {@link JavaFileCollector#cleanRepository} deletes, and a walk that fails is not taken for "none".
 */
class JavaFileCollectorTest {

    @TempDir
    Path tempDir;

    /** A folder made unreadable by a test, given back its permissions so that the temporary folder can be deleted. */
    private Path locked;

    @AfterEach
    void unlock() throws IOException {
        if (locked != null) {
            Files.setPosixFilePermissions(locked, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE));
        }
    }

    @Test
    void theFilesWithTheNameOfAGeneratedClassAreListedAndAreTheOnesDeleted() throws IOException {
        Path repo = tempDir.resolve("repo");
        List<String> generated = List.of("src/test/java/com/acme/CalcTest_NormalizedTest.java",
                "src/test/java/com/acme/CalcTest_SplitTest.java", "src/test/java/com/acme/CalcTest_SplitTestPrefix.java",
                "src/main/java/com/acme/Odd_SplitTest.java");
        List<String> others = List.of("src/test/java/com/acme/CalcTest.java", "src/test/java/com/acme/CalcTest_SplitTestHelper.java",
                "src/test/java/com/acme/_SplitTest.txt", "processed_libs/decompiled/lib/com/x/Y_SplitTest.java");
        for (String file : generated) {
            write(repo, file);
        }
        for (String file : others) {
            write(repo, file);
        }

        Set<String> listed = new TreeSet<>();
        JavaFileCollector.collectGeneratedNamePaths(repo).forEach(path -> listed.add(repo.relativize(path).toString()));
        assertEquals(new TreeSet<>(generated), listed);

        JavaFileCollector.cleanRepository(repo, tempDir.resolve("output"));

        for (String file : generated) {
            assertFalse(Files.exists(repo.resolve(file)), file + " not deleted");
        }
        for (String file : others) {
            assertTrue(Files.exists(repo.resolve(file)), file + " deleted");
        }
    }

    /** A walk that fails (a folder that cannot be read) is logged and thrown, not returned as a partial or empty list. */
    @Test
    void aWalkThatFailsIsThrownNotListedAsNone() throws IOException {
        Path repo = repositoryWithAnUnreadableFolder();

        UncheckedIOException thrown = assertThrows(UncheckedIOException.class, () -> JavaFileCollector.collectGeneratedNamePaths(repo));
        assertTrue(thrown.getMessage().contains(repo.toString()), thrown.getMessage());
    }

    /** The clean of the repository stops when its walk fails: nothing is deleted (before, it went on). */
    @Test
    void theCleanOfTheRepositoryStopsWhenItsWalkFails() throws IOException {
        Path repo = repositoryWithAnUnreadableFolder();

        assertThrows(UncheckedIOException.class, () -> JavaFileCollector.cleanRepository(repo, tempDir.resolve("output")));
        assertTrue(Files.exists(repo.resolve("src/test/java/com/acme/CalcTest_SplitTest.java")));
    }

    /** A repository with a generated file and a folder that cannot be read (skipped where permissions do not apply). */
    private Path repositoryWithAnUnreadableFolder() throws IOException {
        Path repo = tempDir.resolve("repo");
        write(repo, "src/test/java/com/acme/CalcTest_SplitTest.java");
        write(repo, "src/test/java/com/locked/LockedTest.java");
        locked = repo.resolve("src/test/java/com/locked");
        Files.setPosixFilePermissions(locked, Set.of());
        assumeFalse(Files.isReadable(locked), "the folder stays readable (for example, run as root)");
        return repo;
    }

    private static void write(Path repo, String relativePath) throws IOException {
        Path file = repo.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "class X {}\n");
    }
}
