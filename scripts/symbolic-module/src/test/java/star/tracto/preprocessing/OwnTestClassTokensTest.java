package star.tracto.preprocessing;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.lsp.antlr4.Antlr4Utils;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.preprocessing.utils.TokensUtils;
import star.tracto.utils.FilesUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static star.tracto.preprocessing.TokensFixture.candidatesAfter;

/**
 * End-to-end test of Step 56: a split test never meets its own test class in the tokens stage, in the dataset and at
 * inference. The forms of the test class {@code CalcTest} are its original name and that name followed by the suffix of
 * each class the pipeline generates from it. Before: the original test class was a class of the package, so it was
 * offered as a class name to its own split tests; a value of a form of the class (a local variable of the prefix class,
 * the result of a helper method) wrote into the contextual information the record of that class with the body of every
 * method, the test methods included; and the records built from the prefix class file named the class
 * {@code CalcTestSTARSplitTestPrefix}, while the prefix, the target and the class record of the same datapoint name it
 * {@code CalcTestSTARSplitTest}.
 */
class OwnTestClassTokensTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** The forms of the test class {@code CalcTest}: the original name and the names of the classes generated from it. */
    private static final List<String> CALC_TEST_FORMS = List.of("CalcTest", "CalcTestSTARNormalizedTest", "CalcTestSTARSplitTest",
            "CalcTestSTARSplitTestPrefix");
    /** The name of a test method of a split class or of a prefix class. */
    private static final Pattern SPLIT_METHOD = Pattern.compile(".*_split_\\d+");
    private static final String PREFIX_SUFFIX = "STARSplitTestPrefix";

    @TempDir
    Path tempDir;

    @Test
    void noFormOfTheOwnTestClassIsOfferedAsAClassName() throws Exception {
        TokensFixture fixture = calcAndOtherTest();
        fixture.generate();

        assertEquals(Map.of(), fixture.unexpectedTokens());
        Map<String, JsonNode> entries = testClassEntries(fixture);
        assertEquals(Set.of("CalcTestSTARSplitTest", "OtherTestSTARSplitTest"), entries.keySet());
        int classNameSteps = 0;
        for (JsonNode datapoint : entries.get("CalcTestSTARSplitTest").get("datapoints")) {
            for (JsonNode step : datapoint.get("tokenSteps")) {
                List<String> candidates = texts(step.get("nextPossibleProjectTokens"));
                assertNoFormOfCalcTest(candidates, step.get("partialSnippet").asText());
                if (candidates.contains("Calc")) {
                    classNameSteps++;
                    assertTrue(candidates.contains("OtherTest"), "another test class of the package is offered");
                }
            }
        }
        assertTrue(classNameSteps > 0, "no step of CalcTest offers class names");
        // The split tests of another test class are offered CalcTest, as before, and not their own class
        int otherClassNameSteps = 0;
        for (JsonNode datapoint : entries.get("OtherTestSTARSplitTest").get("datapoints")) {
            for (JsonNode step : datapoint.get("tokenSteps")) {
                List<String> candidates = texts(step.get("nextPossibleProjectTokens"));
                if (candidates.contains("Calc")) {
                    otherClassNameSteps++;
                    assertTrue(candidates.contains("CalcTest"), "CalcTest not offered after " + step.get("partialSnippet"));
                    assertFalse(candidates.contains("OtherTest"), "OtherTest offered after " + step.get("partialSnippet"));
                }
            }
        }
        assertTrue(otherClassNameSteps > 0, "no step of OtherTest offers class names");
        // After the name of the package
        List<String> afterPackage = candidatesAfter(datapoint(entries, "CalcTestSTARSplitTest", "testQualified_split_0"),
                "assertEquals(1,com.acme.");
        assertTrue(afterPackage.containsAll(List.of("Calc", "OtherTest")), afterPackage.toString());
        assertNoFormOfCalcTest(afterPackage, "assertEquals(1,com.acme.");
        // After the name of a class, its member types
        List<String> afterClass = candidatesAfter(datapoint(entries, "CalcTestSTARSplitTest", "testQualified_split_0"),
                "assertEquals(1,com.acme.Calc.");
        assertTrue(afterClass.contains("Part"), afterClass.toString());
        assertNoFormOfCalcTest(afterClass, "assertEquals(1,com.acme.Calc.");
    }

    @Test
    void noFormOfTheOwnTestClassIsOfferedAsAClassNameAtInference() throws Exception {
        TokensFixture fixture = calcAndOtherTest();
        fixture.generate();

        List<JsonNode> steps = inferenceSteps(fixture, "CalcTestSTARSplitTest", "testQualified_split_0");

        int classNameSteps = 0;
        boolean afterPackage = false;
        for (JsonNode file : steps) {
            JsonNode step = file.get(0).get("datapoints").get(0).get("tokenSteps").get(0);
            List<String> candidates = texts(step.get("nextPossibleProjectTokens"));
            assertNoFormOfCalcTest(candidates, step.get("partialSnippet").asText());
            if (candidates.contains("Calc")) {
                classNameSteps++;
                assertTrue(candidates.contains("OtherTest"), "OtherTest not offered after " + step.get("partialSnippet"));
            }
            afterPackage |= step.get("partialSnippet").asText().equals("assertEquals(1,com.acme.");
        }
        assertTrue(classNameSteps > 1, "the steps after assertEquals( and after com.acme. offer class names");
        assertTrue(afterPackage, "no step of the inference after com.acme.");
    }

    @Test
    void theTestMethodsOfTheOwnClassAreNeverOfferedNorDescribed() throws Exception {
        TokensFixture fixture = calcTestWithAValueOfItsOwnClass();
        fixture.generate();

        assertEquals(Map.of(), fixture.unexpectedTokens());
        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        Set<String> testMethods = Set.of("testOther", "testTwo", "testCopy", "testOriginal");
        List<String> targets = new ArrayList<>();
        for (JsonNode datapoint : entry.get("datapoints")) {
            targets.add(code(datapoint.get("target").asText()));
        }
        assertEquals(5, targets.size(), targets.toString());
        Set<String> ownRecords = new TreeSet<>();
        List<String> ownRecordMethods = new ArrayList<>();
        for (JsonNode datapoint : entry.get("datapoints")) {
            for (JsonNode step : datapoint.get("tokenSteps")) {
                for (String candidate : texts(step.get("nextPossibleProjectTokens"))) {
                    assertFalse(SPLIT_METHOD.matcher(candidate).matches() || testMethods.contains(candidate),
                            candidate + " offered after " + step.get("partialSnippet"));
                }
                for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                    String identifier = callable.get("identifier").asText();
                    String where = identifier + " described after " + step.get("partialSnippet") + " of "
                            + datapoint.get("testPrefix").get("identifier");
                    assertFalse(SPLIT_METHOD.matcher(identifier).matches() || testMethods.contains(identifier), where);
                    String body = code(callable.get("body").asText());
                    for (String target : targets) {
                        assertFalse(body.contains(target), where + ": its body holds the target " + target);
                    }
                }
                for (JsonNode record : step.get("contextualInfos").findParents("methods")) {
                    if (CALC_TEST_FORMS.contains(record.get("identifier").asText())) {
                        ownRecords.add(record.get("identifier").asText());
                        record.get("methods").forEach(method -> ownRecordMethods.add(method.get("identifier").asText()));
                    }
                }
            }
        }
        // The class is still described, without its test methods: its helper methods. From the prefix class file (named
        // as the split class) and from the original class file
        assertEquals(Set.of("CalcTest", "CalcTestSTARSplitTest"), ownRecords);
        assertTrue(ownRecordMethods.containsAll(List.of("helper", "copy")), "the records of the own class: " + ownRecordMethods);
        // The record of the local variable `other` (its declaration, its class) and of the method `copy` come from the
        // prefix class file
        assertFalse(MAPPER.writeValueAsString(withoutPrefixFilePath(entry)).contains(PREFIX_SUFFIX),
                "the name of the prefix class outside prefixFilePath");
    }

    @Test
    void theSplitsOfAnOverriddenTestCaseAreNeverOfferedNorDescribed() throws Exception {
        TokensFixture fixture = calcTestOverridingTheTestCasesOfItsBase(false);
        fixture.generate();

        assertNoTestCaseOfTheOverridingClassOfferedNorDescribed(fixture);
    }

    /**
     * The same when the methods of the test class are collected one by one (a helper whose signature has a type that
     * cannot be resolved: the test class cannot be resolved as a whole, {@code TestClassScope.methodsOneByOne}).
     */
    @Test
    void theSplitsOfAnOverriddenTestCaseAreNeverOfferedNorDescribedWhenTheMethodsAreCollectedOneByOne() throws Exception {
        TokensFixture fixture = calcTestOverridingTheTestCasesOfItsBase(true);
        fixture.generate();

        assertNoTestCaseOfTheOverridingClassOfferedNorDescribed(fixture);
    }

    /**
     * A test case that overrides one of the superclass with {@code @Override} only and has no split point (an AssertJ
     * chain, an assertion for the oracles stage, is no split point): the split keeps its stub and makes no copy of it;
     * its name has no {@code test}. The stub is a test method of the class (rule (d), recognised by its body since fix
     * wave 2): it is neither offered nor described to the datapoints of the class, in a run without a selection. Before,
     * rule (d) recognised a stub through its copies only (vavr: 13 such stubs, final review 2, I1).
     */
    @Test
    void theStubOfAnOverridingTestCaseWithoutSplitPointIsNeverOfferedNorDescribed() throws Exception {
        TokensFixture fixture = calcTestOverridingATestCaseWithoutSplitPoint();
        fixture.generate();

        String prefixClass = Files.readString(fixture.repoRoot().resolve("src/test/java/com/acme/CalcTestSTARSplitTestPrefix.java"));
        assertTrue(prefixClass.contains("System.out.println(\"Method Overriding!\");") && !prefixClass.contains("shouldTwo_split_"),
                "the stub without copies in the prefix class: " + prefixClass);
        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        assertEquals(Set.of("testThree_split_0"), datapointNames(entry));
        JsonNode datapoint = datapoint(Map.of("CalcTestSTARSplitTest", entry), "CalcTestSTARSplitTest", "testThree_split_0");
        boolean helperDescribed = false;
        for (JsonNode step : datapoint.get("tokenSteps")) {
            String where = " after " + step.get("partialSnippet") + " of testThree_split_0";
            assertFalse(texts(step.get("nextPossibleProjectTokens")).contains("shouldTwo"), "the stub offered" + where);
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                String identifier = callable.get("identifier").asText();
                assertFalse(identifier.equals("shouldTwo"), "the stub described" + where);
                helperDescribed |= identifier.equals("helper");
            }
        }
        assertTrue(helperDescribed, "the helper of the class not described: the method records are not written");
    }

    /**
     * For every step of every oracle of the fixture {@link #calcTestOverridingTheTestCasesOfItsBase}: no candidate and no
     * method record of the contextual information is a split test case or has the name of a test case, and no body
     * holds the target of a datapoint of the class; the overridden test cases have datapoints, the helper method is
     * offered, the class is described from the prefix class file and from the original class file.
     */
    private static void assertNoTestCaseOfTheOverridingClassOfferedNorDescribed(TokensFixture fixture) throws IOException {
        assertEquals(Map.of(), fixture.unexpectedTokens());
        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        List<String> datapoints = new ArrayList<>();
        List<String> targets = new ArrayList<>();
        for (JsonNode datapoint : entry.get("datapoints")) {
            datapoints.add(datapoint.get("testPrefix").get("identifier").asText());
            targets.add(code(datapoint.get("target").asText()));
        }
        // The overridden test cases (`@Override` only, no test annotation) are split: they have datapoints
        assertEquals(List.of("testAdd_split_0", "testAdd_split_1", "shouldSub_split_0", "shouldSub_split_1", "testMul_split_0",
                "testMul_split_1", "testValues_split_0", "testValues_split_1"), datapoints);
        Set<String> testCases = Set.of("testAdd", "shouldSub", "testMul", "testValues");
        boolean helperOffered = false;
        Set<String> ownRecords = new TreeSet<>();
        for (JsonNode datapoint : entry.get("datapoints")) {
            for (JsonNode step : datapoint.get("tokenSteps")) {
                String where = " after " + step.get("partialSnippet") + " of " + datapoint.get("testPrefix").get("identifier");
                for (String candidate : texts(step.get("nextPossibleProjectTokens"))) {
                    assertFalse(SPLIT_METHOD.matcher(candidate).matches() || testCases.contains(candidate), candidate + " offered" + where);
                    helperOffered |= candidate.equals("helper");
                }
                for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                    String identifier = callable.get("identifier").asText();
                    assertFalse(SPLIT_METHOD.matcher(identifier).matches() || testCases.contains(identifier), identifier + " described" + where);
                    String body = code(callable.get("body").asText());
                    for (String target : targets) {
                        assertFalse(body.contains(target), identifier + " described" + where + ": its body holds the target " + target);
                    }
                }
                for (JsonNode record : step.get("contextualInfos").findParents("methods")) {
                    if (CALC_TEST_FORMS.contains(record.get("identifier").asText())) {
                        ownRecords.add(record.get("identifier").asText());
                    }
                }
            }
        }
        assertTrue(helperOffered, "the helper method of the test class is offered");
        // The records of the class from the prefix class file and from the original class file were written (checked above)
        assertEquals(Set.of("CalcTest", "CalcTestSTARSplitTest"), ownRecords);
    }

    /**
     * A method the split leaves whole ({@code @Override} only, not {@code void} or with parameters) is a helper that the
     * tests of its class call: it is offered and described to them. Before (Step 56 as built), rule (b) counted it as a
     * test method of the class and hid it from every datapoint of the class: the oracle could not be written token by
     * token ({@code strip} missing after {@code assertEquals(1,}).
     */
    @Test
    void aMethodTheSplitLeavesWholeIsOfferedAndDescribedToTheOtherTestsOfItsClass() throws Exception {
        TokensFixture fixture = calcTestWithMethodsLeftWhole("");
        fixture.generate();

        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        JsonNode datapoint = datapoint(Map.of("CalcTestSTARSplitTest", entry), "CalcTestSTARSplitTest", "stripsTheHead_split_0");
        assertEquals("assertEquals(1,strip(values).size())", code(datapoint.get("target").asText()));
        List<String> afterFirstArgument = candidatesAfter(datapoint, "assertEquals(1,");
        assertTrue(afterFirstArgument.contains("strip"), "strip not offered after assertEquals(1,: " + afterFirstArgument);
        // Every token of the target is offered at its step (the datapoint `check` is not: the parameters of a test prefix
        // are not offered, a limit of the stage that this test does not concern)
        assertNull(fixture.unexpectedTokens().get("stripsTheHead_split_0"));
        // Described with its body; the other method left whole (void, so never offered where a value is needed) is
        // described with its body where the helpers of the class are: the method records of the steps after `(` and `,`,
        // which describe the methods callable without a receiver
        Map<String, List<String>> bodies = describedBodies(datapoint);
        assertTrue(bodies.getOrDefault("strip", List.of()).stream().anyMatch(body -> body.contains("values.subList")),
                "strip not described with its body to stripsTheHead_split_0: " + bodies.keySet());
        assertTrue(helperRecords(datapoint).stream().anyMatch(record -> record.get("identifier").asText().equals("check") && hasABody(record)),
                "check not described with its body among the method records of the steps after ( and , of stripsTheHead_split_0");
    }

    /**
     * The datapoint made from a method the split leaves whole (named after the method, its target the last assertion of
     * the method) never meets that method: no record of it with its body, which holds the target (rule (e)). Before Step
     * 56 the datapoint was shown the method with its whole body; with rule (b) of Step 56 as built the method was hidden
     * from every datapoint of the class. The other method left whole is described to it, as to any test of the class.
     *
     * <p>The oracles stage makes that datapoint only when the last statement of the method is an assertion
     * ({@code JavaParserUtils.getLastAssertionInMethodDeclaration}, as the census): from {@code check} ({@code void}, with
     * parameters), not from {@code strip}, which ends with its {@code return}, as every method that returns a value.</p>
     */
    @Test
    void theDatapointOfAMethodLeftWholeNeverMeetsThatMethod() throws Exception {
        TokensFixture fixture = calcTestWithMethodsLeftWhole("");
        fixture.generate();

        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        assertEquals(Set.of("check", "stripsTheHead_split_0"), datapointNames(entry));
        assertDatapointNeverMeetsItsMethod(datapoint(Map.of("CalcTestSTARSplitTest", entry), "CalcTestSTARSplitTest", "check"),
                "check", "assertTrue(value>index)", "strip");
    }

    /** The same at inference: every token step the inference of the datapoint {@code check} sends. */
    @Test
    void theDatapointOfAMethodLeftWholeNeverMeetsThatMethodAtInference() throws Exception {
        TokensFixture fixture = calcTestWithMethodsLeftWhole("");
        fixture.generate();

        List<JsonNode> steps = inferenceSteps(fixture, "CalcTestSTARSplitTest", "check");

        assertFalse(steps.isEmpty());
        String target = "assertTrue(value>index)";
        boolean stripDescribed = false;
        for (JsonNode file : steps) {
            JsonNode datapoint = file.get(0).get("datapoints").get(0);
            assertEquals("check", datapoint.get("testPrefix").get("identifier").asText());
            JsonNode step = datapoint.get("tokenSteps").get(0);
            String where = " after " + step.get("partialSnippet") + " of the inference of check";
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                String identifier = callable.get("identifier").asText();
                String body = code(callable.get("body").asText());
                assertFalse(identifier.equals("check") && hasABody(callable), "check described with its body" + where);
                assertFalse(body.contains(target), identifier + " described" + where + ": its body holds the target");
                stripDescribed |= identifier.equals("strip") && hasABody(callable);
            }
        }
        assertTrue(stripDescribed, "strip not described with its body at any step of the inference of check");
    }

    /** The same, and the method left whole offered to the other test, when the methods are collected one by one. */
    @Test
    void theDatapointOfAMethodLeftWholeNeverMeetsThatMethodWhenTheMethodsAreCollectedOneByOne() throws Exception {
        TokensFixture fixture = calcTestWithMethodsLeftWhole(UNRESOLVABLE_HELPER);
        fixture.generate();

        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        Map<String, JsonNode> entries = Map.of("CalcTestSTARSplitTest", entry);
        assertEquals(Set.of("check", "stripsTheHead_split_0"), datapointNames(entry));
        JsonNode stripsTheHead = datapoint(entries, "CalcTestSTARSplitTest", "stripsTheHead_split_0");
        List<String> afterFirstArgument = candidatesAfter(stripsTheHead, "assertEquals(1,");
        assertTrue(afterFirstArgument.contains("strip"), "strip not offered after assertEquals(1,: " + afterFirstArgument);
        // The helper itself, not only the abstract declaration of the base class
        assertTrue(describedBodies(stripsTheHead).getOrDefault("strip", List.of()).stream().anyMatch(body -> body.contains("values.subList")),
                "strip not described with its body to stripsTheHead_split_0");
        assertDatapointNeverMeetsItsMethod(datapoint(entries, "CalcTestSTARSplitTest", "check"), "check",
                "assertTrue(value>index)", "strip");
    }

    /**
     * The same where the record of the class is written (a field of the class: its record at every step after {@code (}
     * and {@code ,} of every datapoint): the record kept on the declaration of the class serves the other datapoints of
     * the class, with the methods left whole; the datapoint of a method left whole gets a record without that method,
     * built for it alone. A record built for one of them and served to another fails here.
     */
    @Test
    void theRecordOfTheClassHidesAMethodLeftWholeFromItsOwnDatapointOnly() throws Exception {
        TokensFixture fixture = calcTestWithMethodsLeftWhole(FIELD_OF_THE_CLASS);
        fixture.generate();

        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        Map<String, JsonNode> entries = Map.of("CalcTestSTARSplitTest", entry);
        assertEquals(Set.of("check", "stripsTheHead_split_0"), datapointNames(entry));
        Map<String, Set<String>> expected = new TreeMap<>(Map.of("check", Set.of("strip"), "stripsTheHead_split_0", Set.of("strip", "check")));
        for (Map.Entry<String, Set<String>> datapointMethods : expected.entrySet()) {
            JsonNode datapoint = datapoint(entries, "CalcTestSTARSplitTest", datapointMethods.getKey());
            int records = 0;
            for (JsonNode step : datapoint.get("tokenSteps")) {
                for (JsonNode record : step.get("contextualInfos").findParents("methods")) {
                    if (!CALC_TEST_FORMS.contains(record.get("identifier").asText())) {
                        continue;
                    }
                    records++;
                    Set<String> leftWhole = new TreeSet<>();
                    record.get("methods").forEach(method -> {
                        String identifier = method.get("identifier").asText();
                        if (identifier.equals("strip") || identifier.equals("check")) {
                            leftWhole.add(identifier);
                        }
                    });
                    assertEquals(datapointMethods.getValue(), leftWhole, "the methods left whole in the record of "
                            + record.get("identifier") + " after " + step.get("partialSnippet") + " of " + datapointMethods.getKey());
                }
            }
            assertTrue(records > 0, "no record of the class in the contextual information of " + datapointMethods.getKey());
        }
    }

    /**
     * The datapoint made from a method left whole: its target is the given one; no record of its contextual information
     * is that method with a body, and no body holds the target; the other method left whole is described with its body
     * at a step. (When the methods are collected one by one, the abstract declarations that the two methods override in
     * the base class are listed too: declarations without a body, of another class.)
     */
    private static void assertDatapointNeverMeetsItsMethod(JsonNode datapoint, String method, String target, String otherMethod) {
        assertEquals(target, code(datapoint.get("target").asText()));
        boolean otherDescribed = false;
        for (JsonNode step : datapoint.get("tokenSteps")) {
            String where = " after " + step.get("partialSnippet") + " of " + method;
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                String identifier = callable.get("identifier").asText();
                String body = code(callable.get("body").asText());
                assertFalse(identifier.equals(method) && hasABody(callable), method + " described with its body" + where);
                assertFalse(body.contains(target), identifier + " described" + where + ": its body holds the target");
                otherDescribed |= identifier.equals(otherMethod) && hasABody(callable);
            }
        }
        assertTrue(otherDescribed, otherMethod + " not described with its body to the datapoint " + method);
    }

    /**
     * Whether a method record of the contextual information has a body: its field {@code body} ends with a block (for a
     * declaration without a body, an abstract method, the field holds the declaration, ended by {@code ;}).
     */
    private static boolean hasABody(JsonNode callable) {
        return callable.get("body").asText().strip().endsWith("}");
    }

    /**
     * The method records ({@code invokedMethods}) of the steps of a datapoint after {@code (} and {@code ,}: the methods
     * callable without a receiver, among them the helpers of the class.
     */
    private static List<JsonNode> helperRecords(JsonNode datapoint) {
        List<JsonNode> records = new ArrayList<>();
        for (JsonNode step : datapoint.get("tokenSteps")) {
            String partialSnippet = step.get("partialSnippet").asText();
            if (partialSnippet.endsWith("(") || partialSnippet.endsWith(",")) {
                for (JsonNode contextualInfo : step.get("contextualInfos")) {
                    contextualInfo.path("invokedMethods").forEach(records::add);
                }
            }
        }
        return records;
    }

    /** The identifiers of the test prefixes of the datapoints of a test class entry. */
    private static Set<String> datapointNames(JsonNode entry) {
        Set<String> names = new TreeSet<>();
        entry.get("datapoints").forEach(datapoint -> names.add(datapoint.get("testPrefix").get("identifier").asText()));
        return names;
    }

    /** The bodies of the records of the contextual information of a datapoint (methods, constructors), by identifier. */
    private static Map<String, List<String>> describedBodies(JsonNode datapoint) {
        Map<String, List<String>> bodies = new LinkedHashMap<>();
        for (JsonNode step : datapoint.get("tokenSteps")) {
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                bodies.computeIfAbsent(callable.get("identifier").asText(), identifier -> new ArrayList<>()).add(callable.get("body").asText());
            }
        }
        return bodies;
    }

    /**
     * The datapoint of a method left whole ({@code check(int, double)}) when the class has a helper of the same name
     * ({@code check(String)}): the split puts the test cases, the methods left whole included, at the end of the prefix
     * class, so the helper comes first there. The test prefix of the datapoint is the method of its name and signature:
     * the datapoint never meets {@code check(int, double)}, whose body holds its target, and is offered and shown the
     * helper. Before (final review 2, probe A), the stage took the first method of the name: the helper was hidden from
     * the datapoint by rule (e), and {@code check(int, double)} was described to it with its target.
     */
    @Test
    void theDatapointOfAMethodLeftWholeIsMadeFromThatMethodWhenAHelperHasItsName() throws Exception {
        TokensFixture fixture = calcTestWithAHelperNamedAsAMethodLeftWhole();
        fixture.generate();

        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        assertEquals(Set.of("check", "twoIsTwo_split_0"), datapointNames(entry));
        JsonNode check = datapoint(Map.of("CalcTestSTARSplitTest", entry), "CalcTestSTARSplitTest", "check");
        assertEquals(CHECK_LEFT_WHOLE, check.get("testPrefix").get("signature").asText());
        assertEquals("assertTrue(value>index)", code(check.get("target").asText()));
        List<String> afterAssertTrue = candidatesAfter(check, "assertTrue(");
        assertTrue(afterAssertTrue.contains("check"), "the helper check(String) not offered after assertTrue(: " + afterAssertTrue);
        List<JsonNode> steps = new ArrayList<>();
        check.get("tokenSteps").forEach(steps::add);
        assertTheHelperAndNotTheMethodLeftWhole(steps, "check");
    }

    /** The same at inference: every token step the inference of the datapoint {@code check} sends. */
    @Test
    void theDatapointOfAMethodLeftWholeIsMadeFromThatMethodWhenAHelperHasItsNameAtInference() throws Exception {
        TokensFixture fixture = calcTestWithAHelperNamedAsAMethodLeftWhole();
        fixture.generate();

        List<JsonNode> files = inferenceSteps(fixture, "CalcTestSTARSplitTest", "check");

        List<JsonNode> steps = new ArrayList<>();
        boolean helperOffered = false;
        for (JsonNode file : files) {
            JsonNode step = file.get(0).get("datapoints").get(0).get("tokenSteps").get(0);
            steps.add(step);
            helperOffered |= step.get("partialSnippet").asText().equals("assertTrue(") && texts(step.get("nextPossibleProjectTokens")).contains("check");
        }
        assertTrue(helperOffered, "the helper check(String) not offered after assertTrue( at inference");
        assertTheHelperAndNotTheMethodLeftWhole(steps, "the inference of check");
    }

    /**
     * Over the given token steps of the datapoint {@code check} of {@link #calcTestWithAHelperNamedAsAMethodLeftWhole}:
     * no record is the method left whole ({@code check} with its signature) and no body holds the target; the helper
     * {@code check(String)} is described with its body at a step.
     */
    private static void assertTheHelperAndNotTheMethodLeftWhole(List<JsonNode> steps, String datapoint) {
        assertFalse(steps.isEmpty(), "no token step of " + datapoint);
        boolean helperDescribed = false;
        for (JsonNode step : steps) {
            String where = " after " + step.get("partialSnippet") + " of " + datapoint;
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                String identifier = callable.get("identifier").asText();
                String signature = callable.path("signature").asText();
                assertFalse(identifier.equals("check") && signature.equals(CHECK_LEFT_WHOLE), "check(int, double) described" + where);
                assertFalse(code(callable.get("body").asText()).contains("assertTrue(value>index)"),
                        identifier + " described" + where + ": its body holds the target");
                helperDescribed |= identifier.equals("check") && signature.equals("boolean check(String label)")
                        && callable.get("body").asText().contains("label.trim()");
            }
        }
        assertTrue(helperDescribed, "the helper check(String) not described with its body to " + datapoint);
    }

    /**
     * Two test cases of one name ({@code value()} and {@code value(int)}): their split tests have one name,
     * {@code value_split_0}, and each datapoint is processed with its own prefix (by name and signature): the local
     * variable of its own test case is offered, not the one of the other. Before (final review 2, probe F), the second
     * datapoint was processed with the prefix of the first: offered {@code first}, and {@code second} missing.
     */
    @Test
    void twoTestCasesOfOneNameGetEachItsOwnPrefix() throws Exception {
        TokensFixture fixture = calcTestWithTwoTestCasesOfOneName();
        fixture.generate();

        assertEquals(Map.of(), fixture.unexpectedTokens());
        Map<String, JsonNode> bySignature = new LinkedHashMap<>();
        testClassEntries(fixture).get("CalcTestSTARSplitTest").get("datapoints")
                .forEach(datapoint -> bySignature.put(datapoint.get("testPrefix").get("signature").asText(), datapoint));
        assertEquals(Set.of(VALUE_WITHOUT_PARAMETERS, VALUE_WITH_A_PARAMETER), bySignature.keySet());
        List<String> first = candidatesAfter(bySignature.get(VALUE_WITHOUT_PARAMETERS), "assertEquals(2,");
        assertTrue(first.contains("first") && !first.contains("second"), first.toString());
        List<String> second = candidatesAfter(bySignature.get(VALUE_WITH_A_PARAMETER), "assertEquals(3,");
        assertTrue(second.contains("second") && !second.contains("first"), second.toString());
    }

    /** The same at inference: every token step the inference of the second datapoint sends. */
    @Test
    void twoTestCasesOfOneNameGetEachItsOwnPrefixAtInference() throws Exception {
        TokensFixture fixture = calcTestWithTwoTestCasesOfOneName();
        fixture.generate();

        List<JsonNode> files = inferenceSteps(fixture, "CalcTestSTARSplitTest",
                datapoint -> datapoint.testPrefix().signature().equals(VALUE_WITH_A_PARAMETER));

        assertFalse(files.isEmpty());
        boolean secondOffered = false;
        for (JsonNode file : files) {
            JsonNode datapoint = file.get(0).get("datapoints").get(0);
            assertEquals(VALUE_WITH_A_PARAMETER, datapoint.get("testPrefix").get("signature").asText());
            JsonNode step = datapoint.get("tokenSteps").get(0);
            List<String> candidates = texts(step.get("nextPossibleProjectTokens"));
            assertFalse(candidates.contains("first"), "first offered after " + step.get("partialSnippet"));
            secondOffered |= candidates.contains("second");
        }
        assertTrue(secondOffered, "second not offered at any step of the inference");
    }

    /**
     * A datapoint whose test prefix has a name that several methods of the prefix class have, none with its signature
     * (an oracles dataset that does not match its prefix class; here the signature of the second datapoint is changed):
     * an error for the oracle in the statistics, and no token steps for it. The other datapoint of the name is processed.
     */
    @Test
    void aTestPrefixWhoseSignatureNoMethodOfItsNameHasGetsAnErrorAndNoTokenSteps() throws Exception {
        TokensFixture fixture = calcTestWithTwoTestCasesOfOneName();
        fixture.generate();
        TestClazzDatapoints<OracleDatapoint> testClass = withTestPrefixSignature(oraclesTestClass(fixture, "CalcTestSTARSplitTest"),
                VALUE_WITH_A_PARAMETER, "public void value_split_0(String factor)");

        var result = TokensUtils.generateTokenSteps(fixture.repoRoot(), testClass);

        JsonNode datapoints = MAPPER.valueToTree(result.getValue0()).get("datapoints");
        assertEquals(1, datapoints.size());
        assertEquals(VALUE_WITHOUT_PARAMETERS, datapoints.get(0).get("testPrefix").get("signature").asText());
        String target = testClass.datapoints().get(1).target();
        List<String> messages = result.getValue1().get("value_split_0").get(target);
        assertNotNull(messages, "no error for the target " + target + ": " + result.getValue1());
        assertTrue(messages.stream().anyMatch(message -> message.contains("public void value_split_0(String factor)")), messages.toString());
    }

    /** The same at inference: the oracle gets an error and the model is never called for it. */
    @Test
    void aTestPrefixWhoseSignatureNoMethodOfItsNameHasGetsAnErrorAtInference() throws Exception {
        TokensFixture fixture = calcTestWithTwoTestCasesOfOneName();
        fixture.generate();
        TestClazzDatapoints<OracleDatapoint> testClass = withTestPrefixSignature(oraclesTestClass(fixture, "CalcTestSTARSplitTest"),
                VALUE_WITH_A_PARAMETER, "public void value_split_0(String factor)");
        TestClazzDatapoints<OracleDatapoint> second = new TestClazzDatapoints<>(testClass.junitVersion(), testClass.testClass(),
                testClass.focalClass(), List.of(testClass.datapoints().get(1)));

        // No server answers there: a call of the model would end the oracle with another error
        var result = TokensUtils.generateInference(fixture.repoRoot(), Files.createDirectories(tempDir.resolve("next-token")),
                "http://127.0.0.1:9/", second);

        assertEquals(1, result.getValue0().size());
        List<String> row = result.getValue0().get(0);
        assertEquals("ERROR", row.get(8), row.toString());
        assertTrue(row.get(10).contains("public void value_split_0(String factor)"), row.toString());
    }

    /** The message of a datapoint whose target is not located in its test prefix (TokensUtils.TARGET_POSITION_NOT_FOUND). */
    private static final String TARGET_POSITION_NOT_FOUND = "Target position not found in the test prefix";

    /**
     * Fix wave 2, item 8: the position of the target is found in the split test case of the name and the signature of
     * the test prefix. Two test cases of one name (the fixture of probe F), the target of the second inside a loop that
     * declares a variable: that variable is offered where a value is expected, and the target is located. Before, the
     * split class was read by name only: with two split tests of the name the position was not found, the stage fell
     * back to the local variables of the top level of the test prefix ({@code inner} missing) and recorded the message.
     * The first datapoint is offered its own top-level variable, as before.
     */
    @Test
    void theTargetOfOneOfTwoTestCasesOfOneNameIsLocatedInItsOwnSplitTest() throws Exception {
        TokensFixture fixture = calcTestWithTwoTestCasesOfOneName("one-name-nested", NESTED_SECOND);
        fixture.generate();

        assertEquals(Map.of(), fixture.unexpectedTokens());
        Map<String, JsonNode> bySignature = new LinkedHashMap<>();
        testClassEntries(fixture).get("CalcTestSTARSplitTest").get("datapoints")
                .forEach(datapoint -> bySignature.put(datapoint.get("testPrefix").get("signature").asText(), datapoint));
        JsonNode second = bySignature.get(VALUE_WITH_A_PARAMETER);
        assertEquals("assertEquals(3,inner)", code(second.get("target").asText()));
        assertTrue(candidatesAfter(second, "assertEquals(3,").contains("inner"), candidatesAfter(second, "assertEquals(3,").toString());
        assertNoTargetPositionMessage(fixture, "value_split_0", second.get("target").asText());
        JsonNode first = bySignature.get(VALUE_WITHOUT_PARAMETERS);
        List<String> afterFirst = candidatesAfter(first, "assertEquals(2,");
        assertTrue(afterFirst.contains("first") && !afterFirst.contains("second") && !afterFirst.contains("inner"), afterFirst.toString());
        assertNoTargetPositionMessage(fixture, "value_split_0", first.get("target").asText());
    }

    /** The same at inference: the inference of the second datapoint. */
    @Test
    void theTargetOfOneOfTwoTestCasesOfOneNameIsLocatedInItsOwnSplitTestAtInference() throws Exception {
        TokensFixture fixture = calcTestWithTwoTestCasesOfOneName("one-name-nested", NESTED_SECOND);
        fixture.generate();

        Inference inference = inference(fixture, "CalcTestSTARSplitTest",
                datapoint -> datapoint.testPrefix().signature().equals(VALUE_WITH_A_PARAMETER));

        assertInnerOfferedAndTheTargetLocated(inference, "assertEquals(3,");
    }

    /** At inference: {@code inner} offered at the step after the given partial oracle, and no message of the target position. */
    private static void assertInnerOfferedAndTheTargetLocated(Inference inference, String partialSnippet) {
        boolean offered = false;
        for (JsonNode file : inference.steps()) {
            JsonNode step = file.get(0).get("datapoints").get(0).get("tokenSteps").get(0);
            offered |= step.get("partialSnippet").asText().equals(partialSnippet) && texts(step.get("nextPossibleProjectTokens")).contains("inner");
        }
        assertTrue(offered, "inner not offered after " + partialSnippet + " at inference");
        assertFalse(inference.errors().toString().contains(TARGET_POSITION_NOT_FOUND), inference.errors().toString());
    }

    /** No message of the target position among the messages of the tokens stage for the given test prefix and target. */
    private static void assertNoTargetPositionMessage(TokensFixture fixture, String testPrefix, String target) throws IOException {
        List<String> messages = new ArrayList<>();
        try (Stream<Path> files = Files.list(fixture.outputPath().resolve("statistics-tokens-dataset-training"))) {
            for (Path file : files.toList()) {
                MAPPER.readTree(file.toFile()).forEach(testClass -> testClass.path(testPrefix).path(target)
                        .forEach(message -> messages.add(message.asText())));
            }
        }
        assertTrue(messages.stream().noneMatch(message -> message.startsWith(TARGET_POSITION_NOT_FOUND)),
                testPrefix + " / " + target + ": " + messages);
    }

    /** The second test case of probe F with its target inside a loop that declares a variable. */
    private static final String NESTED_SECOND = """
                    Calc second = new Calc();
                    for (int i = 0; i < 1; i++) {
                        int inner = second.three();
                        assertEquals(3, inner);
                    }
            """;

    @Test
    void noTextOfADatapointNamesThePrefixClass() throws Exception {
        TokensFixture fixture = calcTestWithAHelperThatNamesItsClass();
        fixture.generate();

        assertEquals(Map.of(), fixture.unexpectedTokens());
        JsonNode entry = testClassEntries(fixture).get("CalcTestSTARSplitTest");
        assertTrue(entry.get("testClass").get("prefixFilePath").asText().endsWith("CalcTestSTARSplitTestPrefix.java"));
        assertFalse(MAPPER.writeValueAsString(withoutPrefixFilePath(entry)).contains(PREFIX_SUFFIX),
                "the name of the prefix class outside prefixFilePath");
        JsonNode datapoint = datapoint(Map.of("CalcTestSTARSplitTest", entry), "CalcTestSTARSplitTest", "testLimit_split_0");
        List<String> helperBodies = new ArrayList<>();
        for (JsonNode step : datapoint.get("tokenSteps")) {
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                if (callable.get("identifier").asText().equals("limit")) {
                    helperBodies.add(callable.get("body").asText());
                }
            }
        }
        assertFalse(helperBodies.isEmpty(), "the helper method is not in the contextual information");
        for (String body : helperBodies) {
            assertTrue(body.contains("CalcTestSTARSplitTest.LIMIT"), body);
        }
        // The constructor of the member type, declared in the prefix class file
        JsonNode box = datapoint(Map.of("CalcTestSTARSplitTest", entry), "CalcTestSTARSplitTest", "testBox_split_0");
        List<String> constructorBodies = new ArrayList<>();
        for (JsonNode step : box.get("tokenSteps")) {
            for (JsonNode contextualInfo : step.get("contextualInfos")) {
                contextualInfo.path("invokedConstructors").forEach(constructor -> constructorBodies.add(constructor.get("body").asText()));
            }
        }
        assertFalse(constructorBodies.isEmpty(), "the constructor of Box is not in the contextual information");
        for (String body : constructorBodies) {
            assertTrue(body.contains("CalcTestSTARSplitTest.LIMIT"), body);
        }
    }

    @Test
    void noTextOfADatapointNamesThePrefixClassAtInference() throws Exception {
        TokensFixture fixture = calcTestWithAHelperThatNamesItsClass();
        fixture.generate();

        List<JsonNode> steps = inferenceSteps(fixture, "CalcTestSTARSplitTest", "testLimit_split_0");

        assertFalse(steps.isEmpty());
        boolean helperDescribed = false;
        for (JsonNode file : steps) {
            assertTrue(file.get(0).get("testClass").get("prefixFilePath").asText().contains(PREFIX_SUFFIX));
            String text = MAPPER.writeValueAsString(withoutPrefixFilePath(file));
            assertFalse(text.contains(PREFIX_SUFFIX), "the name of the prefix class outside prefixFilePath, after "
                    + file.get(0).get("datapoints").get(0).get("tokenSteps").get(0).get("partialSnippet"));
            helperDescribed |= text.contains("CalcTestSTARSplitTest.LIMIT");
        }
        assertTrue(helperDescribed, "the body of the helper method is in the contextual information of a step");
    }

    // ---------------------------------------------------------------------------------------------------------
    // Fixtures
    // ---------------------------------------------------------------------------------------------------------

    /** The source class of the fixtures: {@code Calc}, with two instance methods and a static one. */
    private static void writeCalc(TokensFixture fixture) throws IOException {
        fixture.write("src/main/java/com/acme/Calc.java", """
                package com.acme;

                public class Calc {
                    public static int one() {
                        return 1;
                    }

                    public int two() {
                        return 2;
                    }

                    public int three() {
                        return 3;
                    }
                }
                """);
    }

    /**
     * Two public test classes of one package, each with its source class: the generated classes of both are public
     * classes of the package.
     */
    private TokensFixture calcAndOtherTest() throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("names"));
        // Two member types offered after `Calc.`: one has the name of the test class
        fixture.write("src/main/java/com/acme/Calc.java", """
                package com.acme;

                public class Calc {
                    public static int one() {
                        return 1;
                    }

                    public int two() {
                        return 2;
                    }

                    public static class Part {
                    }

                    public static class CalcTest {
                    }
                }
                """);
        fixture.write("src/main/java/com/acme/Other.java", """
                package com.acme;

                public class Other {
                    public int three() {
                        return 3;
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    @Test
                    public void testTwo() {
                        Calc calc = new Calc();
                        assertEquals(2, calc.two());
                    }

                    @Test
                    public void testQualified() {
                        assertEquals(1, com.acme.Calc.one());
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/OtherTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class OtherTest {
                    @Test
                    public void testThree() {
                        Other other = new Other();
                        assertEquals(3, other.three());
                    }
                }
                """);
        return fixture;
    }

    /**
     * A test class whose tests reach a value of the class itself: a local variable ({@code CalcTest other}, of the prefix
     * class in the prefix), the result of a helper method ({@code copy()}) and a local variable of the original class
     * (a qualified name is not renamed by the split); and a test with two assertions (the prefix of the second one holds
     * the first one).
     */
    private TokensFixture calcTestWithAValueOfItsOwnClass() throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("values"));
        writeCalc(fixture);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    int helper() {
                        return 1;
                    }

                    CalcTest copy() {
                        return this;
                    }

                    @Test
                    public void testOther() {
                        CalcTest other = new CalcTest();
                        assertEquals(1, other.helper());
                    }

                    @Test
                    public void testTwo() {
                        Calc calc = new Calc();
                        assertEquals(2, calc.two());
                        assertEquals(3, calc.three());
                    }

                    @Test
                    public void testCopy() {
                        assertEquals(1, copy().helper());
                    }

                    @Test
                    public void testOriginal() {
                        com.acme.CalcTest original = new com.acme.CalcTest();
                        assertEquals(1, original.helper());
                    }
                }
                """);
        return fixture;
    }

    /**
     * A test class that overrides the two test cases of its abstract base test class with {@code @Override} only (no test
     * annotation: the pipeline counts them as test cases by {@code @Override} with a body and a name that holds "test",
     * or an assertion), each with two assertions; an ordinary test case with two assertions; a helper method; a test
     * case with a value of the class (of the prefix class in the prefix) and one of the original class; if asked, a
     * helper whose signature has types that cannot be resolved. The base test class has no source class, so it has no
     * datapoints of its own.
     */
    private TokensFixture calcTestOverridingTheTestCasesOfItsBase(boolean unresolvableHelper) throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("overridden"));
        fixture.write("src/main/java/com/acme/Calc.java", """
                package com.acme;

                public class Calc {
                    public int add(int a, int b) {
                        return a + b;
                    }

                    public int sub(int a, int b) {
                        return a - b;
                    }

                    public int mul(int a, int b) {
                        return a * b;
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/BaseTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public abstract class BaseTest {
                    @Test
                    public void testAdd() {
                        assertEquals(2, new Calc().add(1, 1));
                    }

                    @Test
                    public void shouldSub() {
                        assertEquals(0, new Calc().sub(1, 1));
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest extends BaseTest {
                    int helper() {
                        return 1;
                    }
                %s
                    @Override
                    public void testAdd() {
                        Calc calc = new Calc();
                        assertEquals(2, calc.add(1, 1));
                        assertEquals(3, calc.add(1, 2));
                    }

                    @Override
                    public void shouldSub() {
                        Calc calc = new Calc();
                        assertEquals(0, calc.sub(1, 1));
                        assertEquals(1, calc.sub(2, helper()));
                    }

                    @Test
                    public void testMul() {
                        Calc calc = new Calc();
                        assertEquals(1, calc.mul(1, 1));
                        assertEquals(4, calc.mul(2, 2));
                    }

                    @Test
                    public void testValues() {
                        CalcTest other = new CalcTest();
                        com.acme.CalcTest original = new com.acme.CalcTest();
                        assertEquals(1, other.helper());
                        assertEquals(1, original.helper());
                    }
                }
                """.formatted(unresolvableHelper ? """

                    static missing.Arguments provider(missing.Info info) {
                        return null;
                    }
                """ : ""));
        return fixture;
    }

    /**
     * A test class that overrides the two abstract methods of its base test class with {@code @Override} only, each with
     * an assertion: {@code strip} returns a value, {@code check} has parameters, so the split leaves both whole (the
     * oracles stage makes one datapoint from {@code check}, named after it, for its last assertion, and none from
     * {@code strip}, whose last statement is its {@code return}); and a test that calls both.
     * And the given member ({@link #FIELD_OF_THE_CLASS}, {@link #UNRESOLVABLE_HELPER}), or none.
     */
    private TokensFixture calcTestWithMethodsLeftWhole(String member) throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("left-whole"));
        writeCalc(fixture);
        fixture.write("src/test/java/com/acme/BaseTest.java", """
                package com.acme;

                import java.util.List;

                public abstract class BaseTest {
                    protected abstract List<String> strip(List<String> values);

                    protected abstract void check(int index, double value);
                }
                """);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import java.util.ArrayList;
                import java.util.List;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest extends BaseTest {
                %s
                    @Override
                    protected List<String> strip(List<String> values) {
                        assertEquals("a", values.get(0));
                        return values.subList(1, values.size());
                    }

                    @Override
                    protected void check(int index, double value) {
                        assertTrue(value > index);
                    }

                    @Test
                    void stripsTheHead() {
                        List<String> values = new ArrayList<>(List.of("a", "b"));
                        check(1, 2.0);
                        assertEquals(1, strip(values).size());
                    }
                }
                """.formatted(member));
        return fixture;
    }

    /**
     * A test class that overrides the test case {@code shouldTwo} of its base test class with {@code @Override} only and
     * an AssertJ chain (no split point), with a helper and a test.
     */
    private TokensFixture calcTestOverridingATestCaseWithoutSplitPoint() throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("without-split-point"));
        writeCalc(fixture);
        fixture.write("src/test/java/com/acme/BaseTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public abstract class BaseTest {
                    @Test
                    public void shouldTwo() {
                        assertEquals(2, new Calc().two());
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.assertj.core.api.Assertions.assertThat;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest extends BaseTest {
                    int helper() {
                        return 1;
                    }

                    @Override
                    public void shouldTwo() {
                        assertThat(new Calc().two()).isEqualTo(2);
                    }

                    @Test
                    public void testThree() {
                        Calc calc = new Calc();
                        assertEquals(3, calc.three());
                    }
                }
                """);
        return fixture;
    }

    /** The signature of the method left whole of {@link #calcTestWithAHelperNamedAsAMethodLeftWhole}. */
    private static final String CHECK_LEFT_WHOLE = "protected void check(int index, double value)";

    /**
     * The fixture of probe A of the final review 2: a test class overrides the abstract method of its base test class with
     * {@code @Override} only, {@code void} with parameters, ending with an assertion (the split leaves it whole, the
     * oracles stage makes the datapoint {@code check} from it), and has a helper of the same name, {@code check(String)},
     * declared after it (it returns a value, so that it can be offered after {@code assertTrue(}); a test calls the
     * method left whole.
     */
    private TokensFixture calcTestWithAHelperNamedAsAMethodLeftWhole() throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("helper-of-the-name"));
        writeCalc(fixture);
        fixture.write("src/test/java/com/acme/BaseTest.java", """
                package com.acme;

                public abstract class BaseTest {
                    protected abstract void check(int index, double value);
                }
                """);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest extends BaseTest {
                    @Override
                    protected void check(int index, double value) {
                        assertTrue(value > index);
                    }

                    boolean check(String label) {
                        return label.trim().isEmpty();
                    }

                    @Test
                    void twoIsTwo() {
                        Calc calc = new Calc();
                        check(1, 2.0);
                        assertEquals(2, calc.two());
                    }
                }
                """);
        return fixture;
    }

    /** The signatures of the two split tests named {@code value_split_0} of {@link #calcTestWithTwoTestCasesOfOneName}. */
    private static final String VALUE_WITHOUT_PARAMETERS = "public void value_split_0()";
    private static final String VALUE_WITH_A_PARAMETER = "public void value_split_0(int factor)";

    /** The fixture of probe F of the final review 2: two test cases of one name, each with a local variable of its own. */
    private TokensFixture calcTestWithTwoTestCasesOfOneName() throws IOException {
        return calcTestWithTwoTestCasesOfOneName("one-name", """
                        Calc second = new Calc();
                        assertEquals(3, second.three());
                """);
    }

    /** The fixture of probe F with the given statements as the body of the second test case, in the given folder. */
    private TokensFixture calcTestWithTwoTestCasesOfOneName(String folder, String secondBody) throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve(folder));
        writeCalc(fixture);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.params.ParameterizedTest;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    @Test
                    public void value() {
                        Calc first = new Calc();
                        assertEquals(2, first.two());
                    }

                    @ParameterizedTest
                    public void value(int factor) {
                %s    }
                }
                """.formatted(secondBody));
        return fixture;
    }

    /** A field of the class itself: the record of the class is written at every step after {@code (} and {@code ,}. */
    private static final String FIELD_OF_THE_CLASS = """
                private final CalcTest self = this;
            """;
    /**
     * A helper whose signature has types that cannot be resolved: the test class cannot be resolved as a whole, its
     * methods are collected one by one ({@code TestClassScope.methodsOneByOne}).
     */
    private static final String UNRESOLVABLE_HELPER = """
                static missing.Arguments provider(missing.Info info) {
                    return null;
                }
            """;

    /**
     * A test class whose helper method and the constructor of whose member type name a constant of the class through the
     * name of the class.
     */
    private TokensFixture calcTestWithAHelperThatNamesItsClass() throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir.resolve("helper"));
        writeCalc(fixture);
        fixture.write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    static final int LIMIT = 3;

                    int limit() {
                        return CalcTest.LIMIT;
                    }

                    static class Box {
                        final int value;

                        Box() {
                            this.value = CalcTest.LIMIT;
                        }

                        int value() {
                            return value;
                        }
                    }

                    @Test
                    public void testLimit() {
                        Calc calc = new Calc();
                        assertEquals(3, limit());
                    }

                    @Test
                    public void testBox() {
                        assertEquals(3, new Box().value());
                    }
                }
                """);
        return fixture;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------

    private static void assertNoFormOfCalcTest(List<String> candidates, String partialSnippet) {
        for (String form : CALC_TEST_FORMS) {
            assertFalse(candidates.contains(form), form + " offered after " + partialSnippet);
        }
    }

    /** The test class entries of the tokens dataset (test class record, focal class, datapoints), by test class. */
    private static Map<String, JsonNode> testClassEntries(TokensFixture fixture) throws IOException {
        Map<String, JsonNode> entries = new LinkedHashMap<>();
        List<Path> files;
        try (Stream<Path> listing = Files.list(fixture.outputPath().resolve("raw-tokens-dataset-training/fixture"))) {
            files = listing.sorted().toList();
        }
        for (Path file : files) {
            for (JsonNode entry : MAPPER.readTree(file.toFile())) {
                entries.put(entry.get("testClass").get("identifier").asText(), entry);
            }
        }
        return entries;
    }

    private static JsonNode datapoint(Map<String, JsonNode> entries, String testClass, String testPrefix) {
        assertNotNull(entries.get(testClass), "no test class " + testClass + " in " + entries.keySet());
        for (JsonNode datapoint : entries.get(testClass).get("datapoints")) {
            if (datapoint.get("testPrefix").get("identifier").asText().equals(testPrefix)) {
                return datapoint;
            }
        }
        throw new AssertionError("no datapoint " + testPrefix + " of " + testClass);
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(element -> texts.add(element.asText()));
        return texts;
    }

    /** The code of a statement or a body without its blanks and the final semicolon (to find a target in a body). */
    private static String code(String text) {
        String code = text.replaceAll("\\s+", "");
        return code.endsWith(";") ? code.substring(0, code.length() - 1) : code;
    }

    /** A copy of a JSON tree without the fields {@code prefixFilePath}, at any depth. */
    private static JsonNode withoutPrefixFilePath(JsonNode tree) {
        JsonNode copy = tree.deepCopy();
        for (JsonNode parent : copy.findParents("prefixFilePath")) {
            ((ObjectNode) parent).remove("prefixFilePath");
        }
        return copy;
    }

    /**
     * Runs the inference ({@code TokensUtils.generateInference}) of one oracle: a local server plays the model and answers
     * the tokens of the target one by one; before each call the module writes the token step it sends
     * ({@code token-step.json} in the folder of the next token), which is recorded whole.
     */
    private List<JsonNode> inferenceSteps(TokensFixture fixture, String testClassIdentifier, String testPrefix) throws Exception {
        return inferenceSteps(fixture, testClassIdentifier, d -> d.testPrefix().identifier().equals(testPrefix));
    }

    /** The same for the first oracle of the test class that the given condition accepts. */
    private List<JsonNode> inferenceSteps(TokensFixture fixture, String testClassIdentifier, Predicate<OracleDatapoint> which) throws Exception {
        return inference(fixture, testClassIdentifier, which).steps();
    }

    /** The token steps the inference sends, and the errors it returns (by test prefix, then target). */
    private record Inference(List<JsonNode> steps, Map<String, ? extends Map<String, List<String>>> errors) {}

    /** The inference of the first oracle of the test class that the given condition accepts (see {@link #inferenceSteps}). */
    private Inference inference(TokensFixture fixture, String testClassIdentifier, Predicate<OracleDatapoint> which) throws Exception {
        TestClazzDatapoints<OracleDatapoint> testClass = oraclesTestClass(fixture, testClassIdentifier);
        OracleDatapoint datapoint = testClass.datapoints().stream().filter(which).findFirst().orElseThrow();
        List<String> tokens = Antlr4Utils.tokenizeSnippet(datapoint.target());
        Path nextTokenPath = Files.createDirectories(tempDir.resolve("next-token"));
        List<JsonNode> steps = new ArrayList<>();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            steps.add(MAPPER.readTree(nextTokenPath.resolve("token-step.json").toFile()));
            int next = requests.getAndIncrement();
            byte[] body = (next < tokens.size() ? tokens.get(next) : ";").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var result = TokensUtils.generateInference(fixture.repoRoot(), nextTokenPath, "http://127.0.0.1:" + server.getAddress().getPort() + "/",
                    new TestClazzDatapoints<>(testClass.junitVersion(), testClass.testClass(), testClass.focalClass(), List.of(datapoint)));
            return new Inference(steps, result.getValue1());
        } finally {
            server.stop(0);
        }
    }

    /** The test class record of the oracles dataset with the given identifier. */
    private static TestClazzDatapoints<OracleDatapoint> oraclesTestClass(TokensFixture fixture, String identifier) throws IOException {
        JavaType type = MAPPER.getTypeFactory().constructParametricType(TestClazzDatapoints.class, OracleDatapoint.class);
        List<Path> files;
        try (Stream<Path> listing = Files.list(fixture.outputPath().resolve("raw-oracles-dataset-training/fixture"))) {
            files = listing.sorted().toList();
        }
        for (Path file : files) {
            try (MappingIterator<TestClazzDatapoints<OracleDatapoint>> it = FilesUtils.readJSONArray(file, type)) {
                while (it.hasNextValue()) {
                    TestClazzDatapoints<OracleDatapoint> testClass = it.nextValue();
                    if (testClass.testClass().identifier().equals(identifier)) {
                        return testClass;
                    }
                }
            }
        }
        throw new AssertionError("no test class " + identifier + " in the oracles dataset");
    }

    /** A copy of a test class record of the oracles dataset where the test prefixes with one signature have another. */
    private static TestClazzDatapoints<OracleDatapoint> withTestPrefixSignature(TestClazzDatapoints<OracleDatapoint> testClass,
                                                                               String signature, String other) {
        JsonNode tree = MAPPER.valueToTree(testClass);
        int changed = 0;
        for (JsonNode datapoint : tree.get("datapoints")) {
            ObjectNode testPrefix = (ObjectNode) datapoint.get("testPrefix");
            if (testPrefix.get("signature").asText().equals(signature)) {
                testPrefix.put("signature", other);
                changed++;
            }
        }
        assertEquals(1, changed, "the test prefixes with the signature " + signature);
        JavaType type = MAPPER.getTypeFactory().constructParametricType(TestClazzDatapoints.class, OracleDatapoint.class);
        return MAPPER.convertValue(tree, type);
    }
}
