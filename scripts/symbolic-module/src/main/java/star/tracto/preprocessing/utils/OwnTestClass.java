package star.tracto.preprocessing.utils;

import star.tracto.data.enums.NamingConvention;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The rule of the oracles that name their own test class: an assertion whose code holds an identifier equal to the
 * original name of the test class, or to that name followed by the suffix of a generated class, is excluded from the
 * selection (its target would show the split tests, or lack the class at the token of its name).
 */
final class OwnTestClass {

    /** The reason of an excluded census row ({@link CensusRow#NAMES_OWN_TEST_CLASS}, where the reasons are listed). */
    static final String REASON = CensusRow.NAMES_OWN_TEST_CLASS;

    private static final List<String> SUFFIXES = List.of(
            NamingConvention.NORMALIZED_TEST_CLASS.getConventionName(),
            NamingConvention.TEST_SPLIT_CLASS.getConventionName(),
            NamingConvention.TEST_PREFIX_SPLIT_CLASS.getConventionName());

    private OwnTestClass() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /** The name without the suffix of a generated class (the longest matching suffix), or the name itself. */
    static String original(String name) {
        String best = "";
        for (String suffix : SUFFIXES) {
            if (name.endsWith(suffix) && name.length() > suffix.length() && suffix.length() > best.length()) {
                best = suffix;
            }
        }
        return name.substring(0, name.length() - best.length());
    }

    /** The original name and the original name followed by each suffix of a generated class. */
    static Set<String> forms(String name) {
        String original = original(name);
        Set<String> forms = new LinkedHashSet<>();
        forms.add(original);
        for (String suffix : SUFFIXES) {
            forms.add(original + suffix);
        }
        return forms;
    }

    /**
     * Whether a code segment of the text (not a literal, not a comment) holds an identifier, a maximal run of Java
     * identifier characters, equal to a form of the name.
     */
    static boolean namedIn(String javaText, String name) {
        Set<String> forms = forms(name);
        for (JavaLexicalText.Segment segment : JavaLexicalText.segments(javaText)) {
            if (!segment.code()) {
                continue;
            }
            String code = segment.text();
            int i = 0;
            while (i < code.length()) {
                if (Character.isJavaIdentifierPart(code.charAt(i))) {
                    int start = i;
                    while (i < code.length() && Character.isJavaIdentifierPart(code.charAt(i))) {
                        i++;
                    }
                    if (forms.contains(code.substring(start, i))) {
                        return true;
                    }
                } else {
                    i++;
                }
            }
        }
        return false;
    }
}
