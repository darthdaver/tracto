package star.tracto.preprocessing.utils;

import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.comments.BlockComment;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.comments.LineComment;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.*;
import com.github.javaparser.ast.type.*;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.UnsolvedSymbolException;
import com.github.javaparser.resolution.declarations.*;
import com.github.javaparser.resolution.types.*;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserAnonymousClassDeclaration;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserInterfaceDeclaration;
import com.github.javaparser.printer.DefaultPrettyPrinter;
import com.github.javaparser.printer.configuration.DefaultConfigurationOption;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import org.javatuples.Pair;
import org.javatuples.Triplet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.data.enums.*;
import star.tracto.data.exceptions.*;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.RepositoryTrack;
import star.tracto.lsp.antlr4.Antlr4Utils;
import star.tracto.preprocessing.builders.*;
import star.tracto.preprocessing.components.*;
import star.tracto.preprocessing.components.Type;
import star.tracto.utils.FilesUtils;
import star.tracto.utils.javaParser.JavaParserUtils;
import star.tracto.utils.javaParser.NamedAnonymousClassDeclaration;
import star.tracto.utils.javaParser.NameAllocator;
import star.tracto.utils.javaParser.visitors.declarations.FieldDeclarationVisitor;
import star.tracto.utils.javaParser.visitors.expressions.MethodCallExprVisitor;
import star.tracto.utils.javaParser.visitors.expressions.NameExprVisitor;
import star.tracto.utils.javaParser.visitors.expressions.VariableDeclarationExprVisitor;
import star.tracto.utils.javaParser.visitors.statements.AssertStmtVisitor;
import star.tracto.utils.javaParser.visitors.statements.ExpressionStmtVisitor;
import star.tracto.utils.javaParser.visitors.statements.helper.StmtVisitorHelper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * This class provides static utility methods to process test files and
 * generate Oracles Datapoints.
 */
public class TestUtils {

    /** Prints the statements without their comments: a target is one statement on one line (Steps 29, 30). */
    private static final DefaultPrettyPrinter TARGET_PRINTER = new DefaultPrettyPrinter(
            new DefaultPrinterConfiguration().removeOption(new DefaultConfigurationOption(DefaultPrinterConfiguration.ConfigOption.PRINT_COMMENTS)));

    /**
     * Prints a target assertion: without its comments (a line comment within the arguments, {@code contains( //},
     * would print the target on several lines, and the printing of the previous phases moves such comments from node
     * to node) and without the class of the assertion ({@link #withoutAssertionClasses(String)}).
     */
    static String printTarget(Statement assertion) {
        return withoutAssertionClasses(TARGET_PRINTER.print(assertion));
    }

    /**
     * Removes the class qualifying the assertions: {@code Assert.} and {@code Assertions.} of JUnit, with their package
     * when it is written ({@code org.junit.Assert.}, {@code org.junit.jupiter.api.Assertions.}: design item 26, the class
     * alone left {@code org.junit.assertEquals(…)}), {@code MatcherAssert.} of Hamcrest before {@code assertThat} (also
     * fully qualified, Step 30). The model generates the assertions without their class. A text replacement (a known
     * defect for {@code Assert.} and {@code Assertions.}: a class of another package with that name loses its name,
     * section 6, step 9 of {@code docs/resume.md}).
     */
    static String withoutAssertionClasses(String source) {
        return source.replaceAll("(?<![a-zA-Z0-9])(?:org\\.junit\\.)?Assert\\.", "")
                .replaceAll("(?<![a-zA-Z0-9])(?:org\\.junit\\.jupiter\\.api\\.)?Assertions\\.", "")
                .replaceAll("(?<![\\w.])(?:org\\.hamcrest\\.)?MatcherAssert\\.(?=assertThat\\b)", "");
    }

    /**
     * Whether a target starts with a JUnit assertion: its first token, as the tokens stage splits a target
     * ({@link Antlr4Utils#tokenizeSnippet}), is the name of a {@link JUnitAssertionType}. The tokens stage builds no
     * datapoint for another target, and the census excludes its row ({@link CensusRow#NOT_A_JUNIT_ASSERTION}): both ask
     * this function (design item 26).
     *
     * @param target the text of a target (or of a partial oracle, at inference)
     * @return whether the first token is the name of a JUnit assertion; {@code false} for a text without token
     */
    static boolean startsWithJUnitAssertion(String target) {
        return startsWithJUnitAssertion(Antlr4Utils.tokenizeSnippet(target));
    }

    /**
     * The same judgement on the tokens of a target ({@link Antlr4Utils#tokenizeSnippet}): the two checks of the tokens
     * stage, which already have them, ask this one; the census asks {@link #startsWithJUnitAssertion(String)}.
     *
     * @param tokens the tokens of a target (or of a partial oracle, at inference)
     * @return whether the first token is the name of a JUnit assertion; {@code false} without tokens
     */
    static boolean startsWithJUnitAssertion(List<String> tokens) {
        return !tokens.isEmpty() && JUnitAssertionType.isJUnitAssertion(tokens.get(0));
    }

    /* The logger for the class. */
    private static final Logger logger = LoggerFactory.getLogger(TestUtils.class);
    /* Do not instantiate this class. */
    private TestUtils() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * Returns the JUnit version used within a test class, identifying it from the collection of imports defined in it and
     * passed to the function.
     *
     * @param imports the collection of `imports` statements defined within a test class
     * @return the JUnit version used within the test class
     * @throws IllegalStateException if the JUnit version cannot be identified within the collection of `imports` passed
     * to the function
     */
    public static JUnitVersion getJunitVersion(NodeList<ImportDeclaration> imports) {
        // The import of the test annotation decides: a test class can import the assertions of the other version
        for (ImportDeclaration importDeclaration : imports) {
            String name = importDeclaration.getNameAsString();
            if (!importDeclaration.isStatic()) {
                if (name.equals("org.junit.jupiter.api.Test") || (importDeclaration.isAsterisk() && name.equals("org.junit.jupiter.api"))) {
                    return JUnitVersion.JUNIT5;
                } else if (name.equals("org.junit.Test") || (importDeclaration.isAsterisk() && name.equals("org.junit"))) {
                    return JUnitVersion.JUNIT4;
                }
            }
        }
        // Otherwise, the first import of JUnit decides
        for (ImportDeclaration importDeclaration : imports) {
            if (importDeclaration.getNameAsString().contains("junit")) {
                if (importDeclaration.getNameAsString().contains("jupiter")) {
                    return JUnitVersion.JUNIT5;
                } else {
                    return JUnitVersion.JUNIT4;
                }
            }
        }
        throw new IllegalStateException("No JUnit version found in the imports");
    }

    /**
     * Check if the test case is in the filter list of test cases collected during the tracking of repositories.
     * The list contains the test cases that has been added after the training cutoff-date of a given model. During
     * the generation of a dataset for experimental evaluation, it prevents to consider test cases that the model
     * could have already seen during the pre-training.
     *
     * @param originalTestCase the test case in the test class
     * @param testCaseFilterList the list of test cases collected during the tracking of repositories
     * @return true if the test case is in the filter list and the body coincides with the test case, false otherwise
     */
    private static boolean matchTestCaseWithRepoTrackTestCase(MethodDeclaration originalTestCase, Optional<List<RepositoryTrack.TestCase>> testCaseFilterList) {
        // Check if the test case is in the filter list
        if (testCaseFilterList != null && testCaseFilterList.isPresent() && testCaseFilterList.get() != null && !testCaseFilterList.get().isEmpty()) {
            String testCaseName = originalTestCase.getNameAsString();
            String testCaseSignature = originalTestCase.getSignature().toString();
            boolean found = false;
            for (RepositoryTrack.TestCase testCaseFilter : testCaseFilterList.get()) {
                if (testCaseName.equals(testCaseFilter.name())) {
                    // Check if the test case signature is in the filter list
                    if (testCaseFilter.signature().replaceAll("\\s+", "").contains(testCaseSignature.replaceAll("\\s+", ""))) {
                        // Check if the body coincides with the test case
                        if (testCaseFilter.body() != null) {
                            Optional<BlockStmt> testCaseBody = originalTestCase.getBody();
                            if (testCaseBody.isPresent()) {
                                // Check if the body of the test case is in the filter list
                                String testCaseBodyString = testCaseBody.get().toString();
                                String testCaseBodyNormalized = testCaseBodyString.replaceAll("\\s+", " ").trim();
                                String testCaseFilterBodyNormalized = testCaseFilter.body().replaceAll("\\s+", " ").trim();
                                if (testCaseBodyNormalized.equals(testCaseFilterBodyNormalized)) {
                                    found = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            return found;
        }
        return false;
    }

    /**
     * Process the test class and its test cases and normalize them according to the following policies:
     *
     * <ul>
     *     <li>Integrates the body of auxiliary methods within the test. An auxiliary method is a method invoked within
     *     the test case and defined within the test class, that can contain assertions or whose body can improve the
     *     understandability of the semantic of the test case (improved explainability) for the model that receives the
     *     test case in input. Auxiliary methods can also contain parametric assertions shared among different test
     *     cases. When integrated within a test case they contribute to the generation of additional datapoints, when
     *     the dataset is built.</li>
     *     <li>`Try-catch-finally` blocks are flattened. The block must satisfy strict requirements: the last method in
     *     the try block must be a `fail` method. The penultimate method call is considered as the method that must throw
     *     an exception to check. The `try-catch` block can contain a single catch clause. The `try` block is flattened
     *     (the statements within the `try` block are extracted and added to the reference block of statements). The
     *     penultimate statement within the original `try` block is integrated within an `assertThrows` call and the
     *     expected exception to throw is considered as the exception defined in the catch clause of the original test
     *     case. The statements within the catch clause are flattened as well and inserted after the `assertThrows` in
     *     the normalized reference block. If a `finally` block is present, it is flattened after the catch-clause statements.
     *     If the try block contains resources, they are integrated, before the try statements.</li>
     * </ul>
     *
     * @param config the configuration options for the dataset to generate
     * @param repoRootPath the path to the root of the repository
     * @param testFilePath the path to the test class file
     * @param outputPath the path to the normalized test class file
     * @param testCaseFilterList the list of test cases to process in the class
     * @return the path to the normalized test class file and the statistics of its test cases
     * @see #normalizeTestClass
     */
    public static Pair<Path, List<TestStats>> normalizeTest(
            OraclesDatasetConfig config,
            Path repoRootPath,
            Path testFilePath,
            Path outputPath,
            Optional<List<RepositoryTrack.TestCase>> testCaseFilterList
    ) {
        NormalizedTest normalized = normalizeTestClass(config, repoRootPath, testFilePath, outputPath, testCaseFilterList);
        return new Pair<>(normalized.path(), normalized.testStats());
    }

    /**
     * The result of the normalization of a test class.
     *
     * @param path      the path to the normalized test class file
     * @param testStats the statistics of the test cases of the class
     * @param origins   the origins of the rows of the census of the normalized class, by test case
     *                  ({@link OracleOrigins#ofClass}); empty without a selection in the configuration, and when the
     *                  class could not be read
     */
    public record NormalizedTest(Path path, List<TestStats> testStats, List<OracleOrigins.TestCase> origins) {
    }

    /**
     * Normalizes a test class as {@link #normalizeTest} does and, with a selection in the configuration, computes the
     * origins of the rows of its census on the normalized class in memory, before it is printed
     * ({@link OracleOrigins#ofClass}: the marks of the statements copied from the helper methods are not in the printed
     * file). The normalized file is written as by {@link #normalizeTest}, with or without a selection.
     *
     * @param config the configuration options for the dataset to generate
     * @param repoRootPath the path to the root of the repository
     * @param testFilePath the path to the test class file
     * @param outputPath the path to the normalized test class file
     * @param testCaseFilterList the list of test cases to process in the class
     * @return the path to the normalized test class file, the statistics of its test cases and the origins of its rows
     */
    public static NormalizedTest normalizeTestClass(
            OraclesDatasetConfig config,
            Path repoRootPath,
            Path testFilePath,
            Path outputPath,
            Optional<List<RepositoryTrack.TestCase>> testCaseFilterList
    ) {
        // Instantiate the list of test statistics
        List<TestStats> testStatsList = new ArrayList<>();
        // Get the relative path of the test file
        String testFileRelativePath = testFilePath.toString().replace(repoRootPath.getParent().toString(), "");
        // Regular output path for report analysis
        Path regularOutputPath = Paths.get(outputPath.toString(), "normalized", testFileRelativePath.replace(".java", NamingConvention.NORMALIZED_TEST_FILE.getConventionName()));
        // Error output path for error analysis
        Path errorOutputPath = Paths.get(outputPath.toString(), "error", "normalized", testFileRelativePath.replace(".java", NamingConvention.NORMALIZED_TEST_FILE.getConventionName()));
        // Output path of the test cases discarded because they contain patterns the dataset does not support
        Path discardedOutputPath = Paths.get(outputPath.toString(), "discarded", "normalized", testFileRelativePath.replace(".java", NamingConvention.NORMALIZED_TEST_FILE.getConventionName()));
        // Test repository output path for further processing
        Path testRepoOutputPath = Paths.get(testFilePath.toString().replace(".java", NamingConvention.NORMALIZED_TEST_FILE.getConventionName()));
        // Create a list to store the normalized test cases generated from the original test cases of the given test class
        List<MethodDeclaration> normalizedTestCases = new ArrayList<>();
        // The origins of the rows of the census, by test case: computed before the class is printed
        List<OracleOrigins.TestCase> origins = List.of();
        try {
            // Parse the test class
            CompilationUnit cu = JavaParserUtils.getCompilationUnit(testFilePath);
            TypeDeclaration testClass = cu.getPrimaryType().get();
            // Get the junit version used in the test class
            JUnitVersion junitVersion = TestUtils.getJunitVersion(cu.getImports());
            // Get the names of the fields defined in the test class
            Set<String> fieldNames = ((List<FieldDeclaration>) testClass.getFields()).stream()
                    .flatMap(field -> field.getVariables().stream())
                    .map(VariableDeclarator::getNameAsString)
                    .collect(Collectors.toSet());
            // Add import for all the assertion types at the beginning of the test class, depending on the JUnit version
            // used within the project. This is necessary when the LLMs approaches will generate target assertions not
            // known a priori (the generated test cases would not compile otherwise, if the corresponding assertion is
            // not imported. The import all `*` is inefficient in terms of performances, but prevent this error to happen
            if (junitVersion == JUnitVersion.JUNIT4) {
                cu.addImport("static org.junit.Assert.*");
            } else {
                cu.addImport("static org.junit.jupiter.api.Assertions.*");
            }
            // Distribute the methods of the class according to their meaning
            Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> testClassMethodsDistribution = distributeMethods(testClass.getMethods());
            // Get the list of all the original test cases within the given test class
            List<MethodDeclaration> originalTestCases = testClassMethodsDistribution.getValue0();
            // Get the list of all the auxiliary methods within the given test class
            HashMap<String, MethodDeclaration> auxiliaryMethods = testClassMethodsDistribution.getValue2();
            // Rename all the constructors in the test class according to the name given to the normalized version of the class
            List<ConstructorDeclaration> constructors = testClass.getConstructors();
            for (ConstructorDeclaration constructor: constructors) {
                constructor.setName(constructor.getNameAsString() + NamingConvention.NORMALIZED_TEST_CLASS.getConventionName());
            }
            // Iterate over the original test cases
            for (MethodDeclaration originalTestCase : originalTestCases) {
                // If a filter list of test cases to process exists, check if the test case is in the filter list.
                // This is useful when performing experiments to avoid data leakage problems: excluding from the
                // experiments the test cases added before the training cutoff-date reduces the risk of unfair
                // benchmark generation
                if (testCaseFilterList.isPresent()) {
                    // Check if the test case is not in the filter list of test cases to process, collected during the
                    // tracking of repositories
                    if (!matchTestCaseWithRepoTrackTestCase(originalTestCase, testCaseFilterList)) {
                        // Add a label to ignore the test case, if it is not in the list: in JUnit 4 the `@Ignore`
                        // annotation is used, while in Junit 5 it has been substituted by the `@Disabled` annotation
                        if (junitVersion == JUnitVersion.JUNIT4) {
                            boolean hasIgnore = originalTestCase.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals("Ignore"));
                            if (!hasIgnore) {
                                originalTestCase.addAnnotation("Ignore");
                                cu.addImport("org.junit.Ignore");
                            }
                        } else {
                            boolean hasDisabled = originalTestCase.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals("Disabled"));
                            if (!hasDisabled) {
                                originalTestCase.addAnnotation("Disabled");
                                cu.addImport("org.junit.jupiter.api.Disabled");
                            }
                        }
                        normalizedTestCases.add(originalTestCase);
                        continue;
                    }
                }
                // Give a unique name to each local variable declared within the original test case. The renaming
                // resolves the symbols, so it must run on the original body, still attached to the compilation unit
                JavaParserUtils.normalizeVariableNames(originalTestCase.getBody().orElseThrow());
                // Get the list of statements within the original test case
                List<Statement> originalTestCaseStatements = originalTestCase.getBody().orElseThrow().getStatements();
                // Generate a mold of the test case and set the body to an empty block
                MethodDeclaration normalizedTestCase = originalTestCase.clone();
                BlockStmt normalizedTestCaseBody = new BlockStmt();
                normalizedTestCase.setBody(normalizedTestCaseBody);
                NormalizationContext context = new NormalizationContext(
                        testClass,
                        auxiliaryMethods,
                        new HashSet<>(JavaParserUtils.getAssignedVariableNames(originalTestCase.getBody().orElseThrow())),
                        fieldNames,
                        variableNamesOf(originalTestCase, fieldNames),
                        labelNamesOf(originalTestCase),
                        new ArrayDeque<>(),
                        junitVersion,
                        config,
                        new HashMap<>(),
                        new AtomicBoolean(false)
                );

                // Parse the statements block and normalize the test case
                boolean thrownedException;
                try {
                    thrownedException = parseNormalizeTestStatementsBlock(
                            originalTestCaseStatements,
                            // The reference block is the body of the normalized test case (initially empty)
                            normalizedTestCaseBody,
                            context
                    );
                } catch (DiscardedTestCaseException e) {
                    // The test case contains a pattern the dataset does not support: it is not added to the normalized
                    // test class (so it produces no datapoints), and it is saved in the report of the discarded test
                    // cases, with the reason recorded in its statistics
                    logger.warn("Test case {} discarded: {}", originalTestCase.getNameAsString(), e.getMessage());
                    saveTestCaseReport(cu, originalTestCase, discardedOutputPath);
                    testStatsList.add(buildTestStats(testClass, testFilePath, originalTestCase, originalTestCase.getBody().orElseThrow(), new HashMap<>(), e.getReason()));
                    continue;
                }
                // If an exception occurred during the normalization of the method, keep track of it for future
                // debugging and analysis
                if (thrownedException) {
                    saveTestCaseReport(cu, originalTestCase, errorOutputPath);
                }
                // The statements moved out of the lambda expression of an assertion can throw the checked exceptions it
                // absorbed
                if (context.statementsLeftALambda().get()) {
                    declareThrowsException(normalizedTestCase);
                }
                testStatsList.add(buildTestStats(testClass, testFilePath, normalizedTestCase, normalizedTestCaseBody, context.assertionLambdaBlocks(), null));
                normalizedTestCases.add(normalizedTestCase);
            }
            //testClass.setName(testClass.getNameAsString() + NamingConvention.NORMALIZED_TEST_CLASS.getConventionName());
            for (MethodDeclaration originalTestCase : originalTestCases) {
                testClass.remove(originalTestCase);
            }
            for (MethodDeclaration normalizedTestCase : normalizedTestCases) {
                testClass.addMember(normalizedTestCase);
            }
            // The other top-level types of the file are dropped: they stay in the original file, in the same package
            cu.setTypes(new NodeList<>(testClass));
            // With a selection: the marks of the statements copied from the helper methods are lost by the printing,
            // so the origins are computed now, on the class in memory (they change nothing in it). Without a selection
            // nothing is marked and nothing is computed
            if (config.selection() != null) {
                origins = OracleOrigins.ofClass(testClass, config);
            }
            CompilationUnit refactoredCu = refactorCompilationUnitModified(cu, testClass, NamingConvention.NORMALIZED_TEST_CLASS);
            // Save the split test class to the output paths (regular and test repository)
            FilesUtils.writeJavaFile(regularOutputPath, refactoredCu);
            FilesUtils.writeJavaFile(testRepoOutputPath, refactoredCu);
        } catch (IOException e) {
            logger.error("Error reading file: " + testFilePath);
        }
        return new NormalizedTest(testRepoOutputPath, testStatsList, origins);
    }

    /**
     * Saves a copy of a test case in a report file (a copy of the test class with only the reported test cases), for
     * future analysis and debugging: the test cases with normalization or splitting errors, and the discarded ones.
     *
     * @param cu the compilation unit of the test class
     * @param originalTestCase the method declaration of the test case to report
     * @param errorOutputPath the path of the report file
     */
    private static void saveTestCaseReport(
            CompilationUnit cu,
            MethodDeclaration originalTestCase,
            Path errorOutputPath
    ) throws IOException {
        // Define the error test class compilation unit as a copy, so that the test class under normalization is not
        // modified
        // The printed texts of the records have the platform's separator (LF on macOS and Linux) because none is taken
        // from a unit printed whole, or whose clone was (as here: the clone shares the printer of cu): printing a whole
        // unit of a CRLF source switches its printer to CRLF
        CompilationUnit errorCu = cu.clone();
        // Define the error test class
        TypeDeclaration errorTestClass = errorCu.getPrimaryType().get();
        // Check if the error test class already exists. Otherwise, create a new one from the original test class
        if (!Files.exists(errorOutputPath)) {
            errorTestClass.setMembers(new NodeList<>());
        } else {
            // Get the error test class from the existing file
            errorCu = JavaParserUtils.getCompilationUnit(errorOutputPath);
            try {
                errorTestClass = errorCu.getPrimaryType().get();
            } catch (NoSuchElementException e) {
                errorTestClass = errorCu.getType(0);
            }
        }
        // Get the list of methods already added in the error test class (if any)
        List<MethodDeclaration> errorTestClassMethods = errorTestClass.getMethods();
        // Check if the error test class already contains the original test case
        if (!errorTestClassMethods.stream().anyMatch(m -> m.getNameAsString().equals(originalTestCase.getNameAsString()))) {
            // Add a copy of the original test case to the error test class (adding the original node would move it
            // out of the test class under normalization)
            errorTestClass.addMember(originalTestCase.clone());
            // Save the error test class to the error output path
            FilesUtils.writeJavaFile(errorOutputPath, errorCu);
        }
    }

    /**
     * Collects the statistics of a test case.
     *
     * @param testClass the test class where the test case is defined
     * @param testFilePath the path to the test class file
     * @param testCase the test case
     * @param body the body of the test case to measure (the normalized body, or the original one for a discarded test case)
     * @param discardReason the reason why the test case has been discarded during the normalization, or {@code null}
     *                      if the test case has been normalized
     * @return the statistics of the test case
     */
    private static TestStats buildTestStats(TypeDeclaration testClass, Path testFilePath, MethodDeclaration testCase, BlockStmt body, HashMap<String, Integer> assertionLambdaBlocks, String discardReason) {
        TestStatsBuilder testStatsBuilder = new TestStatsBuilder();
        testStatsBuilder.setIdentifier(testCase.getNameAsString());
        testStatsBuilder.setSignature(testCase.getSignature().toString());
        testStatsBuilder.setClassIdentifier(testClass.getNameAsString());
        testStatsBuilder.setFilePath(testFilePath.toString());
        testStatsBuilder.setNumberOfAssertions(getNumberOfAssertions(body.getStatements()));
        testStatsBuilder.setTestLength(body.toString().length());
        testStatsBuilder.setAssertionsDistribution(getAssertionsDistribution(body.getStatements()));
        // Count the number of methods found in the test
        int methodCalls = 0;
        for (Statement statement : body.getStatements()) {
            MethodCallExprVisitor methodCallExprCollector = new MethodCallExprVisitor();
            List<MethodCallExpr> methodCallExprs = methodCallExprCollector.visit(statement);
            methodCalls += methodCallExprs.size();
        }
        testStatsBuilder.setNumberOfMethodCalls(methodCalls);
        VariableDeclarationExprVisitor variableDeclarationExprCollector = new VariableDeclarationExprVisitor();
        List<String> declaredVarList = variableDeclarationExprCollector.visit(body).stream().map(VariableDeclarationExpr::toString).collect(Collectors.toList());
        NameExprVisitor nameExprCollector = new NameExprVisitor();
        List<String> usedVarList = nameExprCollector.visit(body).stream().map(NameExpr::toString).collect(Collectors.toList());
        List<String> paramList = testCase.getParameters().stream().map(p -> p.getNameAsString()).collect(Collectors.toList());
        Set<String> allVarList = new HashSet<>();
        allVarList.addAll(declaredVarList);
        allVarList.addAll(usedVarList);
        allVarList.addAll(paramList);
        testStatsBuilder.setNumberOfVariables(allVarList.size());
        testStatsBuilder.setAssertionLambdaBlocks(assertionLambdaBlocks);
        testStatsBuilder.setDiscardReason(discardReason);
        return testStatsBuilder.build();
    }

    /**
     * Renames the occurrences of a test class name in a text, as the split does: every identifier equal to the name,
     * in the code of the text only (the string literals, character literals, text blocks and comments are copied as
     * they are, see {@link JavaLexicalText}). An identifier is a whole name: it is not part of a longer one (a Java
     * identifier character before or after it) and it does not come after a dot (so {@code Other<name>.x()} and
     * {@code com.acme.<name>.x()} are not renamed). For the split naming conventions the new name is the name without
     * the normalized convention, followed by the convention; for the others, the name followed by the convention.
     *
     * @param text             the text (for example the printed compilation unit, or one statement)
     * @param className        the name of the test class as it is in the text
     * @param namingConvention the naming convention of the new name
     * @return the text with the renamed occurrences
     */
    static String renameTestClass(String text, String className, NamingConvention namingConvention) {
        Pattern pattern = Pattern.compile("(?<![\\p{javaJavaIdentifierPart}.])" + Pattern.quote(className)
                + "(?!\\p{javaJavaIdentifierPart})");
        String replacement = className;
        if (namingConvention == NamingConvention.TEST_SPLIT_CLASS || namingConvention == NamingConvention.TEST_PREFIX_SPLIT_CLASS) {
            replacement = replacement.replace(NamingConvention.NORMALIZED_TEST_CLASS.getConventionName(), "") + namingConvention.getConventionName();
        } else {
            replacement += namingConvention.getConventionName();
        }
        String quoted = Matcher.quoteReplacement(replacement);
        StringBuilder renamed = new StringBuilder(text.length());
        for (JavaLexicalText.Segment segment : JavaLexicalText.segments(text)) {
            renamed.append(segment.code() ? pattern.matcher(segment.text()).replaceAll(quoted) : segment.text());
        }
        return renamed.toString();
    }

    /**
     * Refactorize the compilation unit modified with the correct replacement of any occurrence of the original test class name.
     * It replaces any occurrence of the original test class name with the new test class name in the compilation unit.
     *
     * @param cu the compilation unit modified
     * @param testClass the primary type of the compilation unit modified
     * @param namingConvention the naming convention to apply to the test class
     * @throws IOException if an I/O error occurs
     * @return the compilation unit modified with the correct replacement of any occurrence of the original test class name
     */
    private static CompilationUnit refactorCompilationUnitModified(CompilationUnit cu, TypeDeclaration testClass, NamingConvention namingConvention) throws IOException {
        String refactoredContent = renameTestClass(cu.toString(), testClass.getNameAsString(), namingConvention);
        // Create a new CompilationUnit with the normalized content
        CompilationUnit refactoredCu = JavaParserUtils.getCompilationUnit(refactoredContent);
        return refactoredCu;
    }

    /**
     * Split the test cases in the test class, according to the strategy.
     *
     * If strategy is set to `assertion`, the test is split at any occurrence of an assertion.
     * If strategy is set to `statement`, the test is split at any statement.
     *
     * For example, given the following pseudo test class:
     *
     * <pre>
     *     public class TestClass {
     *          @Test
     *          public void testMethod1() {
     *              var result1 = method1();
     *              var result2 = method2();
     *              assert1();
     *              var result3 = method3();
     *              assert2();
     *              assert3();
     *          }
     *
     *          @Test
     *          public void testMethod2() { ... }
     *     }
     * </pre>
     *
     * The STATEMENT strategy will return the following list of methods (in the form of
     * {@link com.github.javaparser.ast.body.MethodDeclaration}):
     *
     * <pre>
     *     [
     *          public void testMethod1_split_0() {
     *              var result1 = method1();
     *          },
     *          public void testMethod1_split_1() {
     *              var result1 = method1();
     *              var result2 = method2();
     *          },
     *          public void testMethod1_split_2() {
     *              var result1 = method1();
     *              var result2 = method2();
     *              assert1();
     *          },
     *          public void testMethod1_split_3() {
     *              var result1 = method1();
     *              var result2 = method2();
     *              assert1();
     *              var result3 = method3();
     *          }
     *          ...
     *     ]
     * </pre>
     *
     * The ASSERTION strategy will return the following list of methods (in the form of
     * {@link com.github.javaparser.ast.body.MethodDeclaration}):
     *
     * <pre>
     *     [
     *          public void testMethod1_split_0() {
     *              var result1 = method1();
     *              var result2 = method2();
     *              assert1();
     *          },
     *          public void testMethod1_split_1() {
     *              var result1 = method1();
     *              var result2 = method2();
     *              assert1();
     *              var result3 = method3();
     *              assert2();
     *         },
     *         public void testMethod1_split_2() {
     *              var result1 = method1();
     *              var result2 = method2();
     *              assert1();
     *              var result3 = method3();
     *              assert2();
     *              assert3();
     *         }
     *    ]
     * </pre>
     *
     * The split test cases are generated by {@link TestCaseSplitter}, and their split test prefixes (the split test
     * cases without their split points) are saved in a second class. A test case that cannot be split is saved in the
     * error report ({@code error/split}).
     *
     * @param config the configuration options for the dataset to generate
     * @param repoRootPath the path to the root of the repository
     * @param testFilePath the path to the test class file
     * @param outputPath the path to the split test class file
     * @return the paths to the split test class file and to the split test prefix class file
     */
    public static Pair<Path,Path> splitTest(
            OraclesDatasetConfig config,
            Path repoRootPath,
            Path testFilePath,
            Path outputPath
    ) {
        return splitTest(config, repoRootPath, testFilePath, outputPath, null);
    }

    /**
     * Splits the test cases of a normalized test class like {@link #splitTest(OraclesDatasetConfig, Path, Path, Path)},
     * generating only the split test cases of the selected split points. The split test cases keep the names of the
     * full split.
     *
     * @param config the configuration options for the dataset to generate
     * @param repoRootPath the path to the root of the repository
     * @param testFilePath the path to the test class file
     * @param outputPath the path to the split test class file
     * @param selected the selected split points: the key is the ordinal of a test case (its position in the list of
     * test cases of {@code distributeMethods}, counting also the ones kept unsplit), the value the positions of its
     * split points to generate. A test case without an entry gets no split test case; an ignored test case and a test
     * case left whole ({@link TestCaseSplitter.Treatment}) are kept, and the support method of an {@code @Override}
     * test case is added, in any case. {@code null} generates every split test case
     * @return the paths to the split test class file and to the split test prefix class file
     */
    public static Pair<Path,Path> splitTest(
            OraclesDatasetConfig config,
            Path repoRootPath,
            Path testFilePath,
            Path outputPath,
            Map<Integer, Set<Integer>> selected
    ) {
        String testFileRelativePath = testFilePath.toString().replace(repoRootPath.getParent().toString(), "");
        // Regular output path for report analysis
        Path regularOutputPath = Paths.get(outputPath.toString(), "regular", testFileRelativePath.replace(NamingConvention.NORMALIZED_TEST_FILE.getConventionName(), NamingConvention.TEST_SPLIT_FILE.getConventionName()));
        Path regularPrefixOutputPath = Paths.get(outputPath.toString(), "regular", testFileRelativePath.replace(NamingConvention.NORMALIZED_TEST_FILE.getConventionName(), NamingConvention.TEST_PREFIX_SPLIT_FILE.getConventionName()));
        // Error output path for error analysis
        Path errorOutputPath = Paths.get(outputPath.toString(), "error", "split", testFileRelativePath.replace(NamingConvention.NORMALIZED_TEST_FILE.getConventionName(), NamingConvention.TEST_SPLIT_FILE.getConventionName()));
        // Test repository output path for further processing
        Path testRepoOutputPath = Paths.get(testFilePath.toString().replace(NamingConvention.NORMALIZED_TEST_FILE.getConventionName(), NamingConvention.TEST_SPLIT_FILE.getConventionName()));
        Path testPrefixRepoOutputPath = Paths.get(testFilePath.toString().replace(NamingConvention.NORMALIZED_TEST_FILE.getConventionName(), NamingConvention.TEST_PREFIX_SPLIT_FILE.getConventionName()));
        // Create a list to store the split test cases generated from the original test cases of the given test class
        List<MethodDeclaration> splitTestCases = new ArrayList<>();
        // Create a list to store the split test cases prefixes generated from the original test cases of the given test class
        List<MethodDeclaration> splitTestCasesPrefixes = new ArrayList<>();
        try {
            // Parse the test class
            CompilationUnit cuTestClass = JavaParserUtils.getCompilationUnit(testFilePath);
            CompilationUnit cuTestPrefixClass = JavaParserUtils.getCompilationUnit(testFilePath);
            TypeDeclaration testClass = cuTestClass.getPrimaryType().get();
            TypeDeclaration testPrefixClass = cuTestPrefixClass.getPrimaryType().get();
            // Distribute the methods of the class according to their meaning
            Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> testClassMethodsDistribution = distributeMethods(testClass.getMethods());
            Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> testPrefixClassMethodsDistribution = distributeMethods(testPrefixClass.getMethods());
            // Get the list of all the original test cases within the given test class
            List<MethodDeclaration> originalTestCases = testClassMethodsDistribution.getValue0();
            List<MethodDeclaration> originalTestPrefixCases = testPrefixClassMethodsDistribution.getValue0();
            // Rename all the constructors in the test class
            List<ConstructorDeclaration> constructors = testClass.getConstructors();
            for (ConstructorDeclaration constructor: constructors) {
                constructor.setName(constructor.getNameAsString().replace(NamingConvention.NORMALIZED_TEST_CLASS.getConventionName(), NamingConvention.TEST_SPLIT_CLASS.getConventionName()));
            }
            // Iterate over the original test cases
            for (int ordinal = 0; ordinal < originalTestCases.size(); ordinal++) {
                MethodDeclaration originalTestCase = originalTestCases.get(ordinal);
                // The treatment of the test case is shared with the census of the assertions (OracleCensus)
                TestCaseSplitter.Treatment treatment = TestCaseSplitter.treatmentOf(originalTestCase);
                // If the test case is annotated with @Ignore, skip it
                if (treatment == TestCaseSplitter.Treatment.IGNORED) {
                    splitTestCases.add(originalTestCase);
                    splitTestCasesPrefixes.add(originalTestCase);
                    continue;
                }
                // An overriding test case that is not void or has parameters is kept whole, in any selection
                if (treatment == TestCaseSplitter.Treatment.LEFT_WHOLE) {
                    logger.warn("Test case annotated with @Override but not a void method or has parameters. Unable to process it: " + originalTestCase.getNameAsString());
                    splitTestCases.add(originalTestCase);
                    splitTestCasesPrefixes.add(originalTestCase);
                    continue;
                }

                if (TestCaseSplitter.isOverride(originalTestCase)) {
                    // The split test cases have other names: a stub with the name of the test case overrides the test
                    // case of the superclass in the split test class (so it is not run, and an abstract one is
                    // implemented); the tokens stage recognises it by its body (TestCaseSplitter.isOverrideStub)
                    MethodDeclaration overrideSupportTestCase = originalTestCase.clone();
                    overrideSupportTestCase.setBody(TestCaseSplitter.overrideStubBody());
                    splitTestCases.add(overrideSupportTestCase);
                    splitTestCasesPrefixes.add(overrideSupportTestCase);
                }

                // With a selection, a test case without an entry gets no split test case
                if (selected != null && !selected.containsKey(ordinal)) {
                    continue;
                }
                // Split the test case: one split test case (and split test prefix) for each split point
                try {
                    Set<Integer> selectedPositions = selected == null ? null : selected.get(ordinal);
                    for (TestCaseSplitter.SplitTestCase splitTestCase : TestCaseSplitter.split(originalTestCase, config, selectedPositions)) {
                        splitTestCases.add(splitTestCase.testCase());
                        splitTestCasesPrefixes.add(splitTestCase.prefix());
                    }
                } catch (Exception | StackOverflowError e) {
                    // The test case produces no split test cases: log the error and save the test case in the error
                    // report, for future analysis
                    logger.error("Error splitting test case " + originalTestCase.getNameAsString() + ": " + e.getMessage());
                    saveTestCaseReport(cuTestClass, originalTestCase, errorOutputPath);
                }
            }
            // Set the methods of the test case to the split test methods
            //testClass.setName(testClass.getNameAsString().replace(NamingConvention.NORMALIZED_TEST_CLASS.getConventionName(), NamingConvention.TEST_SPLIT_CLASS.getConventionName()));
            for (MethodDeclaration originalTestCase : originalTestCases) {
                testClass.remove(originalTestCase);
            }
            for (MethodDeclaration originalTestPrefixCase : originalTestPrefixCases) {
                testPrefixClass.remove(originalTestPrefixCase);
            }
            for (MethodDeclaration splitTestCase : splitTestCases) {
                testClass.addMember(splitTestCase);
            }
            for (MethodDeclaration splitTestCasePrefix : splitTestCasesPrefixes) {
                testPrefixClass.addMember(splitTestCasePrefix);
            }
            CompilationUnit refactoredTestClassPrefixesCu = refactorCompilationUnitModified(cuTestPrefixClass, testPrefixClass, NamingConvention.TEST_PREFIX_SPLIT_CLASS);
            CompilationUnit refactoredTestClassCu = refactorCompilationUnitModified(cuTestClass, testClass, NamingConvention.TEST_SPLIT_CLASS);
            // Save the split test class to the output paths (regular and test repository)
            FilesUtils.writeJavaFile(regularOutputPath, refactoredTestClassCu);
            FilesUtils.writeJavaFile(testRepoOutputPath, refactoredTestClassCu);
            FilesUtils.writeJavaFile(regularPrefixOutputPath, refactoredTestClassPrefixesCu);
            FilesUtils.writeJavaFile(testPrefixRepoOutputPath, refactoredTestClassPrefixesCu);
        } catch (IOException e) {
            logger.error("Error reading file: " + testFilePath);
        }
        return new Pair(testRepoOutputPath, testPrefixRepoOutputPath);
    }

    /**
     * Normalizes a list of statements appending them to the reference block of statements {@code currentBlockStmt} passed
     * to the function. The method iterates over each statement and normalizes them according to the
     * following policies:
     *
     * <ul>
     *     <li>If the statement is an assertion in the form of {@link AssertStmt}, includes it in the reference block of
     *     statements {@code currentBlockStmt}.</li>
     *     <li>If the statement refers to a block of statements {@link BlockStmt}, process the statements within the
     *     block calling the function recursively.</li>
     *     <li>If the statement is a `do` statement {@link DoStmt}, the `do` wrapper with the condition is cloned and the
     *     body is processed as a block statement calling the function recursively. The result of the recursion is
     *     appended to the body of the cloned `do` wrapper.</li>
     *     <li>If the statement is an expression statement {@link ExpressionStmt}, it is analyzed and added to the reference
     *     block of statements, according to their type: (o) if the statement is an {@code assertThrows},
     *     {@code assertThrowsExactly} or {@code assertDoesNotThrow} whose lambda expression is a block of statements,
     *     the statements before the last one move before the assertion, or the assertion is kept and produces no
     *     datapoint ({@link #normalizeAssertionLambdaBlock}); (i) if the expression refers to a method call to an auxiliary method,
     *     the body of the method is inlined in the reference block of statements, if possible, and normalized as well
     *     ({@link #inlineAuxiliaryMethod}); (ii) if the expression refers to a variable declaration, the statement is
     *     added to the reference block as it is; (iii) any other type of expression could contain method calls that
     *     cannot be integrated within the reference block of statements. Therefore they are added to the reference
     *     block as they are</li>
     *     <li>If the statement is a `forEach` statement {@link ForEachStmt} the `foreach` wrapper with the condition
     *     is cloned and the body is processed as a block statement calling the function recursively. The result of the
     *     recursion is appended to the body of the cloned `do` wrapper.</li>
     *     <li>If the statement is a `for` statement {@link ForStmt} the `for` wrapper with the condition is cloned and
     *     the body is processed as a block statement calling the function recursively. The result of the recursion is
     *     appended to the body of the cloned `do` wrapper.</li>
     *     <li>If the statement is an `if-then-else` statement {@link IfStmt} each block of `if`, `if-else`, `else` is
     *     processed: the conditions are cloned and each block processed recursively to be normalized.</li>
     *     <li>If the statement is a labeled statement {@link LabeledStmt}, the labeled statement is processed calling
     *     the function recursively, and labeled with the original label: a loop stays a single labeled statement,
     *     any other statement becomes a labeled block.</li>
     *     <li>If the statement is a synchronized statement {@link SynchronizedStmt} the `synchronized` wrapper is cloned
     *     and the body is processed as a block statement calling the function recursively. The result of the recursion is
     *     appended to the body of the cloned `synchronized` wrapper.</li>
     *     <li>If the statement is a switch statement {@link SwitchStmt}, an exception is thrown: no switch statements are
     *     expected within a test case. The statement process is therefore no supported yet.</li>
     *     <li>If the statement is a `try-catch-finally` statement {@link TryStmt}, its shape is classified by
     *     {@link TryStatementClassifier}. If the shape is not supported, the whole test case is discarded
     *     ({@link DiscardedTestCaseException}). Otherwise, with the `keep-try-catch` strategy the structure of the
     *     statement is kept and the statements of its blocks are normalized; with the `to-assert-throws` strategy the
     *     statement is flattened: the resources, then the statements of the try block (an expected exception, that is a
     *     call followed by `fail()` at the end of the try block, becomes an `assertThrows` with the exception of the
     *     catch clause, followed by the statements of the catch block), then the statements of the finally block.</li>
     *     <li>If the statement is a `while` statement {@link WhileStmt} the `while` wrapper with the condition is cloned and
     *     the body is processed as a block statement calling the function recursively. The result of the recursion is
     *     appended to the body of the cloned `while` wrapper.</li>
     *     <li>For any other statement type, they are added to the normalized reference block as they are.</li>
     * </ul>
     *
     * @param statements the list of statements to process
     * @param currentBlockStmt the reference block of statements representing the normalized body of the test case
     * @param context the state of the normalization of the test case
     * @return A boolean. True if an exception has been thrown during the normalization of the block of statements, false
     * otherwise.
     * @throws IllegalStateException In case of error when processing an `if` statement
     * @throws DiscardedTestCaseException If the test case contains a pattern the dataset does not support
     */
    private static boolean parseNormalizeTestStatementsBlock(
            List<Statement> statements,
            BlockStmt currentBlockStmt,
            NormalizationContext context
    ) throws IllegalStateException {
        boolean thrownedException = false;
        // Iterate over the statements of the original test case
        for (Statement statement : statements) {
            try {
                // Check if the statement is a potential assertion
                if (statement.isAssertStmt()) {
                    currentBlockStmt.addStatement(statement);
                } else if (statement.isBlockStmt()) {
                    // Parse the statements of the block and add them to the current block
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            statement.asBlockStmt().getStatements(),
                            currentBlockStmt,
                            context
                    );
                } else if (statement.isDoStmt()) {
                    // Parse the do statement
                    Statement doStmtBody = statement.asDoStmt().getBody();
                    // Clone the do statement and set the body to an empty block
                    DoStmt doStmtClone = statement.asDoStmt().clone();
                    BlockStmt doStmtCloneBody = new BlockStmt();
                    doStmtClone.setBody(doStmtCloneBody);
                    // Add the cloned do statement to the current block
                    currentBlockStmt.addStatement(doStmtClone);
                    // Parse the statements of the do body and add them to the cloned do statement
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            new ArrayList<>(Arrays.asList(doStmtBody)),
                            // The reference block is now the body of the cloned `do` wrapper
                            doStmtCloneBody,
                            context
                    );
                } else if (AssertionLambdaBlockClassifier.find(statement).isPresent()) {
                    // An assertThrows, assertThrowsExactly or assertDoesNotThrow whose lambda expression is a block of
                    // statements
                    thrownedException |= normalizeAssertionLambdaBlock(AssertionLambdaBlockClassifier.find(statement).get(), currentBlockStmt, context);
                } else if (statement.isExpressionStmt()) {
                    Expression exprStmt = statement.asExpressionStmt().getExpression();
                    // Check if the expression is a method call to an auxiliary method (not an assertion)
                    if (exprStmt.isMethodCallExpr() && !(JUnitAssertionType.isJUnitAssertion(exprStmt.asMethodCallExpr().getNameAsString()))) {
                        try {
                            // Try to inline the auxiliary method within the current block of statements (auxiliary
                            // methods can contain additional assertions)
                            InliningResult inlining = context.config().integrateAuxiliaryMethods() && exprStmt.asMethodCallExpr().getScope().isEmpty()
                                    ? inlineAuxiliaryMethod(exprStmt.asMethodCallExpr(), currentBlockStmt, context)
                                    : InliningResult.NOT_INLINED;
                            if (inlining.inlined()) {
                                thrownedException |= inlining.thrownedException();
                            } else {
                                // If the body of the invoked method cannot be integrated within the test case,
                                // simply add the expression statement to the current body of the normalized test
                                // case
                                currentBlockStmt.addStatement(statement);
                            }
                        } catch (Exception e) {
                            // Log the error occurred while parsing the statements of the test case
                            logger.error(e.getMessage());
                            // If any exception is thrown during the integration of the auxiliary method within the
                            // body of the normalized test case, simply skip the integration and add the expression
                            // statement to the body
                            currentBlockStmt.addStatement(statement);
                            thrownedException = true;
                        }
                    } else if (exprStmt.isVariableDeclarationExpr()) {
                        // Variable declarations are added to the reference block of statements as they were in the
                        // original test case
                        currentBlockStmt.addStatement(statement);
                    } else {
                        // Any other type of expression should not contain method calls that can be integrated within
                        // the reference block of statements, therefore they are added to it unchanged
                        currentBlockStmt.addStatement(statement);
                    }
                } else if (statement.isForEachStmt()) {
                    // Parse the for each statement and add its body to the current block
                    Statement forEachStmtBody = statement.asForEachStmt().getBody();
                    // Clone the for each statement and set the body to an empty block
                    ForEachStmt forEachStmtClone = statement.asForEachStmt().clone();
                    BlockStmt forEachCloneBody = new BlockStmt();
                    forEachStmtClone.setBody(forEachCloneBody);
                    // Add the cloned for each statement to the current block
                    currentBlockStmt.addStatement(forEachStmtClone);
                    // Parse the statements of the for each body and add them to the cloned for each statement
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            new ArrayList<>(Arrays.asList(forEachStmtBody)),
                            // The reference block is now the body of the cloned foreach
                            forEachCloneBody,
                            context
                    );
                } else if (statement.isForStmt()) {
                    // Parse the for statement and split the test case into multiple test cases
                    Statement forStmtBody = statement.asForStmt().getBody();
                    // Clone the for statement and set the body to an empty block
                    ForStmt forStmtClone = statement.asForStmt().clone();
                    BlockStmt forStmtCloneBody = new BlockStmt();
                    forStmtClone.setBody(forStmtCloneBody);
                    // Add the cloned for statement to the current block
                    currentBlockStmt.addStatement(forStmtClone);
                    // Parse the statements of the for current body and add them to the cloned `for` statement
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            new ArrayList<>(Arrays.asList(forStmtBody)),
                            // The reference block is now the body of the cloned `for`
                            forStmtCloneBody,
                            context
                    );
                } else if (statement.isIfStmt()) {
                    // Clone the `if` statement (with its `else if` chain) and add it to the current block. Each
                    // branch of the clone is then replaced with an empty block, filled with the normalized statements
                    // of the corresponding branch of the original statement. The original and the cloned `if` of
                    // each step of the `else if` chain are visited together, so that each branch is filled in its own
                    // `if`
                    IfStmt ifStmt = statement.asIfStmt();
                    IfStmt ifStmtClone = ifStmt.clone();
                    currentBlockStmt.addStatement(ifStmtClone);
                    while (true) {
                        BlockStmt thenStmtClone = new BlockStmt();
                        ifStmtClone.setThenStmt(thenStmtClone);
                        thrownedException |= parseNormalizeTestStatementsBlock(
                                new ArrayList<>(Arrays.asList(ifStmt.getThenStmt())),
                                // The reference block is now the `then` branch of the cloned `if`
                                thenStmtClone,
                                context
                        );
                        if (ifStmt.getElseStmt().isEmpty()) {
                            break;
                        }
                        Statement elseStmt = ifStmt.getElseStmt().get();
                        if (elseStmt.isIfStmt()) {
                            // Move to the next `if` of the `else if` chain
                            ifStmt = elseStmt.asIfStmt();
                            ifStmtClone = ifStmtClone.getElseStmt().get().asIfStmt();
                        } else {
                            BlockStmt elseStmtClone = new BlockStmt();
                            ifStmtClone.setElseStmt(elseStmtClone);
                            thrownedException |= parseNormalizeTestStatementsBlock(
                                    new ArrayList<>(Arrays.asList(elseStmt)),
                                    // The reference block is now the `else` branch of the cloned `if`
                                    elseStmtClone,
                                    context
                            );
                            break;
                        }
                    }
                } else if (statement.isSynchronizedStmt()) {
                    // Parse the synchronized statement and split the test case into multiple test cases
                    Statement synchronizedStmtBody = statement.asSynchronizedStmt().getBody();
                    // Clone the synchronized statement and set the body to an empty block
                    SynchronizedStmt synchronizedStmtClone = statement.asSynchronizedStmt().clone();
                    BlockStmt synchronizedStmtBodyClone = new BlockStmt();
                    synchronizedStmtClone.setBody(synchronizedStmtBodyClone);
                    // Add the cloned synchronized statement to the current block
                    currentBlockStmt.addStatement(synchronizedStmtClone);
                    // Parse the statements of the synchronized body and split it into multiple test cases
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            new ArrayList<>(Arrays.asList(synchronizedStmtBody)),
                            synchronizedStmtBodyClone,
                            context
                    );
                } else if (statement.isLabeledStmt()) {
                    // Normalize the labeled statement within a separate block: a loop stays a single statement, and
                    // keeps its label (a `continue <label>` requires it), while a block or a flattened try statement
                    // become a labeled block
                    LabeledStmt labeledStmt = statement.asLabeledStmt();
                    LabeledStmt labeledStmtClone = labeledStmt.clone();
                    currentBlockStmt.addStatement(labeledStmtClone);
                    BlockStmt labeledStmtBody = new BlockStmt();
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            new ArrayList<>(Arrays.asList(labeledStmt.getStatement())),
                            labeledStmtBody,
                            context
                    );
                    labeledStmtClone.setStatement(labeledStmtBody.getStatements().size() == 1 && !labeledStmt.getStatement().isBlockStmt()
                            ? labeledStmtBody.getStatement(0)
                            : labeledStmtBody);
                } else if (statement.isSwitchStmt()) {
                    throw new UnsupportedOperationException("Switch statement not supported yet.");
                } else if (statement.isTryStmt()) {
                    TryStmt tryStmt = statement.asTryStmt();
                    // A test case containing a try statement with a shape the dataset does not support is discarded
                    TryStatementShape tryStatementShape = TryStatementClassifier.classify(tryStmt);
                    if (!tryStatementShape.isSupported()) {
                        throw new DiscardedTestCaseException(tryStatementShape.name(), tryStatementShape.getDescription());
                    }
                    if (context.config().tryCatchFinallyStrategy() == TryCatchFinallyStrategyType.KEEP_TRY_CATCH) {
                        // Keep the structure of the try statement (resources, catch parameters): clone it with empty
                        // blocks, and fill them with the normalized statements of the original blocks
                        TryStmt tryStmtClone = tryStmt.clone();
                        BlockStmt tryBlockClone = new BlockStmt();
                        tryStmtClone.setTryBlock(tryBlockClone);
                        currentBlockStmt.addStatement(tryStmtClone);
                        thrownedException |= parseNormalizeTestStatementsBlock(
                                tryStmt.getTryBlock().getStatements(),
                                tryBlockClone,
                                context
                        );
                        for (int i = 0; i < tryStmt.getCatchClauses().size(); i++) {
                            BlockStmt catchBodyClone = new BlockStmt();
                            tryStmtClone.getCatchClauses().get(i).setBody(catchBodyClone);
                            thrownedException |= parseNormalizeTestStatementsBlock(
                                    tryStmt.getCatchClauses().get(i).getBody().getStatements(),
                                    catchBodyClone,
                                    context
                            );
                        }
                        if (tryStmt.getFinallyBlock().isPresent()) {
                            BlockStmt finallyBlockClone = new BlockStmt();
                            tryStmtClone.setFinallyBlock(finallyBlockClone);
                            thrownedException |= parseNormalizeTestStatementsBlock(
                                    tryStmt.getFinallyBlock().get().getStatements(),
                                    finallyBlockClone,
                                    context
                            );
                        }
                    } else {
                        // Flatten the try statement into a block statement, converting an expected exception into
                        // an assertThrows
                        BlockStmt flatTryStmtBlock = flatTryStmt(tryStmt, context);
                        // Parse the statements of the flat block and add them to the current block
                        thrownedException |= parseNormalizeTestStatementsBlock(
                                new ArrayList<>(Arrays.asList(flatTryStmtBlock)),
                                currentBlockStmt,
                                context
                        );
                    }
                } else if (statement.isWhileStmt()) {
                    // Parse the while statement and split the test case into multiple test cases
                    Statement whileStmtBody = statement.asWhileStmt().getBody();
                    // Clone the while statement and set the body to an empty block
                    WhileStmt whileStmtClone = statement.asWhileStmt().clone();
                    BlockStmt whileStmtBodyClone= new BlockStmt();
                    whileStmtClone.setBody(whileStmtBodyClone);
                    // Add the cloned while statement to the current block
                    currentBlockStmt.addStatement(whileStmtClone);
                    // Parse the statements of the while body and split it into multiple test cases
                    thrownedException |= parseNormalizeTestStatementsBlock(
                            new ArrayList<>(Arrays.asList(whileStmtBody)),
                            whileStmtBodyClone,
                            context
                    );
                } else {
                    // Add the statement to the current split test case body
                    currentBlockStmt.addStatement(statement);
                    // continue;
                }
            } catch (DiscardedTestCaseException e) {
                // The whole test case is discarded: propagate the exception to the normalization of the test class
                throw e;
            } catch (Exception e) {
                // Log the error occurred while parsing the statements of the test case
                logger.error(e.getMessage());
                thrownedException = true;
                currentBlockStmt.addStatement(statement);
            }
        }
        // Return if an exception occurred while parsing the statements of the test case
        return thrownedException;
    }

    /**
     * The state of the normalization of a test case, shared by the recursive calls of
     * {@link #parseNormalizeTestStatementsBlock}.
     *
     * @param testClass the test class where the test case is defined
     * @param auxiliaryMethods the methods of the test class that can be inlined in the test case, by signature
     * @param reassignedVariables the names of the variables of the test case (and of the inlined auxiliary methods)
     *                            assigned besides their declarations: the names are unique within the test case
     * @param fieldNames the names of the fields of the test class
     * @param variableNames the names of the variables in use within the test case
     * @param labelNames the labels in use within the test case
     * @param inliningStack the signatures of the auxiliary methods being inlined (a recursive call is not inlined)
     * @param junitVersion the version of JUnit used in the test class
     * @param config the configuration options for the dataset to generate
     * @param assertionLambdaBlocks the number of assertions with a lambda block by outcome (the statistics of the test
     *                              case)
     * @param statementsLeftALambda whether statements moved out of the lambda expression of an assertion: the test
     *                              case declares {@code throws Exception}, since they can throw checked exceptions
     */
    private record NormalizationContext(
            TypeDeclaration<?> testClass,
            HashMap<String, MethodDeclaration> auxiliaryMethods,
            Set<String> reassignedVariables,
            Set<String> fieldNames,
            NameAllocator variableNames,
            NameAllocator labelNames,
            Deque<String> inliningStack,
            JUnitVersion junitVersion,
            OraclesDatasetConfig config,
            HashMap<String, Integer> assertionLambdaBlocks,
            AtomicBoolean statementsLeftALambda
    ) {}

    /**
     * The result of the inlining of a call to an auxiliary method.
     *
     * @param inlined whether the call was inlined
     * @param thrownedException whether an error occurred while normalizing the inlined statements
     */
    private record InliningResult(boolean inlined, boolean thrownedException) {
        static final InliningResult NOT_INLINED = new InliningResult(false, false);
    }

    /**
     * Returns the names in use within a test case: the parameters and the variables declared within it (at any
     * depth) are declared, the fields of the test class and the other names it references are reserved.
     *
     * @param testCase the test case
     * @param fieldNames the names of the fields of the test class
     * @return the names in use within the test case
     */
    private static NameAllocator variableNamesOf(MethodDeclaration testCase, Set<String> fieldNames) {
        NameAllocator variableNames = new NameAllocator();
        fieldNames.forEach(variableNames::reserve);
        testCase.findAll(Parameter.class).forEach(parameter -> variableNames.declare(parameter.getNameAsString()));
        testCase.findAll(VariableDeclarator.class).forEach(variable -> variableNames.declare(variable.getNameAsString()));
        testCase.findAll(NameExpr.class).forEach(nameExpr -> variableNames.reserve(nameExpr.getNameAsString()));
        return variableNames;
    }

    /**
     * Returns the labels in use within a test case.
     *
     * @param testCase the test case
     * @return the labels declared within the test case
     */
    private static NameAllocator labelNamesOf(MethodDeclaration testCase) {
        NameAllocator labelNames = new NameAllocator();
        testCase.findAll(LabeledStmt.class).forEach(labeledStmt -> labelNames.declare(labeledStmt.getLabel().asString()));
        return labelNames;
    }

    /**
     * Inlines a call to an auxiliary method, invoked as a statement of the test case, within the current block of
     * statements ({@link AuxiliaryMethodInliner}). The inlined statements are normalized like the statements of the
     * test case: the calls to other auxiliary methods are inlined as well (a recursive call is kept as it is), and the
     * try statements are converted according to the configuration. If the auxiliary method contains a pattern the
     * dataset does not support (an unsupported try statement), the call is not inlined: the test case is not discarded
     * for a pattern that is not written within it.
     *
     * @param call the call to the auxiliary method
     * @param currentBlockStmt the reference block of statements where the call is normalized
     * @param context the state of the normalization of the test case
     * @return the result of the inlining
     */
    private static InliningResult inlineAuxiliaryMethod(MethodCallExpr call, BlockStmt currentBlockStmt, NormalizationContext context) {
        Optional<MethodDeclaration> auxiliaryMethod = AuxiliaryMethodInliner.findAuxiliaryMethod(call, context.testClass(), context.auxiliaryMethods());
        if (auxiliaryMethod.isEmpty()) {
            return InliningResult.NOT_INLINED;
        }
        String signature = auxiliaryMethod.get().getSignature().asString();
        if (context.inliningStack().contains(signature)) {
            logger.info("Recursive call to the auxiliary method {} not inlined.", signature);
            return InliningResult.NOT_INLINED;
        }
        Optional<AuxiliaryMethodInliner.InlinedCall> inlinedCall = AuxiliaryMethodInliner.inline(
                call, auxiliaryMethod.get(), context.testClass(), context.variableNames(), context.labelNames());
        if (inlinedCall.isEmpty()) {
            return InliningResult.NOT_INLINED;
        }
        context.reassignedVariables().addAll(JavaParserUtils.getAssignedVariableNames(inlinedCall.get().body()));
        // The inlined statements are normalized within a separate block, added to the current block only if the
        // normalization succeeds
        BlockStmt inlinedBlock = new BlockStmt();
        inlinedCall.get().bindings().forEach(inlinedBlock::addStatement);
        BlockStmt inlinedBody = inlinedBlock;
        if (inlinedCall.get().label().isPresent()) {
            inlinedBody = new BlockStmt();
            inlinedBlock.addStatement(new LabeledStmt(inlinedCall.get().label().get(), inlinedBody));
        }
        boolean thrownedException;
        context.inliningStack().push(signature);
        try {
            thrownedException = parseNormalizeTestStatementsBlock(inlinedCall.get().body().getStatements(), inlinedBody, context);
        } catch (DiscardedTestCaseException e) {
            logger.warn("Auxiliary method {} not inlined: {}", signature, e.getMessage());
            return InliningResult.NOT_INLINED;
        } finally {
            context.inliningStack().pop();
        }
        // With a selection, every statement of the copy of the body, once normalized, records the helper it comes from
        // (the census reads it, the normalized file does not show it). The bindings of the parameters are not marked:
        // their values are the arguments of the call, written by the caller (a lambda passed to the helper is the text
        // of the caller, not of the helper)
        if (context.config().selection() != null) {
            for (Statement statement : inlinedBlock.getStatements()) {
                if (inlinedCall.get().bindings().stream().noneMatch(binding -> binding == statement)) {
                    OracleOrigins.mark(statement, signature);
                }
            }
        }
        new ArrayList<>(inlinedBlock.getStatements()).forEach(currentBlockStmt::addStatement);
        return new InliningResult(true, thrownedException);
    }

    /**
     * Renames the variables declared within a block of a try statement flattened into the enclosing block, if their
     * names are names of fields of the test class: within the enclosing block they would hide the fields to the
     * statements that follow. The variables of the test case have unique names
     * ({@link JavaParserUtils#normalizeVariableNames}), and the variables of the inlined auxiliary methods are named
     * after them ({@link AuxiliaryMethodInliner}), so only the fields can be hidden.
     *
     * @param block the block to flatten
     * @param context the state of the normalization of the test case
     */
    private static void renameVariablesHidingFields(BlockStmt block, NormalizationContext context) {
        // The keys are compared by reference: distinct declarations with the same content are equal for JavaParser
        Map<VariableDeclarator, String> variablesToRename = new IdentityHashMap<>();
        // The variables are assigned within the block that declares them (the field with the same name can be assigned
        // anywhere in the test case)
        Set<String> assignedVariables = JavaParserUtils.getAssignedVariableNames(block);
        for (VariableDeclarationExpr declaration : new VariableDeclarationExprVisitor().visit(block)) {
            for (VariableDeclarator variable : declaration.getVariables()) {
                if (context.fieldNames().contains(variable.getNameAsString())) {
                    String newName = context.variableNames().allocate(variable.getNameAsString());
                    variablesToRename.put(variable, newName);
                    // A reassigned variable keeps needing a final copy when captured by a lambda expression
                    if (assignedVariables.contains(variable.getNameAsString())) {
                        context.reassignedVariables().add(newName);
                    }
                }
            }
        }
        JavaParserUtils.replaceVariables(block, variablesToRename);
    }

    /**
     * Get the number of assertions in the list of statements.
     *
     * @param statements the list of statements
     * @return the number of assertions
     */
    static int getNumberOfAssertions(List<Statement> statements) {
        int assertionCounter = 0;
        for (Statement statement : statements) {
            MethodCallExprVisitor methodCallExprCollector = new MethodCallExprVisitor();
            List<MethodCallExpr> methodCallExprs = methodCallExprCollector.visit(statement);
            for(MethodCallExpr methodCallExpr : methodCallExprs) {
                if (JUnitAssertionType.isJUnitAssertion(methodCallExpr.getNameAsString())) {
                    assertionCounter++;
                } else {
                    // TODO: Check if the statement is a method call expression that refers to an auxiliary method
                    //       (defined or inherited) with assertions
                }
            }
            AssertStmtVisitor assertStmtCollector = new AssertStmtVisitor();
            List<AssertStmt> assertStmts = assertStmtCollector.visit(statement);
            assertionCounter += assertStmts.size();
        }
        return assertionCounter;
    }

    private static HashMap<String,Integer> getAssertionsDistribution(List<Statement> statements) {
        HashMap<String, Integer> assertionDistribution = new HashMap<>();
        for (JUnitAssertionType assertionType : JUnitAssertionType.values()) {
            assertionDistribution.put(assertionType.getAssertionMethodName(), 0);
        }

        for (Statement statement : statements) {
            MethodCallExprVisitor methodCallExprCollector = new MethodCallExprVisitor();
            List<MethodCallExpr> methodCallExprs = methodCallExprCollector.visit(statement);
            for(MethodCallExpr methodCallExpr : methodCallExprs) {
                if (JUnitAssertionType.isJUnitAssertion(methodCallExpr.getNameAsString())) {
                    assertionDistribution.put(methodCallExpr.getNameAsString(), assertionDistribution.get(methodCallExpr.getNameAsString()) + 1);
                } else {
                    // TODO: Check if the statement is a method call expression that refers to an auxiliary method
                    //       (defined or inherited) with assertions
                }
            }
            AssertStmtVisitor assertStmtCollector = new AssertStmtVisitor();
            List<AssertStmt> assertStmts = assertStmtCollector.visit(statement);
            assertionDistribution.merge("assert", assertStmts.size(), Integer::sum);
        }
        return assertionDistribution;
    }

    /**
     * Flatten a try statement into a block statement. If a catch clause is present, it is converted into an assertThrows
     * statement. The statements within the catch block are added to the flat try block. If a finally block is present,
     * the statements within it are added to the flat try block.
     *
     * Precondition: the shape of the try statement is supported ({@link TryStatementClassifier}): it has no catch
     * clauses, or it is an expected exception (a single catch clause, and a call followed by {@code fail()} at the end
     * of the try block).
     *
     * @param tryStmt the try statement to flatten
     * @param context the state of the normalization of the test case
     * @return try/catch/finally blocks as a flat block of statements
     */
    private static BlockStmt flatTryStmt(TryStmt tryStmt, NormalizationContext context) throws IllegalStateException {
        // Define the flat block of statements (initially empty)
        BlockStmt flatTryStmtBlock = new BlockStmt();
        // Collect all the statements to insert within the final flat block
        List<Statement> statements = new ArrayList<>();
        // Check if the try statement contains a catch clause, in which case collect the statements within it
        if (tryStmt.getCatchClauses().size() == 1) {
            // Add the resources of the try statement (if any) to the flat version of the block
            statements.addAll(flatResources(tryStmt, context));
            // Rename the local variables of the try block that would hide a field, before the failing call is copied
            // into the assertThrows (the resources are renamed by flatResources)
            renameVariablesHidingFields(tryStmt.getTryBlock(), context);
            int tryStmtsSize = tryStmt.getTryBlock().getStatements().size();
            // Convert catch clause into an assertThrows statement
            MethodCallExpr assertThrowsCall = generateAssertThrowsFromTryStmt(context.junitVersion(), tryStmt);
            // Get the exception class expression and the lambda expression with the failing call from the
            // assertThrows (their position depends on the JUnit version and on the presence of a message)
            NodeList<Expression> assertThrowsArguments = assertThrowsCall.getArguments();
            ClassExpr exceptionClassExpr = assertThrowsArguments.stream()
                    .filter(Expression::isClassExpr)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No exception class found in " + assertThrowsCall))
                    .asClassExpr();
            Expression failingExpr = assertThrowsArguments.stream()
                    .filter(Expression::isLambdaExpr)
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No lambda expression found in " + assertThrowsCall));
            // The final copies of the variables reassigned within the test case are defined before the failing call
            tryStmt.getTryBlock().getStatements().addAll(tryStmtsSize - 2,
                    finalCopiesOfReassignedVariables(TryStatementClassifier.getFailingExpression(tryStmt).orElseThrow(), failingExpr, context));
            // Add the list of statements from the try block
            statements.addAll(tryStmt.getTryBlock().getStatements());
            // Remove the method now called in the assertThrows assertion
            statements.remove(statements.size() - 2);
            // Remove the fail() method call at the end of the try block
            statements.remove(statements.size() - 1);
            Parameter catchExceptionParam = tryStmt.getCatchClauses().get(0).getParameter();
            BlockStmt catchBlockStmt = tryStmt.getCatchClauses().get(0).getBody();
            String newExceptionParamName = catchExceptionParam.getNameAsString();
            // The exception thrown is assigned to a variable only if the catch block uses it (for example to check
            // its message): the names of the variables are unique within the test case
            if (catchBlockStmt.findAll(NameExpr.class, nameExpr -> nameExpr.getNameAsString().equals(catchExceptionParam.getNameAsString())).isEmpty()) {
                statements.add(new ExpressionStmt(assertThrowsCall));
            } else {
                // If the variable of the exception would hide a field within the main block, rename it
                if (context.fieldNames().contains(newExceptionParamName)) {
                    newExceptionParamName = context.variableNames().allocate(newExceptionParamName);
                    Map<Parameter,String>  paramMapping = new IdentityHashMap<>();
                    paramMapping.put(catchExceptionParam, newExceptionParamName);
                    JavaParserUtils.replaceParameters(catchBlockStmt, paramMapping);
                }
                // Define a variable to store the exception returned by the assertThrows
                VariableDeclarator exceptionVarDecl = new VariableDeclarator(
                        new ClassOrInterfaceType(null, exceptionClassExpr.getTypeAsString()),
                        newExceptionParamName,
                        assertThrowsCall
                );
                statements.add(new ExpressionStmt(new VariableDeclarationExpr(exceptionVarDecl)));
            }
            // Rename the local variables of the catch block that would hide a field
            renameVariablesHidingFields(catchBlockStmt, context);
            // Add the statements from the catch block to the flat main block
            statements.addAll(catchBlockStmt.getStatements());
        } else if (tryStmt.getCatchClauses().isEmpty()) {
            // A try statement without catch clauses (try-with-resources or try/finally) is flattened as it is: the
            // resources, then the statements of the try block
            statements.addAll(flatResources(tryStmt, context));
            // Rename the local variables of the try block that would hide a field
            renameVariablesHidingFields(tryStmt.getTryBlock(), context);
            statements.addAll(tryStmt.getTryBlock().getStatements());
        }
        // Check if the try statement contains a finally block, in which case collect the statements within it
        Optional<BlockStmt> finallyBlockStmt = tryStmt.getFinallyBlock();
        if (finallyBlockStmt.isPresent()) {
            // Rename the local variables of the finally block that would hide a field
            renameVariablesHidingFields(finallyBlockStmt.get(), context);
            // Add the statements from the finally block to the main block
            statements.addAll(finallyBlockStmt.get().getStatements());
        }

        // Iterate over the statements in the try block
        for (Statement statement : statements) {
            // Add the statement to the flat try block
            flatTryStmtBlock.addStatement(statement);
        }
        // Return the flat try block
        return flatTryStmtBlock;
    }

    /**
     * Normalizes an assertion whose lambda expression is a block of statements ({@link AssertionLambdaBlockClassifier}),
     * according to its outcome:
     * <ul>
     *     <li>{@code MOVE_TO_PREFIX}: the statements before the last one are normalized and added to the current block,
     *     followed by the final copies of the reassigned variables captured by the lambda expression, and by the
     *     assertion with only the call of the last statement within the lambda expression
     *     ({@code a(); assertThrows(E.class, () -> b());}); a block of one statement only becomes an expression
     *     ({@code assertThrows(E.class, () -> { b(); })} becomes {@code assertThrows(E.class, () -> b())});</li>
     *     <li>{@code UNWRAP}: the statements of the block are normalized and added to the current block, in place of the
     *     {@code assertDoesNotThrow};</li>
     *     <li>{@code SKIP}: the assertion is added unchanged (it produces no datapoint: the split does not make it a
     *     split point).</li>
     * </ul>
     * The variables declared within the block that would hide a field are renamed first, since they are visible to the
     * statements that follow the assertion once moved (the names of the variables are unique within the test case).
     *
     * @param lambdaBlock the assertion with its lambda block, attached to the compilation unit
     * @param currentBlockStmt the reference block of statements
     * @param context the state of the normalization of the test case
     * @return {@code true} if an exception has been thrown during the normalization of the moved statements
     */
    private static boolean normalizeAssertionLambdaBlock(AssertionLambdaBlockClassifier.AssertionLambdaBlock lambdaBlock, BlockStmt currentBlockStmt, NormalizationContext context) {
        AssertionLambdaBlockClassifier.Outcome outcome = AssertionLambdaBlockClassifier.outcome(lambdaBlock, context.config().assertionLambdaBlocksStrategy());
        if (outcome == AssertionLambdaBlockClassifier.Outcome.SKIP) {
            context.assertionLambdaBlocks().merge("skipped-" + lambdaBlock.shape().getKey(), 1, Integer::sum);
            currentBlockStmt.addStatement(lambdaBlock.statement());
            return false;
        }
        renameVariablesHidingFields(lambdaBlock.block(), context);
        List<Statement> statements = new ArrayList<>(lambdaBlock.block().getStatements());
        // The comment of the assertion introduces the statements of its block: it moves to the first of them, unless
        // that one has its own comment, or it stays within the assertion (a block of one call: nothing moves)
        Optional<Comment> comment = lambdaBlock.statement().getComment();
        boolean nothingMoves = outcome == AssertionLambdaBlockClassifier.Outcome.MOVE_TO_PREFIX && statements.size() == 1;
        boolean commentMoved = comment.isPresent() && statements.get(0).getComment().isEmpty() && !nothingMoves;
        if (commentMoved) {
            statements.get(0).setComment(comment.get().clone());
        }
        boolean thrownedException;
        if (outcome == AssertionLambdaBlockClassifier.Outcome.UNWRAP) {
            thrownedException = parseNormalizeTestStatementsBlock(statements, currentBlockStmt, context);
            context.assertionLambdaBlocks().merge("unwrapped", 1, Integer::sum);
        } else {
            // The call of the last statement is copied into the lambda expression of a copy of the assertion, with the
            // final copies of the reassigned variables it uses
            Expression lastCall = AssertionLambdaBlockClassifier.lastCall(lambdaBlock);
            Expression lambdaBody = lastCall.clone();
            List<Statement> finalCopies = finalCopiesOfReassignedVariables(lastCall, lambdaBody, context);
            Statement assertion = lambdaBlock.statement().clone();
            AssertionLambdaBlockClassifier.find(assertion).orElseThrow().lambda().setBody(new ExpressionStmt(lambdaBody));
            if (commentMoved) {
                assertion.removeComment();
            }
            thrownedException = parseNormalizeTestStatementsBlock(statements.subList(0, statements.size() - 1), currentBlockStmt, context);
            finalCopies.forEach(currentBlockStmt::addStatement);
            currentBlockStmt.addStatement(assertion);
            if (statements.size() == 1) {
                // A block of one statement: nothing moves, the lambda expression is only written as an expression
                // (Step 29), so no checked exception leaves the lambda
                context.assertionLambdaBlocks().merge("expression-lambda", 1, Integer::sum);
                return thrownedException;
            }
            context.assertionLambdaBlocks().merge("moved-to-prefix", 1, Integer::sum);
        }
        context.statementsLeftALambda().set(true);
        return thrownedException;
    }

    /**
     * Adds {@code throws Exception} to a test case, unless it already declares {@code Exception} or {@code Throwable}.
     */
    private static void declareThrowsException(MethodDeclaration testCase) {
        boolean declared = testCase.getThrownExceptions().stream()
                .map(thrownException -> thrownException.asString().replaceFirst("^java\\.lang\\.", ""))
                .anyMatch(name -> name.equals("Exception") || name.equals("Throwable"));
        if (!declared) {
            testCase.addThrownException(new ClassOrInterfaceType(null, "Exception"));
        }
    }

    /**
     * Defines the final copies of the variables captured by a lambda expression: a local variable reassigned within
     * the test case gets a final copy (`final int finalI = i;`), used within the lambda expression; the other variables
     * and the fields are captured as they are. The variables are resolved on the original expression, still attached
     * to the compilation unit, and renamed in its copy within the lambda expression (the two expressions have the same
     * structure, so their name expressions are found in the same order).
     *
     * @param originalExpr the original expression, attached to the compilation unit
     * @param lambdaExpr the copy of the expression within the lambda expression, whose variables are renamed
     * @param context the state of the normalization of the test case
     * @return the declarations of the final copies, to add before the lambda expression
     */
    private static List<Statement> finalCopiesOfReassignedVariables(Expression originalExpr, Expression lambdaExpr, NormalizationContext context) {
        List<NameExpr> originalNameExprs = originalExpr.findAll(NameExpr.class);
        List<NameExpr> lambdaNameExprs = lambdaExpr.findAll(NameExpr.class);
        List<Statement> declarations = new ArrayList<>();
        // The final copies already defined, for the variables used more than once in the expression (the names of the
        // variables are unique within the test case)
        Map<String, String> finalCopies = new HashMap<>();
        for (int i = 0; i < originalNameExprs.size(); i++) {
            NameExpr nameExpr = originalNameExprs.get(i);
            String name = nameExpr.getNameAsString();
            if (!context.reassignedVariables().contains(name)) {
                continue;
            }
            if (!finalCopies.containsKey(name)) {
                Optional<com.github.javaparser.ast.type.Type> type = declaredTypeOfLocalVariable(nameExpr);
                if (type.isEmpty()) {
                    // A field, or a name that is not a variable
                    continue;
                }
                String finalName = context.variableNames().allocate("final" + Character.toUpperCase(name.charAt(0)) + name.substring(1));
                VariableDeclarationExpr finalVarDeclExpr = new VariableDeclarationExpr(new VariableDeclarator(type.get(), finalName, new NameExpr(name)));
                finalVarDeclExpr.addModifier(Modifier.Keyword.FINAL);
                declarations.add(new ExpressionStmt(finalVarDeclExpr));
                finalCopies.put(name, finalName);
            }
            lambdaNameExprs.get(i).setName(finalCopies.get(name));
        }
        return declarations;
    }

    /**
     * Returns the declared type of the local variable (or parameter) a name refers to: {@code var} if the type is not
     * written (the parameter of a lambda expression). Returns an empty optional if the name refers to a field, or is
     * not resolved.
     *
     * @param nameExpr the name of the variable
     * @return the declared type of the variable
     */
    private static Optional<com.github.javaparser.ast.type.Type> declaredTypeOfLocalVariable(NameExpr nameExpr) {
        ResolvedValueDeclaration declaration;
        try {
            declaration = nameExpr.resolve();
        } catch (RuntimeException e) {
            logger.warn("Variable {} not resolved: it gets no final copy.", nameExpr);
            return Optional.empty();
        }
        if (declaration.isField()) {
            return Optional.empty();
        }
        return declaration.toAst()
                .flatMap(node -> {
                    if (node instanceof Parameter parameter) {
                        return Optional.of(parameter.isVarArgs() ? new ArrayType(parameter.getType().clone()) : parameter.getType().clone());
                    } else if (node instanceof VariableDeclarator variable) {
                        return Optional.of(variable.getType().clone());
                    } else if (node instanceof VariableDeclarationExpr declarationExpr) {
                        return declarationExpr.getVariables().stream()
                                .filter(variable -> variable.getNameAsString().equals(nameExpr.getNameAsString()))
                                .findFirst()
                                .map(variable -> variable.getType().clone());
                    }
                    return Optional.<com.github.javaparser.ast.type.Type>empty();
                })
                .map(type -> type.isUnknownType() ? new VarType() : type);
    }

    /**
     * Collects the resources of a try statement as statements of the flat version of the block. The variables declared
     * as resources are renamed if they would hide a field within the main block (together with their usages within
     * the try block). A resource that refers to a variable already declared (for example {@code try (in) {...}})
     * does not declare anything and is not collected.
     *
     * @param tryStmt the try statement to flatten
     * @param context the state of the normalization of the test case
     * @return the list of statements declaring the resources
     */
    private static List<Statement> flatResources(TryStmt tryStmt, NormalizationContext context) {
        List<Statement> statements = new ArrayList<>();
        for (Expression expr: tryStmt.getResources()) {
            if (expr.isVariableDeclarationExpr()) {
                Map<VariableDeclarator,String> resourcesVarMapping = new IdentityHashMap<>();
                for (VariableDeclarator var : expr.asVariableDeclarationExpr().getVariables()) {
                    if (context.fieldNames().contains(var.getNameAsString())) {
                        resourcesVarMapping.put(var, context.variableNames().allocate(var.getNameAsString()));
                    }
                }
                // Replace any occurrence of the old name with the new one within the old try block
                JavaParserUtils.replaceVariables(tryStmt.getTryBlock(), resourcesVarMapping);
                // Add the resource to the flat version of the block
                statements.add(new ExpressionStmt(expr));
            }
        }
        return statements;
    }

    /**
     * Generate an assertThrows method call expression from a try statement. The assertThrows is created using the exception
     * class from the catch clause and the last method call in the try block preceding the fail() method. If the fail() method
     * contains a message, it is set as the message of the assertThrows statement.
     *
     * Precondition: the try statement is an expected exception ({@link TryStatementShape#EXPECTED_EXCEPTION}).
     *
     * @param junitVersion the version of JUnit used in the test class
     * @param tryStmt the try statement to generate the assertThrows method call expression from
     * @return the assertThrows method call expression
     */
    private static MethodCallExpr generateAssertThrowsFromTryStmt(JUnitVersion junitVersion, TryStmt tryStmt) {
        // Get catch clause
        CatchClause catchClause = tryStmt.getCatchClauses().get(0);
        // Get the exception class from the catch clause
        com.github.javaparser.ast.type.Type exceptionClass = catchClause.getParameter().getType();
        // The last call before the `fail()`, that must throw the exception (if the expected exception is not thrown,
        // the `fail()` makes the test fail)
        Expression lastMethodCall = TryStatementClassifier.getFailingExpression(tryStmt)
                .orElseThrow(() -> new IllegalStateException("No failing call found before fail() in " + tryStmt.getTryBlock()));
        // The `fail()` method call, the last statement of the try block
        List<Statement> statements = tryStmt.getTryBlock().getStatements();
        MethodCallExpr failMethodCall = statements.get(statements.size() - 1).asExpressionStmt().getExpression().asMethodCallExpr();
        String failMessage = "";
        // Check if the fail method has a comment. If so, use it as the fail message in the new `assertThrow` statement
        if (failMethodCall.getArguments().size() > 0) {
            if (failMethodCall.getArguments().get(0).isStringLiteralExpr()) {
                // The replaceAll method is used to escape double quotes in the fail message (not escaped by the asString() method)
                failMessage = failMethodCall.getArguments().get(0).asStringLiteralExpr().asString().replaceAll("\"", "\\\\\"");
            }
        }
        // The lambda expression contains a copy of the failing call: the original call stays in the try block,
        // attached to the compilation unit, so that its symbols can still be resolved
        LambdaExpr lambdaExpr = new LambdaExpr(new NodeList<>(), new ExpressionStmt(lastMethodCall.clone()), true);
        // Create the assertThrows statement
        MethodCallExpr assertThrowsCall = new MethodCallExpr(JUnitAssertionType.ASSERT_THROWS.getAssertionMethodName());
        // Add the arguments to the assertThrows statement (exception class and last method call)
        NodeList<Expression> arguments = new NodeList<>();
        arguments.add(new ClassExpr(exceptionClass));
        arguments.add(lambdaExpr);
        if (!failMessage.isEmpty()) {
            if (junitVersion == JUnitVersion.JUNIT4) {
                arguments.addFirst(new StringLiteralExpr(failMessage));
            } else if (junitVersion == JUnitVersion.JUNIT5) {
                arguments.add(new StringLiteralExpr(failMessage));
            }
        }
        assertThrowsCall.setArguments(arguments);
        return assertThrowsCall;
    }

    /**
     * Process the test class of a given repository to generate all the oracles datapoints {@link TestClazzDatapoints}
     * from its test cases.
     *
     * @param config the configuration of the oracles dataset
     * @param testFilePath the path to the test class to process
     * @param sourceFilePath the path to the corresponding source file, if available
     * @param repoRootPath the path to the root of the repository
     * @return the list of oracle datapoints generated from the test cases of the test class and a hashmap containing
     * the logs of the errors encountered when processing each test cases (which invoked methods cannot be processed
     * in each test case of the test class)
     */
    public static Pair<TestClazzDatapoints<OracleDatapoint>, HashMap<String, HashMap<String, List<String>>>> processSplitTestClass(
            OraclesDatasetConfig config,
            Path testFilePath,
            Path testPrefixFilePath,
            Path sourceFilePath,
            Path repoRootPath
    ) {
        // Create a list to store the oracle datapoints
        List<OracleDatapoint> oracleDatapoints = new ArrayList<>();
        // Create a map to store the processing errors of the test cases (which invoked methods cannot be processed in
        // each test case of the test class)
        HashMap<String, HashMap<String, List<String>>> testsProcessingErrors = new HashMap<>();
        // Instantiate a TestClazzDatapoints builder
        TestClazzDatapointsBuilder<OracleDatapoint> testClassOracleDatapointsBuilder = new TestClazzDatapointsBuilder();
        // Process the test class and generate the corresponding oracles datapoints
        try {
            // Parse the test class and focal classes
            CompilationUnit cuTestClass = JavaParserUtils.getCompilationUnit(testFilePath);
            CompilationUnit cuFocalClass = JavaParserUtils.getCompilationUnit(sourceFilePath);
            // Get the primary type of the test and focal classes
            TypeDeclaration testClass = cuTestClass.getPrimaryType().orElseThrow(() -> new IllegalStateException("Primary type not found in test class: " + testFilePath));
            TypeDeclaration focalClass = cuFocalClass.getPrimaryType().orElseThrow(() -> new IllegalStateException("Primary type not found in focal class: " + sourceFilePath));
            // Get junit version used in the test class
            JUnitVersion junitVersion = TestUtils.getJunitVersion(cuTestClass.getImports());
            // Get the path of the source directory of the repository
            Path repoSourcePath = Path.of(sourceFilePath.toString().replace(FilesUtils.getFQNPath((String) focalClass.getFullyQualifiedName().get()).toString(), ""));
            // Distribute the methods of the class according to their meaning (auxiliary, setup & tear down, test cases)
            Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> distributedMethods = distributeMethods(testClass.getMethods());
            // Set the list of all the test cases defined in the given test class
            List<MethodDeclaration> testCases = distributedMethods.getValue0();
            // Set the list of all the setup & tear down methods defined in the given test class
            HashMap<String, MethodDeclaration> setupTearDownMethods = distributedMethods.getValue1();
            // Set the list of all the auxiliary methods defined in the given test class
            HashMap<String, MethodDeclaration> auxiliaryMethods = distributedMethods.getValue2();
            // Process test class
            TestClazz testClassTracto = processTestClass(testClass, testFilePath, testPrefixFilePath, repoRootPath, distributedMethods);
            // Process focal class
            Clazz focalClazz = processFocalClass(focalClass, sourceFilePath, repoRootPath);
            // The methods and constructors of the class (and of the types nested in it) whose bodies are hidden in the
            // invoked methods of a test prefix (design item 25), judged before the loop below removes the target of each
            // test case from this tree
            Set<CallableDeclaration<?>> hiddenBodies = hiddenBodies(testClass);
            testClassOracleDatapointsBuilder.setJunitVersion(junitVersion.getVersion());
            testClassOracleDatapointsBuilder.setTestClass(testClassTracto);
            testClassOracleDatapointsBuilder.setFocalClass(focalClazz);
            // Process test cases
            for (MethodDeclaration testCase : testCases) {
                // A failure while processing a split test case drops only its datapoint
                try {
                    List<AnnotationExpr> annotations = testCase.getAnnotations();
                    // Check if the test case is annotated with @Ignore
                    boolean isIgnore = false;
                    for (AnnotationExpr annotation : annotations) {
                        if (annotation.getName().getIdentifier().equals("Ignore") || annotation.getName().getIdentifier().equals("Disabled")) {
                            isIgnore = true;
                        }
                    }
                    // If the test case is annotated with @Ignore, skip it
                    if (isIgnore) {
                        continue;
                    }

                    Statement tgtStatement;
                    if (config.splitStrategy() == SplitStrategyType.ASSERTION) {
                        // Get the assertion statement in the test case
                        Optional<Statement> lastAssertion = JavaParserUtils.getLastAssertionInMethodDeclaration(testCase);
                        if (lastAssertion.isEmpty()) {
                            logger.error("No assertion found in test case: " + testCase.getNameAsString());
                            continue;
                        }
                        tgtStatement = lastAssertion.get();
                    } else {
                        tgtStatement = JavaParserUtils.getLastStatementInMethodDeclaration(testCase);
                    }

                    // Remove all comments from the target statement
                    tgtStatement.getAllContainedComments().forEach(Node::remove);
                    tgtStatement.getOrphanComments().forEach(Node::remove);
                    tgtStatement.getComment().ifPresent(Node::remove);

                    String target = config.noAssertionTarget();
                    // The declaration of the variable assigned with the target assertion, if any
                    Assignment assignment = null;

                    if (config.targetStrategy() == TargetStrategyType.ASSERTION) {
                        // An assigned assertion (`Exception e = assertThrows(...)`): the target is the assertion only,
                        // the declaration is kept apart and added back after the generation (Step 27)
                        Optional<AssignedAssertions.Split> assigned = AssignedAssertions.split(tgtStatement);
                        Statement tgtAssertion = assigned.map(AssignedAssertions.Split::assertion).orElse(tgtStatement);
                        if (config.splitStrategy() == SplitStrategyType.ASSERTION) {
                            // A `fail(...)` is a target like any other assertion
                            target = printTarget(tgtAssertion);
                            assignment = assigned.map(AssignedAssertions.Split::assignment).orElse(null);
                        } else if (config.splitStrategy() == SplitStrategyType.STATEMENT) {
                            Optional<Statement> lastAssertion = JavaParserUtils.getLastAssertionInMethodDeclaration(testCase);
                            if (lastAssertion.isPresent()) {
                                if (lastAssertion.get().equals(tgtStatement)) {
                                    target = printTarget(tgtAssertion);
                                    assignment = assigned.map(AssignedAssertions.Split::assignment).orElse(null);
                                }
                            }
                        }
                    } else if (config.targetStrategy() == TargetStrategyType.STATEMENT) {
                        target = tgtStatement.toString();
                    }
                    // Get the parent block statement of the target statement
                    Node parentNode = tgtStatement.getParentNode().orElseThrow(() -> new IllegalStateException("Parent statement not found"));
                    if (config.splitStrategy() == SplitStrategyType.ASSERTION && config.targetStrategy() == TargetStrategyType.ASSERTION) {
                        if (!(config.assertionStrategy() == AssertionStrategyType.KEEP)) {
                            // Remove target statement from the test case
                            tgtStatement.remove();
                        }
                    } else if (config.splitStrategy() == SplitStrategyType.STATEMENT && config.targetStrategy() == TargetStrategyType.STATEMENT) {
                        if (!(config.statementStrategy() == StatementStrategyType.KEEP)) {
                            // Remove target statement from the test case
                            tgtStatement.remove();
                        }
                        // TODO: MANAGE CONDITIONS
                    } else if (config.splitStrategy() == SplitStrategyType.STATEMENT && config.targetStrategy() == TargetStrategyType.ASSERTION) {
                        if (!(config.assertionStrategy() == AssertionStrategyType.KEEP)) {
                            // Remove target statement from the test case
                            tgtStatement.remove();
                        }
                    }
                    Pair<Callable,List<Callable>> invokedMethodsPair = processInvokedMethods(repoSourcePath, focalClass, testClass, testCase, testsProcessingErrors, config, hiddenBodies);
                    if (config.splitStrategy() == SplitStrategyType.ASSERTION && config.assertionStrategy() == AssertionStrategyType.MASK) {
                        // Mask the target statement
                        if (parentNode instanceof BlockStmt) {
                            parentNode.addOrphanComment(new BlockComment(config.mask()));
                        } else {
                            if (tgtStatement instanceof BlockStmt) {
                                tgtStatement.addOrphanComment(new BlockComment(config.mask()));
                            }
                        }
                    }
                    if (config.splitStrategy() == SplitStrategyType.STATEMENT && config.targetStrategy() == TargetStrategyType.STATEMENT && config.statementStrategy() == StatementStrategyType.MASK) {
                        // Mask the target statement
                        if (parentNode instanceof BlockStmt) {
                            parentNode.addOrphanComment(new BlockComment(config.mask()));
                        } else {
                            if (tgtStatement instanceof BlockStmt) {
                                tgtStatement.addOrphanComment(new BlockComment(config.mask()));
                            }
                        }
                    } else if (config.splitStrategy() == SplitStrategyType.STATEMENT && config.targetStrategy() == TargetStrategyType.ASSERTION && config.assertionStrategy() == AssertionStrategyType.MASK) {
                        if (parentNode instanceof BlockStmt) {
                            parentNode.addOrphanComment(new BlockComment(config.mask()));
                        } else {
                            if (tgtStatement instanceof BlockStmt) {
                                tgtStatement.addOrphanComment(new BlockComment(config.mask()));
                            }
                        }
                    }
                    // TODO: Focal method excluded from the analysis for the moment
                    Callable focalMethodTracto = invokedMethodsPair.getValue0();
                    List<Callable> invokedMethods = invokedMethodsPair.getValue1();
                    Callable testPrefix = processCallable(testClass, testCase, invokedMethods);
                    // TODO: Check id the last statement in the test case is an assertion or not
                    // Removed any occurrence of `Assert.` in the body of the method (not useful for the oracle generation)
                    oracleDatapoints.add(new OracleDatapoint(testPrefix, target, assignment));
                } catch (RuntimeException | StackOverflowError e) {
                    String message = "Error processing split test case " + testCase.getNameAsString() + ": " + (e.getMessage() != null ? e.getMessage() : e.toString());
                    logger.error(message);
                    String testClassName = testClass.getFullyQualifiedName().orElse(testClass.getNameAsString()).toString();
                    testsProcessingErrors.computeIfAbsent(testClassName, k -> new HashMap<>())
                            .computeIfAbsent(testCase.getNameAsString(), k -> new ArrayList<>())
                            .add(message);
                }
            }
        } catch (IOException e) {
            logger.error("Error reading file: " + testFilePath);
        } catch (IllegalStateException e) {
            logger.error(e.getMessage());
            TestClazzDatapoints<OracleDatapoint> testClassOracleDatapoints = testClassOracleDatapointsBuilder.build();
            if (testClassOracleDatapoints.testClass() == null || testClassOracleDatapoints.focalClass() == null || testClassOracleDatapoints.junitVersion() == null) {
                throw new IllegalStateException("Test class or focal class null when building the object to collect the datapoints: " + testFilePath);
            }
        }
        // Set the list of oracle datapoints generated from the test cases of the test class
        testClassOracleDatapointsBuilder.setDatapoints(oracleDatapoints);
        return new Pair<>(testClassOracleDatapointsBuilder.build(), testsProcessingErrors);
    }

    /**
     * Extract the information about the fields defined in the type declaration (class) passed as input.
     * @param typeDeclaration the type declaration (class) to analyze
     * @return the list of {@link Field}, providing information about each field defined in the compilation unit
     */
    private static List<Field> processFieldsFromTypeDeclaration(TypeDeclaration typeDeclaration) {
        return processFieldsFromTypeDeclaration(typeDeclaration, false);
    }

    /**
     * Extract the information about the fields defined in the type declaration (class) passed as input.
     * @param typeDeclaration the type declaration (class) to analyze
     * @param contextualInfo if {@code true}, the method will collect a limited information about the fields, the only
     *                       necessary for the prompt used to train the model or at inference time.
     * @return the list of {@link Field}, providing information about each field defined in the compilation unit
     */
    private static List<Field> processFieldsFromTypeDeclaration(TypeDeclaration typeDeclaration, boolean contextualInfo) {
        List<Field> fields = new ArrayList<>();
        FieldBuilder fieldBuilder = new FieldBuilder();

        FieldDeclarationVisitor fieldDeclarationCollector = new FieldDeclarationVisitor();
        List<FieldDeclaration> fieldDeclarations = fieldDeclarationCollector.visit(typeDeclaration);

        for (FieldDeclaration fieldDeclaration : fieldDeclarations) {
            // Get field modifiers
            List<String> modifiers = JavaParserUtils.getModifiersAsStrings(fieldDeclaration.getModifiers());
            // Analyze the single varibles within the given field declaration
            List<VariableDeclarator> variables = fieldDeclaration.getVariables();
            for (VariableDeclarator variable : variables) {
                // Set identifier
                fieldBuilder.setIdentifier(variable.getNameAsString());
                // Set signature
                String signature = JavaParserUtils.getSignatureFromVariableDeclarator(modifiers, variable);
                fieldBuilder.setSignature(signature);
                // Set declarator
                fieldBuilder.setDeclarator(variable.toString());
                // Set field modifiers
                fieldBuilder.setModifiers(modifiers);
                // Analyze the type of the variable
                com.github.javaparser.ast.type.Type varType = variable.getType();
                Type type = !contextualInfo ? processType(typeDeclaration, varType, 0) : null;
                fieldBuilder.setType(type);
                fields.add(fieldBuilder.build());
                fieldBuilder.reset();
            }
        }
        return fields;
    }

    /**
     * Handle a type (that can be primitive, reference or void) and generate the corresponding {@link Type}.
     * @param typeDeclaration the type declaration (class) to support the analysis of a type, (if reference type)
     * @param type the type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the type
     */
    private static Type processType(TypeDeclaration typeDeclaration, com.github.javaparser.ast.type.Type type, int arrayLevel) {
        if (type.isPrimitiveType()) {
            return processPrimitiveType(type.asPrimitiveType(), arrayLevel);
        } else if (type.isArrayType()) {
            com.github.javaparser.ast.type.Type arrayType = type.asArrayType().getComponentType();
            return processType(typeDeclaration, arrayType, arrayLevel + 1);
        } else if (type.isTypeParameter()) {
            return processTypeParameter(typeDeclaration, type.asTypeParameter(), arrayLevel);
        } else if ((typeDeclaration.isClassOrInterfaceDeclaration() && typeDeclaration.asClassOrInterfaceDeclaration().getTypeParameters().stream().anyMatch(t -> t.getNameAsString().equals(type.toString())))) {
            TypeParameter typeParameter = typeDeclaration.asClassOrInterfaceDeclaration().getTypeParameters().stream()
                    .filter(t -> t.getNameAsString().equals(type.toString()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Type parameter not found: " + type.toString()));
            return processTypeParameter(typeDeclaration, typeParameter, arrayLevel);
        } else if (type.isReferenceType()) {
            return processReferenceType(typeDeclaration, type.asReferenceType(), arrayLevel);
        } else if (type.isVoidType()) {
            return processVoidType(type.asVoidType());
        }
        // TODO: Handle other types (like ClassOrInterfaceType, etc.)
        throw new RuntimeException("Type not supported: " + type.toString());
    }

    /**
     * Handle a type (that can be primitive, reference or void) and generate the corresponding {@link Type}.
     * The method is invoked when a constructor or a method cannot be resolved with a callable declaration, for example
     * when it refers to a class of an external library, whose source code is not accessible (only the bytecode is available).
     * Therefore, only the {@link ResolvedType} is available.
     *
     * @param type the type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the type
     */
    private static Type processType(ResolvedType type, int arrayLevel) {
        if (type.isPrimitive()) {
            return processPrimitiveType(type.asPrimitive(), arrayLevel);
        } else if (type.isArray()) {
            ResolvedType arrayType = type.asArrayType().getComponentType();
            return processType(arrayType, arrayLevel + 1);
        } else if (type.isReferenceType()) {
            return processReferenceType(type.asReferenceType(), arrayLevel);
        } else if (type.isTypeVariable()) {
            return processTypeVariable(type.asTypeVariable(), arrayLevel);
        } else if (type.isVoid()) {
            return processVoidType(type);
        }
        // TODO: Handle other types (like ResolvedClassDeclaration, etc.)
        throw new RuntimeException("Type not supported: " + type.toString());
    }

    /**
     * Process the primitive type and generate the corresponding {@link Type} object.
     *
     * @param primitiveType the primitive type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the primitive type
     */
    private static Type processPrimitiveType(PrimitiveType primitiveType, int arrayLevel) {
        // Instantiate a type builder to build a Type object from the primitive type
        TypeBuilder typeBuilder = new TypeBuilder();
        // Set the attributes of the type
        typeBuilder.setIdentifier(primitiveType.getType().asString().replace("Ljava", "java"));
        typeBuilder.setFullyQualifiedIdentifiers(new ArrayList<>());
        typeBuilder.setIsVoid(false);
        typeBuilder.setIsPrimitive(true);
        typeBuilder.setIsGeneric(false);
        typeBuilder.setArrayLevel(arrayLevel);
        // A primitive type does not have any reference to classes. An empty list is set
        typeBuilder.setClazzes(new ArrayList<>());
        // Build the type and return it
        return typeBuilder.build();
    }

    /**
     * Process the primitive type and generate the corresponding {@link Type} object. The method
     * is invoked when the constructor or a method cannot be resolved with a callable declaration, for example when it refers to
     * a class of an external library, whose source code is not accessible (only the bytecode is available). Therefore,
     * only the {@link ResolvedPrimitiveType} is available.
     *
     *
     * @param resolvedPrimitiveType the primitive type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the primitive type
     */
    private static Type processPrimitiveType(ResolvedPrimitiveType resolvedPrimitiveType, int arrayLevel) {
        // Instantiate a type builder to build a Type object from the primitive type
        TypeBuilder typeBuilder = new TypeBuilder();
        // Set the attributes of the type
        typeBuilder.setIdentifier(resolvedPrimitiveType.describe().replace("Ljava", "java"));
        typeBuilder.setFullyQualifiedIdentifiers(new ArrayList<>());
        typeBuilder.setIsVoid(false);
        typeBuilder.setIsPrimitive(true);
        typeBuilder.setIsGeneric(false);
        typeBuilder.setArrayLevel(arrayLevel);
        // A primitive type does not have any reference to classes. An empty list is set
        typeBuilder.setClazzes(new ArrayList<>());
        // Build the type and return it
        return typeBuilder.build();
    }

    /**
     * Check if the reference type is an array type.
     *
     * @param referenceType the reference type to check
     * @return {@code true} if the reference type is an array type, {@code false} otherwise
     */
    private static boolean isArrayType(ReferenceType referenceType) {
        if (referenceType.isArrayType()) {
            return true;
        } else if (referenceType instanceof ClassOrInterfaceType) {
            Optional<Node> parentNode = referenceType.getParentNode();
            if (parentNode.isPresent()) {
                Node parent = parentNode.get();
                if (parent instanceof ArrayType) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Process the reference type and generate the corresponding {@link Type} object.
     *
     * @param typeDeclaration the type declaration (class) to support the analysis of a type, (if reference type)
     * @param referenceType the reference type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the reference type
     */
    private static Type processReferenceType(TypeDeclaration typeDeclaration, ReferenceType referenceType, int arrayLevel) {
        TypeBuilder typeBuilder = new TypeBuilder();
        typeBuilder.setIsVoid(false);
        typeBuilder.setIsPrimitive(false);
        typeBuilder.setIsGeneric(referenceType.isTypeParameter());
        typeBuilder.setArrayLevel(arrayLevel);
        typeBuilder.setIdentifier(referenceType.toString());
        // Try to find additional information about the reference type
        List<String> classNames = new ArrayList<>();
        try {
            // Set the identifier of the reference type
            classNames.add(referenceType.toDescriptor().replace("Ljava", "java"));
        } catch (UnsolvedSymbolException | IllegalStateException | UnsupportedOperationException e) {
            // TODO: Handle complex types like generics, List of reference types, List of Pair, etc.
            // Regex to match class names (starting with uppercase letters)
            Pattern pattern = Pattern.compile("\\b[A-Z][a-zA-Z0-9_]*\\b");
            Matcher matcher = pattern.matcher(referenceType.toString());
            while (matcher.find()) {
                String className = matcher.group();
                // If the reference type is not resolved, try to find the identifier in the imports of the compilation unit
                for (ImportDeclaration importDeclaration : typeDeclaration.findCompilationUnit().get().getImports()) {
                    if (importDeclaration.getNameAsString().endsWith(className)) {
                        classNames.add(importDeclaration.getNameAsString());
                        break;
                    }
                }
            }
        }
        typeBuilder.setFullyQualifiedIdentifiers(classNames);
        typeBuilder.setClazzes(new ArrayList<>());
        return typeBuilder.build();

        // TODO: Implement the processing of the reference type (improved version of the dataset)
        /*Optional<ResolvedReferenceTypeDeclaration> resolvedType = referenceType.resolve().asReferenceType().getTypeDeclaration();

        if (resolvedType.isPresent()) {
            // Initialize a clazz builder to build a ClazzTracto object from the resolved type
            ClazzBuilder clazzBuilder = new ClazzBuilder();
            // Get methods defined and inherited by the resolved type
            Set<MethodUsage> methods = resolvedType.get().getAllMethods();
            // Get constructors defined and inherited by the resolved type
            List<ResolvedConstructorDeclaration> constructors = resolvedType.get().getConstructors();
            // Process the methods of the variable type
            for (MethodUsage method : methods) {
                // Try to resolve the method declaration from the method usage
                Optional<Node> resolvedMethodDeclaration = method.getDeclaration().toAst();
                if (resolvedMethodDeclaration.isPresent()) {
                    MethodDeclaration methodDeclaration = (MethodDeclaration) resolvedMethodDeclaration.get();
                    MethodTracto processedMethod = TestUtils.processCallable(methodDeclaration);
                } else {
                    // TODO: Analyze the method usage
                    throw new RuntimeException("Method declaration not found for method usage: " + method.getName());
                }
            }
        }*/
    }

    /**
     * Process the generic type and generate the corresponding {@link Type} object.
     *
     * @param typeDeclaration the type declaration (class) to support the analysis of a type, (if reference type)
     * @param typeParameter the generic type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the reference type
     */
    private static Type processTypeParameter(TypeDeclaration typeDeclaration, TypeParameter typeParameter, int arrayLevel) {
        TypeBuilder typeBuilder = new TypeBuilder();
        typeBuilder.setIsVoid(false);
        typeBuilder.setIsPrimitive(false);
        typeBuilder.setIsGeneric(true);
        typeBuilder.setArrayLevel(arrayLevel);
        typeBuilder.setIdentifier(typeParameter.toString());
        // Try to find additional information about the reference type
        List<String> classNames = new ArrayList<>();
        try {
            // Set the identifier of the reference type
            classNames.add(typeParameter.toDescriptor().replace("Ljava", "java"));
        } catch (UnsolvedSymbolException | UnsupportedOperationException e) {
            // TODO: Handle complex types like generics, List of reference types, List of Pair, etc.
            // Regex to match class names (starting with uppercase letters)
            Pattern pattern = Pattern.compile("\\b[A-Z][a-zA-Z0-9_]*\\b");
            Matcher matcher = pattern.matcher(typeParameter.toString());
            while (matcher.find()) {
                String className = matcher.group();
                // If the reference type is not resolved, try to find the identifier in the imports of the compilation unit
                for (ImportDeclaration importDeclaration : typeDeclaration.findCompilationUnit().get().getImports()) {
                    if (importDeclaration.getNameAsString().endsWith(className)) {
                        classNames.add(importDeclaration.getNameAsString());
                        break;
                    }
                }
            }
        }
        typeBuilder.setFullyQualifiedIdentifiers(classNames);
        typeBuilder.setClazzes(new ArrayList<>());
        return typeBuilder.build();
    }

    /**
     * Process the reference type and generate the corresponding {@link Type} object. The method is invoked when a
     * constructor or a method cannot be resolved with a callable declaration, for example when it refers to a class of
     * an external library, whose source code is not accessible (only the bytecode is available). Therefore, only the
     * {@link ResolvedReferenceType} is available.
     *
     * @param referenceType the reference type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the reference type
     */
    private static Type processReferenceType(ResolvedReferenceType referenceType, int arrayLevel) {
        TypeBuilder typeBuilder = new TypeBuilder();
        typeBuilder.setIsVoid(false);
        typeBuilder.setIsPrimitive(false);
        typeBuilder.setIsGeneric(false);
        typeBuilder.setArrayLevel(arrayLevel);
        typeBuilder.setIdentifier(referenceType.getQualifiedName().substring(referenceType.getQualifiedName().lastIndexOf(".") + 1));
        // Try to find additional information about the reference type
        List<String> classNames = new ArrayList<>();
        try {
            // Set the identifier of the reference type
            classNames.add(referenceType.getQualifiedName().replace("Ljava", "java"));
        } catch (UnsolvedSymbolException | UnsupportedOperationException | IllegalStateException e) {}
        typeBuilder.setFullyQualifiedIdentifiers(classNames);
        typeBuilder.setClazzes(new ArrayList<>());
        return typeBuilder.build();
    }

    /**
     * Process the generic type and generate the corresponding {@link Type} object. The method is invoked when a
     * constructor or a method cannot be resolved with a callable declaration, for example when it refers to a class of
     * an external library, whose source code is not accessible (only the bytecode is available). Therefore, only the
     * {@link ResolvedTypeVariable} is available.
     *
     * @param typeVariable the generic type to process
     * @param arrayLevel the array level of the type (0 if the type is not an array)
     * @return the {@link Type} object generated from the generic type
     */
    private static Type processTypeVariable(ResolvedTypeVariable typeVariable, int arrayLevel) {
        TypeBuilder typeBuilder = new TypeBuilder();
        typeBuilder.setIsVoid(false);
        typeBuilder.setIsPrimitive(false);
        typeBuilder.setIsGeneric(true);
        typeBuilder.setArrayLevel(arrayLevel);
        typeBuilder.setIdentifier(typeVariable.describe());
        // Try to find additional information about the reference type
        List<String> classNames = new ArrayList<>();
        try {
            // Set the identifier of the reference type
            classNames.add(typeVariable.qualifiedName().replace("Ljava", "java"));
        } catch (UnsolvedSymbolException e) {}
        typeBuilder.setFullyQualifiedIdentifiers(classNames);
        typeBuilder.setClazzes(new ArrayList<>());
        return typeBuilder.build();
    }

    /**
     * Process the void type and generate the corresponding {@link Type} object. The method is invoked when a
     * constructor or a method cannot be resolved with a callable declaration, for example when it refers to a class of
     * an external library, whose source code is not accessible (only the bytecode is available). Therefore, only the
     * {@link ResolvedType} is available.
     *
     * @param voidType the void type to process
     * @return the {@link Type} object generated from the resolved void type
     */
    private static Type processVoidType(ResolvedType voidType) {
        TypeBuilder typeBuilder = new TypeBuilder();
        typeBuilder.setIsVoid(true);
        typeBuilder.setIsPrimitive(false);
        typeBuilder.setIsGeneric(false);
        typeBuilder.setArrayLevel(0);
        // Leave the detailed analysis of the reference type empty for the first version of the oracles dataset
        typeBuilder.setIdentifier(voidType.toString());
        typeBuilder.setFullyQualifiedIdentifiers(new ArrayList<>());
        typeBuilder.setClazzes(new ArrayList<>());
        return typeBuilder.build();
    }

    /**
     * Process the void type and generate the corresponding {@link Type} object.
     *
     * @param voidType the void type to process
     * @return the {@link Type} object generated from the void type
     */
    private static Type processVoidType(VoidType voidType) {
        TypeBuilder typeBuilder = new TypeBuilder();
        typeBuilder.setIsVoid(true);
        typeBuilder.setIsPrimitive(false);
        typeBuilder.setIsGeneric(false);
        typeBuilder.setArrayLevel(0);
        // Leave the detailed analysis of the reference type empty for the first version of the oracles dataset
        typeBuilder.setIdentifier(voidType.toString());
        typeBuilder.setFullyQualifiedIdentifiers(new ArrayList<>());
        typeBuilder.setClazzes(new ArrayList<>());
        return typeBuilder.build();
    }

    /**
     * Process the test class in the form of {@link TypeDeclaration} and generate the corresponding
     * {@link TestClazz} object.
     *
     * @param testClass the test class to process
     * @param testFilePath the path to the test class file
     * @param testPrefixFilePath the path to the test prefix file
     * @param repoRootPath the path to the root of the repository
     * @param distributedMethods the methods of the test class distributed according to their meaning
     *                           (auxiliary, setup & tear down, test cases)
     * @return the {@link TestClazz} object generated from the test class
     */
    private static TestClazz processTestClass(
            TypeDeclaration testClass,
            Path testFilePath,
            Path testPrefixFilePath,
            Path repoRootPath,
            Triplet<List<MethodDeclaration>, HashMap<String, MethodDeclaration>, HashMap<String, MethodDeclaration>> distributedMethods
    ) {
        TestClazzBuilder testClazzBuilder = new TestClazzBuilder();
        // Set test class identifier (name)
        testClazzBuilder.setIdentifier(testClass.getNameAsString());
        // Set test class package
        testClazzBuilder.setPackageIdentifier(JavaParserUtils.getPackageNameFromTypeDeclaration(testClass).orElse(""));
        // Retrieve the superclasses extended and the interfaces implemented by the test class
        List<String> superClasses = new ArrayList<>();
        List<String> interfaces = new ArrayList<>();
        try {
            for(ResolvedReferenceType resolvedReferenceType : testClass.resolve().getAllAncestors()) {
                Optional<ResolvedReferenceTypeDeclaration> resolvedReferenceTypeDeclaration = resolvedReferenceType.getTypeDeclaration();
                if (resolvedReferenceTypeDeclaration.isPresent()) {
                    if (resolvedReferenceTypeDeclaration.get().isClass()) {
                        superClasses.add(resolvedReferenceTypeDeclaration.get().getQualifiedName());
                    } else if (resolvedReferenceTypeDeclaration.get().isInterface()) {
                        interfaces.add(resolvedReferenceTypeDeclaration.get().getQualifiedName());
                    }
                }
                // TODO: We miss the reference type without a corresponding declaration in this way.
                //       We can evaluate if join interfaces and extended classes in a single array and
                //       extract all the information directly from the ResolvedReferenceType
            }
        } catch (UnsolvedSymbolException e) {
            logger.error("Error resolving ancestors of type declaration: " + testClass.getNameAsString());
        }
        // Set test class superclasses and interfaces
        testClazzBuilder.setSuperClasses(superClasses);
        testClazzBuilder.setInterfaces(interfaces);
        // Set file path of the test class
        testClazzBuilder.setFilePath(testFilePath.toString().replace(repoRootPath.toString(), ""));
        testClazzBuilder.setPrefixFilePath(testPrefixFilePath.toString().replace(repoRootPath.toString(), ""));
        // Set test class fields
        testClazzBuilder.setFields(processFieldsFromTypeDeclaration(testClass));
        // Set the list of all the test cases defined in the given test class, every one without its body and its Javadoc
        // (design item 25: the bodies of the split test cases hold their targets)
        List<MethodDeclaration> testCases = distributedMethods.getValue0();
        // TODO: Manage invoked methods recursion in the improved version of the dataset. In the current
        //       version the invoked methods are set to null.
        testClazzBuilder.setTestCases(testCases.stream().map(m -> withoutBody(processCallable(testClass, m, null))).collect(Collectors.toList()));
        // Set the list of all the setup & tear down methods defined in the given test class
        HashMap<String, MethodDeclaration> setupTearDownMethods = distributedMethods.getValue1();
        testClazzBuilder.setSetupTearDownMethods(setupTearDownMethods.values().stream().map(m -> recordOfTestClassMethod(testClass, m)).collect(Collectors.toList()));
        // Set the list of all the auxiliary methods defined in the given test class
        HashMap<String, MethodDeclaration> auxiliaryMethods = distributedMethods.getValue2();
        testClazzBuilder.setAuxiliaryMethods(auxiliaryMethods.values().stream().map(m -> recordOfTestClassMethod(testClass, m)).collect(Collectors.toList()));
        // Generate and return the test class
        return testClazzBuilder.build();
    }

    /**
     * The record of a set-up, tear-down or auxiliary method in the class record of a datapoint: without its body and its
     * Javadoc when {@link TestClassScope#bodyIsHidden} (a method that holds an assertion, the stub the split leaves for an
     * overriding test case), the full record otherwise (design item 25).
     */
    private static Callable recordOfTestClassMethod(TypeDeclaration testClass, MethodDeclaration method) {
        Callable record = processCallable(testClass, method, null);
        return TestClassScope.bodyIsHidden(method) ? withoutBody(record) : record;
    }

    /**
     * Process the focal class in the form of {@link TypeDeclaration} and generate the corresponding
     * {@link Clazz} object.
     *
     * @param focalClass the test class to process
     * @param sourceFilePath the path to the source file representing the focal class
     * @param repoRootPath the path to the root of the repository
     * @return the {@link TestClazz} object generated from the test class
     */
    private static Clazz processFocalClass(TypeDeclaration focalClass, Path sourceFilePath, Path repoRootPath) {
        ClazzBuilder focalClazzBuilder = new ClazzBuilder();
        // Set test class identifier (name)
        focalClazzBuilder.setIdentifier(focalClass.getNameAsString());
        // Set test class package
        focalClazzBuilder.setPackageIdentifier(JavaParserUtils.getPackageNameFromTypeDeclaration(focalClass).orElse(""));
        // Retrieve the superclasses extended and the interfaces implemented by the test class
        List<String> superClasses = new ArrayList<>();
        List<String> interfaces = new ArrayList<>();
        try {
            for (ResolvedReferenceType resolvedReferenceType : focalClass.resolve().getAllAncestors()) {
                Optional<ResolvedReferenceTypeDeclaration> resolvedReferenceTypeDeclaration = resolvedReferenceType.getTypeDeclaration();
                if (resolvedReferenceTypeDeclaration.isPresent()) {
                    if (resolvedReferenceTypeDeclaration.get().isClass()) {
                        superClasses.add(resolvedReferenceTypeDeclaration.get().getQualifiedName());
                    } else if (resolvedReferenceTypeDeclaration.get().isInterface()) {
                        interfaces.add(resolvedReferenceTypeDeclaration.get().getQualifiedName());
                    }
                }
                // TODO: We miss the reference type without a corresponding declaration in this way.
                //       We can evaluate if join interfaces and extended classes in a single array and
                //       extract all the information directly from the ResolvedReferenceType
            }
        } catch (UnsolvedSymbolException e) {
            logger.error("Error resolving ancestors of type declaration: " + focalClass.getNameAsString());
        }
        // Set test class superclasses and interfaces
        focalClazzBuilder.setSuperClasses(superClasses);
        focalClazzBuilder.setInterfaces(interfaces);
        // Set file path of the test class
        focalClazzBuilder.setFilePath(sourceFilePath.toString().replace(repoRootPath.toString(), ""));
        // Set test class fields
        focalClazzBuilder.setFields(processFieldsFromTypeDeclaration(focalClass));
        // Set the list of all the constructors and methods defined in the given focal class
        List<ConstructorDeclaration> constructors = focalClass.getConstructors();
        // TODO: Manage invoked methods recursion in the improved version of the dataset. In the current
        //       version the invoked methods are set to null.
        focalClazzBuilder.setConstructors(constructors.stream().map(m -> processCallable(focalClass, m, null)).collect(Collectors.toList()));
        List<MethodDeclaration> methods = focalClass.getMethods();
        focalClazzBuilder.setMethods(methods.stream().map(m -> processCallable(focalClass, m, null)).collect(Collectors.toList()));
        return focalClazzBuilder.build();
    }

    /** The record of a class given as context to a token step, kept on its declaration while the parsed files are shared. */
    private static final DataKey<Clazz> CONTEXT_CLASS_RECORD = new DataKey<>() { };
    /**
     * The record of a test class given as context to the token steps of its own split tests, without its test methods
     * (Step 56), kept on its declaration as {@link #CONTEXT_CLASS_RECORD}: the same declaration (the original test class)
     * is described with all its methods to the split tests of another test class.
     */
    private static final DataKey<Clazz> CONTEXT_TEST_CLASS_RECORD = new DataKey<>() { };
    /** The record of a called method or constructor, kept on its declaration while the parsed files are shared. */
    private static final DataKey<Callable> CALLED_CALLABLE_RECORD = new DataKey<>() { };
    /**
     * The record of a called method or constructor of a test class (or of a type nested in it) written to the datapoints
     * of that test class: without body and Javadoc when its body is hidden (design item 25), kept on its declaration as
     * {@link #CALLED_CALLABLE_RECORD}: the same declaration is described with its body to the datapoints of another test
     * class ({@link #calledCallableRecord}).
     */
    private static final DataKey<Callable> CALLED_CALLABLE_RECORD_OF_ITS_TEST_CLASS = new DataKey<>() { };
    /** Whether the body of a method or constructor of a test class is hidden, kept on its declaration ({@link #keptBodyIsHidden}). */
    private static final DataKey<Boolean> BODY_IS_HIDDEN = new DataKey<>() { };

    /**
     * Process class for test orales contextual info in the form of {@link TypeDeclaration} and generate the corresponding
     * {@link Clazz} object.
     *
     * @param typeDeclaration the type declaration to process
     * @return the {@link TestClazz} object generated from the type declaration
     */
    public static Clazz processTypeDeclarationForContextualInfo(TypeDeclaration typeDeclaration) {
        return contextualInfoClass(typeDeclaration, method -> true, false, Optional.of(CONTEXT_CLASS_RECORD));
    }

    /**
     * The record of a form of the test class of a datapoint (its original class, its normalized, split or prefix class),
     * or of a type nested in one, for the contextual information of the datapoint's own token steps (Step 56): as
     * {@link #processTypeDeclarationForContextualInfo}, without the test methods
     * ({@link TestClassScope#isTestMethodOfTestClass}), whose bodies hold the targets of the split tests (the split
     * class), the statements before them (the prefix class) or the original tests, and without the method the datapoint
     * is made from (rule (e): a method the split leaves whole, described to the other datapoints of the class). The
     * methods and constructors that hold an assertion are written without their bodies and their Javadoc (design item
     * 25: {@link TestClassScope#bodyIsHidden}). In a type nested in the class only the annotated test methods are left
     * out ({@link TestClassScope#isTestMethodOfTestClass}). The record kept on the declaration is the one of the class
     * alone (rules (a) to (d)), right for every datapoint whose method is not among the methods it holds; the record of a
     * datapoint whose method it holds is built for that datapoint and never kept, so that neither is served to the other. The
     * record kept for the datapoints of the test class ({@link #CONTEXT_TEST_CLASS_RECORD}) is never served to the
     * datapoints of another class, which get the record with every method and every body
     * ({@link #CONTEXT_CLASS_RECORD}).
     *
     * @param typeDeclaration the declaration of a form of the test class, or of a type nested in one
     * @param datapointMethod the method of the datapoint (rule (e)), or empty
     * @return the record of the class without its test methods, the bodies that hold an assertion hidden
     */
    static Clazz processTestClassForContextualInfo(TypeDeclaration<?> typeDeclaration, Optional<TestClassScope.DatapointMethod> datapointMethod) {
        // The method of the datapoint is a member of the primary type of a form, never of a type nested in it (whose
        // record is the kept one, without a scan of its methods at every step)
        boolean holdsTheDatapointMethod = datapointMethod.isPresent() && typeDeclaration.isTopLevelType() && typeDeclaration.getMethods().stream()
                .anyMatch(method -> datapointMethod.get().isDeclaredBy(method) && !TestClassScope.isTestMethodOfTestClass(method, Optional.empty()));
        if (holdsTheDatapointMethod) {
            // Without the method of the datapoint: right for this datapoint only, never kept
            return contextualInfoClass(typeDeclaration, method -> !TestClassScope.isTestMethodOfTestClass(method, datapointMethod),
                    true, Optional.empty());
        }
        // The record of the class alone, kept on the declaration: (e) hides nothing more of it for this datapoint
        return contextualInfoClass(typeDeclaration, method -> !TestClassScope.isTestMethodOfTestClass(method, Optional.empty()),
                true, Optional.of(CONTEXT_TEST_CLASS_RECORD));
    }

    /**
     * The record of a class for the contextual information, with the methods that pass the given filter, kept on its
     * declaration under the given key while the parsed files are shared (not kept without a key). For a record written
     * to the datapoints of the test class ({@code ofTheOwnTestClass}), a method or constructor whose body is hidden is
     * written without its body and its Javadoc (design item 25). A record built from the file of a prefix class names
     * the class as its split class does ({@link #prefixClassRenaming(Node)}).
     */
    private static Clazz contextualInfoClass(TypeDeclaration<?> typeDeclaration, Predicate<MethodDeclaration> described,
                                             boolean ofTheOwnTestClass, Optional<DataKey<Clazz>> recordKey) {
        // While the parsed files are shared (the tokens stage: the trees are not modified), the record of a
        // declaration is built once and kept on its node: every token step gets the same record
        boolean shared = JavaParserUtils.parsedFilesShared() && recordKey.isPresent();
        if (shared && typeDeclaration.containsData(recordKey.get())) {
            return typeDeclaration.getData(recordKey.get());
        }
        ClazzBuilder focalClazzBuilder = new ClazzBuilder();
        // Set test class identifier (name)
        focalClazzBuilder.setIdentifier(typeDeclaration.getNameAsString());
        // Set test class package
        focalClazzBuilder.setPackageIdentifier(JavaParserUtils.getPackageNameFromTypeDeclaration(typeDeclaration).orElse(""));
        // Retrieve the superclasses extended and the interfaces implemented by the test class
        List<String> superClasses = new ArrayList<>();
        List<String> interfaces = new ArrayList<>();
        // Set test class superclasses and interfaces
        focalClazzBuilder.setSuperClasses(superClasses);
        focalClazzBuilder.setInterfaces(interfaces);
        // Set file path of the test class
        focalClazzBuilder.setFilePath("");
        // Set test class fields
        focalClazzBuilder.setFields(processFieldsFromTypeDeclaration(typeDeclaration, true));
        // Set the list of all the constructors and methods defined in the given focal class
        List<ConstructorDeclaration> constructors = typeDeclaration.getConstructors();
        // TODO: Manage invoked methods recursion in the improved version of the dataset. In the current
        //       version the invoked methods are set to null.
        focalClazzBuilder.setConstructors(constructors.stream().map(m -> contextualInfoCallable(typeDeclaration, m, ofTheOwnTestClass)).collect(Collectors.toList()));
        List<MethodDeclaration> methods = typeDeclaration.getMethods();
        focalClazzBuilder.setMethods(methods.stream()
                .filter(described)
                .map(m -> contextualInfoCallable(typeDeclaration, m, ofTheOwnTestClass)).collect(Collectors.toList()));
        Clazz built = focalClazzBuilder.build();
        Clazz clazz = prefixClassRenaming(typeDeclaration).map(names -> renamed(built, names)).orElse(built);
        if (shared) {
            typeDeclaration.setData(recordKey.get(), clazz);
        }
        return clazz;
    }

    /**
     * The record of a method or constructor of a class record of the contextual information; for a record written to the
     * datapoints of the test class, without its body and its Javadoc when its body is hidden (design item 25).
     */
    private static Callable contextualInfoCallable(TypeDeclaration<?> typeDeclaration, CallableDeclaration<?> callable, boolean ofTheOwnTestClass) {
        Callable record = processCallable(typeDeclaration, callable, null, true);
        return ofTheOwnTestClass && keptBodyIsHidden(callable) ? withoutBody(record) : record;
    }

    /**
     * The renaming of the strings of a record built from a node of the file of a prefix class (Step 56): the name of
     * the prefix class becomes the name of its split class, as in the test prefix, the target and the test class record
     * of a datapoint. Every identifier of the code equal to the name is renamed (a qualified one too, as in a signature
     * built from the resolved types), not the literals and comments. The two classes are printed from the same text,
     * renamed in the same places ({@link #renameTestClass}), so the renamed text of the prefix class is the text of the
     * split class. Before, the bodies of the helper methods given as context named the prefix class
     * ({@code …_SplitTestPrefix.LIMIT}). Empty for a node of any other file (the renaming depends on the node only,
     * so a record kept on its node stays right for every datapoint).
     *
     * @param node a declaration
     * @return the renaming of the strings of its record, if it is in the file of a prefix class
     */
    static Optional<UnaryOperator<String>> prefixClassRenaming(Node node) {
        String prefixSuffix = NamingConvention.TEST_PREFIX_SPLIT_CLASS.getConventionName();
        Optional<String> fileClass = node.findCompilationUnit().flatMap(cu -> cu.getPrimaryTypeName().or(() -> outermostTypeName(node)));
        if (fileClass.isEmpty() || !fileClass.get().endsWith(prefixSuffix) || fileClass.get().equals(prefixSuffix)) {
            return Optional.empty();
        }
        String prefixClass = fileClass.get();
        String splitClass = OwnTestClass.original(prefixClass) + NamingConvention.TEST_SPLIT_CLASS.getConventionName();
        Pattern name = Pattern.compile("(?<!\\p{javaJavaIdentifierPart})" + Pattern.quote(prefixClass) + "(?!\\p{javaJavaIdentifierPart})");
        String quoted = Matcher.quoteReplacement(splitClass);
        return Optional.of(text -> {
            if (text == null || !text.contains(prefixClass)) {
                return text;
            }
            StringBuilder renamed = new StringBuilder(text.length());
            for (JavaLexicalText.Segment segment : JavaLexicalText.segments(text)) {
                renamed.append(segment.code() ? name.matcher(segment.text()).replaceAll(quoted) : segment.text());
            }
            return renamed.toString();
        });
    }

    /**
     * The renaming of the strings of a record built without a declaration (a default constructor, a method the symbol
     * solver adds), from its declaring type ({@link #prefixClassRenaming(Node)}); a type without a declaration (read by
     * reflection or from a jar) is no prefix class.
     */
    private static Optional<UnaryOperator<String>> prefixClassRenaming(ResolvedReferenceTypeDeclaration declaringType) {
        return declaringType.toAst().flatMap(TestUtils::prefixClassRenaming);
    }

    /** The name of the outermost type declaration that contains a node (for a tree parsed without a file). */
    private static Optional<String> outermostTypeName(Node node) {
        String name = null;
        for (Node current = node; current != null; current = current.getParentNode().orElse(null)) {
            if (current instanceof TypeDeclaration<?> type) {
                name = type.getNameAsString();
            }
        }
        return Optional.ofNullable(name);
    }

    /** A class record of the contextual information with its strings renamed (a record there has no types). */
    private static Clazz renamed(Clazz clazz, UnaryOperator<String> names) {
        return new Clazz(names.apply(clazz.identifier()), names.apply(clazz.packageIdentifier()), renamed(clazz.superclasses(), names),
                renamed(clazz.interfaces(), names), names.apply(clazz.filePath()),
                clazz.fields() == null ? null : clazz.fields().stream()
                        .map(f -> new Field(names.apply(f.identifier()), names.apply(f.fullSignature()), names.apply(f.declarator()),
                                renamed(f.modifiers(), names), f.type()))
                        .collect(Collectors.toList()),
                clazz.constructors() == null ? null : clazz.constructors().stream().map(c -> renamed(c, names)).collect(Collectors.toList()),
                clazz.methods() == null ? null : clazz.methods().stream().map(m -> renamed(m, names)).collect(Collectors.toList()));
    }

    /**
     * A method or constructor record of the contextual information with its strings renamed (its parameters, return
     * type and invoked methods are not filled there).
     */
    private static Callable renamed(Callable callable, UnaryOperator<String> names) {
        return new Callable(names.apply(callable.identifier()), renamed(callable.annotations(), names), renamed(callable.modifiers(), names),
                names.apply(callable.signature()), renamed(callable.thrownExceptions(), names), callable.parameters(),
                callable.returnType(), names.apply(callable.javadoc()), names.apply(callable.body()), callable.invokedMethods());
    }

    private static List<String> renamed(List<String> texts, UnaryOperator<String> names) {
        return texts == null ? null : texts.stream().map(names).collect(Collectors.toList());
    }

    /**
     * Process a type declaration to retrieve the list of related type declarations (extended and implemented classes), iteratively.
     *
     * @param referenceTypeDeclaration the reference type declaration to analyze
     * @param repoSourcePath the root path of the repository where the type declaration is located
     * @return the list of related type declarations (extended and implemented classes) of the reference type declaration
     */
    private static List<TypeDeclaration> getRelatedTypeDeclarations(TypeDeclaration referenceTypeDeclaration, Path repoSourcePath, Set<String> visited) {
        // Define the list of related type declarations to return. Initially empty.
        List<TypeDeclaration> relatedTypeDeclarations = new ArrayList<>();
        // Define the list of extended and implemented types of the reference type declaration
        List<ClassOrInterfaceType> extendedAndImplementedTypes = new ArrayList<>();
        // Check if the reference type declaration is a class or interface declaration. In this case, retrieve the
        // extended and implemented types.
        if (referenceTypeDeclaration instanceof ClassOrInterfaceDeclaration) {
            extendedAndImplementedTypes.addAll(((ClassOrInterfaceDeclaration) referenceTypeDeclaration).getExtendedTypes());
            extendedAndImplementedTypes.addAll(((ClassOrInterfaceDeclaration) referenceTypeDeclaration).getImplementedTypes());
        } else {
            // Not a class or interface declaration. No extended or implemented types to retrieve. Return an empty list.
            return relatedTypeDeclarations;
        }
        // Retrieve the compilation unit of the reference type declaration
        CompilationUnit referenceTypeCu = (CompilationUnit) referenceTypeDeclaration.getParentNode().orElse(null);
        // Retrieve the list of imports of the reference type compilation unit
        NodeList<ImportDeclaration> referenceTypeImports = referenceTypeCu != null ? referenceTypeCu.getImports() : new NodeList<>();
        // Retrieve the package of the reference type declaration
        PackageDeclaration referenceTypePackage = referenceTypeCu != null ? referenceTypeCu.getPackageDeclaration().orElse(null) : null;
        // Iterate over the extended and implemented types of the reference type declaration
        // to collect the related type declarations (iteratively)
        for (ClassOrInterfaceType extendedOrImplementedType : extendedAndImplementedTypes) {
            // Retrieve the name of the extended or implemented type
            String extendedOrImplementedTypeName = extendedOrImplementedType.getNameAsString();
            // Define the fully qualified name of the extended or implemented type to resolve. Initially null.
            String fqn = null;
            // Check if the extended or implemented type is imported in the reference type compilation unit
            for (ImportDeclaration referenceTypeImport : referenceTypeImports) {
                String importName = referenceTypeImport.getNameAsString();
                // Check if the import name ends with the name of the extended or implemented type
                if (importName.endsWith(extendedOrImplementedTypeName)) {
                    // Set the fully qualified name of the extended or implemented type and break the loop. The reference
                    // type declaration is found in the imports.
                    fqn = importName;
                    break;
                }
            }
            // Check if the fully qualified name of the extended or implemented type is still null. In this case, if
            // the package of the reference type declaration is not null, set the fully qualified name of the extended
            // or implemented type by concatenating the package name and the name of the extended or implemented type.
            // The reference type can lie in the same package of the reference type declaration.
            if (fqn == null && referenceTypePackage != null) {
                fqn = referenceTypePackage.getNameAsString().concat("." + extendedOrImplementedTypeName);
            }

            if (fqn != null && !visited.contains(fqn)) {
                visited.add(fqn);
                try {
                    Optional<TypeDeclaration> relatedTypeDeclaration = JavaParserUtils.retrieveTypeDeclarationFromFullyQualifiedName(fqn, repoSourcePath);
                    if (relatedTypeDeclaration.isPresent()) {
                        relatedTypeDeclarations.add(relatedTypeDeclaration.get());
                        relatedTypeDeclarations.addAll(getRelatedTypeDeclarations(relatedTypeDeclaration.get(), repoSourcePath, visited));
                    }
                } catch (Exception e) {
                    logger.error("Error retrieving related type declaration: " + fqn);
                }
            }
        }
        return relatedTypeDeclarations;
    }

    /**
     * The methods and constructors of a test class, and of the types nested in it, whose bodies the invoked methods of a
     * test prefix hide ({@link TestClassScope#bodyIsHidden}, design item 25), judged on the tree as it is: the
     * datapoints of the class are built after it, while the target of each test case is removed from the tree in turn
     * (a hook left whole whose one assertion is its target holds no assertion once its datapoint is built).
     *
     * @param testClass the split class, before any target is removed
     * @return the callables whose bodies are hidden (identity, for membership only)
     */
    static Set<CallableDeclaration<?>> hiddenBodies(TypeDeclaration<?> testClass) {
        Set<CallableDeclaration<?>> hiddenBodies = Collections.newSetFromMap(new IdentityHashMap<>());
        for (CallableDeclaration<?> callable : testClass.findAll(CallableDeclaration.class)) {
            if (TestClassScope.bodyIsHidden(callable)) {
                hiddenBodies.add(callable);
            }
        }
        return hiddenBodies;
    }

    /**
     * The methods and constructors a test prefix invokes, and the focal method among them. The record of a method or
     * constructor of the test class (a form of it, or a type nested in it: {@link TestClassScope#isOfTestClass}) whose
     * body is hidden ({@link TestClassScope#bodyIsHidden}) is written without its body and its Javadoc, once the
     * duplicates are removed (design item 25); the focal method returned is the one of these records.
     *
     * @param hiddenBodies the callables of the test class whose bodies are hidden, judged before any target was removed
     *                     from the tree of the test class ({@link #hiddenBodies}); a callable of another tree is judged
     *                     here
     */
    static Pair<Callable,List<Callable>> processInvokedMethods(Path repoSourcePath, TypeDeclaration focalClass, TypeDeclaration testClass, MethodDeclaration testCase, HashMap<String, HashMap<String, List<String>>> testsProcessingErrors, OraclesDatasetConfig config, Set<CallableDeclaration<?>> hiddenBodies) {
        // Define list of methods invoked in the test case
        List<Callable> invokedMethods = new ArrayList<>();
        // The records of the methods and constructors of the test class (or of a type nested in it) whose bodies are
        // hidden (design item 25); hidden once the duplicates are removed (membership only)
        Set<Callable> hiddenRecords = new HashSet<>();
        // Define the focal method to find. Initially null.
        Callable focalMethod = null;
        // Get the name of the test case
        String testName = testCase.getNameAsString();
        // Get the name of the test class
        String testClassName = testClass.getFullyQualifiedName().orElse(testClass.getNameAsString()).toString();
        // Setup error map for the test class
        testsProcessingErrors.putIfAbsent(testClassName, new HashMap<>());
        // Setup error map for the test case
        testsProcessingErrors.get(testClassName).putIfAbsent(testName, new ArrayList<>());
        try {
            // Get the list of all the statements within the test
            List<ExpressionStmt> statements = StmtVisitorHelper.getAllExpressionStmts(testCase.getBody().get());
            // Throw an exception if no statements are found (empty test)
            if (statements.size() <= 0 && config.targetStrategy() == TargetStrategyType.ASSERTION) {
                throw new IllegalStateException(String.format("No expression statements found in test %s.", testName));
            }
            // Get statement index
            int stmtIndex = statements.size() - 1;
            // Define an HashMap saving information about the variable progressively defined (and used) within the test case
            HashMap<String, TypeDeclaration> projectVariables = new HashMap<>();
            HashMap<String, ResolvedReferenceType> librariesVariables = new HashMap<>();

            for (FieldDeclaration testClassField : testClass.findAll(FieldDeclaration.class)) {
                for (VariableDeclarator variable : testClassField.getVariables()) {
                    com.github.javaparser.ast.type.Type variableType = variable.getType();
                    while (variableType.isArrayType()) {
                        variableType = variableType.asArrayType().getComponentType();
                    }
                    // TODO: Handle the case when the variable type is an array
                    try {
                        if (variableType.isReferenceType() && !variableType.resolve().isTypeVariable()) {
                            ResolvedReferenceTypeDeclaration resolvedReferenceTypeDeclaration = variableType.resolve().asReferenceType().getTypeDeclaration().orElse(null);

                            if (resolvedReferenceTypeDeclaration != null) {
                                if (resolvedReferenceTypeDeclaration instanceof JavaParserClassDeclaration) {
                                    projectVariables.put(variable.getNameAsString(), ((JavaParserClassDeclaration) resolvedReferenceTypeDeclaration).getWrappedNode());
                                    continue;
                                } else if (resolvedReferenceTypeDeclaration instanceof JavaParserInterfaceDeclaration) {
                                    projectVariables.put(variable.getNameAsString(), ((JavaParserInterfaceDeclaration) resolvedReferenceTypeDeclaration).getWrappedNode());
                                    continue;
                                }
                            }
                            try {
                                ResolvedReferenceType resolvedReferenceType = variableType.resolve().asReferenceType();
                                Optional<TypeDeclaration> resolvedTypeDeclaration = JavaParserUtils.retrieveTypeDeclarationFromFullyQualifiedName(resolvedReferenceType.getQualifiedName(), repoSourcePath);
                                if (resolvedTypeDeclaration.isPresent()) {
                                    projectVariables.put(variable.getNameAsString(), resolvedTypeDeclaration.get());
                                } else {
                                    librariesVariables.put(variable.getNameAsString(), resolvedReferenceType);
                                }
                            } catch (Exception e) {
                                String errorMsg = "Unable to resolve variable type " + variableType.toString() + " in test class " + testClass.getNameAsString();
                                // logger.error(errorMsg);
                                testsProcessingErrors.get(testClassName).get(testName).add(errorMsg + " | " + e.getMessage());
                            }
                        }
                    } catch (Exception e) {
                        String errorMsg = "Unable to resolve variable type " + variableType.toString() + " in test class " + testClass.getNameAsString();
                        // logger.error(errorMsg);
                        testsProcessingErrors.get(testClassName).get(testName).add(errorMsg + " | " + e.getMessage());
                    }
                }
            }


            // Iterate over the statements of the test from the top to the bottom
            for (int i = 0; i <= stmtIndex; i++) {
                // Get current statement
                ExpressionStmt exprStmt = statements.get(i);
                Expression expr = null;
                CallableExprType exprType = null;
                // Get the expression from the current statement
                Expression unparsedExpr = exprStmt.getExpression();
                // Parse the expression to understand if it refers to a method call or construction invocation
                List<Pair<Expression,CallableExprType>> expressionAnalysisResult = JavaParserUtils.parseExpression(unparsedExpr, true);
                for (Pair<Expression,CallableExprType> exprPair : expressionAnalysisResult) {
                    try {
                        // Get the expression and its type
                        expr = exprPair.getValue0();
                        exprType = exprPair.getValue1();
                        boolean fromExternalLibrary = false;
                        // Initialize the invoked class to the reference class. The invoked class is the instance of the class
                        // that contains the invoked method.
                        TypeDeclaration invokedClass = focalClass;

                        if (exprType == CallableExprType.METHOD) {
                            if (expr.asMethodCallExpr().getScope().isPresent()) {
                                Expression scope = expr.asMethodCallExpr().getScope().get();
                                while (scope.isArrayAccessExpr()) {
                                    scope = scope.asArrayAccessExpr().getName();
                                }
                                if (scope.isNameExpr()) {
                                    String scopeName = scope.asNameExpr().getNameAsString();
                                    if (projectVariables.containsKey(scopeName)) {
                                        invokedClass = projectVariables.get(scopeName);
                                    } else if (librariesVariables.containsKey(scopeName)) {
                                        fromExternalLibrary = true;
                                        ResolvedReferenceType resolvedReferenceType = librariesVariables.get(scopeName);
                                        ResolvedMethodDeclaration resolvedMethodDeclaration = JavaParserUtils.searchCandidateResolvedMethodDeclaration(resolvedReferenceType, expr.asMethodCallExpr());
                                        if (resolvedMethodDeclaration == null) {
                                            throw new CandidateCallableDeclarationNotFoundException("The method in the expression " + expr.toString() + " cannot be resolved in the given focal class " + focalClass.getNameAsString());
                                        }
                                        invokedMethods.add(processMethodCallExpr(JavaParserUtils.resolveMethodCall(expr.asMethodCallExpr())));
                                    }
                                }
                            }
                        }
                        if (!fromExternalLibrary) {
                            // Get the invoked method. The invoked method must be a method declaration or a constructor declaration.
                            // Start searching the method or constructor in the test class
                            CallableDeclaration invokedMethod = JavaParserUtils.resolveCallExpression(testClass, expr, exprType);
                            // If the focal method is not found, look at the methods and constructors in the focal class
                            if (invokedMethod == null) {
                                invokedMethod = JavaParserUtils.resolveCallExpression(invokedClass, expr, exprType);
                            }
                            // If the focal method is still not found, search it within the inherited methods of the focal class
                            if (invokedMethod == null) {
                                List<TypeDeclaration> relatedTypeDeclarations = getRelatedTypeDeclarations(invokedClass, repoSourcePath, new HashSet<>());
                                relatedTypeDeclarations.add(0, invokedClass);
                                for (TypeDeclaration relatedTypeDeclaration : relatedTypeDeclarations) {
                                    invokedClass = relatedTypeDeclaration;
                                    if (exprType == CallableExprType.CONSTRUCTOR) {
                                        com.github.javaparser.ast.type.Type constructorType = expr.asObjectCreationExpr().getType();
                                        while (constructorType.isArrayType()) {
                                            constructorType = constructorType.asArrayType().getComponentType();
                                        }
                                        // TODO: Handle the case when the variable type is an array
                                        try {
                                            if (constructorType.isReferenceType() && !constructorType.resolve().isTypeVariable()) {
                                                ResolvedReferenceTypeDeclaration resolvedReferenceTypeDeclaration = constructorType.resolve().asReferenceType().getTypeDeclaration().orElse(null);
                                                if (resolvedReferenceTypeDeclaration != null) {
                                                    if (resolvedReferenceTypeDeclaration instanceof JavaParserClassDeclaration) {
                                                        invokedClass = ((JavaParserClassDeclaration) resolvedReferenceTypeDeclaration).getWrappedNode();
                                                        invokedMethod = JavaParserUtils.resolveCallExpression(invokedClass, expr, exprType);
                                                    } else if (resolvedReferenceTypeDeclaration instanceof JavaParserInterfaceDeclaration) {
                                                        invokedClass = ((JavaParserInterfaceDeclaration) resolvedReferenceTypeDeclaration).getWrappedNode();
                                                        invokedMethod = JavaParserUtils.resolveCallExpression(invokedClass, expr, exprType);
                                                    }
                                                }
                                                if (invokedMethod == null) {
                                                    String candidateClassPath = constructorType.resolve().asReferenceType().getQualifiedName();
                                                    Optional<TypeDeclaration> resolvedTypeDeclaration = JavaParserUtils.retrieveTypeDeclarationFromFullyQualifiedName(candidateClassPath, repoSourcePath);
                                                    if (resolvedTypeDeclaration.isPresent()) {
                                                        invokedClass = resolvedTypeDeclaration.get();
                                                        invokedMethod = JavaParserUtils.resolveCallExpression(invokedClass, expr, exprType);
                                                        if (invokedMethod == null) {
                                                            if (expr.toString().equals("new " + invokedClass.getNameAsString() + "()")) {
                                                                invokedMethod = new ConstructorDeclaration();
                                                                invokedMethod.setName(invokedClass.getNameAsString());
                                                            } else {
                                                                throw new NoFocalMethodMatchingException("The constructor in the expression " + expr.toString() + " cannot be resolved in the given focal class " + invokedClass.getNameAsString());
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        } catch (Exception e) {
                                            String errorMsg = "Unable to resolve constructor type " + constructorType.toString() + " in test class " + testClass.getNameAsString();
                                            // logger.error(errorMsg);
                                            testsProcessingErrors.get(testClassName).get(testName).add(errorMsg + " | " + e.getMessage());
                                        }
                                    } else {
                                        MethodUsage invokedMethodUsage = JavaParserUtils.searchCandidateMethodUsage(invokedClass, expr);
                                        // If the focal method is still not found, raise an exception
                                        if (!(invokedMethodUsage == null)) {
                                            Optional<TypeDeclaration> resolvedTypeDeclaration = JavaParserUtils.retrieveTypeDeclarationFromFullyQualifiedName(invokedMethodUsage.declaringType().getQualifiedName(), repoSourcePath);
                                            if (resolvedTypeDeclaration.isPresent()) {
                                                invokedClass = resolvedTypeDeclaration.get();
                                                List<MethodDeclaration> candidateMethods = invokedClass.getMethods();
                                                invokedMethod = JavaParserUtils.matchMethodUsageWithMethodDeclaration(invokedMethodUsage, candidateMethods);
                                            }
                                        }
                                    }
                                    if(invokedMethod != null) {
                                        break;
                                    }
                                }
                            }
                            // If the invoked method is still not found, process the expression as a call from an external library
                            if (invokedMethod == null) {
                                fromExternalLibrary = true;
                                try {
                                    if (exprType == CallableExprType.METHOD) {
                                        invokedMethods.add(processMethodCallExpr(JavaParserUtils.resolveMethodCall(expr.asMethodCallExpr())));
                                    } else {
                                        invokedMethods.add(processObjectCreationExpr(expr.asObjectCreationExpr()));
                                    }
                                } catch (UnsolvedSymbolException e) {
                                    throw new NoFocalMethodMatchingException("The method in the expression " + expr.toString() + " cannot be resolved in the given focal class " + focalClass.getNameAsString());
                                }
                            } else {
                                // Create the focal method
                                // TODO: Manage invoked methods recursion in the improved version of the dataset. In the current
                                //       version the invoked methods are set to null.
                                Callable invokedRecord = processCallable(invokedClass, invokedMethod, null);
                                invokedMethods.add(invokedRecord);
                                if (TestClassScope.isOfTestClass(invokedMethod, (TypeDeclaration<?>) testClass)
                                        && (hiddenBodies.contains(invokedMethod) || TestClassScope.bodyIsHidden(invokedMethod))) {
                                    hiddenRecords.add(invokedRecord);
                                }
                                // Update focal method
                                if (invokedClass.equals(focalClass)) {
                                    focalMethod = invokedMethods.get(invokedMethods.size() - 1);
                                }
                            }
                        }
                    } catch (RuntimeException e) {
                        // An error drops the invoked methods of this statement only: the matching exceptions of the
                        // module, and the errors of the symbol solver (an UnsupportedOperationException or a
                        // MethodAmbiguityException of JavaParser stopped the matching of the whole test prefix)
                        String errorMsg = "Error processing statement " + exprStmt + " of test case " + testName;
                        // logger.error(errorMsg);
                        testsProcessingErrors.get(testClassName).get(testName).add(errorMsg + " | " + e.getMessage());
                    }
                }
                if (unparsedExpr.isVariableDeclarationExpr() ) {
                    VariableDeclarationExpr varExpr = unparsedExpr.asVariableDeclarationExpr();
                    for (VariableDeclarator var : varExpr.getVariables()) {
                        com.github.javaparser.ast.type.Type varType = var.getType();
                        while (varType.isArrayType()) {
                            varType = varType.asArrayType().getComponentType();
                        }
                        // TODO: Handle the case when the variable type is an array
                        try {
                            if (varType.isReferenceType() && !varType.resolve().isTypeVariable()) {
                                ResolvedReferenceTypeDeclaration resolvedReferenceTypeDeclaration = varType.resolve().asReferenceType().getTypeDeclaration().orElse(null);

                                if (resolvedReferenceTypeDeclaration != null) {
                                    if (resolvedReferenceTypeDeclaration instanceof JavaParserClassDeclaration) {
                                        projectVariables.put(var.getNameAsString(), ((JavaParserClassDeclaration) resolvedReferenceTypeDeclaration).getWrappedNode());
                                        continue;
                                    } else if (resolvedReferenceTypeDeclaration instanceof JavaParserInterfaceDeclaration) {
                                        projectVariables.put(var.getNameAsString(), ((JavaParserInterfaceDeclaration) resolvedReferenceTypeDeclaration).getWrappedNode());
                                        continue;
                                    }
                                }

                                try {
                                    String fqnReturnType = varType.resolve().asReferenceType().getQualifiedName();
                                    Optional<TypeDeclaration> resolvedTypeDeclaration = JavaParserUtils.retrieveTypeDeclarationFromFullyQualifiedName(fqnReturnType, repoSourcePath);
                                    if (resolvedTypeDeclaration.isPresent()) {
                                        projectVariables.put(var.getNameAsString(), resolvedTypeDeclaration.get());
                                    } else {
                                        librariesVariables.put(var.getNameAsString(), varType.resolve().asReferenceType());
                                    }
                                } catch (Exception e) {
                                    String errorMsg = "Unable to resolve variable type " + varType.toString() + " in test class " + testClass.getNameAsString();
                                    // logger.error(errorMsg);
                                    testsProcessingErrors.get(testClassName).get(testName).add(errorMsg + " | " + e.getMessage());
                                }
                            }
                        } catch (Exception e) {
                            String errorMsg = "Unable to resolve variable type " + varType.toString() + " in test class " + testClass.getNameAsString();
                            // logger.error(errorMsg);
                            testsProcessingErrors.get(testClassName).get(testName).add(errorMsg + " | " + e.getMessage());
                        }
                    }
                }
            }
        } catch (Exception e) {
            String errMsg = String.format(
                    "[ERROR] - Unexpected error while matching focal method of class %s for test %s (%s)",
                    focalClass.getNameAsString(),
                    testCase.getNameAsString(),
                    e.getClass().getName()
            );
            // logger.error(errMsg);
            testsProcessingErrors.get(testClassName).get(testName).add(errMsg + " | " + e.getMessage());
        }
        // Remove duplicates from the list of invoked methods, then hide the bodies of the methods of the test class (after:
        // two records that differ only by their bodies stay two records, in their order), and return the focal method (its
        // record after the hiding) and the set of invoked methods (as list)
        List<Callable> distinctInvokedMethods = new ArrayList<>(new LinkedHashSet<>(invokedMethods));
        int focalMethodIndex = focalMethod == null ? -1 : distinctInvokedMethods.indexOf(focalMethod);
        distinctInvokedMethods.replaceAll(record -> hiddenRecords.contains(record) ? withoutBody(record) : record);
        return new Pair<>(focalMethodIndex < 0 ? null : distinctInvokedMethods.get(focalMethodIndex), distinctInvokedMethods);
    }

    /**
     * Process the class or interface type and generate the corresponding {@link Clazz} object.
     *
     * @param classOrInterfaceType the class or interface type to process
     * @return the {@link Clazz} object generated from the class or interface type
     */
    private static Clazz processClassOrInterface(ClassOrInterfaceType classOrInterfaceType) {
        ClazzBuilder clazzBuilder = new ClazzBuilder();
        Optional<ResolvedReferenceTypeDeclaration> resolvedReferenceTypeDeclaration = classOrInterfaceType.resolve().asReferenceType().getTypeDeclaration();

        clazzBuilder.setIdentifier(classOrInterfaceType.getNameAsString());

        if (resolvedReferenceTypeDeclaration.isPresent()) {
            Optional<Node> classOrInterfaceDeclaration = resolvedReferenceTypeDeclaration.get().toAst();

            if (classOrInterfaceDeclaration.isPresent() && classOrInterfaceDeclaration.get() instanceof ClassOrInterfaceDeclaration) {
                // TODO: Check
                //return processClassOrInterface(((ClassOrInterfaceDeclaration) classOrInterfaceDeclaration.get());
            }
        }
        //TODO: manage the other cases
        return null;
    }

    /**
     * Process the method declaration and generate the corresponding {@link Callable} object.
     *
     * @param typeDeclaration the type declaration (class) to which the method belongs
     * @param callableDeclaration the method or constructor declaration to process
     * @param invokedMethods the list of invoked methods within the method or constructor declaration. It can be null.
     * @return the {@link Callable} object generated from the method declaration
     */
    public static Callable processCallable(TypeDeclaration typeDeclaration, CallableDeclaration callableDeclaration, List<Callable> invokedMethods) {
        return processCallable(typeDeclaration, callableDeclaration, invokedMethods, false);
    }

    /**
     * Process the method declaration and generate the corresponding {@link Callable} object.
     *
     * @param typeDeclaration the type declaration (class) to which the method belongs
     * @param callableDeclaration the method or constructor declaration to process
     * @param invokedMethods the list of invoked methods within the method or constructor declaration. It can be null.
     * @param contextualInfo a boolean flag to indicate if the method is processed as contextual information for the tokens
     *                       dataset prompt (in this case limited information are provided. The only necessary for the
     *                       prompt to the model)
     * @return the {@link Callable} object generated from the method declaration
     */
    public static Callable processCallable(TypeDeclaration typeDeclaration, CallableDeclaration callableDeclaration, List<Callable> invokedMethods, boolean contextualInfo) {
        // Instantiate a method builder to build a MethodTracto object from the method declaration
        CallableBuilder callableBuilder = new CallableBuilder();
        // Set the attributes of the method
        callableBuilder.setIdentifier(callableDeclaration.getNameAsString());
        callableBuilder.setAnnotations(JavaParserUtils.getAnnotationsAsStrings(callableDeclaration.getAnnotations()));
        callableBuilder.setModifiers(JavaParserUtils.getModifiersAsStrings(callableDeclaration.getModifiers()));
        callableBuilder.setSignature(JavaParserUtils.getCallableSignature(callableDeclaration));
        callableBuilder.setThrownExceptions(JavaParserUtils.getExceptionsAsString(callableDeclaration.getThrownExceptions()));
        callableBuilder.setJavadoc(JavaParserUtils.getCallableJavadoc(callableDeclaration));
        // Removed any occurrence of `Assert.` in the body of the method (not useful for the oracle generation)
        callableBuilder.setBody(withoutAssertionClasses(JavaParserUtils.getCallableSourceCode(callableDeclaration)));
        // TODO: Manage invoked methods recursion in the improved version of the dataset
        callableBuilder.setInvokedMethods(invokedMethods); // avoid recursion in the first version of the dataset
        if (callableDeclaration instanceof MethodDeclaration && !contextualInfo) {
            callableBuilder.setReturnType(processType(typeDeclaration, ((MethodDeclaration) callableDeclaration).getType(),0));
        } else {
            callableBuilder.setReturnType(null);
        }
        // Process the parameters of the method
        List<Callable.Parameter> parameters = !contextualInfo ? new ArrayList<>() : null;

        if (!contextualInfo) {
            for (Object obj : callableDeclaration.getParameters()) {
                Parameter parameter = (Parameter) obj;
                String parameterName = parameter.getNameAsString();
                Type parameterType = processType(typeDeclaration, parameter.getType(), 0);
                parameters.add(new Callable.Parameter(parameterName, parameterType));
            }
        }
        callableBuilder.setParameters(parameters);
        // Build the method and return it
        return callableBuilder.build();
    }

    /**
     * The record of a called method or constructor built from its declaration, kept on the declaration while the parsed
     * files are shared (every token step gets the same record). For the datapoints of the test class that declares it
     * (a form of the class, or a type nested in it), the record is without its body and its Javadoc when its body is
     * hidden ({@link TestClassScope#bodyIsHidden}, design item 25); that record is kept apart
     * ({@link #CALLED_CALLABLE_RECORD_OF_ITS_TEST_CLASS}): the same declaration is described with its body to the datapoints
     * of another test class, and neither record is ever served for the other, whichever is built first.
     *
     * @param declaration    the declaration of the method or constructor
     * @param ofItsTestClass whether the record is written to the datapoints of the test class that declares it
     * @param build          builds the record with its body
     * @return the record
     */
    private static Callable calledCallableRecord(CallableDeclaration<?> declaration, boolean ofItsTestClass, Supplier<Callable> build) {
        DataKey<Callable> key = ofItsTestClass ? CALLED_CALLABLE_RECORD_OF_ITS_TEST_CLASS : CALLED_CALLABLE_RECORD;
        boolean shared = JavaParserUtils.parsedFilesShared();
        if (shared && declaration.containsData(key)) {
            return declaration.getData(key);
        }
        Callable record;
        if (ofItsTestClass) {
            Callable withBody = calledCallableRecord(declaration, false, build);
            record = keptBodyIsHidden(declaration) ? withoutBody(withBody) : withBody;
        } else {
            record = build.get();
        }
        if (shared) {
            declaration.setData(key, record);
        }
        return record;
    }

    /**
     * Whether the body of a method or constructor of the own test class of a datapoint is hidden
     * ({@link TestClassScope#bodyIsHidden}, design item 25), decided once for a declaration and kept on it while the
     * parsed files are shared (the tokens stage: the trees are not modified). The decision depends on the declaration
     * only (its annotations, its class, the assertions it holds), not on the datapoint.
     */
    private static boolean keptBodyIsHidden(CallableDeclaration<?> declaration) {
        boolean shared = JavaParserUtils.parsedFilesShared();
        if (shared && declaration.containsData(BODY_IS_HIDDEN)) {
            return declaration.getData(BODY_IS_HIDDEN);
        }
        boolean hidden = TestClassScope.bodyIsHidden(declaration);
        if (shared) {
            declaration.setData(BODY_IS_HIDDEN, hidden);
        }
        return hidden;
    }

    /**
     * The record of a method or constructor without its body and its Javadoc (design item 25), written as the records of
     * the library methods already are ({@link #processMethodCallExpr}: {@code "body": null}, {@code "javadoc": ""}); every
     * other component is the one of the given record. Used for the methods of the test class of a datapoint whose body
     * is hidden ({@link TestClassScope#bodyIsHidden}). A record without body text (its body {@code null} or empty: a
     * default constructor, an implicit member of a record or an enum, read without a declaration) is returned as it
     * is, its Javadoc included: the hiding applies to a body that exists (controller's ruling B on Task 22).
     *
     * @param callable the record of a method or constructor
     * @return the same record without body and Javadoc
     */
    static Callable withoutBody(Callable callable) {
        if (callable.body() == null || callable.body().isEmpty()) {
            return callable;
        }
        return new Callable(callable.identifier(), callable.annotations(), callable.modifiers(), callable.signature(),
                callable.thrownExceptions(), callable.parameters(), callable.returnType(), "", null, callable.invokedMethods());
    }

    /**
     * Process the method usage and generate the corresponding {@link Callable} object without information related
     * to type declaration, return type and invoked methods. A method of the own test class of the datapoint is written
     * without its body and its Javadoc when its body is hidden ({@link #calledCallableRecord}, design item 25), and
     * when it has no declaration whose body can be judged and its body text is not empty (fail closed); a record
     * without body text is left as it is ({@link #withoutBody}).
     *
     * @param methodUsage the method usage to process
     * @param ofTheOwnTestClass whether the method is declared in the test class of the datapoint (a form of it, or a type
     *                          nested in it), as the tokens stage decides it
     * @return the {@link Callable} object generated from the method declaration
     */
    public static Callable processCallable(MethodUsage methodUsage, boolean ofTheOwnTestClass) {
        // Instantiate a method builder to build a MethodTracto object from the method declaration
        CallableBuilder callableBuilder = new CallableBuilder();
        Optional<CallableDeclaration<?>> declarationNode = TestClassScope.declarationOf(methodUsage.getDeclaration());
        if (declarationNode.isPresent() && declarationNode.get() instanceof MethodDeclaration) {
            MethodDeclaration callableDeclaration = (MethodDeclaration) declarationNode.get();
            // Built once for a declaration while the parsed files are shared (see processTypeDeclarationForContextualInfo)
            return calledCallableRecord(callableDeclaration, ofTheOwnTestClass, () -> {
                // Set the attributes of the method
                callableBuilder.setIdentifier(callableDeclaration.getNameAsString());
                callableBuilder.setAnnotations(JavaParserUtils.getAnnotationsAsStrings(callableDeclaration.getAnnotations()));
                callableBuilder.setModifiers(JavaParserUtils.getModifiersAsStrings(callableDeclaration.getModifiers()));
                callableBuilder.setSignature(JavaParserUtils.getCallableSignature(callableDeclaration));
                callableBuilder.setThrownExceptions(JavaParserUtils.getExceptionsAsString(callableDeclaration.getThrownExceptions()));
                callableBuilder.setJavadoc(JavaParserUtils.getCallableJavadoc(callableDeclaration));
                // Removed any occurrence of `Assert.` in the body of the method (not useful for the oracle generation)
                callableBuilder.setBody(withoutAssertionClasses(JavaParserUtils.getCallableSourceCode(callableDeclaration)));
                // TODO: Manage invoked methods recursion in the improved version of the dataset
                callableBuilder.setInvokedMethods(new ArrayList<>()); // avoid recursion in the first version of the dataset
                if (callableDeclaration instanceof MethodDeclaration) {
                    callableBuilder.setReturnType(null);
                }
                // Process the parameters of the method
                callableBuilder.setParameters(new ArrayList<>());
                // Build the method and return it (named as the split class does, if declared in a prefix class, Step 56)
                Callable built = callableBuilder.build();
                return prefixClassRenaming(callableDeclaration).map(names -> renamed(built, names)).orElse(built);
            });
        } else {
            // Set the attributes of the method
            callableBuilder.setIdentifier(methodUsage.getName());
            callableBuilder.setAnnotations(JavaParserUtils.getAnnotationsAsStrings(new ArrayList<>()));
            callableBuilder.setModifiers(JavaParserUtils.getModifiersAsStrings(new ArrayList<>()));
            callableBuilder.setSignature(JavaParserUtils.getMethodSignature(methodUsage));
            callableBuilder.setThrownExceptions(JavaParserUtils.getExceptions(methodUsage));
            callableBuilder.setJavadoc(JavaParserUtils.getJavadocByPattern(methodUsage.toString()));
            Optional<String> body = JavaParserUtils.getBodyFromMethodUsage(methodUsage);
            // Removed any occurrence of `Assert.` in the body of the method (not useful for the oracle generation)
            callableBuilder.setBody(body.isPresent() ? body.get() : "");
            // TODO: Manage invoked methods recursion in the improved version of the dataset
            callableBuilder.setInvokedMethods(new ArrayList<>());
            // Process the parameters of the method
            callableBuilder.setParameters(new ArrayList<>());
            // Build the method and return it (named as the split class does, if of a prefix class, Step 56)
            Callable built = callableBuilder.build();
            Callable callable = prefixClassRenaming(methodUsage.declaringType()).map(names -> renamed(built, names)).orElse(built);
            // No declaration whose body can be judged: a method of the own test class is written without body when it has
            // body text (fail closed, design item 25); a record without body text is left as it is (withoutBody)
            return ofTheOwnTestClass ? withoutBody(callable) : callable;
        }
    }

    /**
     * Process the resolved constructor declaration and generate the corresponding {@link Callable} object without
     * information related to type declaration, return type and invoked methods. A constructor of the own test class of
     * the datapoint is written without its body and its Javadoc when its body is hidden ({@link #calledCallableRecord},
     * design item 25), and when it has no declaration whose body can be judged and its body text is not empty (fail
     * closed); a record without body text, a default constructor for example, is left as it is ({@link #withoutBody}).
     *
     * @param resolvedConstructorDeclaration the resolved constructor declaration to process
     * @param ofTheOwnTestClass whether the constructor is declared in the test class of the datapoint (a form of it, or a
     *                          type nested in it), as the tokens stage decides it
     * @return the {@link Callable} object generated from the resolved constructor declaration
     */
    public static Callable processCallable(ResolvedConstructorDeclaration resolvedConstructorDeclaration, boolean ofTheOwnTestClass) {
        // Instantiate a method builder to build a MethodTracto object from the method declaration
        CallableBuilder callableBuilder = new CallableBuilder();
        Optional<CallableDeclaration<?>> declarationNode = TestClassScope.declarationOf(resolvedConstructorDeclaration);
        if (declarationNode.isPresent() && declarationNode.get() instanceof ConstructorDeclaration) {
            ConstructorDeclaration callableDeclaration = (ConstructorDeclaration) declarationNode.get();
            // Built once for a declaration while the parsed files are shared (see processTypeDeclarationForContextualInfo)
            return calledCallableRecord(callableDeclaration, ofTheOwnTestClass, () -> {
                // Set the attributes of the method
                callableBuilder.setIdentifier(callableDeclaration.getNameAsString());
                callableBuilder.setAnnotations(JavaParserUtils.getAnnotationsAsStrings(callableDeclaration.getAnnotations()));
                callableBuilder.setModifiers(JavaParserUtils.getModifiersAsStrings(callableDeclaration.getModifiers()));
                callableBuilder.setSignature(JavaParserUtils.getCallableSignature(callableDeclaration));
                callableBuilder.setThrownExceptions(JavaParserUtils.getExceptionsAsString(callableDeclaration.getThrownExceptions()));
                callableBuilder.setJavadoc(JavaParserUtils.getCallableJavadoc(callableDeclaration));
                // Removed any occurrence of `Assert.` in the body of the method (not useful for the oracle generation)
                callableBuilder.setBody(withoutAssertionClasses(JavaParserUtils.getCallableSourceCode(callableDeclaration)));
                // TODO: Manage invoked methods recursion in the improved version of the dataset
                callableBuilder.setInvokedMethods(new ArrayList<>()); // avoid recursion in the first version of the dataset
                callableBuilder.setReturnType(null);
                // Process the parameters of the method
                callableBuilder.setParameters(new ArrayList<>());
                // Build the constructor and return it (named as the split class does, if declared in a prefix class, Step 56)
                Callable built = callableBuilder.build();
                return prefixClassRenaming(callableDeclaration).map(names -> renamed(built, names)).orElse(built);
            });
        } else {
            // Set the attributes of the method
            callableBuilder.setIdentifier(resolvedConstructorDeclaration.getName());
            callableBuilder.setAnnotations(JavaParserUtils.getAnnotationsAsStrings(new ArrayList<>()));
            callableBuilder.setModifiers(JavaParserUtils.getModifiersAsStrings(new ArrayList<>()));
            callableBuilder.setSignature(resolvedConstructorDeclaration.getSignature());
            callableBuilder.setThrownExceptions(new ArrayList<>());
            callableBuilder.setJavadoc(JavaParserUtils.getJavadocByPattern(resolvedConstructorDeclaration.toString()));
            Optional<String> body = JavaParserUtils.getBodyFromResolvedConstructorDeclaration(resolvedConstructorDeclaration);
            // Removed any occurrence of `Assert.` in the body of the method (not useful for the oracle generation)
            callableBuilder.setBody(body.isPresent() ? body.get() : "");
            // TODO: Manage invoked methods recursion in the improved version of the dataset
            callableBuilder.setInvokedMethods(new ArrayList<>());
            callableBuilder.setReturnType(null);
            // Process the parameters of the method
            callableBuilder.setParameters(new ArrayList<>());
            // Build the constructor and return it (named as the split class does, if of a prefix class: its default
            // constructor, Step 56)
            Callable built = callableBuilder.build();
            Callable callable = prefixClassRenaming(resolvedConstructorDeclaration.declaringType()).map(names -> renamed(built, names)).orElse(built);
            // No declaration whose body can be judged: a constructor of the own test class is written without body when
            // it has body text (fail closed, design item 25); a record without body text is left as it is (withoutBody)
            return ofTheOwnTestClass ? withoutBody(callable) : callable;
        }

    }

    /**
     * Process the object creation expression and generate the corresponding {@link Callable} object. The method
     * is invoked when the constructor cannot be resolved with a callable declaration, for example when it refers to
     * a class of an external library, whose source code is not accessible (only the bytecode is available). Therefore,
     * some information are missing or less accurate.
     *
     * @param objCreationExpr the object creation expression to process
     * @return the {@link Callable} object generated from the method declaration
     */
    private static Callable processObjectCreationExpr(ObjectCreationExpr objCreationExpr) {
        ResolvedConstructorDeclaration resolvedConstructor = objCreationExpr.resolve();
        String name = resolvedConstructor.getName();
        String signature = resolvedConstructor.getSignature();
        if (resolvedConstructor.declaringType() instanceof JavaParserAnonymousClassDeclaration anonymousClass) {
            // The creation of an anonymous class of an interface (which has no constructor) resolves to the default
            // constructor of the anonymous class, which JavaParser names Anonymous-<UUID.randomUUID()>, a new name each
            // time it builds the class: named after the interface instead, so that the datasets are the same at each
            // run (Step 52), with its qualified name, so that two interfaces with the same simple name are told apart
            // (Step 53). JavaParser 3.28.2 does not override isAnonymousClass() (false) in its anonymous class
            // declaration
            String anonymousName = NamedAnonymousClassDeclaration.nameOf(objCreationExpr, anonymousClass.getSuperTypeDeclaration());
            signature = anonymousName + signature.substring(name.length());
            name = anonymousName;
        }
        // Instantiate a method builder to build a MethodTracto object from the method declaration
        CallableBuilder callableBuilder = new CallableBuilder();
        // Set the attributes of the method
        callableBuilder.setIdentifier(name);
        callableBuilder.setAnnotations(null);
        callableBuilder.setModifiers(null);
        callableBuilder.setSignature(signature);
        callableBuilder.setThrownExceptions(null);
        callableBuilder.setJavadoc("");
        callableBuilder.setBody(null);
        callableBuilder.setInvokedMethods(null); // avoid recursion in the first version of the dataset
        callableBuilder.setReturnType(null);
        // Process the parameters of the method
        List<Callable.Parameter> parameters = new ArrayList<>();
        for (int i = 0; i < resolvedConstructor.getNumberOfParams(); i++) {
            ResolvedParameterDeclaration resolvedParam = resolvedConstructor.getParam(i);
            Type parameterType = processType(resolvedParam.getType(), 0);
            parameters.add(new Callable.Parameter(null, parameterType));
        }
        callableBuilder.setParameters(parameters);
        // Build the method and return it
        return callableBuilder.build();
    }

    /**
     * Process the resolved method declaration and generate the corresponding {@link Callable} object. The method
     * is invoked when the method call cannot be resolved with a callable declaration, for example when it refers to
     * a class of an external library, whose source code is not accessible (only the bytecode is available). Therefore,
     * some information are missing or less accurate.
     *
     * @param resolvedMethod the resolved method declaration to process
     * @return the {@link Callable} object generated from the method declaration
     */
    private static Callable processMethodCallExpr(ResolvedMethodDeclaration resolvedMethod) {
        // Instantiate a method builder to build a MethodTracto object from the method declaration
        CallableBuilder callableBuilder = new CallableBuilder();
        // Set the attributes of the method
        callableBuilder.setIdentifier(resolvedMethod.getName());
        callableBuilder.setAnnotations(null);
        callableBuilder.setModifiers(null);
        callableBuilder.setSignature(resolvedMethod.getSignature());
        callableBuilder.setThrownExceptions(null);
        callableBuilder.setJavadoc("");
        callableBuilder.setBody(null);
        callableBuilder.setInvokedMethods(null); // avoid recursion in the first version of the dataset
        callableBuilder.setReturnType(null);
        // Process the parameters of the method
        List<Callable.Parameter> parameters = new ArrayList<>();
        for (int i = 0; i < resolvedMethod.getNumberOfParams(); i++) {
            ResolvedParameterDeclaration resolvedParam = resolvedMethod.getParam(i);
            Type parameterType = processType(resolvedParam.getType(), 0);
            parameters.add(new Callable.Parameter(null, parameterType));
        }
        callableBuilder.setParameters(parameters);
        // Build the method and return it
        return callableBuilder.build();
    }


    /**
     * Distribute the methods of the class according to their meaning.
     * The methods are distributed into the following categories, asked in this order:
     * <ul>
     *     <li>Test cases: methods with a body annotated with a test annotation ({@code @Test}, …;
     *     {@link JUnitAnnotationType#isTestAnnotation}), whatever their other annotations. A method with a test
     *     annotation and without a body is in no category</li>
     *     <li>Setup and tear down methods: the other methods annotated with one of the eight life-cycle annotations
     *     (@Before, @BeforeEach, @BeforeAll, @BeforeClass, @After, @AfterEach, @AfterAll, @AfterClass;
     *     {@link JUnitAnnotationType#isLifecycleAnnotation}), whatever their other annotations, their name and their
     *     body: also with {@code @Override} (design item 28; before, {@code @Override} was asked first and such a method
     *     with an assertion or {@code test} in its name was a test case, otherwise an auxiliary method)</li>
     *     <li>Test cases too (overriding a test case of the superclass): the other methods annotated with
     *     {@code @Override} that {@link #isTestCase} takes for test cases; the others are auxiliary methods. So an
     *     overriding method with another JUnit annotation ({@code @Tag}, {@code @Disabled}, …) is classified as before
     *     item 28</li>
     *     <li>Setup and tear down methods too: the other methods with a JUnit annotation that is not a test annotation
     *     ({@link JUnitAnnotationType#isSetUpTearDownAnnotation}: also {@code @Disabled}, {@code @Tag}, …), as before
     *     item 28</li>
     *     <li>Auxiliary methods: the other methods (can contain assertions or procedures shared by multiple methods)</li>
     * </ul>
     *
     * @param testClassMethods the list of methods in the test class
     * @return a triplet containing the test cases, the setup and tear down methods, and the auxiliary methods
     */
    static Triplet<List<MethodDeclaration>,HashMap<String,MethodDeclaration>, HashMap<String,MethodDeclaration>> distributeMethods(List<MethodDeclaration> testClassMethods) {
        // Create a map to store the setup and tear down methods (@Before, @BeforeEach, @After, @AfterEach, etc.)
        // The key is the signature of the method while the value is the method declaration
        HashMap<String, MethodDeclaration> setUpTearDownMethods = new HashMap<>();
        // Create a map to store auxiliary methods defined within the test class.
        // The key is the signature of the method while the value is the method declaration
        HashMap<String, MethodDeclaration> auxiliaryMethods = new HashMap<>();
        // Create a list to store the test cases
        List<MethodDeclaration> testCases = new ArrayList<>();
        // Distribute the methods into the corresponding set of methods
        for (MethodDeclaration method : testClassMethods) {
            NodeList<AnnotationExpr> methodAnnotations = method.getAnnotations();
            if (methodAnnotations.size() > 0) {
                if (hasTestAnnotation(method)) {
                    // Without a body: neither a test case nor another method
                    if (isTestCase(method)) {
                        testCases.add(method);
                    }
                } else if (hasLifecycleAnnotation(method)) {
                    // Before @Override: a set-up or tear-down method is never a test case (design item 28)
                    setUpTearDownMethods.put(method.getSignature().asString(), method);
                } else if (methodAnnotations.stream().anyMatch(a -> a.getName().getIdentifier().equals("Override"))) {
                    if (isTestCase(method)) {
                        testCases.add(method);
                    } else {
                        auxiliaryMethods.put(method.getSignature().asString(), method);
                    }
                } else if (methodAnnotations.stream().anyMatch(a -> JUnitAnnotationType.isSetUpTearDownAnnotation(a.getName().getIdentifier()))) {
                    setUpTearDownMethods.put(method.getSignature().asString(), method);
                } else {
                    auxiliaryMethods.put(method.getSignature().asString(), method);
                }
            } else {
                auxiliaryMethods.put(method.getSignature().asString(), method);
            }
        }
        return new Triplet<>(testCases, setUpTearDownMethods, auxiliaryMethods);
    }

    /**
     * Whether a method of a test class is a test case ({@link #distributeMethods}): a method with a body annotated with a
     * test annotation of JUnit ({@link JUnitAnnotationType#isTestAnnotation}), whatever its other annotations; or a
     * method with a body annotated with {@code @Override} (a test case of the superclass overridden without its own test
     * annotation) whose name holds {@code test} or that has an assertion, unless it has one of the eight life-cycle
     * annotations ({@link JUnitAnnotationType#isLifecycleAnnotation}: {@code @Before}, {@code @BeforeEach},
     * {@code @After}, …): a set-up or tear-down method is never a test case, whatever its other annotations, its name
     * and its body (design item 28; before, an {@code @AfterEach @Override} method with an assertion was a test case).
     * Another JUnit annotation that is not a test annotation ({@code @Tag}, {@code @Disabled}, …) changes nothing. The
     * tokens stage leaves the test cases of the own test class of a
     * datapoint out of its candidates and of its contextual information (Step 56,
     * {@link TestClassScope#isTestMethodOfTestClass}).
     *
     * @param method a method of a test class
     * @return whether the method is a test case
     */
    static boolean isTestCase(MethodDeclaration method) {
        if (method.getBody().isEmpty()) {
            return false;
        }
        if (hasTestAnnotation(method)) {
            // TODO: Check if the method contains method calls to auxiliary methods with assertions
            //      instead of discard the test method
            return true;
        }
        if (hasLifecycleAnnotation(method)) {
            return false;
        }
        return method.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals("Override"))
                && (method.getNameAsString().contains("test") || getNumberOfAssertions(method.getBody().get().getStatements()) > 0);
    }

    /** Whether a method is annotated with a test annotation of JUnit ({@link JUnitAnnotationType#isTestAnnotation}). */
    private static boolean hasTestAnnotation(MethodDeclaration method) {
        return method.getAnnotations().stream().anyMatch(a -> JUnitAnnotationType.isTestAnnotation(a.getName().getIdentifier()));
    }

    /**
     * Whether a method is annotated with one of the eight life-cycle annotations of JUnit
     * ({@link JUnitAnnotationType#isLifecycleAnnotation}: {@code @Before}, {@code @BeforeEach}, {@code @After}, …).
     */
    private static boolean hasLifecycleAnnotation(MethodDeclaration method) {
        return method.getAnnotations().stream().anyMatch(a -> JUnitAnnotationType.isLifecycleAnnotation(a.getName().getIdentifier()));
    }
}
