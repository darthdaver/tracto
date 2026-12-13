package star.tracto;

import static star.tracto.PrefixConstants.BLOCK_REQUEST_FILE;
import static star.tracto.PrefixConstants.BLOCK_RESPONSE_FILE;
import static star.tracto.PrefixConstants.CYCLE_BLOCK_MODE;
import static star.tracto.PrefixConstants.CYCLE_DIAGNOSTIC;
import static star.tracto.PrefixConstants.CYCLE_LINE_MODE;
import static star.tracto.PrefixConstants.CYCLE_MODE;
import static star.tracto.PrefixConstants.CYCLE_REJECTED;
import static star.tracto.PrefixConstants.CYCLE_SEGMENT_PREFIX;
import static star.tracto.PrefixConstants.DEFAULT_JAVA_VERSION;
import static star.tracto.PrefixConstants.DEFAULT_MAX_ORACLES;
import static star.tracto.PrefixConstants.DEFAULT_MAX_STEPS;
import static star.tracto.PrefixConstants.ERROR;
import static star.tracto.PrefixConstants.LIMIT;
import static star.tracto.PrefixConstants.LOCAL_SERVER;
import static star.tracto.PrefixConstants.NEXT_TOKEN_ENDPOINT;
import static star.tracto.PrefixConstants.OK;
import static star.tracto.PrefixConstants.ORACLE_TOKEN_DIRECTORY;
import static star.tracto.PrefixConstants.PREFIX_BLOCK_ENDPOINT;
import static star.tracto.PrefixConstants.PREFIX_REPAIR_DIRECTORY;
import static star.tracto.PrefixConstants.PREFIX_TRACE_PROPERTY;
import static star.tracto.PrefixConstants.PREFIX_VALIDATION_DIRECTORY;
import static star.tracto.PrefixConstants.REPAIR_REQUEST_FILE;
import static star.tracto.PrefixConstants.STOP;
import static star.tracto.PrefixConstants.TEST_FIELD;
import static star.tracto.PrefixConstants.TOKEN_STEP_FILE;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ParseProblemException;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.stmt.AssertStmt;
import com.github.javaparser.ast.stmt.BlockStmt;
import star.tracto.data.enums.JUnitAssertionType;
import star.tracto.preprocessing.OracleInsertion;
import star.tracto.preprocessing.OracleCycleCursor;
import star.tracto.preprocessing.PrefixInference;
import star.tracto.preprocessing.components.*;
import star.tracto.preprocessing.utils.TokensUtilsTestPrefix;
import star.tracto.data.enums.PrefixGenerationMode;
import star.tracto.utils.JavaUtils;
import star.tracto.utils.javaParser.JavaParserUtils;
import java.nio.file.*;
import java.util.*;


/** Entry point for test-prefix generation. */
public final class PrefixClient {

    /** The JDK sources used by the prefix modes when no Java version is configured. */

    /** Coordinates generation, saves the report, and validates the outcome. */
    public static void main(String[] args) throws Exception {
        run(args, null, null, null);
    }

    /**
     * Runs a prefix mode. Non-null arguments, from a configuration file, take precedence over the
     * corresponding settings ({@code TRACTO_PREFIX_ORACLE_PORT}, {@code TRACTO_PREFIX_MAX_ORACLES},
     * {@code TRACTO_PREFIX_JAVA_VERSION}).
     */
    static void run(String[] args, String configuredOraclePort, Integer configuredMaxOracles,
                    String configuredJavaVersion) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Options options = readOptions(args, mapper, configuredOraclePort, configuredMaxOracles, configuredJavaVersion);
        String mode = options.mode().name().toLowerCase(Locale.ROOT);
        System.out.printf("mode=%s responseSource=%s%n", mode,
                options.replay() != null ? "replay" : "model");
        Files.createDirectories(options.output());
        String classpath = configureJavaParser(options.repo(), options.javaContext(), options.javaVersion());
        DatasetResult datasetResult = processDataset(options, classpath, mapper);
        saveResults(options.output(), datasetResult.results(), mapper);
        validateResults(options.selectedCases(), datasetResult);
    }

    /** Reads launcher arguments, filters, scenarios, and optional replay responses. */
    private static Options readOptions(String[] args, ObjectMapper mapper, String configuredOraclePort,
                                       Integer configuredMaxOracles, String configuredJavaVersion) throws Exception {
        if (args.length < 6) {
            throw new IllegalArgumentException("repo dataset output java-context port config [maxSteps] "
                    + "[--block|--interleaved|--interleaved-lines] [choices.json]");
        }
        int maxSteps = args.length > 6 ? Integer.parseInt(args[6]) : DEFAULT_MAX_STEPS;
        PrefixGenerationMode mode = readGenerationMode(args);
        if (mode.usesOracleCycle() && maxSteps < 1) {
            throw new IllegalArgumentException("Cycle generation requires a positive maxSteps");
        }
        int replayIndex = mode == PrefixGenerationMode.TOKEN ? 7 : 8;
        Iterator<String> replay = args.length > replayIndex
                ? Arrays.asList(mapper.readValue(Path.of(args[replayIndex]).toFile(), String[].class)).iterator()
                : null;

        // Without a filter, all dataset cases are processed.
        Set<String> selectedCases = new HashSet<>(Arrays.asList(setting("TRACTO_PREFIX_CASES", "").split(",")));
        selectedCases.remove("");
        String scenarioFile = setting("TRACTO_PREFIX_SCENARIOS", null);
        Map<String, String> scenarios = scenarioFile == null || scenarioFile.isBlank() ? Map.of() : mapper.readValue(
                Path.of(scenarioFile).toFile(), new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {});

        String oraclePort = configuredOraclePort == null
                ? setting("TRACTO_PREFIX_ORACLE_PORT", null) : configuredOraclePort;
        if (mode.usesOracleCycle() && oraclePort == null) {
            System.out.println("WARNING: TRACTO_PREFIX_ORACLE_PORT is not set: the oracle uses the prefix model server.");
        }
        int maxOracles = configuredMaxOracles != null ? configuredMaxOracles
                : Integer.parseInt(setting("TRACTO_PREFIX_MAX_ORACLES", Integer.toString(DEFAULT_MAX_ORACLES)));
        if (maxOracles < 1) throw new IllegalArgumentException("The oracle limit must be positive");
        if (mode.usesOracleCycle()) {
            // Validates TRACTO_PREFIX_ORACLE_TIMEOUT_SECONDS before the first round, only in the cycle modes
            star.tracto.preprocessing.utils.TokensUtils.cycleNextTokenReadTimeoutMillis();
        }
        String javaVersion = configuredJavaVersion != null ? configuredJavaVersion
                : setting("TRACTO_PREFIX_JAVA_VERSION", DEFAULT_JAVA_VERSION);
        return new Options(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), Path.of(args[3]),
                args[4], args[5], oraclePort == null ? args[4] : oraclePort, javaVersion,
                maxSteps, maxOracles, mode, replay, selectedCases, scenarios,
                Boolean.parseBoolean(setting("TRACTO_PREFIX_REPAIR", "false")),
                Boolean.parseBoolean(setting("TRACTO_PREFIX_REPAIR_RECEIVER", "false")));
    }

    /** Reads an option from a system property (IntelliJ launcher) or from the environment (CMD launcher). */
    private static String setting(String name, String defaultValue) {
        String value = System.getProperty(name, System.getenv(name));
        return value == null ? defaultValue : value;
    }

    /** Reads the optional generation strategy from the command line. */
    private static PrefixGenerationMode readGenerationMode(String[] args) {
        if (args.length <= 7 || !args[7].startsWith("--") || "--token".equals(args[7])) {
            return PrefixGenerationMode.TOKEN;
        }
        return switch (args[7]) {
            case "--block" -> PrefixGenerationMode.BLOCK;
            case "--prefix-oracle-cycle", "--interleaved" -> PrefixGenerationMode.PREFIX_ORACLE_CYCLE;
            case "--interleaved-lines" -> PrefixGenerationMode.PREFIX_ORACLE_CYCLE_LINES;
            default -> throw new IllegalArgumentException("Unknown prefix mode: " + args[7]);
        };
    }

    /** Configures JavaParser with the libraries of the analyzed project. */
    private static String configureJavaParser(Path repo, Path javaContext, String javaVersion) throws Exception {
        // A major version, or `auto` to detect it from the build files of the repository, as in `tracto` mode
        JavaUtils.setJavaLibPath(javaContext, javaVersion, repo);
        String classpath = JavaUtils.initializeJavaClassPath();
        for (Path library : SymbolicModule.findLibrariesPaths(repo)) {
            classpath += java.io.File.pathSeparator + library;
        }
        String extras = System.getProperty("tracto.prefix.classpath", System.getenv("TRACTO_PROJECT_CLASSPATH"));
        if (extras != null && !extras.isBlank()) {
            classpath += java.io.File.pathSeparator + extras;
        }
        JavaParserUtils.setRepoJavaParser(repo, classpath);
        return classpath;
    }

    /** Finds dataset JSON files and sorts them by path. */
    private static List<Path> findDatasetFiles(Path dataset) throws java.io.IOException {
        try (var files = Files.walk(dataset)) {
            return files.filter(path -> path.getFileName().toString().startsWith("oracles-datapoints-")
                            && path.toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }

    /** Reads dataset files and collects test-class outcomes. */
    private static DatasetResult processDataset(Options options, String classpath, ObjectMapper mapper) throws Exception {
        var testClassType = mapper.getTypeFactory().constructParametricType(TestClazzDatapoints.class, OracleDatapoint.class);
        var datasetFileType = mapper.getTypeFactory().constructCollectionType(List.class, testClassType);
        DatasetResult datasetResult = new DatasetResult(new ArrayList<>(), new HashSet<>());

        for (Path file : findDatasetFiles(options.dataset())) {
            System.out.printf("file=%s%n", file.getFileName());
            List<TestClazzDatapoints<OracleDatapoint>> testClasses = mapper.readValue(file.toFile(), datasetFileType);
            for (var testClass : testClasses) {
                processTestClass(testClass, options, classpath, mapper, datasetResult);
            }
        }
        return datasetResult;
    }

    /** Generates a prefix for each selected case and records its result. */
    private static void processTestClass(TestClazzDatapoints<OracleDatapoint> testClass, Options options,
                                         String classpath, ObjectMapper mapper,
                                         DatasetResult datasetResult) throws Exception {
        for (OracleDatapoint testCase : testClass.datapoints()) {
            String caseName = testCase.testPrefix().identifier();
            String originalName = originalTestName(caseName);
            if (!isSelectedCase(options.selectedCases(), originalName)) {
                continue;
            }
            datasetResult.foundCases().add(originalName);
            System.out.printf("name=%s focalClass=%s mode=%s%n", caseName,
                    testClass.focalClass().identifier(), options.mode().name().toLowerCase(Locale.ROOT));

            Path caseOutput = options.output().resolve(testClass.testClass().identifier() + "-" + caseName);
            Files.createDirectories(caseOutput);
            PrefixInference.Result result = generatePrefix(testClass, testCase, originalName, caseOutput,
                    options, classpath, mapper);
            datasetResult.results().add(result);
            String outcome = describeOutcome(result.status());
            System.out.printf("test=%s status=%s outcome=%s durationMs=%d message=%s%n",
                    result.test(), result.status(), outcome, result.milliseconds(), result.message());
        }
    }

    /** Returns whether a case passes the optional case-name filter. */
    private static boolean isSelectedCase(Set<String> selectedCases, String caseName) {
        return selectedCases.isEmpty() || selectedCases.contains(caseName);
    }

    /** Converts an internal status into a short human-readable description. */
    private static String describeOutcome(String status) {
        return switch (status) {
            case OK -> "completed";
            case LIMIT -> "stopped: step limit reached";
            default -> "failed";
        };
    }

    /** Starts block or incremental generation for a single case. */
    private static PrefixInference.Result generatePrefix(TestClazzDatapoints<OracleDatapoint> testClass,
                                                          OracleDatapoint testCase, String originalName,
                                                          Path caseOutput, Options options,
                                                          String classpath, ObjectMapper mapper) throws Exception {
        if (options.mode() == PrefixGenerationMode.BLOCK) {
            return PrefixInference.generateBlock(options.repo(), caseOutput, classpath, testClass, testCase,
                    options.repair(), options.repairReceiver(), request ->
                            generateBlockResponse(request, caseOutput, originalName, options, mapper));
        }

        if (options.mode().usesOracleCycle()) {
            return generatePrefixOracleCycle(testClass, testCase, originalName, caseOutput,
                    options, classpath, mapper);
        }
        String endpoint = tokenEndpoint(options.port(), options.config(), caseOutput, "prefix");
        return PrefixInference.generate(options.repo(), caseOutput, classpath, testClass, testCase,
                step -> options.replay() == null
                        ? TokensUtilsTestPrefix.getNextToken(step, caseOutput, endpoint)
                        : options.replay().next(),
                options.maxSteps());
    }

    /**
     * Advances the mask after each accepted prefix reply and invokes Tracto on assertion requests.
     * A rejected reply is retried once with the diagnostic and the rejected method.
     */
    private static PrefixInference.Result generatePrefixOracleCycle(
            TestClazzDatapoints<OracleDatapoint> testClass, OracleDatapoint testCase,
            String originalName, Path caseOutput, Options options,
            String classpath, ObjectMapper mapper) {
        long start = System.nanoTime();
        String testName = testCase.testPrefix().identifier();
        LastValidatedTest lastValidated = new LastValidatedTest(caseOutput);
        int segment = 1;
        try {
            PrefixInference.clearCyclePublications(options.output(), caseOutput);
            var request = PrefixInference.oracleCycleTemplate(options.repo(), testClass, testCase);
            var method = StaticJavaParser.parseMethodDeclaration(request.get(TEST_FIELD));
            boolean singleLine = options.mode() == PrefixGenerationMode.PREFIX_ORACLE_CYCLE_LINES;
            request.put(CYCLE_MODE, singleLine ? CYCLE_LINE_MODE : CYCLE_BLOCK_MODE);
            var cycle = new CycleContext(testClass, testCase, testName, originalName, options,
                    classpath, mapper, start, singleLine);
            int cursor = 0;
            for (; segment <= options.maxSteps(); segment++) {
                Path output = Files.createDirectories(caseOutput.resolve(CYCLE_SEGMENT_PREFIX + segment));
                switch (runCycleStep(cycle, lastValidated, method, cursor, request, output)) {
                    case Finished(var result) -> {
                        return result;
                    }
                    case Continue(var body, var nextCursor) -> {
                        method.setBody(body);
                        cursor = nextCursor;
                    }
                }
            }
        } catch (Exception error) {
            return lastValidated.incomplete(testName, ERROR, start, "Segment " + segment + ": " + error);
        }
        return lastValidated.incomplete(testName, LIMIT, start, "Prefix step limit reached");
    }

    private record CycleContext(TestClazzDatapoints<OracleDatapoint> testClass, OracleDatapoint testCase,
                                String testName, String originalName, Options options, String classpath,
                                ObjectMapper mapper, long start, boolean singleLine) {}

    private sealed interface CycleStep permits Continue, Finished {}

    private record Continue(BlockStmt body, int nextCursor) implements CycleStep {}

    private record Finished(PrefixInference.Result result) implements CycleStep {}

    private static CycleStep runCycleStep(CycleContext cycle, LastValidatedTest lastValidated, MethodDeclaration method,
                                          int cursor, Map<String, String> template, Path output) throws Exception {
        var request = new LinkedHashMap<>(template);
        String input = OracleCycleCursor.masked(method, cursor);
        request.put(TEST_FIELD, input);
        BlockStmt current = method.getBody().orElseThrow();

        String proposal = null;
        try {
            proposal = requestCycleReply(cycle, request, output);
            return applyCycleReply(cycle, lastValidated, current, cursor, input, proposal, output);
        } catch (IllegalArgumentException | ParseProblemException rejected) {
            request.put(CYCLE_DIAGNOSTIC, String.valueOf(rejected.getMessage()));
            if (proposal != null) request.put(CYCLE_REJECTED, proposal);
            Path repair = Files.createDirectories(output.resolve(PREFIX_REPAIR_DIRECTORY));
            String correction = requestCycleReply(cycle, request, repair);
            return applyCycleReply(cycle, lastValidated, current, cursor, input, correction, repair);
        }
    }

    private static String requestCycleReply(CycleContext cycle, Map<String, String> request, Path output)
            throws Exception {
        cycle.mapper().writeValue(output.resolve(BLOCK_REQUEST_FILE).toFile(), request);
        String reply = generateBlockResponse(request, output, cycle.originalName(), cycle.options(), cycle.mapper())
                .strip();
        Files.writeString(output.resolve(BLOCK_RESPONSE_FILE), reply);
        return reply;
    }

    private static CycleStep applyCycleReply(CycleContext cycle, LastValidatedTest lastValidated, BlockStmt current,
                                             int cursor, String input, String reply, Path output) throws Exception {
        if (STOP.equals(reply)) return new Finished(finishCycle(cycle, lastValidated, current, cursor, output));

        var edit = OracleCycleCursor.read(input, reply, cycle.singleLine());
        if (assertionCount(edit.body()) != assertionCount(current)) {
            throw new IllegalArgumentException("Leave the new assertion to Tracto");
        }
        // Compared without comments (OracleCycleCursor.read): body().equals(current) would count a dropped comment
        boolean advanceOnly = edit.maskRemoved();
        if (advanceOnly) {
            var empty = OracleCycleCursor.leftEmptyBlock(current, cursor);
            if (empty.isPresent()) {
                throw new IllegalArgumentException("Leave no empty block: fill " + empty.get()
                        + " before removing the mask");
            }
        }
        int next = OracleCycleCursor.next(current, edit, cursor);
        if (next >= OracleCycleCursor.size(edit.body())) {
            throw new IllegalArgumentException("At the end of the method, add code or reply STOP");
        }
        if (edit.oracle()) {
            if (lastValidated.oracles >= cycle.options().maxOracles()) {
                return new Finished(lastValidated.incomplete(cycle.testName(), LIMIT, cycle.start(), "Oracle limit reached"));
            }
            generateAndValidateOracle(cycle, lastValidated, edit.body(), output);
        } else if (!advanceOnly) {
            validateAddedPrefix(cycle, edit.body(), output);
        }
        // A reply that only removed the mask keeps the body as it was, with the comments the model may have dropped
        return new Continue(advanceOnly ? current : edit.body(), next);
    }

    private static void validateAddedPrefix(CycleContext cycle, BlockStmt body, Path output) throws Exception {
        String diagnostic = PrefixInference.validatePartialBody(cycle.options().repo(),
                output.resolve(PREFIX_VALIDATION_DIRECTORY), cycle.classpath(), cycle.testClass(), cycle.testCase(),
                body);
        if (!diagnostic.isEmpty()) throw new IllegalArgumentException(diagnostic);
    }

    private static PrefixInference.Result finishCycle(CycleContext cycle, LastValidatedTest lastValidated, BlockStmt body,
                                                       int cursor, Path output) throws Exception {
        if (lastValidated.oracles == 0) throw new IllegalArgumentException("STOP before the first oracle");
        if (cursor != OracleCycleCursor.size(body) - 1) {
            throw new IllegalArgumentException("STOP is only allowed at the end of the method");
        }
        var empty = OracleCycleCursor.emptyBlock(body);
        if (empty.isPresent()) {
            throw new IllegalArgumentException("STOP with an empty block: fill " + empty.get() + " before STOP");
        }
        var result = PrefixInference.validateBody(cycle.options().repo(), output, cycle.classpath(),
                cycle.testClass(), cycle.testCase(), body);
        if (!OK.equals(result.status())) throw new IllegalArgumentException(result.message());
        PrefixInference.publishValidatedBody(output, lastValidated.caseOutput);
        return new PrefixInference.Result(cycle.testName(), result.prefix(), OK,
                elapsedMillis(cycle.start()), result.message());
    }

    /**
     * Asks Tracto for an oracle at the marker and accepts the round only if the whole test compiles.
     * Rejections that the prefix model can correct are reported as {@link IllegalArgumentException}.
     */
    private static void generateAndValidateOracle(CycleContext cycle, LastValidatedTest lastValidated,
                                                  BlockStmt proposedBody, Path output) throws Exception {
        String diagnostic = PrefixInference.validateOraclePrefix(cycle.options().repo(),
                output.resolve(PREFIX_VALIDATION_DIRECTORY), cycle.classpath(), cycle.testClass(), cycle.testCase(),
                proposedBody);
        if (!diagnostic.isEmpty()) throw new IllegalArgumentException(diagnostic);
        var insertion = OracleInsertion.position(proposedBody);
        String oracle = generatePrefixOracle(cycle.testClass(), cycle.testName(), output, cycle.options(),
                proposedBody, OracleInsertion.assignment(insertion));
        try {
            OracleInsertion.insert(insertion, oracle);
        } catch (ParseProblemException notAStatement) {
            throw new IllegalArgumentException("The generated oracle is not a Java statement: " + oracle);
        }
        var result = PrefixInference.validateBody(cycle.options().repo(), output, cycle.classpath(),
                cycle.testClass(), cycle.testCase(), proposedBody);
        if (!OK.equals(result.status())) {
            throw new IllegalArgumentException("With the generated oracle " + oracle
                    + " the test is invalid: " + result.message());
        }
        lastValidated.accept(result, output);
    }

    /** The most recent test validated after inserting an oracle, available for partial publication. */
    private static final class LastValidatedTest {
        private final Path caseOutput;
        private String body = "";
        private Path validatedOutput;
        private int oracles;

        private LastValidatedTest(Path caseOutput) {
            this.caseOutput = caseOutput;
        }

        private void accept(PrefixInference.Result result, Path output) {
            body = result.prefix();
            validatedOutput = output;
            oracles++;
        }

        /**
         * Ends the cycle without STOP. The last test that compiled, if any, goes to {@code partial}:
         * {@code final} holds only the tests completed with STOP.
         */
        private PrefixInference.Result incomplete(String testName, String status, long start, String message) {
            if (validatedOutput != null) {
                try {
                    PrefixInference.publishPartialBody(validatedOutput, caseOutput);
                    message += " (the last validated test, with " + oracles + " oracles, is in partial)";
                } catch (java.io.IOException publishError) {
                    message += " (could not publish the last validated test in partial: " + publishError + ")";
                }
            }
            return new PrefixInference.Result(testName, body, status, elapsedMillis(start), message);
        }
    }

    /** Counts the assertions anywhere in the body, including those inside lambdas and nested calls. */
    private static int assertionCount(BlockStmt body) {
        return body.findAll(AssertStmt.class).size()
                + body.findAll(MethodCallExpr.class,
                        call -> JUnitAssertionType.isJUnitAssertion(call.getNameAsString())).size();
    }

    /** Milliseconds elapsed since the given {@link System#nanoTime()} value. */
    private static long elapsedMillis(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    /** Generates one oracle and records it for the current interleaved context. */
    private static String generatePrefixOracle(TestClazzDatapoints<OracleDatapoint> testClass,
                                               String prefixIdentifier, Path caseOutput,
                                               Options options, BlockStmt body, Assignment assignment) throws Exception {
        Path tokenOutput = caseOutput.resolve(ORACLE_TOKEN_DIRECTORY);
        String endpoint = tokenEndpoint(options.oraclePort(), options.config(), tokenOutput, "interleaved");
        Client.OracleGenerationResult oracle = Client.generateOracleForPrefix(
                options.repo(), tokenOutput, endpoint, testClass, prefixIdentifier, body, assignment);
        Files.writeString(caseOutput.resolve("generated-oracle.txt"), oracle.generatedOracle());
        System.out.printf("[PREFIX_ORACLE_CYCLE][ORACLE] model status=%s value=%s%n",
                oracle.status(), oracle.generatedOracle());
        if (!OK.equals(oracle.status())) throw new IllegalStateException("Oracle generation failed: " + oracle.message());
        return oracle.generatedOracle();
    }


    /** Extracts the method name before splitting, used for filters and scenarios. */
    private static String originalTestName(String caseName) {
        return caseName.replaceFirst("_split_[0-9]+$", "");
    }

    /** Writes the JSON report before validation reports possible errors. */
    private static void saveResults(Path output, List<PrefixInference.Result> results,
                                    ObjectMapper mapper) throws java.io.IOException {
        Path report = output.resolve("results.json");
        mapper.writerWithDefaultPrettyPrinter().writeValue(report.toFile(), results);
        System.out.printf("results=%s cases=%d%n", report, results.size());
    }

    /** Reports missing requested cases and failed generations. */
    private static void validateResults(Set<String> selectedCases, DatasetResult datasetResult) {
        Set<String> missingCases = new HashSet<>(selectedCases);
        missingCases.removeAll(datasetResult.foundCases());
        if (!missingCases.isEmpty()) {
            throw new IllegalStateException("Casi richiesti non trovati: " + missingCases);
        }
        if (datasetResult.results().isEmpty()
                || datasetResult.results().stream().anyMatch(result -> !OK.equals(result.status()))) {
            throw new IllegalStateException("Generazione prefix non completata: consultare " + "results.json");
        }
    }

    /** Options shared while generating cases. */
    private record Options(Path repo, Path dataset, Path output, Path javaContext, String port, String config,
                           String oraclePort, String javaVersion,
                           int maxSteps, int maxOracles, PrefixGenerationMode mode, Iterator<String> replay, Set<String> selectedCases,
                           Map<String, String> scenarios, boolean repair, boolean repairReceiver) {}

    /** Generated results and case names found in the dataset. */
    private record DatasetResult(List<PrefixInference.Result> results, Set<String> foundCases) {}

    /** Builds the server address for incremental generation. */
    private static String tokenEndpoint(String port, String config, Path tokenOutput, String projectId) {
        String stepFile = java.net.URLEncoder.encode(
                tokenOutput.resolve(TOKEN_STEP_FILE).toAbsolutePath().toString(),
                java.nio.charset.StandardCharsets.UTF_8);
        return LOCAL_SERVER + port + NEXT_TOKEN_ENDPOINT + "?filepath=" + stepFile
                + "&config=" + config + "&project_id=" + projectId;
    }

    /** Uses a saved response or sends the request with its scenario to the model. */
    private static String generateBlockResponse(Map<String, String> request, Path caseOutput, String originalName,
                                                Options options, ObjectMapper mapper) throws Exception {
        // Replay replaces the initial response; a retry uses the server.
        boolean retry = request.containsKey("diagnostics");
        if (options.replay() != null && !retry) {
            if (Boolean.getBoolean(PREFIX_TRACE_PROPERTY)) {
                System.out.println("using saved model response");
            }
            return options.replay().next();
        }
        if (!options.scenarios().containsKey(originalName)) {
            return requestBlock(options.port(), request, mapper);
        }

        var requestWithScenario = new LinkedHashMap<>(request);
        requestWithScenario.put("scenario", options.scenarios().get(originalName));
        Path requestFile = caseOutput.resolve(retry ? REPAIR_REQUEST_FILE : BLOCK_REQUEST_FILE);
        mapper.writeValue(requestFile.toFile(), requestWithScenario);
        return requestBlock(options.port(), requestWithScenario, mapper);
    }

    /** Sends JSON to the Python server and returns the generated Java body. */
    private static String requestBlock(String port, Map<String, String> request, ObjectMapper mapper) throws Exception {
        if (Boolean.getBoolean(PREFIX_TRACE_PROPERTY)) {
            System.out.printf("POST %s port=%s%n", PREFIX_BLOCK_ENDPOINT, port);
        }
        return PrefixServerClient.postBody(LOCAL_SERVER + Integer.parseInt(port) + PREFIX_BLOCK_ENDPOINT,
                mapper, request);
    }
}

