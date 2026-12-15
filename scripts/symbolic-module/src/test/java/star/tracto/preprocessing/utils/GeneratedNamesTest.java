package star.tracto.preprocessing.utils;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the names of the generated classes as the utilities use them: the suffix a name ends with gives back the name
 * of the test class, and the main code reads the suffixes from {@code NamingConvention} only (the checks of the enum
 * itself are in {@code NamingConventionTest}).
 */
class GeneratedNamesTest {

    private static final Path MAIN_SOURCES = Path.of("src/main/java");
    private static final Path NAMING_CONVENTION = MAIN_SOURCES.resolve("star/tracto/data/enums/NamingConvention.java");
    /** The texts of a generated name, today's and the ones before 2026-12-15. */
    private static final List<String> GENERATED_TEXTS = List.of("_SplitTest", "_NormalizedTest", "STARSplitTest", "STARNormalizedTest");

    /** The longest suffix a name ends with is well defined (no suffix is the end of another): it gives the test class. */
    @Test
    void theNameOfEachGeneratedClassGivesBackTheTestClass() {
        for (String name : List.of("CalcTest_SplitTestPrefix", "CalcTest_SplitTest", "CalcTest_NormalizedTest")) {
            assertEquals("CalcTest", OwnTestClass.original(name), name);
        }
    }

    /**
     * No file of the main code but {@code NamingConvention.java} writes a generated name, today's or the one before,
     * in its code or in a string literal (a comment may: it can tell the history). The other classes read the names
     * from the enum.
     */
    @Test
    void noMainSourceWritesAGeneratedSuffix() throws IOException {
        List<Path> files;
        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            files = paths.filter(path -> path.toString().endsWith(".java")).sorted().toList();
        }
        assertTrue(files.contains(NAMING_CONVENTION), "the main sources are read from " + MAIN_SOURCES.toAbsolutePath());
        List<String> found = new ArrayList<>();
        for (Path file : files) {
            if (file.equals(NAMING_CONVENTION)) {
                continue;
            }
            for (String segment : codeAndStringLiterals(Files.readString(file))) {
                for (String text : GENERATED_TEXTS) {
                    if (segment.contains(text)) {
                        found.add(file + ": " + text);
                    }
                }
            }
        }
        assertEquals(List.of(), found);
    }

    /**
     * The segments of a Java text that are code or a string literal (a text block, a string or a character literal),
     * not a comment, as cut by {@link JavaLexicalText#segments}.
     */
    private static List<String> codeAndStringLiterals(String javaText) {
        List<String> kept = new ArrayList<>();
        for (JavaLexicalText.Segment segment : JavaLexicalText.segments(javaText)) {
            boolean isComment = segment.text().startsWith("//") || segment.text().startsWith("/*");
            if (segment.code() || !isComment) {
                kept.add(segment.text());
            }
        }
        return kept;
    }
}
