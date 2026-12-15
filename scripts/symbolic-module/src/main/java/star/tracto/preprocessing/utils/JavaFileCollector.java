package star.tracto.preprocessing.utils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.data.enums.NamingConvention;
import star.tracto.utils.FilesUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/**
 * This class provides static utility methods to collect the different type
 * of java files (e.g. source files and test files) within a java repository.
 */
public class JavaFileCollector {

    private static final Logger logger = LoggerFactory.getLogger(JavaFileCollector.class);

    /** Do not instantiate this class. */
    private JavaFileCollector() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * Process the whole repository to find test files. A file is considered a test file
     * if it contains the @Test annotation. The method walks the file tree starting from
     * the root path of the repository and checks each file for the presence of the @Test
     * annotation. The method returns a list of paths referring to the test files found
     * within the repository, according to the given rule.
     *
     * @param repoRootPath the root path of the repository
     * @return a list of paths referring to test files
     */
    public static List<Path> collectTestFilePaths(Path repoRootPath) {
        // Create a list to store the paths of the test files
        List<Path> testFiles = new ArrayList<>();
        try {
            // Walk the file tree starting from the root path
            // The method includes a visitor that checks if a file is a test file
            // by looking for the @Test annotation
            Files.walkFileTree(repoRootPath, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (dir.toString().contains(NamingConvention.DECOMPILED_LIB_FOLDER.getConventionName())) {
                        return FileVisitResult.SKIP_SUBTREE; // Skip this directory and its subdirectories
                    }
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    // Check if the file is a Java file
                    if (file.toString().endsWith(".java")) {
                        // Read the lines of the file
                        List<String> lines = Files.readAllLines(file);
                        // Process each line of the file and check if it contains the @Test annotation
                        for (String line : lines) {
                            // If the line contains the @Test annotation, add the file to the list
                            if (line.contains("@Test") || line.contains("@org.junit.Test") || line.contains("@org.junit.jupiter.api.Test")
                                    || line.contains("@ParameterizedTest") || line.contains("@org.junit.jupiter.params.ParameterizedTest")) {
                                testFiles.add(file);
                                break;
                            }
                        }
                    }
                    // Continue walking the file tree
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            e.printStackTrace();
        }
        // Return the list of collected test java file paths
        return testFiles;
    }

    /**
     * Collect all non-test Java files within the repository. The method walks the file tree
     * starting from the root path of the repository and checks each file for the presence of
     * the .java extension. The method excludes test files from the list of source files.
     * The method calls the collectTestFiles method to collect the test files first.
     *
     * @param repoRootPath the root path of the repository
     * @return a list of paths referring to source files (excluding test files)
     */
    public static List<Path> collectSourceFilePaths(Path repoRootPath) {
        List<Path> testFiles = JavaFileCollector.collectTestFilePaths(repoRootPath);
        return JavaFileCollector.collectSourceFilePaths(repoRootPath, testFiles);
    }

    /**
     * Collect all non-test Java files within the repository. The method walks the file tree
     * starting from the root path of the repository and checks each file for the presence of
     * the .java extension. The method excludes test files from the list of source files.
     *
     * @param repoRootPath the root path of the repository
     * @param testFiles a list of paths referring to test files
     * @return a list of paths referring to source files (excluding test files)
     */
    public static List<Path> collectSourceFilePaths(Path repoRootPath, List<Path> testFiles) {
        // Collect all non-test Java files
        List<Path> srcFiles = new ArrayList<>();
        // Collect all source java files (excluding test files)
        try {
            // Walk the file tree starting from the root path
            // The method includes a visitor that checks if a file is a source file
            // by looking for the .java extension and excluding test files
            Files.walkFileTree(repoRootPath, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (dir.toString().contains(NamingConvention.DECOMPILED_LIB_FOLDER.getConventionName())) {
                        return FileVisitResult.SKIP_SUBTREE; // Skip this directory and its subdirectories
                    }
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    // Check if the file is a Java file
                    if (file.toString().endsWith(".java")) {
                        // If the file is not a test file, add it to the list
                        if (!testFiles.contains(file) && !file.toString().contains("src/test")) {
                            srcFiles.add(file);
                        }
                    }
                    // Continue walking the file tree
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            e.printStackTrace();
        }
        // Return the list of collected source java file paths
        return srcFiles;
    }

    /**
     * Collect all Java files within the repository. The method walks the file tree
     * starting from the root path of the repository and checks each file for the presence of
     * the .java extension.
     *
     * @param repoRootPath the root path of the repository
     * @return a list of paths referring to all Java files
     */
    public static List<Path> collectAllJavaFilePaths(Path repoRootPath) {
        // Collect all Java files
        List<Path> javaFilesourceFilePaths = new ArrayList<>();
        // Collect all source java files (excluding test files)
        try {
            // Walk the file tree starting from the root path
            // The method includes a visitor that checks if a file is a java file
            // by looking for the .java extension
            Files.walkFileTree(repoRootPath, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (dir.toString().contains(NamingConvention.DECOMPILED_LIB_FOLDER.getConventionName())) {
                        return FileVisitResult.SKIP_SUBTREE; // Skip this directory and its subdirectories
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    // Check if the file is a Java file
                    if (file.toString().endsWith(".java")) {
                        // If the file is a java file, add it to the list
                        javaFilesourceFilePaths.add(file);
                    }
                    // Continue walking the file tree
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            e.printStackTrace();
        }
        // Return the list of collected source java file paths
        return javaFilesourceFilePaths;
    }

    /**
     * Collects the Java files of the repository whose name ends with the name of a file generated by the
     * {@link star.tracto.preprocessing.OraclesDataset} program (the conventions {@code TEST_SPLIT_FILE},
     * {@code TEST_PREFIX_SPLIT_FILE} and {@code NORMALIZED_TEST_FILE} of {@link NamingConvention}), the folder of the
     * decompiled libraries skipped: the files that {@link #cleanRepository} deletes.
     *
     * @param repoRootPath the root path of the repository
     * @return the paths of the files found, in the order of the walk (not sorted)
     * @throws UncheckedIOException if the walk fails (logged): a partial list would be taken for the whole one
     */
    public static List<Path> collectGeneratedNamePaths(Path repoRootPath) {
        List<Path> generatedNamePaths = new ArrayList<>();
        try {
            Files.walkFileTree(repoRootPath, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    if (dir.toString().contains(NamingConvention.DECOMPILED_LIB_FOLDER.getConventionName())) {
                        return FileVisitResult.SKIP_SUBTREE; // Skip this directory and its subdirectories
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (hasGeneratedName(file)) {
                        generatedNamePaths.add(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            String message = "Unable to walk the repository " + repoRootPath + " for the files with the name of a generated class";
            logger.error("{}: {}", message, e.toString());
            throw new UncheckedIOException(message, e);
        }
        return generatedNamePaths;
    }

    /** Whether the name of a file ends with the name of a file generated by the OraclesDataset program. */
    private static boolean hasGeneratedName(Path file) {
        return file.toString().endsWith(NamingConvention.TEST_SPLIT_FILE.getConventionName()) ||
                file.toString().endsWith(NamingConvention.TEST_PREFIX_SPLIT_FILE.getConventionName()) ||
                file.toString().endsWith(NamingConvention.NORMALIZED_TEST_FILE.getConventionName());
    }

    /**
     * Clean the repository by removing all files generated in a previous execution of the
     * {@link star.tracto.preprocessing.OraclesDataset} program.
     * The method removes the directories and files generated in the output path and the files of the repository
     * with the name of a generated class (the normalized, split and prefix test classes generated by the
     * {@link star.tracto.preprocessing.utils.TestUtils} class), the ones {@link #collectGeneratedNamePaths} lists. If
     * that walk fails, the {@link UncheckedIOException} is thrown before anything is deleted (before, the clean went on
     * after a failed walk).
     *
     * @param repoRootPath the root path of the repository
     * @throws UncheckedIOException if the walk of the repository fails
     */
    public static void cleanRepository(Path repoRootPath, Path outputPath) {
        // Delete the files with the name of a generated class (the order of the deletions does not matter)
        for (Path file : collectGeneratedNamePaths(repoRootPath)) {
            try {
                Files.delete(file);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        // Delete the output directory
        try {
            FilesUtils.deleteDirectory(Paths.get(outputPath.toString(), "test-split", "regular", repoRootPath.getFileName().toString()));
            FilesUtils.deleteDirectory(Paths.get(outputPath.toString(), "test-split", "error", repoRootPath.getFileName().toString()));
        } catch (Error e) {
            e.printStackTrace();
        }
    }
}
