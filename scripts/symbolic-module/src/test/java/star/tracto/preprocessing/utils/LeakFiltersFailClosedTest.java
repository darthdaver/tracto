package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import star.tracto.preprocessing.OraclesDataset;
import star.tracto.preprocessing.TokensDataset;
import star.tracto.utils.JavaUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Fix wave 2, item 3 (final review 2, M1 and M2): the two filters of the tokens stage that keep the own test class of a
 * datapoint out of its candidates fail closed. M1: the generated classes and the forms of the own test class are
 * removed from the class names of the root even when a collection before the removal throws (an input: a class imported
 * by the test class whose file the parser cannot read at all, which makes the collection of the imported classes throw).
 * M2: a method of the own test class whose test-method check throws is left out of the lists of methods; a method of any
 * other class whose check throws is kept, as before. No input makes that check throw for a method of the own test class
 * (its declaration always has its node), so the check is made to throw by a static mock of {@link TestClassScope}, as
 * {@code StackOverflowRecoveryTest} does; this test is in the package of the utilities because that class is package
 * private. Design item 25 fails closed the same way: a record of a method of the own test class built without its
 * declaration (made unavailable by the same kind of mock) is written without body.
 */
class LeakFiltersFailClosedTest {

    private static final String PROJECT = "fixture";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> SUFFIXES = List.of("_SplitTestPrefix", "_SplitTest", "_NormalizedTest");

    @TempDir
    Path tempDir;

    private Path repo;
    private Path output;

    @BeforeEach
    void setUp() throws IOException {
        repo = tempDir.resolve("repo");
        output = tempDir.resolve("output");
        write("src/main/java/com/acme/Calc.java", """
                package com.acme;

                public class Calc {
                    public int value() {
                        return 1;
                    }
                }
                """);
    }

    /**
     * M1: the test class imports first a class of the repository whose file holds no Java code the parser can read
     * (its parse gives no compilation unit): the collection of the imported classes of the test prefix class throws
     * after the types of the prefix class file were put among the class names. The removal of the generated classes and
     * of the forms of the own test class happens all the same. Before, it was inside the same {@code try}: the prefix
     * class was offered to its own split test at every step that offers class names.
     */
    @Test
    void theClassNamesLeaveOutTheGeneratedClassesAndTheOwnTestClassWhenTheirCollectionThrows() throws IOException {
        write("src/main/java/com/other/Broken.java", "\u0000\u0001");
        write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import com.other.Broken;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    @Test
                    public void testValue() {
                        Calc calc = new Calc();
                        assertEquals(1, calc.value());
                    }
                }
                """);
        generate();

        JsonNode datapoint = tokensDatapoint("testValue_split_0");
        assertTrue(messages().contains("No value present"), "the collection of the class names did not throw: " + messages());
        int classNameSteps = 0;
        for (JsonNode step : datapoint.get("tokenSteps")) {
            List<String> candidates = texts(step.get("nextPossibleProjectTokens"));
            for (String candidate : candidates) {
                assertFalse(candidate.equals("CalcTest") || SUFFIXES.stream().anyMatch(candidate::endsWith),
                        candidate + " offered after " + step.get("partialSnippet"));
            }
            classNameSteps += candidates.contains("calc") ? 1 : 0;
        }
        assertTrue(classNameSteps > 0, "no step offers the names of the root");
    }

    /**
     * M2: the test-method check of the helper of the test class throws in the method collectors: the helper is left out
     * of the lists of methods (it was kept, as a method that cannot be checked, and offered after {@code assertEquals(1,}).
     */
    @Test
    void aMethodOfTheOwnTestClassWhoseTestMethodCheckThrowsIsLeftOut() throws IOException {
        writeCalcTestWithAHelper();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath());

        try (MockedStatic<TestClassScope> ignored = Mockito.mockStatic(TestClassScope.class, throwsInTheCollectorsFor(inv ->
                inv.getMethod().getName().equals("isTestMethodOfTestClass")
                        && inv.getArgument(0) instanceof MethodDeclaration method && method.getNameAsString().equals("helper")))) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath());
        }

        JsonNode datapoint = tokensDatapoint("testHelper_split_0");
        for (JsonNode step : datapoint.get("tokenSteps")) {
            assertFalse(texts(step.get("nextPossibleProjectTokens")).contains("helper"), "helper offered after " + step.get("partialSnippet"));
            for (JsonNode callable : step.get("contextualInfos").findParents("body")) {
                assertNotEquals("helper", callable.get("identifier").asText(), "helper described after " + step.get("partialSnippet"));
            }
        }
        // The value of the local variable is still offered after its name: the stage went on
        assertTrue(candidatesAfter(datapoint, "assertEquals(1,calc.").contains("value"));
    }

    /**
     * M2: the test-method check of a method of another class (the focal class) throws in the method collectors: the
     * method is kept, as before (offered after the name of a value of the class).
     */
    @Test
    void aMethodOfAnotherClassWhoseTestMethodCheckThrowsIsKept() throws IOException {
        writeCalcTestWithAHelper();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath());

        try (MockedStatic<TestClassScope> ignored = Mockito.mockStatic(TestClassScope.class, throwsInTheCollectorsFor(inv ->
                inv.getMethod().getName().equals("isTestMethod")
                        && inv.getArgument(0) instanceof MethodDeclaration method && method.getNameAsString().equals("value")))) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath());
        }

        assertTrue(candidatesAfter(tokensDatapoint("testHelper_split_0"), "assertEquals(1,calc.").contains("value"));
    }

    /**
     * M2, the collector of the declared methods ({@code collectResolvedMethodDeclaration}, which lists the methods of a
     * type whose methods cannot be resolved as a whole, one by one): the test-method check of a method of the own test
     * class throws there, for a method only that collector lists (its signature cannot be resolved), offered after a
     * value of the class ({@code self.}): the method is left out.
     */
    @Test
    void aMethodOfTheOwnTestClassWhoseTestMethodCheckThrowsInTheCollectorOfTheDeclaredMethodsIsLeftOut() throws IOException {
        writeClassesWithAMethodOfAnUnresolvableSignature();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath());

        AtomicInteger throwsCount = new AtomicInteger();
        try (MockedStatic<TestClassScope> ignored = Mockito.mockStatic(TestClassScope.class, throwsInTheCollectorOfTheDeclaredMethodsFor(inv ->
                inv.getMethod().getName().equals("isTestMethodOfTestClass")
                        && inv.getArgument(0) instanceof MethodDeclaration method && method.getNameAsString().equals("provider"), throwsCount))) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath());
        }

        assertTrue(throwsCount.get() > 0, "the check of provider never threw in collectResolvedMethodDeclaration");
        List<String> afterSelf = candidatesAfter(tokensDatapoint("testHelper_split_0"), "assertEquals(1,calc.value()*self.");
        assertFalse(afterSelf.contains("provider"), "provider offered after self.: " + afterSelf);
        // The other methods of the class are still offered after the value: the stage went on
        assertTrue(afterSelf.contains("helper"), afterSelf.toString());
    }

    /**
     * M2, the collector of the declared methods: the test-method check of a method of another class (the focal class)
     * throws there, for a method only that collector lists, offered after a value of the class ({@code calc.}): the
     * method is kept, as before. And the control of the test above: {@code provider}, whose check does not throw here,
     * is offered after {@code self.}.
     */
    @Test
    void aMethodOfAnotherClassWhoseTestMethodCheckThrowsInTheCollectorOfTheDeclaredMethodsIsKept() throws IOException {
        writeClassesWithAMethodOfAnUnresolvableSignature();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath());

        AtomicInteger throwsCount = new AtomicInteger();
        try (MockedStatic<TestClassScope> ignored = Mockito.mockStatic(TestClassScope.class, throwsInTheCollectorOfTheDeclaredMethodsFor(inv ->
                inv.getMethod().getName().equals("isTestMethod")
                        && inv.getArgument(0) instanceof MethodDeclaration method && method.getNameAsString().equals("make"), throwsCount))) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath());
        }

        assertTrue(throwsCount.get() > 0, "the check of make never threw in collectResolvedMethodDeclaration");
        List<String> afterCalc = candidatesAfter(tokensDatapoint("testHelper_split_0"), "assertEquals(1,calc.");
        assertTrue(afterCalc.contains("make"), "make not offered after calc.: " + afterCalc);
        assertTrue(afterCalc.contains("value"), afterCalc.toString());
        // The control of the test above: when its check does not throw, provider is offered after self. (by the
        // collector of the declared methods only), so its absence there comes from the throw
        List<String> afterSelf = candidatesAfter(tokensDatapoint("testHelper_split_0"), "assertEquals(1,calc.value()*self.");
        assertTrue(afterSelf.contains("provider"), "provider not offered after self.: " + afterSelf);
    }

    /**
     * Design item 25, a record built without the declaration of the called method: the declaration is made unavailable
     * by a static mock of {@link TestClassScope} ({@code declarationOf}, from which the records of the contextual
     * information are built), so the record is built from the resolved method, whose text holds the source of the
     * method, and the method is judged of the own test class by the qualified name of its declaring type. Whether its
     * body holds an assertion cannot be judged: a method of the own test class ({@code helper}) and a method of a type
     * nested in it ({@code Box.size}: the qualified name of the test class followed by a dot) are written without body
     * and without Javadoc (fail closed); a method of another class is written as before, with the body read from that
     * text: of the focal class ({@code value}), and of a class whose qualified name starts with the one of the test class
     * ({@code CalcTestHelper.helped}). All are still offered.
     */
    @Test
    void aMethodOfTheOwnTestClassWithoutItsDeclarationIsWrittenWithoutBody() throws IOException {
        writeCalcTestWithAHelperANestedClassAndAHelperClass();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath());

        Set<String> withoutDeclaration = Set.of("helper", "size", "value", "helped");
        Set<String> unavailable = new TreeSet<>();
        try (MockedStatic<TestClassScope> ignored = Mockito.mockStatic(TestClassScope.class, invocation -> {
            if (invocation.getMethod().getName().equals("declarationOf") && invocation.getArgument(0) instanceof ResolvedMethodLikeDeclaration callable
                    && withoutDeclaration.contains(callable.getName())) {
                unavailable.add(callable.getName());
                return Optional.empty();
            }
            return invocation.callRealMethod();
        })) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath());
        }

        assertEquals(withoutDeclaration, unavailable, "the declarations read");
        JsonNode datapoint = tokensDatapoint("testHelper_split_0");
        Map<String, Integer> records = new TreeMap<>();
        for (JsonNode step : datapoint.get("tokenSteps")) {
            String where = " after " + step.get("partialSnippet");
            for (JsonNode contextualInfo : step.get("contextualInfos")) {
                for (JsonNode method : contextualInfo.path("invokedMethods")) {
                    String identifier = method.get("identifier").asText();
                    switch (identifier) {
                        case "helper", "size" -> {
                            assertTrue(method.get("body").isNull(), identifier + " with a body" + where + ": " + method.get("body"));
                            assertEquals("", method.get("javadoc").asText(), identifier + where);
                        }
                        case "value" -> assertTrue(method.get("body").asText().contains("return 1;"),
                                "value without its body" + where + ": " + method.get("body"));
                        case "helped" -> assertTrue(method.get("body").asText().contains("return 3;"),
                                "helped without its body" + where + ": " + method.get("body"));
                        default -> {
                            continue;
                        }
                    }
                    records.merge(identifier, 1, Integer::sum);
                }
            }
        }
        assertEquals(withoutDeclaration, records.keySet(), "the records written: " + records);
        assertTrue(candidatesAfter(datapoint, "assertEquals(6,calc.").contains("value"));
        assertTrue(candidatesAfter(datapoint, "assertEquals(6,calc.value()*").contains("helper"));
        assertTrue(candidatesAfter(datapoint, "assertEquals(6,calc.value()*helper()*box.").contains("size"));
        assertTrue(candidatesAfter(datapoint, "assertEquals(6,calc.value()*helper()*box.size()*assist.").contains("helped"));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------

    private interface Condition {
        boolean test(InvocationOnMock invocation);
    }

    /**
     * Answers by calling the real method, except when the condition holds and the call comes from a method collector of
     * the tokens stage ({@code collectMethodUsages}, {@code collectResolvedMethodDeclaration}): then it throws.
     */
    private static Answer<Object> throwsInTheCollectorsFor(Condition condition) {
        return invocation -> {
            if (condition.test(invocation) && Stream.of(new Throwable().getStackTrace()).anyMatch(frame ->
                    frame.getMethodName().equals("collectMethodUsages") || frame.getMethodName().equals("collectResolvedMethodDeclaration"))) {
                throw new IllegalStateException("the check of the test methods failed");
            }
            return invocation.callRealMethod();
        };
    }

    /**
     * Answers by calling the real method, except when the condition holds and the call comes from the collector of the
     * declared methods ({@code collectResolvedMethodDeclaration}): then it counts the call and throws.
     */
    private static Answer<Object> throwsInTheCollectorOfTheDeclaredMethodsFor(Condition condition, AtomicInteger throwsCount) {
        return invocation -> {
            if (condition.test(invocation) && Stream.of(new Throwable().getStackTrace()).anyMatch(frame ->
                    frame.getMethodName().equals("collectResolvedMethodDeclaration"))) {
                throwsCount.incrementAndGet();
                throw new IllegalStateException("the check of the test methods failed");
            }
            return invocation.callRealMethod();
        };
    }

    /**
     * The focal class and the test class each with a method whose signature names types that cannot be resolved
     * ({@code make}, {@code provider}): the methods of neither class can be resolved as a whole, and that method is
     * listed by the collector of the declared methods only. The test class has a field of its own type ({@code self}),
     * and the target calls a method of the focal class and a helper of the test class through the field.
     */
    private void writeClassesWithAMethodOfAnUnresolvableSignature() throws IOException {
        write("src/main/java/com/acme/Calc.java", """
                package com.acme;

                public class Calc {
                    public int value() {
                        return 1;
                    }

                    public missing.Arguments make(missing.Info info) {
                        return null;
                    }
                }
                """);
        write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    private final CalcTest self = this;

                    missing.Arguments provider(missing.Info info) {
                        return null;
                    }

                    int helper() {
                        return 1;
                    }

                    @Test
                    public void testHelper() {
                        Calc calc = new Calc();
                        assertEquals(1, calc.value() * self.helper());
                    }
                }
                """);
    }

    /**
     * A test class with a helper, a field of a type nested in it ({@code Box}) and a field of a class of the package whose
     * name starts with the name of the test class ({@code CalcTestHelper}); the target calls a method of each and a
     * method of the focal class.
     */
    private void writeCalcTestWithAHelperANestedClassAndAHelperClass() throws IOException {
        write("src/main/java/com/acme/CalcTestHelper.java", """
                package com.acme;

                public class CalcTestHelper {
                    public int helped() {
                        return 3;
                    }
                }
                """);
        write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    private final Box box = new Box();
                    private final CalcTestHelper assist = new CalcTestHelper();

                    static class Box {
                        int size() {
                            return 2;
                        }
                    }

                    int helper() {
                        return 1;
                    }

                    @Test
                    public void testHelper() {
                        Calc calc = new Calc();
                        assertEquals(6, calc.value() * helper() * box.size() * assist.helped());
                    }
                }
                """);
    }

    /** A test class with a helper that returns a value and a test whose target calls it and a method of the focal class. */
    private void writeCalcTestWithAHelper() throws IOException {
        write("src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    int helper() {
                        return 1;
                    }

                    @Test
                    public void testHelper() {
                        Calc calc = new Calc();
                        assertEquals(1, calc.value() * helper());
                    }
                }
                """);
    }

    private void generate() throws IOException {
        String classpath = classpath();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath);
        TokensDataset.generate(repo, output, "training", PROJECT, classpath);
    }

    private static String classpath() {
        JavaUtils.setJavaLibPath(Path.of("").toAbsolutePath(), Optional.of(21));
        String classpath = JavaUtils.initializeJavaClassPath();
        assertFalse(classpath.isEmpty(), "no JDK sources in lib/java21");
        return classpath;
    }

    private void write(String relativePath, String source) throws IOException {
        Path file = repo.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    /** The tokens datapoint with the given test prefix. */
    private JsonNode tokensDatapoint(String testPrefix) throws IOException {
        try (Stream<Path> files = Files.list(output.resolve("raw-tokens-dataset-training").resolve(PROJECT))) {
            for (Path file : files.toList()) {
                for (JsonNode testClass : MAPPER.readTree(file.toFile())) {
                    for (JsonNode datapoint : testClass.get("datapoints")) {
                        if (datapoint.get("testPrefix").get("identifier").asText().equals(testPrefix)) {
                            return datapoint;
                        }
                    }
                }
            }
        }
        throw new AssertionError("no tokens datapoint " + testPrefix);
    }

    /** Every message of the statistics of the tokens stage. */
    private List<String> messages() throws IOException {
        List<String> messages = new ArrayList<>();
        try (Stream<Path> files = Files.list(output.resolve("statistics-tokens-dataset-training"))) {
            for (Path file : files.toList()) {
                MAPPER.readTree(file.toFile()).forEach(testClass -> testClass.forEach(testCase -> testCase.forEach(target ->
                        target.forEach(message -> messages.add(message.asText())))));
            }
        }
        return messages;
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(element -> texts.add(element.asText()));
        return texts;
    }

    /** The candidates of the token step that follows a partial oracle (as {@code TokensFixture.candidatesAfter}). */
    private static List<String> candidatesAfter(JsonNode datapoint, String partialSnippet) {
        for (JsonNode step : datapoint.get("tokenSteps")) {
            if (step.get("partialSnippet").asText().equals(partialSnippet)) {
                return texts(step.get("nextPossibleProjectTokens"));
            }
        }
        throw new AssertionError("no token step after " + partialSnippet);
    }
}
