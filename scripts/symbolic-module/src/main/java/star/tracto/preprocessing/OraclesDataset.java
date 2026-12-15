package star.tracto.preprocessing;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.javatuples.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.SymbolicModule;
import star.tracto.data.enums.SplitStrategyType;
import star.tracto.data.enums.TargetStrategyType;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.RepositoryTrack;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.preprocessing.components.TestStats;
import star.tracto.preprocessing.utils.JavaFileCollector;
import star.tracto.preprocessing.utils.OracleOrigins;
import star.tracto.preprocessing.utils.OracleSelection;
import star.tracto.preprocessing.utils.TestUtils;
import star.tracto.utils.ChunkedJsonArrayWriter;
import star.tracto.utils.FilesUtils;
import star.tracto.utils.JavaUtils;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;


/**
 * This class provides the main method to generate the oracles dataset.
 */
public class OraclesDataset {

    private static final Logger logger = LoggerFactory.getLogger(OraclesDataset.class);

    /**
     * Generates the dataset of target oracles from a given Java project. The method retrieves the test classes defined
     * within the project and the corresponding focal classes. For each match (test class <--> focal class), the method
     * collects the list of test cases defined in the test class and process them to extract the original oracles and create
     * pairs of test prefixes and target oracles. The method creates a list of oracle datapoints {@link OracleDatapoint}
     * saved in a JSON file in the output oath (provided as argument, @code outputPath).
     *
     * The method can generate both training and inference datasets of oracles. If the path to the @code repoTrackPath is
     * not empty, the method will operate to generate a dataset for inference scope, otherwise for training. The @code repoTrackPath
     * contains an optional path to a JSON object that contains all the information about the evolution of the repository
     * of the java projects, in terms of commits. It keeps track of the test cases added/modified to the project after a
     * given date. At inference time, this information is important to prevent data leakage issues during an experimental
     * evaluation.
     *
     * The configuration file passed to the method through the {@code configPath} argument, defines customizable parameters
     * on how to process the test cases.
     *
     * Before to process the test cases in the test classes, the method normalizes the test cases adding additional oracles
     * extracted from methods called by the test cases that contains general parametric assertions shared among different test cases.
     *
     * @param repoRootPath The path to the root of the Java repository to process
     * @param repoTrackPath The optional path to the repo track file. Empty if the method operates in training generation mode.
     * @param configPath The path to a file with information about how to process the test cases and test oracles.
     * @param outputPath The path where to save the generated dataset of oracles.
     * @param projectIdentifier The identifier of the Java project to process
     * @param classpath The classpath of the project.
     * @throws IOException in case of errors when reading project files
     */
    public static void generate(Path repoRootPath, Optional<Path> repoTrackPath, Path configPath, Path outputPath, String projectIdentifier, String classpath) throws IOException {
        generate(repoRootPath, repoTrackPath, configPath, outputPath, projectIdentifier, classpath, Optional.empty());
    }

    /**
     * Generates the dataset like {@link #generate(Path, Optional, Path, Path, String, String)}, with the optional
     * selection of the assertions. When the configuration has a {@code selection}, the assertions of the normalized test
     * classes are listed in a census ({@code oracles-census/<id>/census-<id>.jsonl} in the output path), ranked with
     * the seeded keys, and only the selected ones are split and become datapoints. Without the {@code selection} key
     * the stage runs as always, and a {@code newTestsPath} is refused.
     *
     * @param newTestsPath The optional file of the new test cases ({@code <class>#<method>} per line). With a selection,
     *                     only the assertions of these test cases are eligible, and all of them are selected.
     * @throws IllegalArgumentException if the configuration has a selection and its {@code split} or {@code target} is
     *                                  not {@code assertion}, or it keeps the statements after the last assertion, or a
     *                                  repository track is given (the inference mode); or if a file of new tests is
     *                                  given and the configuration has no selection (checked before anything is
     *                                  written)
     */
    public static void generate(Path repoRootPath, Optional<Path> repoTrackPath, Path configPath, Path outputPath, String projectIdentifier, String classpath, Optional<Path> newTestsPath) throws IOException {
        // Update classpath with the libraries paths
        List<Path> librariesPaths = SymbolicModule.findLibrariesPaths(repoRootPath);
        for (Path libraryPath : librariesPaths) {
            classpath += ":" + libraryPath.toString();
        }
        // Load configuration file
        OraclesDatasetConfig oraclesDatasetConfig = FilesUtils.readJSON(configPath, OraclesDatasetConfig.class);
        if (oraclesDatasetConfig.selection() != null
                && (oraclesDatasetConfig.splitStrategy() != SplitStrategyType.ASSERTION
                || oraclesDatasetConfig.targetStrategy() != TargetStrategyType.ASSERTION)) {
            throw new IllegalArgumentException("A configuration with a \"selection\" requires \"split\": \"assertion\" and \"target\": \"assertion\" (the census lists assertions).");
        }
        if (oraclesDatasetConfig.selection() != null && oraclesDatasetConfig.keepStatementsAfterLastAssertion()) {
            throw new IllegalArgumentException("A configuration with a \"selection\" requires \"keep-statements-after-last-assertion\": false (the census has no row for the split test case of the statements after the last assertion).");
        }
        if (oraclesDatasetConfig.selection() != null && repoTrackPath.isPresent()) {
            throw new IllegalArgumentException("A configuration with a \"selection\" cannot be used with a repository track (" + repoTrackPath.get() + "): the inference mode does not select; give the new tests with --new-tests=<file>.");
        }
        if (newTestsPath.isPresent() && oraclesDatasetConfig.selection() == null) {
            throw new IllegalArgumentException("A file of new tests (" + newTestsPath.get() + ") needs a \"selection\" in the configuration of the oracles dataset: without it the file would be ignored and every oracle generated.");
        }
        Optional<RepositoryTrack> repoTrack = repoTrackPath.isPresent() ? Optional.of(FilesUtils.readJSON(repoTrackPath.get(), RepositoryTrack.class)) : Optional.empty();
        // Define test mapping hash map
        HashMap<Path, Path> mappedTests = new HashMap<>();
        // Define statistics hash map
        HashMap<String, Object> statistics = new HashMap<>();
        // The Java version of the repository and the JDKs whose sources are given to the symbol solver
        statistics.put("javaVersion", JavaUtils.getJavaVersion().orElse(null));
        statistics.put("javaVersionSource", JavaUtils.getJavaVersionSource());
        statistics.put("jdkVersions", JavaUtils.getJdkVersions());
        statistics.put("runtimeJdkVersion", JavaUtils.getRuntimeJdkVersion().orElse(null));
        // Generate directories to output path if they do not exist
        Path outputDatasetPath = outputPath.resolve(repoTrackPath.isPresent() ? "raw-oracles-dataset-inference" : "raw-oracles-dataset-training");
        Path outputStatisticsPath = outputPath.resolve(repoTrackPath.isPresent() ? "statistics-oracles-dataset-inference" : "statistics-oracles-dataset-training");
        FilesUtils.createDirectories(outputDatasetPath);
        FilesUtils.createDirectories(outputStatisticsPath);
        // Log step 1
        logger.info("1. Repository classes analysis...");
        // Setup the repository root path for JavaParser
        JavaParserUtils.setRepoJavaParser(repoRootPath, classpath);
        // The Java files that already have the name of a generated class (Task 16), written as the other files of the
        // statistics (the path from the root of the repository, with the leading slash), sorted: listed before the
        // stage deletes such files (the files of an earlier run) and writes its own. On a fresh copy of a clone a file
        // listed is a class of the project that the module takes for a generated one; the stage goes on
        List<String> generatedNamesAlreadyPresent = JavaFileCollector.collectGeneratedNamePaths(repoRootPath).stream()
                .map(path -> path.toString().replace(repoRootPath.toString(), ""))
                .sorted()
                .toList();
        if (!generatedNamesAlreadyPresent.isEmpty()) {
            logger.warn("{} Java file(s) of the repository already have the name of a generated class (they are deleted as the files of an earlier run): {}",
                    generatedNamesAlreadyPresent.size(), generatedNamesAlreadyPresent);
        }
        // Clean repository from previous execution of the current program
        JavaFileCollector.cleanRepository(repoRootPath, outputPath);
        // Collect java files within the repository
        List<Path> javaFilePaths = JavaFileCollector.collectAllJavaFilePaths(repoRootPath);
        // Collect java test files within the repository
        List<Path> testFilePaths = repoTrack.isPresent() ?
                repoTrack.get().track().keySet().stream().map(testClassPath -> Paths.get(repoRootPath.toString(), testClassPath)).collect(Collectors.toList())
                :
                JavaFileCollector.collectTestFilePaths(repoRootPath);
        // Collect java source files within the repository
        List<Path> sourceFilePaths = JavaFileCollector.collectSourceFilePaths(repoRootPath, testFilePaths);
        // Collect the java classes excluded from the test and source files
        List<Path> excludedClasses = excludedClasses(javaFilePaths, testFilePaths, sourceFilePaths);
        // Store statistics
        statistics.put("javaFilePaths", javaFilePaths.size());
        statistics.put("testFilePaths", testFilePaths.size());
        statistics.put("sourceFilePaths", sourceFilePaths.size());
        statistics.put("excludedClasses", excludedClasses.size());
        // Log info data
        logger.info("Java Files: {}", javaFilePaths.size());
        logger.info("Test Classes: {}", testFilePaths.size());
        logger.info("Source Classes: {}", sourceFilePaths.size());
        logger.info("Excluded Classes: {}", excludedClasses.size());
        // Log step 2
        logger.info("2. Perfect name matching analysis (Test Class <--> Source Class)");
        List<Path> perfectMatchNotFounds = new ArrayList<>();
        for (Path testClassPath : testFilePaths) {
            Path expectedSourceClassNormPath = testClassPathToSourceClassNormPath(testClassPath);
            for(Path sourceFilePath : sourceFilePaths) {
                if (sourceFilePath.toString().toLowerCase().equals(expectedSourceClassNormPath.toString().toLowerCase())) {
                    mappedTests.put(testClassPath, sourceFilePath);
                    break;
                }
            }
            if (!mappedTests.containsKey(testClassPath)) {
                perfectMatchNotFounds.add(testClassPath);
            }
        }
        // Log info data
        logger.info("Perfect matches found: {}", mappedTests.size());
        logger.info("Perfect matches not found: {}", perfectMatchNotFounds.size());
        // Store statistics
        statistics.put("perfectMatches", mappedTests.size());
        statistics.put("perfectMatchesNotFound", perfectMatchNotFounds.size());
        List<Pair<Path,Path>> normalizedTestFilePaths = new ArrayList<>();
        // The origins of the rows of the census of each normalized class, by normalized file (for the selection; lookups
        // only)
        Map<Path, List<OracleOrigins.TestCase>> origins = new HashMap<>();
        List<TestStats> testStatsList = new ArrayList<>();
        // The test classes dropped at normalization, in the order met: their file and the message (fix wave 2)
        List<Map<String, String>> classesNotNormalized = new ArrayList<>();
        // Remove the test classes that are not perfect matches
        testFilePaths.removeAll(perfectMatchNotFounds);
        // Iterate over the original test class files and normalize them
        for (Path testClassPath : testFilePaths) {
            // if (testClassPath.toString().contains("/TableauCutGeneratorTest")) {
            try {
                logger.info("Normalizing test class: {}", testClassPath.toString().replace(repoRootPath.toString(), ""));
                Optional<List<RepositoryTrack.TestCase>> testCaseFilterList = Optional.empty();
                if (repoTrack.isPresent()) {
                    for (Map.Entry<String, List<RepositoryTrack.TestCase>> testClassRepoTrack: repoTrack.get().track().entrySet()) {
                        if (testClassPath.toString().contains(testClassRepoTrack.getKey())) {
                            testCaseFilterList = Optional.of(testClassRepoTrack.getValue());
                            break;
                        }
                    }
                }
                TestUtils.NormalizedTest normalizedTestClassresult = TestUtils.normalizeTestClass(
                        oraclesDatasetConfig,
                        repoRootPath,
                        testClassPath,
                        Paths.get(outputPath.toString(), "test-normalize", projectIdentifier),
                        testCaseFilterList
                );
                Path normalizedTestClassPath = normalizedTestClassresult.path();
                testStatsList.addAll(normalizedTestClassresult.testStats());
                // Store the normalized test class path and the original test class path
                normalizedTestFilePaths.add(new Pair<>(normalizedTestClassPath, testClassPath));
                origins.put(normalizedTestClassPath, normalizedTestClassresult.origins());
            } catch (Exception | StackOverflowError e) {
                logger.error("Error while normalizing test class: {}", testClassPath.toString().replace(repoRootPath.toString(), ""));
                logger.error("Error message: {}", e.getMessage() != null ? e.getMessage() : e.toString());
                // Listed in the statistics (before, the class left only these lines)
                Map<String, String> classNotNormalized = new LinkedHashMap<>();
                classNotNormalized.put("file", testClassPath.toString().replace(repoRootPath.toString(), ""));
                classNotNormalized.put("message", failureMessage(e, repoRootPath));
                classesNotNormalized.add(classNotNormalized);
            }
            // }
        }
        // Store the number of test cases discarded during the normalization (the reason of each one is in its statistics)
        statistics.put("discardedTestCases", (int) testStatsList.stream().filter(testStats -> testStats.discardReason() != null).count());
        // Store the number of assertions with a lambda block by outcome: moved to the prefix, unwrapped, or skipped (no
        // datapoint) by shape
        HashMap<String, Integer> assertionLambdaBlocks = new HashMap<>();
        testStatsList.stream()
                .filter(testStats -> testStats.discardReason() == null)
                .forEach(testStats -> testStats.assertionLambdaBlocks().forEach((outcome, count) -> assertionLambdaBlocks.merge(outcome, count, Integer::sum)));
        statistics.put("assertionLambdaBlocks", assertionLambdaBlocks);
        // With a selection: list the assertions of the normalized classes, rank them and write the census before the split
        OracleSelection selection = null;
        if (oraclesDatasetConfig.selection() != null) {
            logger.info("Selection of the assertions...");
            selection = OracleSelection.of(oraclesDatasetConfig, repoRootPath, normalizedTestFilePaths, origins, newTestsPath, projectIdentifier);
            selection.write(outputPath.resolve("oracles-census").resolve(projectIdentifier).resolve(String.format("census-%s.jsonl", projectIdentifier)));
            statistics.putAll(selection.statistics());
        }
        // Update java parser considering the new split files generated within the repository
        JavaParserUtils.setRepoJavaParser(repoRootPath, classpath);
        // Define the list to store the test pair of split test cases (generated from the original test cases) and the
        // corresponding source class (if available)
        List<Pair<Pair<Path,Path>, Optional<Path>>> splittedTestFilePaths = new ArrayList<>();
        // The normalized class of each split class (only with a selection; lookups only)
        Map<Path, Path> normalizedOfSplit = new HashMap<>();
        // Iterate over the original test class files and split the test cases at any occurrence of an assertion
        for (Pair<Path,Path> normalizedTestClassPair : normalizedTestFilePaths) {
            Path normalizedTestClassPath = normalizedTestClassPair.getValue0();
            Path originalTestClassPath = normalizedTestClassPair.getValue1();
            // if (normalizedTestClassPath.toString().contains("/TableauCutGeneratorTest")) {
            try {
                // With a selection, only the selected assertions are split, and a class without one is not split
                Map<Integer, Set<Integer>> selected = null;
                if (selection != null) {
                    selected = selection.selectedOf(normalizedTestClassPath);
                    if (selected.isEmpty()) {
                        continue;
                    }
                }
                logger.info("Splitting test class: {}", normalizedTestClassPath.toString().replace(repoRootPath.toString(), ""));
                Pair<Path,Path> result = TestUtils.splitTest(
                        oraclesDatasetConfig,
                        repoRootPath,
                        normalizedTestClassPath,
                        Paths.get(outputPath.toString(), "test-split", projectIdentifier),
                        selected
                );
                splittedTestFilePaths.add(new Pair<>(result, Optional.ofNullable(mappedTests.get(originalTestClassPath))));
                if (selection != null) {
                    normalizedOfSplit.put(result.getValue0(), normalizedTestClassPath);
                }
            } catch (Exception | StackOverflowError e) {
                logger.error("Error while splitting test class: {}", normalizedTestClassPath.toString().replace(repoRootPath.toString(), ""));
                logger.error("Error message: {}", e.getMessage() != null ? e.getMessage() : e.toString());
                if (selection != null) {
                    // The selected rows of the class have no datapoint: this is their reason
                    selection.classFailed(normalizedTestClassPath, failureMessage(e, repoRootPath));
                }
            }
            // }
        }
        // Update java parser considering the new split files generated within the repository
        JavaParserUtils.setRepoJavaParser(repoRootPath, classpath);
        // Convert statistics to JSON
        ObjectMapper objectMapper = new ObjectMapper();
        int oraclesDatapoints = 0;
        HashMap<String,HashMap<String, HashMap<String, List<String>>>> errorsStatistics = new HashMap<>();
        // The datapoints of each test class are written as soon as they are generated, in chunks of at most 50 MB,
        // instead of being kept in memory until the end (Step 23)
        long maxFileSizeBytes = 50 * 1024 * 1024; // 50 MB
        Path outputDatasetProjectPath = outputDatasetPath.resolve(projectIdentifier);
        ChunkedJsonArrayWriter oraclesDatasetWriter = new ChunkedJsonArrayWriter(objectMapper, maxFileSizeBytes,
                fileCounter -> outputDatasetProjectPath.resolve(String.format("oracles-datapoints-%s-%d.json", projectIdentifier, fileCounter)));
        try (oraclesDatasetWriter) {
            // Iterate over the original test class files and split the test cases at any occurrence of an assertion
            for (Pair<Pair<Path,Path>, Optional<Path>> splitTestClassPathsPair : splittedTestFilePaths) {
                Path splitTestClassPath = splitTestClassPathsPair.getValue0().getValue0();
                Path splitTestPrefixClassPath = splitTestClassPathsPair.getValue0().getValue1();
                Optional<Path> sourceFilePath = splitTestClassPathsPair.getValue1();
                logger.info("Processing split test class {} to generate oracles datapoints", splitTestClassPath.toString().replace(repoRootPath.toString(), ""));
                if (sourceFilePath.isPresent()) {
                    // Debugging
                    // if (splitTestClassPath.toString().replace(repoRootPath.toString(), "").contains("/TableauCutGeneratorTest")) {
                    //     try {
                    //         Pair<TestClazzDatapoints<OracleDatapoint>, HashMap<String, HashMap<String, List<String>>>> processedSplitTestClassResult = TestUtils.processSplitTestClass(oraclesDatasetConfig, splitTestClassPath, sourceFilePath.get(), repoRootPath);
                    //         TestClazzDatapoints<OracleDatapoint> splitTestClasstestClassesOracleDatapoints = processedSplitTestClassResult.getValue0();
                    //         HashMap<String, HashMap<String, List<String>>> splitTestClassErrorsStatistics = processedSplitTestClassResult.getValue1();
                    //         oraclesDatapoints += splitTestClasstestClassesOracleDatapoints.datapoints().size();
                    //         oraclesDatasetWriter.write(splitTestClasstestClassesOracleDatapoints);
                    //     } catch (Exception e) {
                    //         logger.error("Error while processing split test class: {}", splitTestClassPath.toString().replace(repoRootPath.toString(), ""));
                    //         logger.error("Error message: {}", e.getMessage());
                    //     }
                    // }
                    TestClazzDatapoints<OracleDatapoint> splitTestClasstestClassesOracleDatapoints = null;
                    try {
                        Pair<TestClazzDatapoints<OracleDatapoint>, HashMap<String, HashMap<String, List<String>>>> processedSplitTestClassResult = TestUtils.processSplitTestClass(oraclesDatasetConfig, splitTestClassPath, splitTestPrefixClassPath, sourceFilePath.get(), repoRootPath);
                        if (selection != null) {
                            // Only the datapoints of selected rows are written (the others are named in the statistics)
                            TestClazzDatapoints<OracleDatapoint> generated = processedSplitTestClassResult.getValue0();
                            List<OracleDatapoint> kept = selection.keep(normalizedOfSplit.get(splitTestClassPath), generated.datapoints());
                            splitTestClasstestClassesOracleDatapoints = new TestClazzDatapoints<>(generated.junitVersion(), generated.testClass(), generated.focalClass(), kept);
                        } else {
                            splitTestClasstestClassesOracleDatapoints = processedSplitTestClassResult.getValue0();
                        }
                        HashMap<String, HashMap<String, List<String>>> splitTestClassErrorsStatistics = processedSplitTestClassResult.getValue1();
                        oraclesDatapoints += splitTestClasstestClassesOracleDatapoints.datapoints().size();
                        errorsStatistics.put(splitTestClassPath.toString().replace(repoRootPath.toString(), ""), splitTestClassErrorsStatistics);
                    } catch (Exception | StackOverflowError e) {
                        logger.error("Error while processing split test class: {}", splitTestClassPath.toString().replace(repoRootPath.toString(), ""));
                        logger.error("Error message: {}", e.getMessage() != null ? e.getMessage() : e.toString());
                        if (selection != null) {
                            // The selected rows of the class have no datapoint: this is their reason
                            selection.classFailed(normalizedOfSplit.get(splitTestClassPath), failureMessage(e, repoRootPath));
                        }
                    }
                    // Outside the try: an error writing the dataset stops the generation, as before (Step 23)
                    if (splitTestClasstestClassesOracleDatapoints != null) {
                        oraclesDatasetWriter.write(splitTestClasstestClassesOracleDatapoints);
                    }
                }
            }
        }
        // TODO: Log statistics
        // Log info data
        logger.info("Test classes processed: {}", oraclesDatasetWriter.written());
        logger.info("Oracles datapoints generated: {}", oraclesDatapoints);
        // Store statistics
        statistics.put("testClassesProcessed", oraclesDatasetWriter.written());
        statistics.put("oracleDatapoints", oraclesDatapoints);
        if (selection != null) {
            // The selected assertions that did not become a datapoint (the reason is in the errors statistics or in the
            // class failures), the datapoints dropped, the targets that differ from their row, the class failures
            statistics.putAll(selection.datapointStatistics());
        }
        // The test classes dropped at normalization (fix wave 2, put after the other keys); an empty list when none
        statistics.put("classesNotNormalized", classesNotNormalized);
        // The Java files that had the name of a generated class before the stage ran (Task 16); an empty list when none
        statistics.put("generatedNamesAlreadyPresent", generatedNamesAlreadyPresent);
        String statisticsJSON = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(statistics);
        String errorsStatisticsJSON = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(errorsStatistics);
        String testStatsJSON = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(testStatsList);
        // Write statistics to file
        FilesUtils.writeJSONFile(Paths.get(outputStatisticsPath.resolve(projectIdentifier).toString(), String.format("statistics-%s.json", projectIdentifier)), statisticsJSON);
        FilesUtils.writeJSONFile(Paths.get(outputStatisticsPath.resolve(projectIdentifier).toString(), String.format("errors-statistics-%s.json", projectIdentifier)), errorsStatisticsJSON);
        FilesUtils.writeJSONFile(Paths.get(outputStatisticsPath.resolve(projectIdentifier).toString(), String.format("test-stats-%s.json", projectIdentifier)), testStatsJSON);
    }

    /**
     * The message of the failure of a class for the statistics: the exception or error and its message, without the path of the
     * repository on this machine.
     */
    private static String failureMessage(Throwable e, Path repoRootPath) {
        return e.toString().replace(repoRootPath.toString(), "");
    }

    /**
     * Maps the test class path to the expected corresponding source class normalized path.
     * The normalization is performed transforming the original string into a corresponding
     * string with only lower case characters.
     *
     * @param testClassPath the test class path
     * @return the corresponding source class path
     */
    private static Path testClassPathToSourceClassNormPath(Path testClassPath) {
        // Normalize the test class path string
        String testFileNormStr = testClassPath.toString().toLowerCase();
        // Split the normalized test class path string
        String[] testFileNormStrSplitted = testFileNormStr.split("/");
        // Get the test class name
        String testClassName = testFileNormStrSplitted[testFileNormStrSplitted.length - 1];
        // Generate the expected corresponding source class name, removing the `test` suffix and prefix of the test
        // class name (`CalcTest`, `TestCalc`), not the other occurrences of `test` (`LatestTest` tests `Latest`)
        String sourceClassName = testClassName.substring(0, testClassName.length() - ".java".length());
        if (sourceClassName.endsWith("test") && sourceClassName.length() > "test".length()) {
            sourceClassName = sourceClassName.substring(0, sourceClassName.length() - "test".length());
        }
        if (sourceClassName.startsWith("test") && sourceClassName.length() > "test".length()) {
            sourceClassName = sourceClassName.substring("test".length());
        }
        sourceClassName += ".java";
        // Apply changes to the original test class path to complete the transformation
        String sourceClassPathStr = testFileNormStr
                .replace("/src/test/", "/src/main/")
                .replace(testClassName, sourceClassName);
        // Return the expected corresponding source class path
        return Paths.get(sourceClassPathStr);
    }

    /**
     * Collects the java classes that are part of the repository (contained within the {@code javaFilePaths}), but are not
     * contained neither in the {@code testFilePaths} nor in the {@code sourceFilePaths}.
     *
     * @param javaFilePaths
     * @param testFilePaths
     * @param sourceFilePaths
     * @return
     */
    private static List<Path> excludedClasses(List<Path> javaFilePaths, List<Path> testFilePaths, List<Path> sourceFilePaths) {
        List<Path> excludedClasses = new ArrayList<>();

        // Iterate over all the collected java files of the repository
        for (Path classPath : javaFilePaths) {
            // Check if the class of the project is not contained in the test file list and in the source file list
            if (!testFilePaths.contains(classPath) && !sourceFilePaths.contains(classPath)) {
                // Add the class to the excluded class list
                excludedClasses.add(classPath);
            }
        }
        // Return the list of excluded classes
        return excludedClasses;
    }
}
