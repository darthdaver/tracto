package star.tracto.preprocessing.utils;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Tests the lexical cut of Java text into code and non-code. */
class JavaLexicalTextTest {

    private static String code(String text) {
        return JavaLexicalText.segments(text).stream().filter(JavaLexicalText.Segment::code)
                .map(JavaLexicalText.Segment::text).collect(Collectors.joining("|"));
    }

    private static List<String> nonCode(String text) {
        return JavaLexicalText.segments(text).stream().filter(s -> !s.code()).map(JavaLexicalText.Segment::text).toList();
    }

    @Test
    void theSegmentsAlwaysGiveBackTheText() {
        List<String> texts = List.of("", "a(\"x\\\"y\", b)", "f('\"', '\\'', x)", "s = \"\"\"\n a \"b\" c\n \"\"\"; t",
                "a // b \"c\nd", "a /* b \"c */ d", "/** doc */ x", "\"abc", "/* x", "'", "\"\"\"abc", "x // y");
        for (String text : texts) {
            assertEquals(text, JavaLexicalText.segments(text).stream().map(JavaLexicalText.Segment::text)
                    .collect(Collectors.joining()), text);
        }
    }

    @Test
    void aStringLiteralIsNotCode() {
        List<JavaLexicalText.Segment> segments = JavaLexicalText.segments("a(\"x\\\"y\", b)");
        assertEquals(List.of(new JavaLexicalText.Segment(true, "a("), new JavaLexicalText.Segment(false, "\"x\\\"y\""),
                new JavaLexicalText.Segment(true, ", b)")), segments);
    }

    @Test
    void aCharacterLiteralIsNotCode() {
        String text = "f('\"', '\\'', x)";
        assertEquals(List.of("'\"'", "'\\''"), nonCode(text));
        assertEquals("f(|, |, x)", code(text));
    }

    @Test
    void aTextBlockIsNotCode() {
        String text = "s = \"\"\"\n a \"b\" c\n \"\"\"; t";
        assertEquals(List.of("\"\"\"\n a \"b\" c\n \"\"\""), nonCode(text));
        assertEquals("s = |; t", code(text));
    }

    @Test
    void aLineCommentEndsAtTheLineBreak() {
        assertEquals(List.of("// b \"c"), nonCode("a // b \"c\nd"));
        assertEquals("a |\nd", code("a // b \"c\nd"));
    }

    @Test
    void aBlockCommentIsNotCode() {
        assertEquals(List.of("/* b \"c */"), nonCode("a /* b \"c */ d"));
        assertEquals("a | d", code("a /* b \"c */ d"));
        assertEquals(List.of("/** see \"x\" */"), nonCode("/** see \"x\" */ y"));
        assertEquals(" y", code("/** see \"x\" */ y"));
    }
}
