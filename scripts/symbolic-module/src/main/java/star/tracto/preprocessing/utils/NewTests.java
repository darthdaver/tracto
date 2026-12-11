package star.tracto.preprocessing.utils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Reader of the "new tests" file: the test cases that the census restricts the ranking to. One line per test case,
 * {@code <qualified class>#<method>}.
 */
final class NewTests {

    private NewTests() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * Reads the file (UTF-8). Blank lines are ignored.
     *
     * @param file the "new tests" file
     * @return the lines, in the order of the file
     * @throws IllegalArgumentException if a line has no {@code #}; the message names the line number (from 1)
     * @throws java.io.UncheckedIOException if the file cannot be read
     */
    static Set<String> read(Path file) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException("Error when reading file " + file, e);
        }
        Set<String> tests = new LinkedHashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty()) {
                continue;
            }
            if (line.indexOf('#') < 0) {
                throw new IllegalArgumentException("Line " + (i + 1) + " of " + file
                        + " is not of the form <class>#<method>: " + line);
            }
            tests.add(line);
        }
        return tests;
    }
}
