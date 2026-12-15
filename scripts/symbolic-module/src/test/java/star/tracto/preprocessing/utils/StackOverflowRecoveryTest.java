package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.body.MethodDeclaration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.MappingIterator;
import star.tracto.lsp.antlr4.Antlr4Utils;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.utils.FilesUtils;
import star.tracto.preprocessing.OraclesDataset;
import star.tracto.preprocessing.TokensDataset;
import star.tracto.utils.JavaUtils;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A stack overflow (a {@link StackOverflowError} thrown by the library that resolves the symbols) in one test class,
 * one test case or one oracle is recorded as an exception is, and the stage goes on with the next one; any other
 * error still stops the stage. The error is thrown by a static step of the stage (static mocking), never by a deep
 * input, so that the tests do not depend on the size of the stack. The tests are in the package of the utilities
 * because {@link TestCaseSplitter} is package private.
 */
class StackOverflowRecoveryTest {

    private static final String PROJECT = "fixture";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String ALPHA_FILE = "/src/test/java/com/acme/AlphaTest.java";
    private static final String BETA_FILE = "/src/test/java/com/acme/BetaTest.java";

    @TempDir
    Path tempDir;

    private Path repo;
    private Path output;

    @BeforeEach
    void setUp() throws IOException {
        repo = tempDir.resolve("repo");
        output = tempDir.resolve("output");
        for (String name : List.of("Alpha", "Beta")) {
            write("src/main/java/com/acme/" + name + ".java", """
                    package com.acme;

                    public class %s {
                        public int value() {
                            return 1;
                        }

                        public int twice(int x) {
                            return 2 * x;
                        }
                    }
                    """.formatted(name));
            write("src/test/java/com/acme/" + name + "Test.java", """
                    package com.acme;

                    import org.junit.jupiter.api.Test;
                    import static org.junit.jupiter.api.Assertions.*;

                    public class %1$sTest {
                        @Test
                        public void test%1$sValue() {
                            %1$s a = new %1$s();
                            assertEquals(1, a.value());
                            assertEquals(2, a.twice(1));
                        }

                        @Test
                        public void test%1$sTwice() {
                            %1$s a = new %1$s();
                            assertEquals(4242, a.twice(2121));
                        }
                    }
                    """.formatted(name));
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Oracles stage
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void aStackOverflowInTheDatapointsOfOneClassIsAClassFailure() throws IOException {
        try (MockedStatic<TestUtils> ignored = Mockito.mockStatic(TestUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("processSplitTestClass") && fileName(inv, 1).startsWith("BetaTest")))) {
            generateOracles(selectionConfig());
        }

        assertEquals(Set.of("AlphaTest_SplitTest"), datapointClasses());
        JsonNode statistics = statistics();
        assertEquals(List.of(BETA_FILE), names(statistics.get("classFailures").fieldNames()));
        assertTrue(statistics.get("classFailures").get(BETA_FILE).asText().contains("java.lang.StackOverflowError"));
        assertEquals(List.of(BETA_FILE + "#testBetaTwice_split_0", BETA_FILE + "#testBetaValue_split_0",
                BETA_FILE + "#testBetaValue_split_1"), sorted(statistics.get("selectedWithoutDatapoint")));
    }

    @Test
    void aStackOverflowInTheDatapointsOfOneClassWithoutASelection() throws IOException {
        try (MockedStatic<TestUtils> ignored = Mockito.mockStatic(TestUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("processSplitTestClass") && fileName(inv, 1).startsWith("BetaTest")))) {
            generateOracles(FixtureRepo.COMMITTED_CONFIG_PATH);
        }

        assertEquals(Set.of("AlphaTest_SplitTest"), datapointClasses());
        assertFalse(statistics().has("classFailures"));
    }

    @Test
    void aStackOverflowInOneSplitTestCaseDropsOnlyItsDatapoint() throws IOException {
        // getLastAssertionInMethodDeclaration is called inside the try of one split test case of processSplitTestClass
        try (MockedStatic<JavaParserUtils> ignored = Mockito.mockStatic(JavaParserUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("getLastAssertionInMethodDeclaration")
                        && ((MethodDeclaration) inv.getArgument(0)).getNameAsString().equals("testAlphaValue_split_1")))) {
            generateOracles(FixtureRepo.COMMITTED_CONFIG_PATH);
        }

        assertEquals(Set.of("testAlphaValue_split_0", "testAlphaTwice_split_0", "testBetaValue_split_0",
                "testBetaValue_split_1", "testBetaTwice_split_0"), datapointNames());
        String messages = errorsStatistics().toString();
        JsonNode testCase = findField(errorsStatistics(), "testAlphaValue_split_1");
        assertNotNull(testCase, messages);
        assertTrue(testCase.toString().contains("StackOverflowError"), messages);
    }

    @Test
    void aStackOverflowInTheSplitOfOneClassIsAClassFailure() throws IOException {
        try (MockedStatic<TestUtils> ignored = Mockito.mockStatic(TestUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("splitTest") && fileName(inv, 2).startsWith("BetaTest")))) {
            generateOracles(selectionConfig());
        }

        JsonNode failures = statistics().get("classFailures");
        assertEquals(List.of(BETA_FILE), names(failures.fieldNames()));
        assertTrue(failures.get(BETA_FILE).asText().contains("java.lang.StackOverflowError"));
        assertEquals(Set.of("AlphaTest_SplitTest"), datapointClasses());
    }

    @Test
    void aStackOverflowInTheSplitOfOneTestCaseDropsOnlyItsSplitTestCases() throws IOException {
        try (MockedStatic<TestCaseSplitter> ignored = Mockito.mockStatic(TestCaseSplitter.class, throwsFor(inv ->
                inv.getMethod().getName().equals("split") && inv.getArguments().length == 3
                        && ((MethodDeclaration) inv.getArgument(0)).getNameAsString().equals("testAlphaValue")))) {
            generateOracles(FixtureRepo.COMMITTED_CONFIG_PATH);
        }

        assertEquals(Set.of("testAlphaTwice_split_0", "testBetaValue_split_0", "testBetaValue_split_1",
                "testBetaTwice_split_0"), datapointNames());
    }

    @Test
    void aStackOverflowWhileListingOneTestCase() throws IOException {
        try (MockedStatic<TestCaseSplitter> ignored = Mockito.mockStatic(TestCaseSplitter.class, throwsFor(inv ->
                inv.getMethod().getName().equals("splitPoints")
                        && ((MethodDeclaration) inv.getArgument(0)).getNameAsString().equals("testAlphaValue")))) {
            generateOracles(selectionConfig());
        }

        JsonNode statistics = statistics();
        assertEquals(List.of(ALPHA_FILE + "#testAlphaValue"), names(statistics.get("testCasesNotListedNames").elements()));
        assertTrue(Files.exists(output.resolve("oracles-census/fixture/census-fixture.jsonl")));
        assertEquals(Set.of("testAlphaTwice_split_0", "testBetaValue_split_0", "testBetaValue_split_1",
                "testBetaTwice_split_0"), datapointNames());
    }

    @Test
    void aStackOverflowWhileListingOneClass() throws IOException {
        try (MockedStatic<TestUtils> ignored = Mockito.mockStatic(TestUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("distributeMethods") && calledBy("OracleCensus")
                        && ((List<?>) inv.getArgument(0)).get(0) instanceof MethodDeclaration method
                        && method.findCompilationUnit().flatMap(cu -> cu.getPrimaryType()).get().getNameAsString().startsWith("Beta")))) {
            generateOracles(selectionConfig());
        }

        assertEquals(List.of(BETA_FILE), names(statistics().get("classesNotListed").elements()));
        assertEquals(Set.of("AlphaTest_SplitTest"), datapointClasses());
    }

    // ---------------------------------------------------------------------------------------------------------
    // Tokens stage
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void aStackOverflowInTheTokenStepsOfOneOracle() throws IOException {
        String classpath = classpath();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath);

        try (MockedStatic<Antlr4Utils> ignored = Mockito.mockStatic(Antlr4Utils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("tokenizeSnippet") && ((String) inv.getArgument(0)).contains("4242")))) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath);
        }

        Set<String> tokensDatapoints = tokensDatapointNames();
        assertTrue(tokensDatapoints.containsAll(Set.of("testAlphaValue_split_0", "testAlphaValue_split_1", "testBetaValue_split_0")),
                tokensDatapoints.toString());
        assertFalse(tokensDatapoints.contains("testAlphaTwice_split_0"));
        assertFalse(tokensDatapoints.contains("testBetaTwice_split_0"));
        List<String> messages = new ArrayList<>();
        try (Stream<Path> files = Files.list(output.resolve("statistics-tokens-dataset-training"))) {
            for (Path file : files.toList()) {
                messages.add(MAPPER.readTree(file.toFile()).toString());
            }
        }
        JsonNode oracle = null;
        try (Stream<Path> files = Files.list(output.resolve("statistics-tokens-dataset-training"))) {
            for (Path file : files.toList()) {
                JsonNode found = findField(MAPPER.readTree(file.toFile()), "testAlphaTwice_split_0");
                oracle = found != null ? found : oracle;
            }
        }
        assertNotNull(oracle, String.join("", messages));
        assertTrue(oracle.toString().contains("java.lang.StackOverflowError"), oracle.toString());
        assertFalse(oracle.toString().contains("null"), oracle.toString());
    }

    @Test
    void aStackOverflowOutsideTheOraclesOfOneTestClassSkipsTheClassAndTheStageGoesOn() throws IOException {
        String classpath = classpath();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath);

        // The compilation unit of the test prefix class is read by generateTokenSteps itself, outside the try of each
        // oracle; the same file is also read, from inside an oracle, to collect the classes of the package of another
        // class (a call through sharedCompilationUnit): only the first read throws
        try (MockedStatic<JavaParserUtils> ignored = Mockito.mockStatic(JavaParserUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("getCompilationUnit") && inv.getArguments().length == 1
                        && inv.getArgument(0) instanceof Path path
                        && path.getFileName().toString().startsWith("BetaTest")
                        && path.getFileName().toString().contains("_SplitTestPrefix")
                        && !calledByMethod("sharedCompilationUnit")))) {
            TokensDataset.generate(repo, output, "training", PROJECT, classpath);
        }

        Set<String> tokensDatapoints = tokensDatapointNames();
        assertTrue(tokensDatapoints.containsAll(Set.of("testAlphaValue_split_0", "testAlphaValue_split_1", "testAlphaTwice_split_0")),
                tokensDatapoints.toString());
        assertTrue(tokensDatapoints.stream().noneMatch(name -> name.startsWith("testBeta")), tokensDatapoints.toString());
    }

    @Test
    void aStackOverflowInTheNormalizationOfOneClassDropsOnlyThatClass() throws IOException {
        try (MockedStatic<TestUtils> ignored = Mockito.mockStatic(TestUtils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("normalizeTestClass") && fileName(inv, 2).startsWith("BetaTest")))) {
            generateOracles(selectionConfig());
        }

        assertEquals(Set.of("AlphaTest_SplitTest"), datapointClasses());
        List<String> censusFiles = new ArrayList<>();
        for (String line : Files.readAllLines(output.resolve("oracles-census/fixture/census-fixture.jsonl"))) {
            censusFiles.add(MAPPER.readTree(line).get("file").asText());
        }
        assertFalse(censusFiles.isEmpty());
        assertEquals(Set.of(ALPHA_FILE), new TreeSet<>(censusFiles));
    }

    /**
     * Fix wave 2, item 4 (final review 2, M4): a test class dropped at normalization, by an exception or by a stack
     * overflow, is listed in the statistics of the stage ({@code classesNotNormalized}: its file and the message, without
     * the path of the repository, in the order met). Before, it left only a log line.
     */
    @Test
    void aClassDroppedAtNormalizationIsListedInTheStatistics() throws IOException {
        // The order met: the order in which the stage walks the test files (it normalizes them in that order)
        List<String> walked = JavaFileCollector.collectTestFilePaths(repo).stream()
                .map(path -> path.toString().replace(repo.toString(), ""))
                .filter(file -> file.equals(ALPHA_FILE) || file.equals(BETA_FILE))
                .toList();
        assertEquals(2, walked.size(), walked.toString());
        try (MockedStatic<TestUtils> ignored = Mockito.mockStatic(TestUtils.class, invocation -> {
            if (invocation.getMethod().getName().equals("normalizeTestClass") && fileName(invocation, 2).startsWith("AlphaTest")) {
                throw new IllegalStateException("not normalized: " + invocation.getArgument(2));
            }
            if (invocation.getMethod().getName().equals("normalizeTestClass") && fileName(invocation, 2).startsWith("BetaTest")) {
                throw new StackOverflowError();
            }
            return invocation.callRealMethod();
        })) {
            generateOracles(FixtureRepo.COMMITTED_CONFIG_PATH);
        }

        JsonNode classes = statistics().get("classesNotNormalized");
        assertNotNull(classes, "no classesNotNormalized in the statistics");
        Set<String> entries = new TreeSet<>();
        classes.forEach(entry -> entries.add(entry.get("file").asText() + " | " + entry.get("message").asText()));
        assertEquals(Set.of(ALPHA_FILE + " | java.lang.IllegalStateException: not normalized: " + ALPHA_FILE,
                BETA_FILE + " | java.lang.StackOverflowError"), entries);
        assertEquals(2, classes.size());
        List<String> order = new ArrayList<>();
        classes.forEach(entry -> order.add(entry.get("file").asText()));
        assertEquals(walked, order);
    }

    @Test
    void aStackOverflowInTheStepsOfAnOracleOfTheInferenceIsRecordedLikeAnException() throws Exception {
        String classpath = classpath();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath);
        JavaType type = MAPPER.getTypeFactory()
                .constructParametricType(TestClazzDatapoints.class, OracleDatapoint.class);
        Path datapointsFile;
        try (Stream<Path> files = Files.list(output.resolve("raw-oracles-dataset-training/fixture"))) {
            datapointsFile = files.sorted().findFirst().orElseThrow();
        }
        TestClazzDatapoints<OracleDatapoint> alpha = null;
        try (MappingIterator<TestClazzDatapoints<OracleDatapoint>> it =
                     FilesUtils.readJSONArray(datapointsFile, type)) {
            while (it.hasNextValue()) {
                var testClass = it.nextValue();
                if (testClass.testClass().identifier().startsWith("Alpha")) {
                    alpha = testClass;
                }
            }
        }
        assertNotNull(alpha);
        // A local server plays the model: it always answers the first token of an assertion (the first step of each
        // oracle asks it); the next step tokenizes the partial snippet, where the stack overflow is thrown
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = "assertEquals".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try (MockedStatic<Antlr4Utils> ignored = Mockito.mockStatic(Antlr4Utils.class, throwsFor(inv ->
                inv.getMethod().getName().equals("tokenizeSnippet") && inv.getArgument(0).equals("assertEquals")))) {
            var result = TokensUtils.generateInference(repo, Files.createDirectories(tempDir.resolve("next-token")),
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/", alpha);

            List<List<String>> rows = result.getValue0();
            assertEquals(alpha.datapoints().size(), rows.size());
            for (List<String> row : rows) {
                assertEquals("ERROR", row.get(8), row.toString());
                assertTrue(row.get(10).contains("java.lang.StackOverflowError"), row.toString());
            }
            assertTrue(result.getValue1().toString().contains("java.lang.StackOverflowError"), result.getValue1().toString());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anotherErrorStillStopsTheStage() throws IOException {
        String classpath = classpath();
        OraclesDataset.generate(repo, Optional.empty(), FixtureRepo.COMMITTED_CONFIG_PATH, output, PROJECT, classpath);

        try (MockedStatic<Antlr4Utils> ignored = Mockito.mockStatic(Antlr4Utils.class, Mockito.withSettings().defaultAnswer(inv ->
                inv.getMethod().getName().equals("tokenizeSnippet") && ((String) inv.getArgument(0)).contains("4242")
                        ? sneaky(new InternalError("x")) : inv.callRealMethod()))) {
            assertThrows(InternalError.class, () -> TokensDataset.generate(repo, output, "training", PROJECT, classpath));
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------

    private interface Condition {
        boolean test(InvocationOnMock invocation);
    }

    /** Answers by calling the real method, except when the condition holds: it throws a stack overflow. */
    private static Answer<Object> throwsFor(Condition condition) {
        return invocation -> {
            if (condition.test(invocation)) {
                throw new StackOverflowError();
            }
            return invocation.callRealMethod();
        };
    }

    private static Object sneaky(Error error) {
        throw error;
    }

    private static boolean calledBy(String className) {
        return Stream.of(new Throwable().getStackTrace()).anyMatch(frame -> frame.getClassName().endsWith("." + className));
    }

    private static boolean calledByMethod(String methodName) {
        return Stream.of(new Throwable().getStackTrace()).anyMatch(frame -> frame.getMethodName().equals(methodName));
    }

    private static String fileName(InvocationOnMock invocation, int argument) {
        return ((Path) invocation.getArgument(argument)).getFileName().toString();
    }

    private Path selectionConfig() throws IOException {
        Path file = tempDir.resolve("config-selection.json");
        Files.writeString(file, "{\"split\":\"assertion\",\"try-catch-finally\":\"to-assert-throws\","
                + "\"assertion-lambda-blocks\":\"move-to-prefix\",\"statement\":\"keep\",\"condition\":\"keep\","
                + "\"assertion\":\"mask\",\"target\":\"assertion\",\"mask-placeholder\":\"<MASK_PLACEHOLDER>\","
                + "\"no-assertion-target-placeholder\":\"<NO_ASSERTION>\",\"integrate-auxiliary-methods\":true,"
                + "\"keep-statements-after-last-assertion\":false,"
                + "\"selection\":{\"seed\":20261211,\"max-rank\":1000,\"rules\":\"kinds-v1\"}}");
        return file;
    }

    private void generateOracles(Path config) throws IOException {
        OraclesDataset.generate(repo, Optional.empty(), config, output, PROJECT, Files.createDirectories(tempDir.resolve("no-libs")).toString());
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

    private JsonNode statistics() throws IOException {
        Path file = output.resolve("statistics-oracles-dataset-training/fixture/statistics-fixture.json");
        assertTrue(Files.exists(file), "Expected the statistics file " + file);
        return MAPPER.readTree(file.toFile());
    }

    private JsonNode errorsStatistics() throws IOException {
        return MAPPER.readTree(output.resolve("statistics-oracles-dataset-training/fixture/errors-statistics-fixture.json").toFile());
    }

    private static JsonNode findField(JsonNode node, String name) {
        if (node.has(name)) {
            return node.get(name);
        }
        for (JsonNode child : node) {
            JsonNode found = findField(child, name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private List<JsonNode> oraclesTestClasses() throws IOException {
        List<JsonNode> testClasses = new ArrayList<>();
        try (Stream<Path> files = Files.list(output.resolve("raw-oracles-dataset-training/fixture"))) {
            for (Path file : files.toList()) {
                MAPPER.readTree(file.toFile()).forEach(testClasses::add);
            }
        }
        return testClasses;
    }

    private Set<String> datapointClasses() throws IOException {
        Set<String> classes = new TreeSet<>();
        oraclesTestClasses().forEach(testClass -> classes.add(testClass.get("testClass").get("identifier").asText()));
        return classes;
    }

    private Set<String> datapointNames() throws IOException {
        Set<String> names = new TreeSet<>();
        for (JsonNode testClass : oraclesTestClasses()) {
            testClass.get("datapoints").forEach(datapoint -> names.add(datapoint.get("testPrefix").get("identifier").asText()));
        }
        return names;
    }

    private Set<String> tokensDatapointNames() throws IOException {
        Set<String> names = new TreeSet<>();
        try (Stream<Path> files = Files.list(output.resolve("raw-tokens-dataset-training").resolve(PROJECT))) {
            for (Path file : files.toList()) {
                for (JsonNode testClass : MAPPER.readTree(file.toFile())) {
                    testClass.get("datapoints").forEach(datapoint -> names.add(datapoint.get("testPrefix").get("identifier").asText()));
                }
            }
        }
        return names;
    }

    private static List<String> names(java.util.Iterator<?> iterator) {
        List<String> list = new ArrayList<>();
        iterator.forEachRemaining(item -> list.add(item instanceof JsonNode node ? node.asText() : item.toString()));
        return list;
    }

    private static List<String> sorted(JsonNode array) {
        List<String> list = names(array.elements());
        list.sort(null);
        return list;
    }
}
