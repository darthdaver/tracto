package star.tracto.utils;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.github.javaparser.ast.CompilationUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileAttribute;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * This class provides file input and output utilities, such as: creating, copying, moving, writing, reading, etc.
 */
public class FilesUtils {
    private static final Logger log = LoggerFactory.getLogger(FilesUtils.class);

    /** Do not instantiate this class. */
    private FilesUtils() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    public static class CSVWriter {
        private final BufferedWriter writer;
        private Path filePath;

        // Constructor - creates file and writes header
        public CSVWriter(Path filePath, List<String> header) throws IOException {
            this.filePath = filePath;
            this.writer = new BufferedWriter(new FileWriter(filePath.toFile()));
            writeHeader(header);
        }

        // Write the CSV header
        private void writeHeader(List<String> header) throws IOException {
            writer.write(String.join(",", header));
            writer.newLine();
            writer.flush(); // Ensure header is written immediately
        }

        // Add a new row to the CSV
        public void addRow(List<String> fields) throws IOException {
            StringBuilder row = new StringBuilder();
            for (int i = 0; i < fields.size(); i++) {
                row.append(escapeCSV(fields.get(i)));
                if (i < fields.size() - 1) {
                    row.append(",");
                }
            }
            writer.write(row.toString());
            writer.newLine();
            writer.flush(); // Ensures data is written immediately
        }

        // Escape special characters in CSV fields
        private String escapeCSV(String value) {
            if (value == null) {
                return "";
            }
            if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
                return "\"" + value.replace("\"", "\"\"") + "\"";
            }
            return value;
        }

        // Close the writer when done
        public void close() throws IOException {
            if (writer != null) {
                writer.close();
            }
        }
    }

    /**
     * Creates an empty directory. Creates parent directories if necessary. If
     * the directory already exists, then this method does nothing. <br> This
     * method is a wrapper method of {@link Files#createDirectories(Path, FileAttribute[])}
     * to substitute {@link IOException} with {@link Error} and avoid
     * superfluous try/catch blocks.
     *
     * @param path a path
     * @throws Error if an error occurs while creating the directory
     */
    public static void createDirectories(Path path) {
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            throw new Error("Error when creating directory " + path, e);
        }
    }

    /**
     * Creates an empty file. Creates parent directories if necessary. If the
     * file already exists, then this method does nothing.
     *
     * @param path a file
     * @throws Error if an error occurs while creating the parent directories
     * or new file
     */
    public static void createFile(Path path) {
        try {
            createDirectories(path.getParent());
            if (!Files.exists(path)) {
                Files.createFile(path);
            }
        } catch (IOException e) {
            throw new Error("Error when creating file " + path, e);
        }
    }

    /**
     * Converts a fully qualified class name into a relative file Path. For
     * example,
     *     {@code com.example.MyClass}    -&gt;
     *     {@code com/example/MyClass.java}
     *
     * @param fullyQualifiedName a fully qualified class name
     * @return the path corresponding to the fully qualified class name
     */
    public static Path getFQNPath(String fullyQualifiedName) {
        return Paths.get(fullyQualifiedName.replaceAll("[.]", "/") + ".java");
    }

    /**
     * Converts a package name into a relative file Path. For
     * example,
     *     {@code com.org.example}    -&gt;
     *     {@code com/org/example}
     *
     * @param packageName a package name
     * @return the relative path to the corresponding package name
     */
    public static Path getPackageNamePath(String packageName) {
        return Paths.get(packageName.replaceAll("[.]", "/"));
    }

    /**
     * Get the absolute path of the SymbolicModule project root.
     */
    public static Path getProjectRootAbsolutePath() {
        // Get the absolute path to the current class:
        // [path_to_root]/target/classes/star/tracto/utils/FilesUtils.class
        Path absPathToCurrentClass = Path.of(FilesUtils.class.getResource("FilesUtils.class").getPath());
        // Return the path to the root of the SymbolicModule project (6 levels up from the current class)
        return absPathToCurrentClass.getParent().getParent().getParent().getParent().getParent().getParent();
    }

    /**
     * Reads a JSON file and maps it to a Java record.
     *
     * @param path the path to the file
     * @param clazz the class of the objects to read
     * @return the Java record representing the JSON file
     * @throws Error if an error occurs while reading the file
     */
    public static <T> T readJSON(Path path, Class<T> clazz) {
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            return objectMapper.readValue(path.toFile(), clazz);
        } catch (IOException e) {
            throw new Error("Error when reading file " + path, e);
        }
    }

    /**
     * Reads a JSON file containing a list and maps it to a Java record.
     *
     * @param path the path to the file
     * @param javaType the JavaType of the objects to read
     * @return the list of Java record representing the JSON file
     * @throws Error if an error occurs while reading the file
     */
    /**
     * Reads the elements of a JSON array one at a time (Step 23), instead of the whole list at once
     * ({@link #readJSONList(Path, JavaType)}): each element is deserialized as it would be as an element of the list.
     * The caller closes the iterator.
     *
     * @param path the file of the array
     * @param elementType the type of the elements
     * @return the elements of the array
     */
    public static <T> MappingIterator<T> readJSONArray(Path path, JavaType elementType) {
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            objectMapper.registerModule(new Jdk8Module());
            return objectMapper.readerFor(elementType).readValues(path.toFile());
        } catch (IOException e) {
            throw new Error("Error when reading file " + path, e);
        }
    }

    public static <T> List<T> readJSONList(Path path, JavaType javaType) {
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            objectMapper.registerModule(new Jdk8Module());
            return objectMapper.readValue(path.toFile(), javaType);
        } catch (IOException e) {
            throw new Error("Error when reading file " + path, e);
        }
    }

    /**
     * Writes an object representing a compilation unit to a Java file, with LF line endings whatever the line endings
     * of its source (design item A1 of 2026-12-16): the printed text passes through
     * {@link JavaParserUtils#withoutCarriageReturns}, nothing else of it changes. JavaParser prints a unit with the
     * line endings it detected when it read the text, which depend on where its reads fall in a text with CRLF line
     * endings ({@code LineEndingProcessingProvider}), or with the line separator of the platform when it takes them
     * as mixed. Every class the oracles stage generates is written here: the normalized class, the split class and the
     * prefix class (in the repository and under the output folder), and the reports of the test cases with errors or
     * discarded. The stubs and the delomboked copies ({@code StubGenerator}, {@code LombokMembers}) are written
     * otherwise and keep the line endings of their texts.
     *
     * @param path the path to the file
     * @throws Error if an error occurs while writing the file
     */
    public static void writeJavaFile(Path path, CompilationUnit cu) {
        createFile(path);
        try {
            Files.write(path, JavaParserUtils.withoutCarriageReturns(cu.toString()).getBytes());
        } catch (IOException e) {
            throw new Error("Error when writing to file " + path, e);
        }
    }

    /**
     * Writes a JSON string to a file.
     *
     * @param path the path to the file
     * @param json the JSON string to write
     * @throws Error if an error occurs while writing the file
     */
    public static void writeJSONFile(Path path, String json) {
        createFile(path);
        try {
            Files.write(path, json.getBytes());
        } catch (IOException e) {
            throw new Error("Error when writing to file " + path, e);
        }
    }

    /**
     * Recursively deletes a directory and its contents. If the file does not
     * exist, then this method does nothing.
     *
     * @param dirPath a directory
     * @throws Error if an error occurs while traversing or deleting files
     */
    public static void deleteDirectory(Path dirPath) {
        if (!Files.exists(dirPath)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dirPath)) {
            walk
                    .filter(p -> !p.equals(dirPath))
                    .forEach(p -> {
                        if (Files.isDirectory(p)) {
                            deleteDirectory(p);
                        } else {
                            try {
                                Files.delete(p);
                            } catch (IOException e) {
                                throw new Error("Error when trying to delete the file " + p, e);
                            }
                        }
                    });
            // delete root directory last
            Files.delete(dirPath);
        } catch (IOException e) {
            throw new Error("Error when trying to delete the directory " + dirPath, e);
        }
    }

    /**
     * List the directories in the given path.
     * @param path the path to list directories from
     * @return the list of directories in the given path. An empty list if the path does not exist or is not a directory.
     */
    public static List<Path> listDirectories(Path path) {
        if (!Files.exists(path) || !Files.isDirectory(path)) {
            return new ArrayList<>();
        }
        try (Stream<Path> stream = Files.list(path)) {  // Ensure the stream is closed
            // In a fixed order (Step 38): the folders of the libraries are given to the symbol solver in this order, and
            // two libraries can define the same class (the first one wins)
            return stream.filter(Files::isDirectory).sorted().collect(Collectors.toList());
        } catch (IOException e) {
            log.error("Error when trying to list directories in path " + path, e);
            return new ArrayList<>();
        }
    }

    /**
     * Check if the given path has a child directory with the given name.
     * @param parent the parent path
     * @param child the name of the child directory
     * @return true if the parent path has a child directory with the given name, false otherwise.
     */
    public static boolean hasChildDirectory(Path parent, String child) {
        return listDirectories(parent).stream().anyMatch(p -> p.getFileName().toString().equals(child));
    }
}
