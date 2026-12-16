import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.io.JsonStringEncoder;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.StringWriter;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads a tokens dataset (a JSON array of test class records) from the standard input as a stream and prints one JSON
 * line per datapoint, for the comparison of the candidates of two tokens datasets (tools/gen/candidates_check.py):
 * <ul>
 *   <li>{@code file}: the file of the test class ({@code testClass.filePath});</li>
 *   <li>{@code identifier}: the test prefix identifier;</li>
 *   <li>{@code md5}: the md5 of the datapoint with the {@code nextPossibleProjectTokens} of every step replaced by an
 *       empty array;</li>
 *   <li>{@code fields}: the md5 of each field of the datapoint but {@code tokenSteps}, and {@code steps}: the md5 of each
 *       field of each token step but {@code nextPossibleProjectTokens} (they name the field of a difference);</li>
 *   <li>{@code formsMd5}, {@code formsFields}, {@code formsSteps}: the same md5s computed after every form of the own
 *       test class (its original name followed by the suffix of a generated class, a whole identifier) was replaced by
 *       its original name in every string, after the other replacements (Task 14 names the own test class in two forms:
 *       a string literal keeps the original name, a type argument is renamed), but in the values of the fields
 *       {@code filePath} and {@code prefixFilePath}, wherever they are;</li>
 *   <li>{@code orderMd5}, {@code orderFields}, {@code orderSteps}: the md5s of the forms with, in addition, every JSON
 *       array inside the objects of the field {@code contextualInfos} of a step, at any depth, sorted by the canonical
 *       JSON text of its elements (their compact text, their own arrays sorted first, the fields of an object in their
 *       order); the list of those objects keeps its order, and so do the arrays outside {@code contextualInfos} (rule 4
 *       of candidates_check.py, another order);</li>
 *   <li>{@code candidates}: the {@code nextPossibleProjectTokens} of each step ({@code null} for a step without that
 *       array);</li>
 *   <li>{@code ownClass}: the original name of the test class of the datapoint (the identifier of the test class
 *       record without the suffix of a generated class), {@code null} without one;</li>
 *   <li>{@code renamed}: with the option {@code --rename-prefix-class} (the old folder of a comparison, Step 56), the
 *       number of strings of the datapoint in which the name of the prefix class of its test class
 *       ({@code <ownClass>_SplitTestPrefix}, a whole identifier) was replaced by the name of its split class
 *       ({@code <ownClass>_SplitTest}) before the md5s were computed (the values of the fields
 *       {@code prefixFilePath} are left as they are); 0 without the option;</li>
 *   <li>{@code prefixClassNamed}: the number of strings of the datapoint (its candidates included), outside the fields
 *       {@code prefixFilePath}, that hold the name of the prefix class of its test class as a whole identifier, counted
 *       as they are read (before a renaming);</li>
 *   <li>{@code normalizedClassNamed}: the same for the name of the normalized class of its test class
 *       ({@code <ownClass>_NormalizedTest}), outside the fields {@code filePath} and {@code prefixFilePath} (fix
 *       wave 2: a form reduced to the original name by the md5s of the forms, so it needs the guard of the prefix
 *       class);</li>
 *   <li>{@code ownTestMethods}: the names of the test methods of the own class of the datapoint (Step 56, rule 2): the
 *       records of {@code testClass.testCases} with an annotation named {@code Override}, {@code returnType.isVoid}
 *       true and no parameter (the stub and the copies of a test case that overrides one of the superclass), and those
 *       with the {@code signature} of the test prefix of the datapoint; and the stubs of
 *       {@code testClass.auxiliaryMethods}: the records with an annotation named {@code Override},
 *       {@code returnType.isVoid} true, no parameter and either no {@code body} (null or absent: since design item 25
 *       the module writes the stub, a test method of the class, without its body) or the body of the stub as the module
 *       wrote it before item 25, its {@code signature} followed by the block the split writes
 *       ({@code {\n    System.out.println("Method Overriding!");\n}}; fix wave 2: the stub of an overriding test case
 *       without copies, whose name has no {@code test}, is not a test case for the oracles stage). Since item 25 a
 *       record of {@code auxiliaryMethods} with {@code Override} and no body is the stub: an overriding method whose
 *       body holds an assertion is a test case for the oracles stage ({@code TestUtils.isTestCase}), so it is in
 *       {@code testCases}, or, with a life-cycle annotation, a set-up or tear-down method (design item 28), so it
 *       is in {@code setupTearDownMethods} (without body, the shape of the stub, but in another list); the module
 *       writes the body of every other method of the class;</li>
 *   <li>{@code ownTestMethodRecords}: the number of method records of the contextual information that are one of these
 *       test methods (the same {@code identifier} and {@code signature}): in {@code invokedMethods} of every object of
 *       the contextual information of every step, and in {@code methods} of a class record of {@code currentClasses}
 *       and {@code returnClasses} whose {@code identifier} is a form of the own test class. With the option
 *       {@code --drop-own-test-methods} (the old folder of a comparison) these records are removed before the md5s
 *       are computed. The signatures are matched after the renaming of the prefix class, when it is asked; a method of
 *       another class with the signature of a test method of the own class is taken for it.</li>
 *   <li>{@code ownHiddenBodyShown} (design item 25): the number of method and constructor records of the datapoint with
 *       a body (a string that is not empty) that holds an assertion (the code-only search of
 *       {@code classRecordBodyWithAssertion} below, on that body) and whose {@code identifier} and {@code signature}
 *       (renamed as above, when it is asked) are those of a record of {@code testCases}, {@code auxiliaryMethods} or
 *       {@code setupTearDownMethods} of its testClass that has none. A shown body without assertion is not counted: a
 *       test method shown is counted by {@code ownTestMethodRecords}; a method the split leaves whole whose name holds
 *       {@code test} and that holds no assertion (an {@code @Override boolean test(String s)} of a test class that
 *       implements {@code Predicate<String>}) is listed in {@code testCases}, so without body in the class record, and
 *       is rightly described with its body by the token steps (it is a helper for them, design item 15). The places:
 *       in {@code testPrefix.invokedMethods}, and in the contextual information of every
 *       step, in {@code invokedMethods}, in {@code invokedConstructors} and in the {@code methods} and
 *       {@code constructors} of every class record inside ({@code currentClasses}, {@code returnClasses},
 *       {@code fields[].clazz}, at any depth) whose {@code identifier} is a form of the own test class (the records of
 *       the class record of another class are not matched: a method that the test class overrides is rightly shown
 *       there). The records of a list without class ({@code testPrefix.invokedMethods}, {@code invokedMethods},
 *       {@code invokedConstructors}) are all matched: one of another class with the identifier and signature of a
 *       method of the test class is counted too; {@code ownHiddenBodyShownOverride} is the part of them whose method of
 *       the test class is annotated with {@code Override} (an ancestor has a method of that signature, so the record
 *       may be its).</li>
 *   <li>{@code fieldDeclaratorWithAssertion}: the number of field records of the contextual information whose
 *       {@code declarator} holds an assertion in its code (as {@code classRecordBodyWithAssertion} below, on the whole
 *       declarator): those of {@code fields} of every object (their class is not written: all are counted) and those
 *       of the {@code fields} of a class record of a form of the own test class, at any depth.</li>
 * </ul>
 * After the datapoints of each test class record it prints one line {@code {"class": <file>, "testClass": <md5 of the
 * testClass without its "testCases">, "focalClass": <md5 of the focalClass, "-" if absent>, "formsTestClass": ...,
 * "formsFocalClass": ..., "testClassPrefixClassNamed": ..., "focalClassPrefixClassNamed": ...,
 * "testClassNormalizedClassNamed": ..., "focalClassNormalizedClassNamed": ..., "classRecordBodyWithAssertion": ...,
 * "fieldDeclaratorWithAssertion": ...}}:
 * the md5s of the forms computed as for a datapoint, the top-level {@code identifier} of the testClass left as it is
 * too; the next two count the strings of each record (the testClass without its {@code testCases}), outside the fields
 * {@code prefixFilePath}, that hold the name of the prefix class as a whole identifier, and the next two those, outside
 * the fields {@code filePath} and {@code prefixFilePath}, that hold the name of the normalized class. The last counts
 * the method records of {@code testCases}, {@code auxiliaryMethods} and {@code setupTearDownMethods} of the testClass
 * that have a body (a string that is not empty) and either are in {@code testCases} or have a body whose code holds an
 * assertion, as the module decides it (design item 25: the module writes none of these bodies). The code is the text
 * of the body from its first <code>{</code>, after the signature the body starts with, without its comments, string
 * literals, text blocks and character literals (a body without <code>{</code> has none); an assertion in it is the name
 * of a JUnit assertion of the module ({@code JUnitAssertionType}) not preceded by an identifier character and followed
 * by optional white space and {@code (}, or the reserved word {@code assert} not preceded by an identifier character or
 * a dot and not followed by an identifier character. {@code fieldDeclaratorWithAssertion} counts the field records of
 * {@code fields} of the testClass whose {@code declarator} holds an assertion in its code (the same search on the whole
 * declarator; design item 25 leaves the fields as they are: a count, not a check). The test methods of a class
 * are read from its {@code testClass}, which must come before its {@code datapoints} in the record, and the signature
 * of the test prefix of a datapoint from its {@code testPrefix}, which must come before its {@code tokenSteps}:
 * otherwise the program exits with a message.
 * <p>
 * Memory: the datapoints are read one at a time, as a stream. What is held: the testClass record of the current test
 * class whole (its {@code testCases}, and the stubs of its {@code auxiliaryMethods} that join them, reduced to
 * identifier, signature and two flags each: an {@code Override}, {@code void} method without parameters, and the stub;
 * its {@code auxiliaryMethods} and {@code setupTearDownMethods} as bytes while they are read)
 * and its focalClass record whole, as bytes; for the test class, the identifier, the signature and one flag of each
 * method record of its record without body; one method record or class record of the contextual information while it
 * is matched (a class record inside another, through {@code fields[].clazz}, while the outer one is held); and the whole value of {@code contextualInfos} of the current step, as bytes and as its canonical string
 * (for the md5s of the order). Never more than one datapoint.
 */
public class CandidateLists {

    private static final String CANDIDATES = "nextPossibleProjectTokens";
    private static final String PREFIX_FILE_PATH = "prefixFilePath";
    private static final String FILE_PATH = "filePath";
    private static final String PREFIX_SUFFIX = "_SplitTestPrefix";
    private static final String SPLIT_SUFFIX = "_SplitTest";
    private static final String NORMALIZED_SUFFIX = "_NormalizedTest";
    private static final List<String> GENERATED_SUFFIXES = List.of(PREFIX_SUFFIX, SPLIT_SUFFIX, NORMALIZED_SUFFIX);
    private static final String RENAME_OPTION = "--rename-prefix-class";
    private static final String DROP_OPTION = "--drop-own-test-methods";
    private static final JsonFactory FACTORY = new JsonFactory();

    /** The own test class of a test class record: its original name, its forms, and the replacements in a string. */
    private static final class OwnClass {
        private final String name;
        private final Set<String> forms = new HashSet<>();
        private final Pattern prefixClass;
        private final Pattern normalizedClass;
        private final String splitClass;
        private final Pattern generatedForms;

        OwnClass(String name) {
            this.name = name;
            forms.add(name);
            GENERATED_SUFFIXES.forEach(suffix -> forms.add(name + suffix));
            prefixClass = wholeIdentifier(List.of(name + PREFIX_SUFFIX));
            normalizedClass = wholeIdentifier(List.of(name + NORMALIZED_SUFFIX));
            splitClass = Matcher.quoteReplacement(name + SPLIT_SUFFIX);
            generatedForms = wholeIdentifier(GENERATED_SUFFIXES.stream().map(suffix -> name + suffix).toList());
        }

        /** Whether a name is a form of the own test class: its original name, or that name followed by a suffix. */
        boolean isForm(String identifier) {
            return forms.contains(identifier);
        }

        /** Whether the text holds the name of the prefix class as a whole identifier. */
        boolean namesPrefixClass(String text) {
            return text.contains(name) && prefixClass.matcher(text).find();
        }

        /** Whether the text holds the name of the normalized class as a whole identifier. */
        boolean namesNormalizedClass(String text) {
            return text.contains(name) && normalizedClass.matcher(text).find();
        }

        /** The text with the name of the prefix class, a whole identifier, replaced by the name of the split class. */
        String renamed(String text) {
            return text.contains(name) ? prefixClass.matcher(text).replaceAll(splitClass) : text;
        }

        /** The text with every generated form of the own test class, a whole identifier, replaced by the original name. */
        String formsReplaced(String text) {
            return text.contains(name) ? generatedForms.matcher(text).replaceAll(Matcher.quoteReplacement(name)) : text;
        }

        private static Pattern wholeIdentifier(List<String> names) {
            return Pattern.compile("(?<!\\p{javaJavaIdentifierPart})(?:"
                    + names.stream().map(Pattern::quote).collect(Collectors.joining("|"))
                    + ")(?!\\p{javaJavaIdentifierPart})");
        }
    }

    /**
     * The block the split writes as the body of the stub of an overriding test case ({@code TestCaseSplitter} of the
     * module), as a record writes a body: its signature followed by this block.
     */
    private static final String STUB_BLOCK = "{\n    System.out.println(\"Method Overriding!\");\n}";

    /**
     * The names of the JUnit assertions of the module ({@code star.tracto.data.enums.JUnitAssertionType}, which
     * {@code TestClassScope.holdsAssertion} uses to decide that a body is hidden). A copy: test_candidates_check.py
     * reads the enum and checks that every name of it is found.
     */
    private static final List<String> JUNIT_ASSERTIONS = List.of("assertAll", "assertArrayEquals", "assertDoesNotThrow",
            "assertEquals", "assertFalse", "assertInstanceOf", "assertIterableEquals", "assertLinesMatch", "assertNotEquals",
            "assertNotNull", "assertNotSame", "assertNull", "assertSame", "assertThat", "assertThrows", "assertThrowsExactly",
            "assertTimeout", "assertTimeoutPreemptively", "assertTrue", "fail");
    /**
     * In code (see {@link #codeOnly}): a call named like a JUnit assertion (the name not preceded by an identifier
     * character, so {@code Assert.assertEquals(} is one and {@code myassertEquals(} is not, followed by optional white
     * space and {@code (}), or an {@code assert} statement (the reserved word, not preceded by an identifier character
     * or a dot and not followed by an identifier character: {@code assert x;}, {@code assert(x != null);},
     * {@code assert!flag;}).
     */
    private static final Pattern ASSERTION = Pattern.compile("(?<!\\p{javaJavaIdentifierPart})(?:"
            + JUNIT_ASSERTIONS.stream().map(Pattern::quote).collect(Collectors.joining("|"))
            + ")\\s*\\(|(?<![\\p{javaJavaIdentifierPart}.])assert(?!\\p{javaJavaIdentifierPart})");

    /**
     * A record of {@code testClass.testCases} or {@code testClass.auxiliaryMethods}: its identifier, its signature,
     * whether it is a method with an annotation named {@code Override}, {@code void} and without parameters (the stub or
     * a copy of an overriding test case), and whether it is also the stub (no {@code body}, or a {@code body} that is
     * its signature followed by {@link #STUB_BLOCK}: see {@link #isStub}).
     */
    private record TestCase(String identifier, String signature, boolean overridingVoidWithoutParameters, boolean stub) {

        static TestCase of(Object tree) {
            if (!(tree instanceof Map<?, ?> testCase)) {
                return new TestCase(null, null, false, false);
            }
            boolean override = testCase.get("annotations") instanceof List<?> annotations
                    && annotations.stream().anyMatch(a -> a instanceof String name && annotationName(name).equals("Override"));
            boolean isVoid = testCase.get("returnType") instanceof Map<?, ?> type && Boolean.TRUE.equals(type.get("isVoid"));
            boolean noParameter = testCase.get("parameters") instanceof List<?> parameters && parameters.isEmpty();
            String signature = text(testCase.get("signature"));
            boolean overridingVoidWithoutParameters = override && isVoid && noParameter;
            boolean stub = overridingVoidWithoutParameters && signature != null && isStub(signature, testCase.get("body"));
            return new TestCase(text(testCase.get("identifier")), signature, overridingVoidWithoutParameters, stub);
        }

        /**
         * Whether the body of an overriding {@code void} record without parameters is the one of the stub: none (null or
         * absent: since design item 25 the module writes the stub, a test method of the class, without its body), or
         * its signature followed by {@link #STUB_BLOCK} (the module before item 25).
         */
        private static boolean isStub(String signature, Object body) {
            return body == null || (signature + STUB_BLOCK).equals(text(body));
        }

        /**
         * Whether a method record of the testClass shows a body that design item 25 hides: it has a body (a string that
         * is not empty) and it is a record of {@code testCases}, or the code of its body holds an assertion
         * ({@link #ASSERTION}), as the module decides it ({@code TestClassScope.holdsAssertion}: a call or an
         * {@code assert} statement, not a text in a comment or a literal). The code is the text of the body from its
         * first {@code {}, after the signature the body starts with (a helper named like an assertion is not one), with
         * its comments and literals removed ({@link #codeOnly}); a body without {@code {} has no code (an abstract
         * method).
         */
        static boolean showsHiddenBody(Object tree, boolean testCase) {
            if (!(tree instanceof Map<?, ?> record) || !(record.get("body") instanceof String body) || body.isEmpty()) {
                return false;
            }
            if (testCase) {
                return true;
            }
            return bodyHoldsAssertion(body, text(record.get("signature")));
        }

        /**
         * Whether the code of a body holds an assertion ({@link #ASSERTION}): the text from its first {@code {}, after
         * the signature the body starts with, without its comments and literals ({@link #codeOnly}); a body without
         * {@code {} has no code.
         */
        static boolean bodyHoldsAssertion(String body, String signature) {
            int start = signature != null && body.startsWith(signature) ? signature.length() : 0;
            int block = body.indexOf('{', start);
            return block >= 0 && ASSERTION.matcher(codeOnly(body.substring(block))).find();
        }

        /**
         * The code of a Java text: every comment ({@code //} to the end of the line, {@code /* ... *\/}), text block,
         * string literal and character literal replaced by one space, an unfinished one taking the rest of the text (as
         * {@code selection_check.NON_CODE}). Read once from left to right, so a comment mark inside a literal and a quote
         * inside a comment are not taken for what they are elsewhere; a backslash in a literal escapes the next
         * character.
         */
        static String codeOnly(String text) {
            StringBuilder code = new StringBuilder(text.length());
            int n = text.length();
            int i = 0;
            while (i < n) {
                char c = text.charAt(i);
                int end;
                if (text.startsWith("//", i)) {
                    end = i + 2;
                    while (end < n && text.charAt(end) != '\n' && text.charAt(end) != '\r') {
                        end++;
                    }
                } else if (text.startsWith("/*", i)) {
                    int close = text.indexOf("*/", i + 2);
                    end = close < 0 ? n : close + 2;
                } else if (text.startsWith("\"\"\"", i)) {
                    end = i + 3;
                    while (end < n && !text.startsWith("\"\"\"", end)) {
                        end += text.charAt(end) == '\\' ? 2 : 1;
                    }
                    end = Math.min(n, end + 3);
                } else if (c == '"' || c == '\'') {
                    end = i + 1;
                    while (end < n && text.charAt(end) != c) {
                        end += text.charAt(end) == '\\' ? 2 : 1;
                    }
                    end = Math.min(n, end + 1);
                } else {
                    code.append(c);
                    i++;
                    continue;
                }
                code.append(' ');
                i = end;
            }
            return code.toString();
        }

        /** The simple name of an annotation written as in the source ({@code @Override}, {@code @java.lang.Override}). */
        static String annotationName(String annotation) {
            String name = annotation.strip();
            name = name.startsWith("@") ? name.substring(1) : name;
            int arguments = name.indexOf('(');
            name = (arguments < 0 ? name : name.substring(0, arguments)).strip();
            return name.substring(name.lastIndexOf('.') + 1);
        }
    }

    /**
     * The md5s of a class record (plain, forms, order), the number of its strings that name the prefix class, and the
     * number of those that name the normalized class.
     */
    private record Hashed(String[] md5s, int prefixClassNamed, int normalizedClassNamed) {}

    /**
     * The test class of a record: its file, its own test class, its test cases, the md5s of its record, the number of
     * its method records that show a body design item 25 hides ({@link TestCase#showsHiddenBody}), its method records
     * without body ({@code hidden}: identifier and signature, mapped to whether the method is annotated with
     * {@code Override}) and the number of its field records whose declarator holds an assertion.
     */
    private record TestClass(String file, OwnClass own, List<TestCase> testCases, Hashed hashed, int bodiesWithAssertion,
                             Map<List<String>, Boolean> hidden, int fieldDeclarators) {

        /**
         * The testClass whose START_OBJECT is the current token of the parser (read up to its END_OBJECT); its md5s are
         * those of the record without its {@code testCases}. Its test cases are the records of {@code testCases} and
         * the stubs of {@code auxiliaryMethods} (a stub whose name has no {@code test} and that has no copy is not a test
         * case for the oracles stage). The records of {@code testCases}, {@code auxiliaryMethods} and
         * {@code setupTearDownMethods} are counted when they show a body that item 25 hides, and kept by identifier and
         * signature when they have none; the records of {@code fields} are counted when their declarator holds an
         * assertion.
         */
        static TestClass read(JsonParser p) throws IOException {
            String file = "?";
            OwnClass own = null;
            List<TestCase> testCases = new ArrayList<>();
            int bodiesWithAssertion = 0;
            int fieldDeclarators = 0;
            Map<List<String>, Boolean> hidden = new HashMap<>();
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (JsonGenerator g = FACTORY.createGenerator(bytes)) {
                g.writeStartObject();
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String field = p.currentName();
                    JsonToken value = p.nextToken();
                    if (field.equals("testCases")) {
                        if (value == JsonToken.START_ARRAY) {
                            while (p.nextToken() != JsonToken.END_ARRAY) {
                                Object record = tree(p);
                                testCases.add(TestCase.of(record));
                                bodiesWithAssertion += TestCase.showsHiddenBody(record, true) ? 1 : 0;
                                keepWithoutBody(record, hidden);
                            }
                        } else {
                            p.skipChildren();
                        }
                        continue;
                    }
                    g.writeFieldName(field);
                    boolean auxiliary = field.equals("auxiliaryMethods");
                    boolean fields = field.equals("fields");
                    if ((auxiliary || fields || field.equals("setupTearDownMethods")) && value == JsonToken.START_ARRAY) {
                        // Hashed as it is, and read for its bodies and (the auxiliary methods) its stubs, or (the fields)
                        // for their declarators
                        byte[] records = buffer(p);
                        try (JsonParser r = FACTORY.createParser(records)) {
                            r.nextToken();
                            g.copyCurrentStructure(r);
                        }
                        try (JsonParser r = FACTORY.createParser(records)) {
                            r.nextToken();
                            while (r.nextToken() != JsonToken.END_ARRAY) {
                                Object record = tree(r);
                                if (fields) {
                                    fieldDeclarators += record instanceof Map<?, ?> f && holdsAssertion(f.get("declarator")) ? 1 : 0;
                                    continue;
                                }
                                bodiesWithAssertion += TestCase.showsHiddenBody(record, false) ? 1 : 0;
                                keepWithoutBody(record, hidden);
                                TestCase method = TestCase.of(record);
                                if (auxiliary && method.stub()) {
                                    testCases.add(method);
                                }
                            }
                        }
                        continue;
                    }
                    g.copyCurrentStructure(p);
                    if (value == JsonToken.VALUE_STRING && field.equals("filePath")) {
                        file = p.getText();
                    } else if (value == JsonToken.VALUE_STRING && field.equals("identifier")) {
                        own = new OwnClass(original(p.getText()));
                    }
                }
                g.writeEndObject();
            }
            return new TestClass(file, own, testCases, hashClassRecord(bytes.toByteArray(), own, true), bodiesWithAssertion,
                    hidden, fieldDeclarators);
        }

        /** Keeps a method record without body (no body, or an empty one) by its identifier and signature. */
        private static void keepWithoutBody(Object tree, Map<List<String>, Boolean> hidden) {
            if (tree instanceof Map<?, ?> record && !(record.get("body") instanceof String body && !body.isEmpty())
                    && text(record.get("identifier")) != null && text(record.get("signature")) != null) {
                boolean override = record.get("annotations") instanceof List<?> annotations
                        && annotations.stream().anyMatch(a -> a instanceof String name && TestCase.annotationName(name).equals("Override"));
                hidden.merge(List.of(text(record.get("identifier")), text(record.get("signature"))), override, Boolean::logicalOr);
            }
        }
    }

    /** Whether a text (a field declarator) holds an assertion in its code ({@link #ASSERTION}, {@link TestCase#codeOnly}). */
    private static boolean holdsAssertion(Object text) {
        return text instanceof String code && ASSERTION.matcher(TestCase.codeOnly(code)).find();
    }

    /**
     * The md5 of a JSON value written three times: with its strings as they are given; with the forms of the own test
     * class replaced by its original name; the same with the arrays inside {@code contextualInfos} in their canonical
     * order (written by the datapoint, see {@link Copier#capture}).
     */
    private static final class Md5s {
        private final MessageDigest plainDigest = md5();
        private final MessageDigest formsDigest = md5();
        private final MessageDigest orderDigest = md5();
        private final JsonGenerator plain;
        private final JsonGenerator forms;
        private final JsonGenerator order;

        Md5s() throws IOException {
            plain = FACTORY.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), plainDigest));
            forms = FACTORY.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), formsDigest));
            order = FACTORY.createGenerator(new DigestOutputStream(OutputStream.nullOutputStream(), orderDigest));
        }

        /** Closes the generators and returns the three md5s: the plain one, the one of the forms, the one of the order. */
        String[] digests() throws IOException {
            plain.close();
            forms.close();
            order.close();
            return new String[] {hex(plainDigest.digest()), hex(formsDigest.digest()), hex(orderDigest.digest())};
        }
    }

    /**
     * Copies the values of one datapoint, or of one class record, to md5 pairs: the strings renamed if asked, the forms
     * replaced for the second md5 of each pair; counts the strings renamed and those that name the prefix class, and
     * matches the method records of the contextual information with the test methods of the own class.
     */
    private static final class Copier {
        private final OwnClass own;
        private final boolean rename;
        private final boolean drop;
        private final List<TestCase> testCases;
        /** The test methods of the own class for the datapoint, by identifier and signature (renamed if asked). */
        private final Set<List<String>> testMethods = new HashSet<>();
        private final Set<String> testMethodNames = new LinkedHashSet<>();
        private int renamed = 0;
        private int prefixClassNamed = 0;
        private int normalizedClassNamed = 0;
        private int testMethodRecords = 0;
        /**
         * The method records of the class record without body, by identifier and signature, mapped to whether the
         * method is annotated with {@code Override} (see {@link TestClass#hidden}).
         */
        private final Map<List<String>, Boolean> hidden;
        /** The method records of the datapoint with a body whose identifier and signature are of {@link #hidden}. */
        private int hiddenBodyShown = 0;
        /** Those of them in a list without class (see {@link Place#NO_CLASS}) whose method is annotated with Override. */
        private int hiddenBodyShownOverride = 0;
        /** The field records of the contextual information whose declarator holds an assertion (see {@link #copyFields}). */
        private int fieldDeclarators = 0;
        /**
         * While the contextual information of a step is copied: the generator that receives its events as the md5s of
         * the forms do (once), in place of the generators of the order of the targets; the datapoint writes its text in
         * the canonical order to those afterwards.
         */
        private JsonGenerator capture;

        Copier(OwnClass own, boolean rename, boolean drop, List<TestCase> testCases, Map<List<String>, Boolean> hidden) {
            this.own = own;
            this.rename = rename && own != null;
            this.drop = drop;
            this.testCases = testCases;
            this.hidden = new HashMap<>();
            hidden.forEach((key, override) -> this.hidden.merge(List.of(key.get(0), renamedSignature(key.get(1))), override,
                    Boolean::logicalOr));
            setPrefixSignature(null);
        }

        /** The test methods of the own class for a datapoint whose test prefix has this signature (null: none). */
        void setPrefixSignature(String signature) {
            testMethods.clear();
            testMethodNames.clear();
            String prefix = signature == null ? null : renamedSignature(signature);
            for (TestCase testCase : testCases) {
                if (testCase.identifier() == null || testCase.signature() == null) {
                    continue;
                }
                String caseSignature = renamedSignature(testCase.signature());
                if (testCase.overridingVoidWithoutParameters() || caseSignature.equals(prefix)) {
                    testMethods.add(List.of(testCase.identifier(), caseSignature));
                    testMethodNames.add(testCase.identifier());
                }
            }
        }

        private String renamedSignature(String signature) {
            return rename ? own.renamed(signature) : signature;
        }

        /** Writes the current event of the parser to every target. */
        private void event(JsonParser p, Md5s[] targets) throws IOException {
            if (p.currentToken() != JsonToken.VALUE_STRING) {
                for (Md5s target : targets) {
                    target.plain.copyCurrentEvent(p);
                    target.forms.copyCurrentEvent(p);
                    if (capture == null) {
                        target.order.copyCurrentEvent(p);
                    }
                }
                if (capture != null) {
                    capture.copyCurrentEvent(p);
                }
                return;
            }
            string(p.getText(), p.currentName(), true, targets);
        }

        /**
         * Writes a string value of the field {@code field} to every target: renamed if asked (but in
         * {@code prefixFilePath}), counted if it names the prefix class (but in {@code prefixFilePath}) or the
         * normalized class (but in {@code filePath} and {@code prefixFilePath}), and with the forms of the own test
         * class replaced for the md5s of the forms and of the order when it is {@code reducible} and not the value of a
         * field {@code filePath} or {@code prefixFilePath}.
         */
        private void string(String text, String field, boolean reducible, Md5s[] targets) throws IOException {
            boolean filePath = FILE_PATH.equals(field) || PREFIX_FILE_PATH.equals(field);
            if (own != null && !filePath && own.namesNormalizedClass(text)) {
                normalizedClassNamed++;
            }
            if (own != null && !PREFIX_FILE_PATH.equals(field)) {
                if (own.namesPrefixClass(text)) {
                    prefixClassNamed++;
                }
                if (rename) {
                    String renamedText = own.renamed(text);
                    if (!renamedText.equals(text)) {
                        renamed++;
                    }
                    text = renamedText;
                }
            }
            String formsText = own == null || filePath || !reducible ? text : own.formsReplaced(text);
            for (Md5s target : targets) {
                target.plain.writeString(text);
                target.forms.writeString(formsText);
                if (capture == null) {
                    target.order.writeString(formsText);
                }
            }
            if (capture != null) {
                capture.writeString(formsText);
            }
        }

        /** Counts a candidate that names the prefix class or the normalized class (the candidates are not hashed). */
        void candidate(String text) {
            if (own != null && own.namesPrefixClass(text)) {
                prefixClassNamed++;
            }
            if (own != null && own.namesNormalizedClass(text)) {
                normalizedClassNamed++;
            }
        }

        /**
         * Copies the value whose first token is the current token of the parser to every target; with
         * {@code topStrings}, keeps there the texts of its top-level string fields.
         */
        void copy(JsonParser p, Map<String, String> topStrings, Md5s... targets) throws IOException {
            int depth = 0;
            String field = null;
            JsonToken t = p.currentToken();
            while (true) {
                event(p, targets);
                if (t.isStructStart()) depth++;
                else if (t.isStructEnd()) depth--;
                else if (t == JsonToken.FIELD_NAME && depth == 1) field = p.currentName();
                else if (topStrings != null && t == JsonToken.VALUE_STRING && depth == 1 && field != null) topStrings.put(field, p.getText());
                if (depth == 0) break;
                t = p.nextToken();
            }
        }

        /**
         * Copies the test prefix of a datapoint (its first token is the current token of the parser), keeping the texts of
         * its top-level string fields in {@code topStrings}: the method records of its {@code invokedMethods} are matched
         * with the records of the class record without body ({@link Place#NO_CLASS}).
         */
        void copyPrefix(JsonParser p, Map<String, String> topStrings, Md5s... targets) throws IOException {
            if (p.currentToken() != JsonToken.START_OBJECT) {
                copy(p, topStrings, targets);
                return;
            }
            event(p, targets);
            while (p.nextToken() == JsonToken.FIELD_NAME) {
                String field = p.currentName();
                event(p, targets);
                JsonToken value = p.nextToken();
                if (value == JsonToken.START_ARRAY && field.equals("invokedMethods")) {
                    copyMethods(p, targets, false, Place.NO_CLASS);
                } else {
                    if (value == JsonToken.VALUE_STRING) {
                        topStrings.put(field, p.getText());
                    }
                    copy(p, null, targets);
                }
            }
            event(p, targets);
        }

        /**
         * Copies the contextual information of a step (its START_ARRAY is the current token of the parser). In every
         * object, the method records of {@code invokedMethods} and of the {@code methods} of a class record of a form of
         * the own test class in {@code currentClasses} and {@code returnClasses} are matched with the test methods; the
         * method and constructor records of {@code invokedMethods}, {@code invokedConstructors} and of every class
         * record inside ({@code currentClasses}, {@code returnClasses}, {@code fields[].clazz}, at any depth) are matched
         * with the records of the class record without body ({@link Place}); the field records of {@code fields} and of
         * the class records of a form of the own test class are counted when their declarator holds an assertion.
         */
        void copyContextualInfos(JsonParser p, Md5s... targets) throws IOException {
            event(p, targets);
            while (p.nextToken() != JsonToken.END_ARRAY) {
                if (p.currentToken() != JsonToken.START_OBJECT) {
                    copy(p, null, targets);
                    continue;
                }
                event(p, targets);
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String field = p.currentName();
                    event(p, targets);
                    JsonToken value = p.nextToken();
                    if (value == JsonToken.START_ARRAY && field.equals("invokedMethods")) {
                        copyMethods(p, targets, true, Place.NO_CLASS);
                    } else if (value == JsonToken.START_ARRAY && field.equals("invokedConstructors")) {
                        copyMethods(p, targets, false, Place.NO_CLASS);
                    } else if (value == JsonToken.START_ARRAY && (field.equals("currentClasses") || field.equals("returnClasses"))) {
                        copyClasses(p, targets);
                    } else if (value == JsonToken.START_ARRAY && field.equals("fields")) {
                        copyFields(p, targets, true);
                    } else {
                        copy(p, null, targets);
                    }
                }
                event(p, targets);
            }
            event(p, targets);
        }

        /**
         * Copies an array of method or constructor records (its START_ARRAY is the current token): with
         * {@code testMethods}, without the test methods if asked (and they are counted); a record whose body holds an
         * assertion and whose identifier and signature are those of a record of the class record without body is
         * counted, but in the class record of another class ({@link Place#OTHER_CLASS}).
         */
        private void copyMethods(JsonParser p, Md5s[] targets, boolean testMethods, Place place) throws IOException {
            event(p, targets);
            while (p.nextToken() != JsonToken.END_ARRAY) {
                byte[] record = buffer(p);
                Map<String, String> strings = topLevelStrings(record, Set.of("identifier", "signature", "body"));
                String identifier = strings.get("identifier");
                String signature = strings.get("signature");
                if (place != Place.OTHER_CLASS && identifier != null && signature != null && strings.get("body") != null
                        && !strings.get("body").isEmpty()) {
                    Boolean override = hidden.get(List.of(identifier, renamedSignature(signature)));
                    if (override != null && TestCase.bodyHoldsAssertion(strings.get("body"), signature)) {
                        hiddenBodyShown++;
                        hiddenBodyShownOverride += place == Place.NO_CLASS && override ? 1 : 0;
                    }
                }
                if (testMethods && isTestMethod(identifier, signature)) {
                    testMethodRecords++;
                    if (drop) {
                        continue;
                    }
                }
                try (JsonParser r = FACTORY.createParser(record)) {
                    r.nextToken();
                    copy(r, null, targets);
                }
            }
            event(p, targets);
        }

        /**
         * Copies an array of class records of {@code currentClasses} or {@code returnClasses} (its START_ARRAY is the
         * current token): see {@link #copyContextualInfos}; the {@code methods} of a class record of a form of the own
         * test class are matched with the test methods.
         */
        private void copyClasses(JsonParser p, Md5s[] targets) throws IOException {
            event(p, targets);
            while (p.nextToken() != JsonToken.END_ARRAY) {
                copyClass(p, targets, true);
            }
            event(p, targets);
        }

        /**
         * Copies a class record (its first token is the current token of the parser; it is held as bytes while it is
         * copied): its {@code methods} and {@code constructors} are matched with the records of the class record without
         * body as the methods of a form of the own test class ({@link Place#OWN_CLASS}) or of another class, and, with
         * {@code testMethods}, its {@code methods} with the test methods when it is a form; the field records of its
         * {@code fields} are counted when it is a form, and the class records of their {@code clazz} are copied the same
         * way (without matching the test methods).
         */
        private void copyClass(JsonParser p, Md5s[] targets, boolean testMethods) throws IOException {
            byte[] record = buffer(p);
            String identifier = topLevelStrings(record, Set.of("identifier")).get("identifier");
            boolean form = own != null && identifier != null && own.isForm(identifier);
            try (JsonParser r = FACTORY.createParser(record)) {
                if (r.nextToken() != JsonToken.START_OBJECT) {
                    copy(r, null, targets);
                    return;
                }
                event(r, targets);
                while (r.nextToken() == JsonToken.FIELD_NAME) {
                    String field = r.currentName();
                    event(r, targets);
                    JsonToken value = r.nextToken();
                    if (value == JsonToken.START_ARRAY && field.equals("methods")) {
                        copyMethods(r, targets, testMethods && form, form ? Place.OWN_CLASS : Place.OTHER_CLASS);
                    } else if (value == JsonToken.START_ARRAY && field.equals("constructors")) {
                        copyMethods(r, targets, false, form ? Place.OWN_CLASS : Place.OTHER_CLASS);
                    } else if (value == JsonToken.START_ARRAY && field.equals("fields")) {
                        copyFields(r, targets, form);
                    } else {
                        copy(r, null, targets);
                    }
                }
                event(r, targets);
            }
        }

        /**
         * Copies an array of field records (its START_ARRAY is the current token): with {@code count}, a field whose
         * declarator holds an assertion is counted ({@link #fieldDeclarators}); the class record of its {@code clazz} is
         * copied by {@link #copyClass}.
         */
        private void copyFields(JsonParser p, Md5s[] targets, boolean count) throws IOException {
            event(p, targets);
            while (p.nextToken() != JsonToken.END_ARRAY) {
                if (p.currentToken() != JsonToken.START_OBJECT) {
                    copy(p, null, targets);
                    continue;
                }
                event(p, targets);
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String field = p.currentName();
                    event(p, targets);
                    JsonToken value = p.nextToken();
                    if (value == JsonToken.START_OBJECT && field.equals("clazz")) {
                        copyClass(p, targets, false);
                    } else {
                        if (count && value == JsonToken.VALUE_STRING && field.equals("declarator") && holdsAssertion(p.getText())) {
                            fieldDeclarators++;
                        }
                        copy(p, null, targets);
                    }
                }
                event(p, targets);
            }
            event(p, targets);
        }

        /** Whether a method record is one of the test methods of the own class (identifier and signature, renamed if asked). */
        private boolean isTestMethod(String identifier, String signature) {
            return identifier != null && signature != null && testMethods.contains(List.of(identifier, renamedSignature(signature)));
        }
    }

    /**
     * Where a method or constructor record of a datapoint is: in a list without class ({@code testPrefix.invokedMethods},
     * {@code invokedMethods}, {@code invokedConstructors}: the record may be of another class with the same identifier and
     * signature, a method the test class overrides for example), in a class record of a form of the own test class, or
     * in a class record of another class (never matched with the records of the class record without body).
     */
    private enum Place { NO_CLASS, OWN_CLASS, OTHER_CLASS }

    /** The name without the longest suffix of a generated class that it ends with, or the name itself. */
    private static String original(String name) {
        String best = "";
        for (String suffix : GENERATED_SUFFIXES) {
            if (name.endsWith(suffix) && name.length() > suffix.length() && suffix.length() > best.length()) {
                best = suffix;
            }
        }
        return name.substring(0, name.length() - best.length());
    }

    public static void main(String[] args) throws Exception {
        Set<String> options = new HashSet<>(Arrays.asList(args));
        if (options.size() != args.length || !Set.of(RENAME_OPTION, DROP_OPTION).containsAll(options)) {
            throw new IllegalArgumentException("usage: CandidateLists [" + RENAME_OPTION + "] [" + DROP_OPTION + "] < dataset.json");
        }
        boolean rename = options.contains(RENAME_OPTION);
        boolean drop = options.contains(DROP_OPTION);
        PrintStream out = new PrintStream(new BufferedOutputStream(System.out, 1 << 16), false, "UTF-8");
        try (JsonParser p = FACTORY.createParser(new BufferedInputStream(System.in, 1 << 20))) {
            if (p.nextToken() != JsonToken.START_ARRAY) throw new IllegalStateException("not an array");
            while (p.nextToken() == JsonToken.START_OBJECT) {
                TestClass testClass = null;
                byte[] focalClass = null;
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String name = p.currentName();
                    JsonToken value = p.nextToken();
                    if (name.equals("testClass") && value == JsonToken.START_OBJECT) {
                        testClass = TestClass.read(p);
                    } else if (name.equals("focalClass")) {
                        focalClass = buffer(p);
                    } else if (name.equals("datapoints") && value == JsonToken.START_ARRAY) {
                        if (testClass == null) {
                            throw new IllegalStateException("a test class record with its datapoints before its testClass "
                                    + "(the test methods of a class are read from its testClass before its datapoints)");
                        }
                        while (p.nextToken() == JsonToken.START_OBJECT) {
                            out.println(datapoint(p, testClass, new Copier(testClass.own(), rename, drop, testClass.testCases(), testClass.hidden())));
                        }
                    } else {
                        p.skipChildren();
                    }
                }
                OwnClass own = testClass == null ? null : testClass.own();
                Hashed absent = new Hashed(new String[] {"-", "-", "-"}, 0, 0);
                Hashed testClassMd5s = testClass == null ? absent : testClass.hashed();
                Hashed focalClassMd5s = focalClass == null ? absent : hashClassRecord(focalClass, own, false);
                StringWriter line = new StringWriter();
                try (JsonGenerator w = FACTORY.createGenerator(line)) {
                    w.writeStartObject();
                    w.writeStringField("class", testClass == null ? "?" : testClass.file());
                    w.writeStringField("testClass", testClassMd5s.md5s()[0]);
                    w.writeStringField("focalClass", focalClassMd5s.md5s()[0]);
                    w.writeStringField("formsTestClass", testClassMd5s.md5s()[1]);
                    w.writeStringField("formsFocalClass", focalClassMd5s.md5s()[1]);
                    w.writeNumberField("testClassPrefixClassNamed", testClassMd5s.prefixClassNamed());
                    w.writeNumberField("focalClassPrefixClassNamed", focalClassMd5s.prefixClassNamed());
                    w.writeNumberField("testClassNormalizedClassNamed", testClassMd5s.normalizedClassNamed());
                    w.writeNumberField("focalClassNormalizedClassNamed", focalClassMd5s.normalizedClassNamed());
                    w.writeNumberField("classRecordBodyWithAssertion", testClass == null ? 0 : testClass.bodiesWithAssertion());
                    w.writeNumberField("fieldDeclaratorWithAssertion", testClass == null ? 0 : testClass.fieldDeclarators());
                    w.writeEndObject();
                }
                out.println(line);
            }
        }
        out.flush();
    }

    /**
     * The line of the datapoint whose START_OBJECT is the current token of the parser (read up to its END_OBJECT); its
     * strings (not its candidates) are copied by the copier, which renames them and drops the test methods if asked.
     */
    private static String datapoint(JsonParser p, TestClass testClass, Copier copier) throws IOException {
        Md5s whole = new Md5s();
        Map<String, String[]> fields = new LinkedHashMap<>();
        List<Map<String, String[]>> steps = new ArrayList<>();
        List<List<String>> candidates = new ArrayList<>();
        String identifier = "?";
        boolean stepsRead = false;
        copier.event(p, new Md5s[] {whole});
        while (p.nextToken() == JsonToken.FIELD_NAME) {
            String name = p.currentName();
            copier.event(p, new Md5s[] {whole});
            if (p.nextToken() == JsonToken.START_ARRAY && name.equals("tokenSteps")) {
                stepsRead = true;
                copier.event(p, new Md5s[] {whole});
                while (p.nextToken() == JsonToken.START_OBJECT) {
                    copier.event(p, new Md5s[] {whole});
                    Map<String, String[]> step = new LinkedHashMap<>();
                    List<String> stepCandidates = null;
                    while (p.nextToken() == JsonToken.FIELD_NAME) {
                        String field = p.currentName();
                        copier.event(p, new Md5s[] {whole});
                        JsonToken value = p.nextToken();
                        if (value == JsonToken.START_ARRAY && field.equals(CANDIDATES)) {
                            stepCandidates = new ArrayList<>();
                            while (p.nextToken() != JsonToken.END_ARRAY) {
                                stepCandidates.add(p.getText());
                                copier.candidate(p.getText());
                            }
                            for (JsonGenerator g : List.of(whole.plain, whole.forms, whole.order)) {
                                g.writeStartArray();
                                g.writeEndArray();
                            }
                        } else {
                            Md5s md5s = new Md5s();
                            if (value == JsonToken.START_ARRAY && field.equals("contextualInfos")) {
                                ByteArrayOutputStream forms = new ByteArrayOutputStream();
                                copier.capture = FACTORY.createGenerator(forms);
                                copier.copyContextualInfos(p, whole, md5s);
                                copier.capture.close();
                                copier.capture = null;
                                String canonical = canonical(forms.toByteArray());
                                whole.order.writeRawValue(canonical);
                                md5s.order.writeRawValue(canonical);
                            } else {
                                copier.copy(p, null, whole, md5s);
                            }
                            step.put(field, md5s.digests());
                        }
                    }
                    copier.event(p, new Md5s[] {whole});
                    steps.add(step);
                    candidates.add(stepCandidates);
                }
                copier.event(p, new Md5s[] {whole});
            } else {
                Map<String, String> prefix = name.equals("testPrefix") ? new HashMap<>() : null;
                if (prefix != null && stepsRead) {
                    throw new IllegalStateException("a datapoint of " + testClass.file() + " with its testPrefix after its "
                            + "tokenSteps (the test methods of a datapoint depend on the signature of its test prefix)");
                }
                Md5s md5s = new Md5s();
                if (prefix != null) {
                    copier.copyPrefix(p, prefix, whole, md5s);
                } else {
                    copier.copy(p, null, whole, md5s);
                }
                fields.put(name, md5s.digests());
                if (prefix != null) {
                    identifier = prefix.getOrDefault("identifier", identifier);
                    copier.setPrefixSignature(prefix.get("signature"));
                }
            }
        }
        copier.event(p, new Md5s[] {whole});
        String[] md5s = whole.digests();
        StringWriter line = new StringWriter();
        try (JsonGenerator w = FACTORY.createGenerator(line)) {
            w.writeStartObject();
            w.writeStringField("file", testClass.file());
            w.writeStringField("identifier", identifier);
            w.writeStringField("md5", md5s[0]);
            w.writeStringField("formsMd5", md5s[1]);
            w.writeStringField("orderMd5", md5s[2]);
            w.writeStringField("ownClass", testClass.own() == null ? null : testClass.own().name);
            w.writeNumberField("renamed", copier.renamed);
            w.writeNumberField("prefixClassNamed", copier.prefixClassNamed);
            w.writeNumberField("normalizedClassNamed", copier.normalizedClassNamed);
            w.writeNumberField("ownTestMethodRecords", copier.testMethodRecords);
            w.writeNumberField("ownHiddenBodyShown", copier.hiddenBodyShown);
            w.writeNumberField("ownHiddenBodyShownOverride", copier.hiddenBodyShownOverride);
            w.writeNumberField("fieldDeclaratorWithAssertion", copier.fieldDeclarators);
            w.writeArrayFieldStart("ownTestMethods");
            for (String method : copier.testMethodNames) {
                w.writeString(method);
            }
            w.writeEndArray();
            List<String> sets = List.of("", "forms", "order");
            for (int which = 0; which < sets.size(); which++) {
                writeMd5s(w, which == 0 ? "fields" : sets.get(which) + "Fields", fields, which);
            }
            for (int which = 0; which < sets.size(); which++) {
                w.writeArrayFieldStart(which == 0 ? "steps" : sets.get(which) + "Steps");
                for (Map<String, String[]> step : steps) {
                    writeMd5s(w, null, step, which);
                }
                w.writeEndArray();
            }
            w.writeArrayFieldStart("candidates");
            for (List<String> stepCandidates : candidates) {
                if (stepCandidates == null) {
                    w.writeNull();
                    continue;
                }
                w.writeStartArray();
                for (String candidate : stepCandidates) {
                    w.writeString(candidate);
                }
                w.writeEndArray();
            }
            w.writeEndArray();
            w.writeEndObject();
        }
        return line.toString();
    }

    /** Writes an object of md5s, the plain ones ({@code which} 0), those of the forms (1) or of the order (2), as a field or a value. */
    private static void writeMd5s(JsonGenerator w, String field, Map<String, String[]> md5s, int which) throws IOException {
        if (field == null) {
            w.writeStartObject();
        } else {
            w.writeObjectFieldStart(field);
        }
        for (Map.Entry<String, String[]> entry : md5s.entrySet()) {
            w.writeStringField(entry.getKey(), entry.getValue()[which]);
        }
        w.writeEndObject();
    }

    /** The value whose first token is the current token of the parser, as written by a generator. */
    private static byte[] buffer(JsonParser p) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (JsonGenerator g = FACTORY.createGenerator(bytes)) {
            g.copyCurrentStructure(p);
        }
        return bytes.toByteArray();
    }

    /**
     * The md5s (plain, forms, order) of a class record buffered by {@link #buffer}, its strings as they are (no
     * renaming), and the number of its strings that name the prefix class; for the testClass record
     * ({@code testClassRecord}) its top-level {@code identifier} keeps its form in the md5s of the forms.
     */
    private static Hashed hashClassRecord(byte[] value, OwnClass own, boolean testClassRecord) throws IOException {
        Md5s md5s = new Md5s();
        Md5s[] targets = {md5s};
        Copier copier = new Copier(own, false, false, List.of(), Map.of());
        try (JsonParser r = FACTORY.createParser(value)) {
            if (r.nextToken() != JsonToken.START_OBJECT || !testClassRecord) {
                copier.copy(r, null, targets);
            } else {
                copier.event(r, targets);
                while (r.nextToken() == JsonToken.FIELD_NAME) {
                    String field = r.currentName();
                    copier.event(r, targets);
                    if (r.nextToken() == JsonToken.VALUE_STRING && field.equals("identifier")) {
                        copier.string(r.getText(), field, false, targets);
                    } else {
                        copier.copy(r, null, targets);
                    }
                }
                copier.event(r, targets);
            }
        }
        return new Hashed(md5s.digests(), copier.prefixClassNamed, copier.normalizedClassNamed);
    }

    /** The texts of the given top-level fields of a buffered value that are strings (none if it is not an object). */
    private static Map<String, String> topLevelStrings(byte[] value, Set<String> fields) throws IOException {
        Map<String, String> strings = new HashMap<>();
        try (JsonParser r = FACTORY.createParser(value)) {
            if (r.nextToken() != JsonToken.START_OBJECT) {
                return strings;
            }
            while (r.nextToken() == JsonToken.FIELD_NAME) {
                String field = r.currentName();
                if (r.nextToken() == JsonToken.VALUE_STRING && fields.contains(field)) {
                    strings.put(field, r.getText());
                } else {
                    r.skipChildren();
                }
            }
        }
        return strings;
    }

    /**
     * The canonical text of the contextual information of a step, written by a generator: the canonical text (see
     * {@link #canonical(JsonParser)}) of each of its objects, the list of the objects in its order.
     */
    private static String canonical(byte[] value) throws IOException {
        try (JsonParser r = FACTORY.createParser(value)) {
            if (r.nextToken() != JsonToken.START_ARRAY) {
                return canonical(r);
            }
            List<String> objects = new ArrayList<>();
            while (r.nextToken() != JsonToken.END_ARRAY) {
                objects.add(canonical(r));
            }
            return "[" + String.join(",", objects) + "]";
        }
    }

    /**
     * The canonical JSON text of the value whose first token is the current token of the parser: compact, every array
     * sorted by the canonical text of its elements, the fields of an object in their order.
     */
    private static String canonical(JsonParser p) throws IOException {
        switch (p.currentToken()) {
            case START_OBJECT: {
                StringBuilder text = new StringBuilder("{");
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    if (text.length() > 1) {
                        text.append(',');
                    }
                    quoted(text, p.currentName()).append(':');
                    p.nextToken();
                    text.append(canonical(p));
                }
                return text.append('}').toString();
            }
            case START_ARRAY: {
                List<String> elements = new ArrayList<>();
                while (p.nextToken() != JsonToken.END_ARRAY) {
                    elements.add(canonical(p));
                }
                Collections.sort(elements);
                return "[" + String.join(",", elements) + "]";
            }
            case VALUE_STRING:
                return quoted(new StringBuilder(), p.getText()).toString();
            default:
                return p.getText();
        }
    }

    private static StringBuilder quoted(StringBuilder text, String value) {
        text.append('"');
        JsonStringEncoder.getInstance().quoteAsString(value, text);
        return text.append('"');
    }

    /** The value whose first token is the current token of the parser, as maps, lists, strings, numbers and booleans. */
    private static Object tree(JsonParser p) throws IOException {
        switch (p.currentToken()) {
            case START_OBJECT: {
                Map<String, Object> object = new LinkedHashMap<>();
                while (p.nextToken() == JsonToken.FIELD_NAME) {
                    String field = p.currentName();
                    p.nextToken();
                    object.put(field, tree(p));
                }
                return object;
            }
            case START_ARRAY: {
                List<Object> array = new ArrayList<>();
                while (p.nextToken() != JsonToken.END_ARRAY) {
                    array.add(tree(p));
                }
                return array;
            }
            case VALUE_STRING:
                return p.getText();
            case VALUE_TRUE:
                return true;
            case VALUE_FALSE:
                return false;
            case VALUE_NULL:
                return null;
            default:
                return p.getNumberValue();
        }
    }

    private static String text(Object value) {
        return value instanceof String text ? text : null;
    }

    private static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] digest) {
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) hex.append(String.format("%02x", b));
        return hex.toString();
    }
}
