package star.tracto.preprocessing.utils;

import java.util.ArrayList;
import java.util.List;

/**
 * A minimal lexical cut of Java text into code and non-code: string literals, character literals, text blocks and
 * comments are non-code. It follows no other lexical rule (no unicode escapes), and never fails: a literal or comment
 * that does not end takes the rest of the text.
 */
final class JavaLexicalText {

    private JavaLexicalText() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * A part of the text.
     *
     * @param code whether the part is code (not a literal and not a comment)
     * @param text the text of the part
     */
    record Segment(boolean code, String text) {
    }

    /**
     * The text cut into code and non-code segments, in order. The concatenation of the segment texts is the input.
     * A line comment ends before the line break (the line break is code).
     */
    static List<Segment> segments(String text) {
        List<Segment> segments = new ArrayList<>();
        int codeStart = 0;
        int i = 0;
        int n = text.length();
        while (i < n) {
            int end = nonCodeEnd(text, i);
            if (end < 0) {
                i++;
                continue;
            }
            if (i > codeStart) {
                segments.add(new Segment(true, text.substring(codeStart, i)));
            }
            segments.add(new Segment(false, text.substring(i, end)));
            i = end;
            codeStart = end;
        }
        if (n > codeStart) {
            segments.add(new Segment(true, text.substring(codeStart)));
        }
        return segments;
    }

    /** The end (exclusive) of the non-code segment that starts at {@code i}, or -1 when the text there is code. */
    private static int nonCodeEnd(String text, int i) {
        char c = text.charAt(i);
        if (c == '"') {
            if (text.startsWith("\"\"\"", i)) {
                int close = text.indexOf("\"\"\"", i + 3);
                while (close >= 0 && isEscaped(text, close)) {
                    close = text.indexOf("\"\"\"", close + 1);
                }
                return close < 0 ? text.length() : close + 3;
            }
            return quotedEnd(text, i, '"');
        }
        if (c == '\'') {
            return quotedEnd(text, i, '\'');
        }
        if (c == '/' && text.startsWith("//", i)) {
            int lineBreak = i + 2;
            while (lineBreak < text.length() && text.charAt(lineBreak) != '\n' && text.charAt(lineBreak) != '\r') {
                lineBreak++;
            }
            return lineBreak;
        }
        if (c == '/' && text.startsWith("/*", i)) {
            int close = text.indexOf("*/", i + 2);
            return close < 0 ? text.length() : close + 2;
        }
        return -1;
    }

    /** The end of a string or character literal that opens at {@code start}, with {@code \} escaping the next char. */
    private static int quotedEnd(String text, int start, char quote) {
        int i = start + 1;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return text.length();
    }

    /** Whether the character at {@code position} is escaped by an odd number of backslashes before it. */
    private static boolean isEscaped(String text, int position) {
        int backslashes = 0;
        for (int i = position - 1; i >= 0 && text.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return backslashes % 2 == 1;
    }
}
