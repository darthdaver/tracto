package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.*;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.ast.type.PrimitiveType;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.types.ResolvedPrimitiveType;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import org.antlr.v4.runtime.misc.Triple;
import org.javatuples.Pair;
import org.javatuples.Triplet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.utils.LinkedIdentitySet;
import star.tracto.data.enums.*;
import star.tracto.data.exceptions.ServerErrorException;
import star.tracto.data.exceptions.ServerUnexpectedResponseCodeException;
import star.tracto.data.exceptions.TokenNotFoundException;
import star.tracto.lsp.antlr4.Antlr4Utils;
import star.tracto.preprocessing.builders.PartialOracleDatapointBuilder;
import star.tracto.preprocessing.builders.TestClazzDatapointsBuilder;
import star.tracto.preprocessing.builders.TokenStepBuilder;
import star.tracto.preprocessing.components.*;
import star.tracto.utils.FilesUtils;
import star.tracto.utils.JavaUtils;
import star.tracto.utils.javaParser.JavaParserUtils;
import star.tracto.utils.javaParser.NamedAnonymousClassDeclaration;
import star.tracto.utils.javaParser.DelombokCopies;
import star.tracto.utils.javaParser.PackageIndex;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

public class TokensUtils {

    /* The logger for the class. */
    private static final Logger logger = LoggerFactory.getLogger(TokensUtils.class);
    private static TokenIdentifiersCollector rootTokenIdentifiersCollector;
    private static TokenReferencesCollector rootTokenReferencesCollector;
    private static Set<String> rootUnsolvableTokens = new HashSet<>();
    private static Path repoSourcePath;
    private static Path repoTestPath;
    private static Path testPrefixClassPath;
    private static Path focalClassPath;
    private static HashMap<String, HashMap<String, List<String>>> clazzDatapointsErrors;
    private static final String streamClassReference = "java.util.stream.Stream";
    private static final String streamTypeParameter = "T";
    private static boolean streamFlag = false;
    private static Set<String> unsolvableTokens = new HashSet<>();
    private static boolean unsolvableWarn = false;
    /*
     * The forms of the test class whose datapoints are processed (Step 56): its original name and that name followed by
     * the suffix of each class the pipeline generates from it (OwnTestClass#forms), simple and qualified; and its package
     * ("" for the default package).
     */
    private static Set<String> ownTestClassNames = Set.of();
    private static Set<String> ownTestClassQualifiedNames = Set.of();
    private static String ownTestPackage = "";
    /*
     * The method the datapoint processed is made from (Step 56, rule (e) of TestClassScope#isTestMethodOfTestClass): the
     * name and the parameter types of its test prefix. Set when a datapoint starts (setDatapointMethod), cleared when a
     * test class starts (setOwnTestClass).
     */
    private static Optional<TestClassScope.DatapointMethod> datapointMethod = Optional.empty();
    /* The message recorded when the position of the target is not found in its test prefix. */
    static final String TARGET_POSITION_NOT_FOUND = "Target position not found in the test prefix: the local variables in scope are limited to the top level of the test prefix";

    /**
     * A support class to collect various types of candidate token identifiers categorized by their type when processing
     * an assertion.
     *
     */
    private static class TokenIdentifiersCollector {
        HashMap<String, List<Path>> classPathIdentifiers;
        HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers;
        HashMap<String, List<Type>> parameterIdentifiers;
        HashMap<String, List<ResolvedType>> lambdaIdentifiers;
        HashMap<String, List<MethodUsage>> methodIdentifiers;
        HashMap<String, List<ResolvedConstructorDeclaration>> constructorIdentifiers;
        HashMap<String, List<EnumConstantDeclaration>> enumIdentifiers;
        // The packages whose name can follow, by the name that follows (Step 44): the first names of the packages
        // where a class name can be written, the subpackages after the name of a package. Reset with the classes
        HashMap<String, String> packageIdentifiers = new HashMap<>();

        /*
         * Constructor to initialize the token identifiers' collector.
         * @param classPathIdentifiers A map of class identifiers, where the key is the identifier name and the value
         *                         is a list of TypeDeclarations representing the homonyms classes
         * @param fieldIdentifiers A map of field identifiers, where the key is the identifier name and the value
         *                         is a list of VariableDeclarator representing the homonyms fields
         * @param parameterIdentifiers A map of parameter identifiers, where the key is the identifier name and the value
         * @param lambdaIdentifiers A map of lambda identifiers, where the key is the identifier name and the value
         * @param methodIdentifiers A map of method identifiers, where the key is the identifier name and the value
         *                          is a list of MethodUsage representing the homonyms methods
         * @param constructorIdentifiers A map of constructor identifiers, where the key is the identifier name and
         *                               the value is a list of ResolvedConstructorDeclaration representing the
         *                               homonyms constructors
         * @param enumIdentifiers A map of enum constant identifiers, where the key is the identifier name and
         *                        the value is a list of EnumConstantDeclaration representing the
         *                        homonyms enum constants
         */
        public TokenIdentifiersCollector(
                HashMap<String, List<Path>> classPathIdentifiers,
                HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers,
                HashMap<String, List<Type>> parameterIdentifiers,
                HashMap<String, List<ResolvedType>> lambdaIdentifiers,
                HashMap<String, List<MethodUsage>> methodIdentifiers,
                HashMap<String, List<ResolvedConstructorDeclaration>> constructorIdentifiers,
                HashMap<String, List<EnumConstantDeclaration>> enumIdentifiers
        ) {
            this.classPathIdentifiers = classPathIdentifiers;
            this.fieldIdentifiers = fieldIdentifiers;
            this.parameterIdentifiers = parameterIdentifiers;
            this.lambdaIdentifiers = lambdaIdentifiers;
            this.methodIdentifiers = methodIdentifiers;
            this.constructorIdentifiers = constructorIdentifiers;
            this.enumIdentifiers = enumIdentifiers;
        }

        public TokenIdentifiersCollector() {
            this.classPathIdentifiers = new HashMap<>();
            this.fieldIdentifiers = new HashMap<>();
            this.parameterIdentifiers = new HashMap<>();
            this.lambdaIdentifiers = new HashMap<>();
            this.methodIdentifiers = new HashMap<>();
            this.constructorIdentifiers = new HashMap<>();
            this.enumIdentifiers = new HashMap<>();
        }

        public void setClassIdentifiersMap(HashMap<String, List<Path>> classIdentifiers) {
            this.classPathIdentifiers = classIdentifiers;
            this.packageIdentifiers = new HashMap<>();
        }

        public void setPackageIdentifiersMap(HashMap<String, String> packageIdentifiers) {
            this.packageIdentifiers = packageIdentifiers;
        }

        public void setFieldIdentifiersMap(HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers) {
            this.fieldIdentifiers = fieldIdentifiers;
        }

        public void setParameterIdentifiersMap(HashMap<String, List<Type>> parameterIdentifiers) {
            this.parameterIdentifiers = parameterIdentifiers;
        }

        public void setLambdaIdentifiersMap(HashMap<String, List<ResolvedType>> lambdaIdentifiers) {
            this.lambdaIdentifiers = lambdaIdentifiers;
        }

        public void setMethodIdentifiersMap(HashMap<String, List<MethodUsage>> methodIdentifiers) {
            this.methodIdentifiers = methodIdentifiers;
        }

        public void setConstructorIdentifiersMap(HashMap<String, List<ResolvedConstructorDeclaration>> constructorIdentifiers) {
            this.constructorIdentifiers = constructorIdentifiers;
        }

        public void setEnumIdentifiersMap(HashMap<String, List<EnumConstantDeclaration>> enumIdentifiers) {
            this.enumIdentifiers = enumIdentifiers;
        }
    }

    /**
     * A support class to collect the concrete element (CompilationUnit for class, MethodUsage for method or
     * constructor, and Type for field) references for the current token.
     *
     */
    private static class TokenReferencesCollector {
        ContextualInfoType contextualInfoType;
        HashMap<String, List<ResolvedType>> typeParametersReferences;
        HashMap<String, List<ResolvedType>> parametersReferences;
        HashMap<String, List<ResolvedType>> lambdaReferences;
        HashMap<String, List<Path>> currentClasses;
        HashMap<String, List<Path>> returnClasses;
        HashMap<String, List<Pair<VariableDeclarator,Type>>> fields;
        HashMap<String, List<MethodUsage>> methods;
        HashMap<String, List<ResolvedConstructorDeclaration>> constructors;
        HashMap<String, List<EnumConstantDeclaration>> enums;
        // The casts (Step 32). A frame opened by a parenthesis that is not the one of a call or of a statement (`if`,
        // `while`, ...): a parenthesized expression, or the type of a cast
        boolean parenthesizedExpression = false;
        // The tokens of the frame since it was opened (a nested group counts as its opening token)
        List<String> groupTokens = new ArrayList<>();
        // The classes of the cast that starts the parenthesized expression of the frame, `((T) expression)`
        HashMap<String, List<Path>> castClasses = new HashMap<>();
        // After `new`, until the class name ends (a qualified name, `new java.util.Random(` or `new Outer.Inner(`, Step 44)
        boolean afterNew = false;
        // The frame of a parenthesized expression just closed, `(value)`: its members follow if a dot follows (Step 44)
        Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> parenthesizedValue = null;
        // The frame of an argument of a call: the name of the method called and the position of the argument (Step 45)
        String callName = null;
        int argumentIndex = 0;
        // The values of the type variables known for the receiver of the method named last (`E` of `items.` for
        // `items.removeIf(`, Step 45): the types of the parameters of the method can use them
        HashMap<String, List<ResolvedType>> receiverTypeParameters = new HashMap<>();
        // The parameters of the lambdas whose body contains the frame, with their types (Step 45): in scope until the
        // end of the argument that holds the lambda
        HashMap<String, List<ResolvedType>> lambdaScope = new HashMap<>();
        // The type arguments of the class created by `new` (`new HashMap<String, List<Item>>(`, Step 45): the frame
        // opened by `<`, and the count of the `<` opened inside it
        boolean typeArguments = false;
        int typeArgumentsDepth = 0;
        // The parameter list of a lambda argument, `(a, b) ->` or `(Item a) ->` (Step 47): the frame opened by its `(`
        // where an argument of a call with a functional parameter starts, the position of the current parameter, and
        // the names declared so far with their types (given to the enclosing frame at the closing parenthesis)
        boolean lambdaParameterList = false;
        int lambdaParameterPosition = 0;
        HashMap<String, List<ResolvedType>> declaredLambdaParameters = new HashMap<>();


        public TokenReferencesCollector(
                ContextualInfoType contextualInfoType,
                HashMap<String, List<ResolvedType>> typeParametersReferences,
                HashMap<String, List<ResolvedType>> parametersReferences,
                HashMap<String, List<ResolvedType>> lambdaReferences,
                HashMap<String, List<Path>> currentClasses,
                HashMap<String, List<Path>> returnClasses,
                HashMap<String, List<Pair<VariableDeclarator,Type>>> fields,
                HashMap<String, List<MethodUsage>> methods,
                HashMap<String, List<ResolvedConstructorDeclaration>> constructors,
                HashMap<String, List<EnumConstantDeclaration>> enums
        ) {
            this.contextualInfoType = contextualInfoType;
            this.parametersReferences = parametersReferences;
            this.typeParametersReferences = typeParametersReferences;
            this.lambdaReferences = lambdaReferences;
            this.currentClasses = currentClasses;
            this.returnClasses = returnClasses;
            this.fields = fields;
            this.methods = methods;
            this.constructors = constructors;
            this.enums = enums;
        }

        public TokenReferencesCollector() {
            this.contextualInfoType = ContextualInfoType.INIT;
            this.typeParametersReferences = new HashMap<>();
            this.parametersReferences = new HashMap<>();
            this.lambdaReferences = new HashMap<>();
            this.currentClasses = new HashMap<>();
            this.returnClasses = new HashMap<>();
            this.fields = new HashMap<>();
            this.methods = new HashMap<>();
            this.constructors = new HashMap<>();
            this.enums = new HashMap<>();
        }

        public void setContextualInfoType(ContextualInfoType contextualInfoType) {
            this.contextualInfoType = contextualInfoType;
        }

        public void setTypeParameterReferences(HashMap<String,List<ResolvedType>> typeParametersReferences) {
            this.typeParametersReferences = typeParametersReferences;
        }

        public void setParameterReferences(HashMap<String, List<ResolvedType>> parametersReferences) {
            this.parametersReferences = parametersReferences;
        }

        public void setLambdaReferences(HashMap<String,List<ResolvedType>> lambdaReferences) {
            this.lambdaReferences = lambdaReferences;
        }

        public void setCurrentClasses(HashMap<String,List<Path>> currentClasses) {
            this.currentClasses = currentClasses;
        }

        public void setReturnClasses(HashMap<String,List<Path>> returnClasses) {
            this.returnClasses = returnClasses;
        }

        public void setFields(HashMap<String,List<Pair<VariableDeclarator,Type>>> fieldTypes) {
            this.fields = fieldTypes;
        }

        public void setMethods(HashMap<String,List<MethodUsage>> methods) {
            this.methods = methods;
        }

        public void setConstructors(HashMap<String,List<ResolvedConstructorDeclaration>> constructors) {
            this.constructors = constructors;
        }

        public void setEnums(HashMap<String,List<EnumConstantDeclaration>> enums) {
            this.enums = enums;
        }
    }

    /**
     * Processes the test prefix and the compilation unit of the test class and the focal class,
     * and generates a list of token steps from the target assertion
     *
     * @param repoRootPath the path to the repository root
     * @param testClazzDatapoints the test class datapoints to process
     * @return a pair containing the test class datapoints with the generated token steps and a map of processing errors
     */
    public static Pair<TestClazzDatapoints,HashMap<String, HashMap<String, List<String>>>> generateTokenSteps (
            Path repoRootPath,
            TestClazzDatapoints<OracleDatapoint> testClazzDatapoints
    ) throws IllegalStateException {
        // Create a map to store the processing errors when processing the datapoints
        clazzDatapointsErrors = new HashMap<>();
        // Define test class datapoints builder
        TestClazzDatapointsBuilder<PartialOracleDatapoint> testClazzDatapointsBuilder = new TestClazzDatapointsBuilder<>();
        // Define the set of literal tokens to be replaced with "LITERAL"
        Set<String> literalsSet = new HashSet<>(Arrays.asList(
                "DECIMAL_LITERAL", "HEX_LITERAL", "OCT_LITERAL", "BINARY_LITERAL",
                "FLOAT_LITERAL", "HEX_FLOAT_LITERAL", "BOOL_LITERAL",
                "CHAR_LITERAL", "STRING_LITERAL"
        ));
        // Retrieve the datapoints and the path of the test class and the focal class from the test class object
        List<OracleDatapoint> datapoints = testClazzDatapoints.datapoints();
        Path testClassPath = repoRootPath.resolve(testClazzDatapoints.testClass().filePath().substring(1));
        testPrefixClassPath = repoRootPath.resolve(testClazzDatapoints.testClass().prefixFilePath().substring(1));
        focalClassPath = repoRootPath.resolve(testClazzDatapoints.focalClass().filePath().substring(1));
        setOwnTestClass(testClazzDatapoints.testClass());
        String fqnTestClass = testClazzDatapoints.testClass().packageIdentifier() + "." + testClazzDatapoints.testClass().identifier();
        String fqnFocalClass = testClazzDatapoints.focalClass().packageIdentifier() + "." + testClazzDatapoints.focalClass().identifier();
        // Get the path of the test directory of the repository
        repoTestPath = Path.of(testClassPath.toString().replace(FilesUtils.getFQNPath(fqnTestClass).toString(), ""));
        // Get the path of the source directory of the repository
        repoSourcePath = Path.of(focalClassPath.toString().replace(FilesUtils.getFQNPath(fqnFocalClass).toString(), ""));

        try {
            // Get the compilation units for the test class and the focal class
            CompilationUnit tcCu = JavaParserUtils.getCompilationUnit(testPrefixClassPath);
            CompilationUnit fcCu = JavaParserUtils.getCompilationUnit(focalClassPath);
            // The split test cases, ending with their targets: they locate the position of each target in its prefix
            Optional<CompilationUnit> splitTestCu = parseSplitTestClass(testClassPath);
            // Check that the compilation units are not null
            if (tcCu == null || fcCu == null) {
                logger.error("Compilation unit is null for test class: " + testPrefixClassPath + " or focal class: " + focalClassPath);
                testClazzDatapointsBuilder.setDatapoints(new ArrayList<>());
                return new Pair<>(testClazzDatapointsBuilder.build(), clazzDatapointsErrors);
            }
            // A file without its primary type (for example the print of a class that could not be parsed, "???") gives
            // no test prefix: its test class is skipped with this message (TokensDataset), not the whole repository
            TypeDeclaration testPrefixClass = tcCu.getPrimaryType().orElseThrow(() -> new IllegalStateException(
                    "No primary type in the test prefix class " + testPrefixClassPath + ": the " + datapoints.size()
                            + " oracles of its test class are skipped"));
            TypeDeclaration focalClass = fcCu.getPrimaryType().orElseThrow(() -> new IllegalStateException(
                    "No primary type in the focal class " + focalClassPath + ": the " + datapoints.size()
                            + " oracles of its test class are skipped"));
            // Get the test prefixes from the test class (test cases and auxiliary methods defined in the test class)
            List<MethodDeclaration> testPrefixes = testPrefixClass.getMethods();

            testClazzDatapointsBuilder.setTestClass(testClazzDatapoints.testClass());
            testClazzDatapointsBuilder.setFocalClass(testClazzDatapoints.focalClass());
            testClazzDatapointsBuilder.setJunitVersion(testClazzDatapoints.junitVersion());
            // Define list of token steps to return
            List<PartialOracleDatapoint> partialOraclesDatapoints = new ArrayList<>();
            // Commented if statement for debug
            //if (testPrefixClass.getNameAsString().contains("ShelfReadyCompletenessTest_SplitTest")) {
            // Iterate over the oracle datapoints and process each test prefix and associated target assertion
            for (OracleDatapoint datapoint : datapoints) {
                // Get the test prefix from the datapoint
                Callable targetTestPrefix = datapoint.testPrefix();
                // Define partial oracle datapoints builder
                PartialOracleDatapointBuilder partialOracleDatapointBuilder = new PartialOracleDatapointBuilder();
                // The method of the prefix class the datapoint is made from, by name and signature (none: no datapoint,
                // as before; several of its name, none with its signature: an error for the oracle and no token steps)
                MethodDeclaration datapointPrefix;
                try {
                    datapointPrefix = testPrefixMethod(testPrefixes, targetTestPrefix).orElse(null);
                } catch (IllegalStateException e) {
                    logger.error(e.getMessage());
                    String name = targetTestPrefix.identifier();
                    clazzDatapointsErrors.putIfAbsent(name, new HashMap<>());
                    clazzDatapointsErrors.get(name).putIfAbsent(datapoint.target(), new ArrayList<>());
                    clazzDatapointsErrors.get(name).putIfAbsent("targetFound", new ArrayList<>());
                    clazzDatapointsErrors.get(name).putIfAbsent("targetMissing", new ArrayList<>());
                    clazzDatapointsErrors.get(name).get(datapoint.target()).add(e.getMessage());
                    continue;
                }
                // Iterate over the test methods to find the one the datapoint is made from
                for (MethodDeclaration testPrefix : testPrefixes) {
                    if (testPrefix == datapointPrefix) {
                        List<Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>>> tokenIdentifiersStack = new ArrayList<>();
                        rootTokenIdentifiersCollector = new TokenIdentifiersCollector();
                        rootTokenReferencesCollector = new TokenReferencesCollector();
                        resetDatapointState();
                        setDatapointMethod(testPrefix);
                        // Get the target assertion from the test prefix
                        String targetAssertion = datapoint.target();

                        logger.info("Processing test class " + (testPrefixClass.getFullyQualifiedName().isPresent() ? testPrefixClass.getFullyQualifiedName().get() : testPrefixClass.getNameAsString()) + " - target assertion: " + targetAssertion);
                        // Commented if statement for debug
                        //if (targetAssertion.replaceAll(" ","").contains("assertEquals(List.of(\"a\", \"h\"), map.get(ShelfReadyFieldsBooks.TAG250).get(\"032@\"));".replaceAll(" ",""))) {
                        try {
                            // Setup error map for the test class
                            clazzDatapointsErrors.putIfAbsent(testPrefix.getNameAsString(), new HashMap<>());
                            // Setup error map for the test case
                            clazzDatapointsErrors.get(testPrefix.getNameAsString()).putIfAbsent(targetAssertion, new ArrayList<>());
                            clazzDatapointsErrors.get(testPrefix.getNameAsString()).putIfAbsent("targetFound", new ArrayList<>());
                            clazzDatapointsErrors.get(testPrefix.getNameAsString()).putIfAbsent("targetMissing", new ArrayList<>());
                            // Setup the root token identifiers amd references collector
                            setUpRootTokenIdentifiers(tcCu, testPrefix, targetAssertion, targetPosition(splitTestCu, testPrefix, targetTestPrefix));
                            setupRootTokenReferences(rootTokenReferencesCollector, rootTokenIdentifiersCollector);
                            TokenIdentifiersCollector currentTokenIdentifiersCollector = cloneRootTokenIdentifiers();
                            TokenReferencesCollector currentTokenReferences = new TokenReferencesCollector(); //cloneRootTokenReferences();
                            rootUnsolvableTokens = new HashSet<>(unsolvableTokens);
                            tokenIdentifiersStack.add(new Triplet<>(currentTokenIdentifiersCollector, currentTokenReferences, unsolvableTokens));
                            // Initialize the list of token steps
                            List<TokenStep> tokenSteps = new ArrayList<>();
                            // Split the target assertion into tokens
                            List<String> tokens = Antlr4Utils.tokenizeSnippet(targetAssertion);
                            // Check that the first token is a valid JUnit assertion method (the census excludes the
                            // other targets with the same function, design item 26)
                            if (!TestUtils.startsWithJUnitAssertion(tokens)) {
                                IllegalArgumentException e = notAJUnitAssertion(tokens);
                                String message = "Assertion do not start with JUnit api (do not implemented yet): " + targetAssertion + " - " + e.getMessage();
                                logger.error(message);
                                clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                logger.error("********************************************************************");
                                logger.error("Stack trace:");
                                for (StackTraceElement ste : e.getStackTrace()) {
                                    logger.error("\tat " + ste.toString());
                                }
                                logger.error("********************************************************************");
                                continue;
                            }
                            // Log target assertion
                            logger.info("Target assertion: " + targetAssertion);
                            logger.info("Target assertion tokens: " + tokens.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(", ")));
                            // Start with an empty partial snippet
                            String partialSnippet = "";
                            // Iterate over the tokens to build the token steps
                            for (int i = 0; i < tokens.size(); i++) {
                                // Get the current token to process
                                String token = tokens.get(i);
                                logger.info("Partial Oracle: " + partialSnippet);
                                logger.info("Processing token: " + token);
                                // Define a new token step builder for the current token step
                                TokenStepBuilder tokenStepBuilder = new TokenStepBuilder();
                                tokenStepBuilder.setPartialSnippet(partialSnippet);
                                // In the first step, we know that the next possible tokens are only JUnit assertion methods
                                if (partialSnippet.isEmpty()) {
                                    tokenStepBuilder.setNextPossibleJavaTokens(Arrays.stream(JUnitAssertionType.values()).map(a -> a.getAssertionMethodName()).collect(Collectors.toList()));
                                    tokenStepBuilder.setNextPossibleProjectTokens(new ArrayList<>());
                                    tokenStepBuilder.setNextPossibleGenericTokens(new ArrayList<>());
                                    tokenStepBuilder.setSyntaxCorrect(false);
                                    tokenStepBuilder.setTarget("ASSERT:" + tokens.get(0));
                                    tokenStepBuilder.setContextualInfos(new ArrayList<>());
                                    tokenSteps.add(tokenStepBuilder.build());
                                    partialSnippet += token;
                                    continue;
                                }
                                // Define the list of next possible tokens, divided by type
                                List<String> adjustedNextJavaTokens = new ArrayList<>();
                                List<String> adjustedNextConcreteTokens = new ArrayList<>();
                                List<String> adjustedNextGenericTokens = new ArrayList<>();
                                // Collect the list of possible raw next tokens using ANTLR4 (they need to be processed afterward)
                                List<String> nextANTLRTokens = Antlr4Utils.parseSnippet(JUnitAssertionType.fromString(tokens.get(0)), partialSnippet, 600);
                                // If ANTLR4 returns an empty list of candidates and the token is not a semicolon
                                // (terminal symbol in Java statements), raise an exception because the expression
                                // do not follow the Java syntax imposed by the grammar
                                if (nextANTLRTokens.isEmpty() && !token.equals(";")) {
                                    IllegalStateException exception = new IllegalStateException("Unexpected empty token candidates after partial snippet: " + partialSnippet + " and token: " + token);
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(exception.getMessage());
                                    throw exception;
                                }
                                // Process the list of raw ANTLR next tokens
                                for (String nextANTLRToken : nextANTLRTokens) {
                                    if (literalsSet.contains(nextANTLRToken)) {
                                        adjustedNextGenericTokens.add(nextANTLRToken);
                                    } else if (nextANTLRToken.equals("IDENTIFIER")) {
                                        if (!Antlr4Utils.getAntlrToken(tokens.get(i - 1)).equals(AntlrToken.IDENTIFIER)) {
                                            adjustedNextConcreteTokens.addAll(classNameCandidates(currentTokenIdentifiersCollector));
                                            for (String packageName : new TreeSet<>(currentTokenIdentifiersCollector.packageIdentifiers.keySet())) {
                                                if (!adjustedNextConcreteTokens.contains(packageName)) {
                                                    adjustedNextConcreteTokens.add(packageName);
                                                }
                                            }
                                            adjustedNextConcreteTokens.addAll(methodCandidates(currentTokenIdentifiersCollector, tokens.subList(0, i)));
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.constructorIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.fieldIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.parameterIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.lambdaIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.enumIdentifiers.keySet());
                                        }
                                        if (streamFlag && Antlr4Utils.getAntlrToken(tokens.get(i - 1)).equals(AntlrToken.LPAREN) && !adjustedNextGenericTokens.contains(token) && !adjustedNextConcreteTokens.contains(token) && !adjustedNextJavaTokens.contains(token) && ((i-2) > 0) && !tokens.get(i-2).equals("collect")) {
                                            adjustedNextConcreteTokens.add("LAMBDA_PARAM");
                                        }
                                        // The parameter of a lambda argument of a call (Step 45)
                                        if (!adjustedNextConcreteTokens.contains("LAMBDA_PARAM") && lambdaArgumentExpected(tokenIdentifiersStack)) {
                                            adjustedNextConcreteTokens.add("LAMBDA_PARAM");
                                        }
                                    } else {
                                        adjustedNextJavaTokens.add(nextANTLRToken);
                                    }
                                }
                                logger.info("Next java tokens: " + adjustedNextJavaTokens.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(", ")));
                                logger.info("Next concrete tokens: " + adjustedNextConcreteTokens.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(", ")));
                                logger.info("Next generic tokens: " + adjustedNextGenericTokens.stream().map(t -> "\"" + t + "\"").collect(Collectors.joining(", ")));
                                // If the target token is not in the list of next possible tokens, warn about the
                                // Impossibility to provide the target token among the candidates (it can happen for
                                // example when the token is an identifier from an external library impossible to
                                // process by JavaParser)
                                if (!adjustedNextConcreteTokens.contains(token) && !adjustedNextJavaTokens.contains(token) && !adjustedNextGenericTokens.contains(token)) {
                                    // If the token type is not a literal warn about the impossibility to provide the
                                    // token among the candidates
                                    if (!literalsSet.contains(Antlr4Utils.getAntlrToken(token).toString()) && !adjustedNextConcreteTokens.contains("LAMBDA_PARAM")) {
                                        String message = "Unexpected token: " + token + " not found in the collected list of candidate tokens: " + partialSnippet;
                                        logger.error(message);
                                        clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                        clazzDatapointsErrors.get(testPrefix.getNameAsString()).get("targetMissing").add(token);
                                    } else {
                                        // If the token is a literal, is the model responsible for generating the specific token
                                        clazzDatapointsErrors.get(testPrefix.getNameAsString()).get("targetFound").add(Antlr4Utils.getAntlrToken(token) + ":" + token);
                                    }
                                } else {
                                    // Token found among the candidates
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get("targetFound").add(Antlr4Utils.getAntlrToken(token) + ":" + token);
                                }
                                // Build the token step
                                tokenStepBuilder.setNextPossibleGenericTokens(adjustedNextGenericTokens);
                                tokenStepBuilder.setNextPossibleProjectTokens(adjustedNextConcreteTokens);
                                tokenStepBuilder.setNextPossibleJavaTokens(adjustedNextJavaTokens);
                                tokenStepBuilder.setSyntaxCorrect(false);
                                boolean lambdaArgumentParameter = Antlr4Utils.getAntlrToken(token) == AntlrToken.IDENTIFIER
                                        && adjustedNextConcreteTokens.contains("LAMBDA_PARAM") && lambdaArgumentExpected(tokenIdentifiersStack);
                                if ((streamFlag && Antlr4Utils.getAntlrToken(tokens.get(i - 1)).equals(AntlrToken.LPAREN) && !adjustedNextGenericTokens.contains(token) && !adjustedNextConcreteTokens.contains(token) && !adjustedNextJavaTokens.contains(token)  && ((i-2) > 0) && !tokens.get(i-2).equals("collect"))
                                        || (lambdaArgumentParameter && !adjustedNextConcreteTokens.contains(token) && i + 1 < tokens.size() && tokens.get(i + 1).equals("->"))
                                        || (lambdaArgumentParameter && !adjustedNextConcreteTokens.contains(token) && tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1).getValue1().lambdaParameterList && namesALambdaParameter(tokens, i))) {
                                    tokenStepBuilder.setTarget("LAMBDA_PARAM" + ":" + token);
                                    logger.info("Target: LAMBDA_PARAM" + ":" + token + "\n");
                                } else {
                                    tokenStepBuilder.setTarget(Antlr4Utils.getAntlrToken(token) + ":" + token);
                                    logger.info("Target: " + Antlr4Utils.getAntlrToken(token) + ":" + token + "\n");
                                }
                                //tokenStepBuilder.setContextualInfos(tokenIdentifiersStack.stream().map(t -> generateTokenStepContextualInfo(t.getValue1())).collect(Collectors.toList()));
                                tokenStepBuilder.setContextualInfos(List.of(generateTokenStepContextualInfo(tokenIdentifiersStack.get(tokenIdentifiersStack.size()-1).getValue1(), true)));
                                tokenSteps.add(tokenStepBuilder.build());
                                // Update the partial snippet
                                partialSnippet = appendToken(partialSnippet, token);
                                // Update the token identifiers and references collectors
                                Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> updatedCollectors = updateTokenIdentifiersAndReferences(tokenIdentifiersStack, token, tokens.get(i - 1), testPrefixClass, testPrefix.getNameAsString(), targetAssertion);
                                currentTokenIdentifiersCollector = updatedCollectors.getValue0();
                                currentTokenReferences = updatedCollectors.getValue1();
                                unsolvableTokens = updatedCollectors.getValue2();
                            }
                            // Build the partial oracle datapoint
                            partialOracleDatapointBuilder.setTestPrefix(targetTestPrefix);
                            partialOracleDatapointBuilder.setTarget(targetAssertion);
                            partialOracleDatapointBuilder.setDatapoints(tokenSteps);
                            partialOraclesDatapoints.add(partialOracleDatapointBuilder.build());
                        } catch (Exception | StackOverflowError e) {
                            logger.error(e.getMessage());
                            clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(e.getMessage() != null ? e.getMessage() : e.toString());
                            logger.error("********************************************************************");
                            logger.error("Stack trace:");
                            for (StackTraceElement ste : e.getStackTrace()) {
                                logger.error("\tat " + ste.toString());
                            }
                            logger.error("********************************************************************");
                        }
                        //}
                        break;
                    }
                }
            }
            //}
            testClazzDatapointsBuilder.setDatapoints(partialOraclesDatapoints);
        } catch (IOException e) {
            logger.error("Error reading file: " + testPrefixClassPath);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
        return new Pair<>(testClazzDatapointsBuilder.build(), clazzDatapointsErrors);
    }

    /**
     * The error of a target (or of a partial oracle) that does not start with a JUnit assertion
     * ({@link TestUtils#startsWithJUnitAssertion(List)}): with the message of the exception that
     * {@link JUnitAssertionType#fromString} throws for its first token ({@link JUnitAssertionType#noConstantMessage}, one
     * text for both), so that the message of the check ends as before design item 26. Without tokens it throws
     * {@link IndexOutOfBoundsException}, as the check did before: the datapoint gets the message of that exception as
     * its error, and no token steps.
     *
     * @param tokens the tokens of the target ({@link Antlr4Utils#tokenizeSnippet})
     */
    private static IllegalArgumentException notAJUnitAssertion(List<String> tokens) {
        return new IllegalArgumentException(JUnitAssertionType.noConstantMessage(tokens.get(0)));
    }

    private static String getNextToken(
            TestClazzDatapoints<PartialOracleDatapoint> tokenStep,
            Path nextTokenPath,
            String apiURL
    ) {
        // ObjectMapper for JSON processing
        ObjectMapper objectMapper = new ObjectMapper();
        Path nextTokenFilePath = nextTokenPath.resolve("token-step.json");

        try {
            objectMapper.writeValue(nextTokenFilePath.toFile(), List.of(tokenStep));
            HttpURLConnection mlModelApiConn = (HttpURLConnection) new URL(apiURL).openConnection();
            mlModelApiConn.setRequestMethod("GET");
            mlModelApiConn.connect();
            int responseCode = mlModelApiConn.getResponseCode();
            String nextToken;
            if (responseCode == HttpURLConnection.HTTP_OK) {
                nextToken = new String(mlModelApiConn.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            } else if (responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
                // Handle 404 response
                String errorResponse = new String(mlModelApiConn.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
                throw new TokenNotFoundException(errorResponse);
            } else if (responseCode == HttpURLConnection.HTTP_INTERNAL_ERROR) {
                throw new ServerErrorException("Unexpected internal error: " + responseCode);
            } else {
                throw new ServerUnexpectedResponseCodeException("Unexpected response code: " + responseCode);
            }
            mlModelApiConn.disconnect();
            return nextToken;
        } catch (IOException e) {
            throw new RuntimeException("Error writing JSON to file", e);
        }
    }

    public static boolean detectPatternRepetition(
            List<String> tokens,
            int minLen,
            int maxLen,
            int maxRepeats) {

        int tokenCount = tokens.size();
        // Check if we have enough tokens to detect repetition
        if (tokenCount < minLen * maxRepeats) {
            return false;
        }
        // Check from largest to smallest pattern
        for (int patternLen = Math.min(maxLen, tokenCount / maxRepeats);
             patternLen >= minLen;
             patternLen--) {
            // Get pattern from end of list
            List<String> pattern = tokens.subList(
                    tokenCount - patternLen,
                    tokenCount
            );
            // Count repetitions going backward
            int repeats = 1;
            int pos = tokenCount - patternLen;

            while (pos >= patternLen && repeats < maxRepeats) {
                // Get previous segment
                List<String> prevSegment = tokens.subList(
                        pos - patternLen,
                        pos
                );
                // Compare segments
                if (prevSegment.equals(pattern)) {
                    repeats++;
                    pos -= patternLen;
                } else {
                    break;
                }
            }
            // If pattern repeats enough times, return info
            if (repeats >= maxRepeats) {
                return true;
            }
        }
        return false;
    }

    /**
     * Joins the next token to a partial oracle, the same way in the tokens dataset and at inference (Step 28): a
     * keyword is followed by a space, and preceded by one when it follows an operand (an identifier, a literal, a
     * {@code )} or a {@code ]}), so that it is not joined to it ({@code x instanceof T}, not {@code xinstanceof T},
     * that the lexer reads as one identifier); the other tokens are joined without spaces.
     *
     * @param partialSnippet the partial oracle
     * @param token the next token
     * @return the partial oracle followed by the token
     */
    /**
     * The simple name of the class of a key of the class references: its qualified name, with type arguments
     * ({@code java.util.List<com.acme.Item>} → {@code List}, Step 49). Before, the text between the last dot and the last
     * {@code <}: a qualified type argument put the dot after the {@code <}, and the substring failed (the error
     * {@code Range [131, 126) out of bounds} of dataset v1, on a key holding the description of an object).
     */
    static String simpleClassName(String classNameKey) {
        int typeArguments = classNameKey.indexOf('<');
        String rawName = typeArguments == -1 ? classNameKey : classNameKey.substring(0, typeArguments);
        return rawName.substring(rawName.lastIndexOf('.') + 1);
    }

    static String appendToken(String partialSnippet, String token) {
        if (!AntlrToken.isAtomicKeywordToken(Antlr4Utils.getAntlrToken(token))) {
            // Two names in a row (a declaration: `(Item a) ->`, `x instanceof Item a`) are separated (Step 47: before,
            // `Itema`, which the grammar reads as one name)
            boolean twoNames = !partialSnippet.isEmpty() && !token.isEmpty()
                    && Character.isJavaIdentifierPart(partialSnippet.charAt(partialSnippet.length() - 1))
                    && Character.isJavaIdentifierPart(token.charAt(0));
            return partialSnippet + (twoNames ? " " : "") + token;
        }
        boolean afterOperand = false;
        if (!partialSnippet.isEmpty()) {
            char last = partialSnippet.charAt(partialSnippet.length() - 1);
            afterOperand = Character.isJavaIdentifierPart(last) || last == ')' || last == ']' || last == '"' || last == '\'';
        }
        return partialSnippet + (afterOperand ? " " : "") + token + " ";
    }

    /**
     * The generated oracle, the status and the message of a generation that ended with {@code ;} (Step 27): when the
     * target assertion is assigned to a variable, the declaration of the variable is joined with the generated
     * assertion (the generated text is kept as it is), and the statement must parse.
     *
     * @param datapoint the oracle datapoint
     * @param generatedAssertion the assertion generated
     * @return the generated oracle, its status ({@code OK} or {@code ERROR}) and the message (empty if {@code OK})
     */
    static List<String> completedInference(OracleDatapoint datapoint, String generatedAssertion) {
        String generated = datapoint.statement(generatedAssertion);
        if (datapoint.assignment() != null) {
            Optional<String> problem = JavaParserUtils.statementParseProblem(generated);
            if (problem.isPresent()) {
                return List.of(generated, "ERROR", "The generated assertion with the declaration of its variable is not a statement: "
                        + generated + " - " + problem.get());
            }
        }
        return List.of(generated, "OK", "");
    }

    public static Pair<List<List<String>>,HashMap<String, HashMap<String, List<String>>>> generateInference(
            Path repoRootPath,
            Path nextTokenPath,
            String apiURL,
            TestClazzDatapoints<OracleDatapoint> testClazzDatapoints
    ) throws IllegalStateException {
        // Define the set of literal tokens to be replaced with "LITERAL"
        Set<String> literalsSet = new HashSet<>(Arrays.asList(
                "DECIMAL_LITERAL", "HEX_LITERAL", "OCT_LITERAL", "BINARY_LITERAL",
                "FLOAT_LITERAL", "HEX_FLOAT_LITERAL", "BOOL_LITERAL",
                "CHAR_LITERAL", "STRING_LITERAL"
        ));
        List<List<String>> inferenceList = new ArrayList<>();
        // Create a map to store the processing errors when processing the datapoints
        clazzDatapointsErrors = new HashMap<>();
        // Retrieve the datapoints and the path of the test class and the focal class from the test class object
        List<OracleDatapoint> datapoints = testClazzDatapoints.datapoints();
        Path testClassPath = repoRootPath.resolve(testClazzDatapoints.testClass().filePath().substring(1));
        Path relativeTestClassPath = Path.of(testClazzDatapoints.testClass().filePath());
        testPrefixClassPath = repoRootPath.resolve(testClazzDatapoints.testClass().prefixFilePath().substring(1));
        focalClassPath = repoRootPath.resolve(testClazzDatapoints.focalClass().filePath().substring(1));
        setOwnTestClass(testClazzDatapoints.testClass());
        String fqnTestClass = testClazzDatapoints.testClass().packageIdentifier() + "." + testClazzDatapoints.testClass().identifier();
        String fqnFocalClass = testClazzDatapoints.focalClass().packageIdentifier() + "." + testClazzDatapoints.focalClass().identifier();
        // Get the path of the test directory of the repository
        repoTestPath = Path.of(testClassPath.toString().replace(FilesUtils.getFQNPath(fqnTestClass).toString(), ""));
        // Get the path of the source directory of the repository
        repoSourcePath = Path.of(focalClassPath.toString().replace(FilesUtils.getFQNPath(fqnFocalClass).toString(), ""));
        try {
            // Get the compilation units for the test class and the focal class
            CompilationUnit tcCu = JavaParserUtils.getCompilationUnit(testPrefixClassPath);
            CompilationUnit fcCu = JavaParserUtils.getCompilationUnit(focalClassPath);
            // The split test cases, ending with their targets: they locate the position of each target in its prefix
            Optional<CompilationUnit> splitTestCu = parseSplitTestClass(testClassPath);
            // Check that the compilation units are not null
            if (tcCu == null || fcCu == null) {
                logger.error("Compilation unit is null for test class: " + testPrefixClassPath + " or focal class: " + focalClassPath);
                return new Pair<>(new ArrayList<>(), clazzDatapointsErrors);
            }
            TypeDeclaration testPrefixClass = tcCu.getPrimaryType().get();
            TypeDeclaration focalClass = fcCu.getPrimaryType().get();
            // Get the test prefixes from the test class (test cases and auxiliary methods defined in the test class)
            List<MethodDeclaration> testPrefixes = testPrefixClass.getMethods();
            // Commented if statement for debug
            //if (testPrefixClass.getNameAsString().contains("MarcFactoryTest_SplitTestPrefix")) {
            int datapointCounter = 0;
            // Iterate over the oracle datapoints and process each test prefix and associated target assertion
            for (OracleDatapoint datapoint : datapoints) {
                List<String> oracleInference = new ArrayList<>();
                String datapointId = testClazzDatapoints.testClass().identifier() + "-" + datapoint.testPrefix().identifier() + "-" + datapointCounter++;
                oracleInference.add(datapointId);
                oracleInference.add(relativeTestClassPath.toString());
                oracleInference.add(testClazzDatapoints.testClass().identifier());
                oracleInference.add(datapoint.testPrefix().identifier());
                oracleInference.add(datapoint.testPrefix().signature());
                oracleInference.add(datapoint.testPrefix().body());
                // The target statement as written in the test (with the declaration of its variable, if assigned)
                oracleInference.add(datapoint.statement(datapoint.target()));
                // Get the test prefix from the datapoint
                Callable targetTestPrefix = datapoint.testPrefix();
                // Set flag to check if the prefix has been found
                boolean prefixFound = false;
                // The method of the prefix class the datapoint is made from, by name and signature (none: "Test prefix
                // not found", as before; several of its name, none with its signature: the oracle ends with that error)
                MethodDeclaration datapointPrefix = null;
                String prefixError = "Test prefix not found";
                try {
                    datapointPrefix = testPrefixMethod(testPrefixes, targetTestPrefix).orElse(null);
                } catch (IllegalStateException e) {
                    logger.error(e.getMessage());
                    prefixError = e.getMessage();
                    String name = targetTestPrefix.identifier();
                    clazzDatapointsErrors.putIfAbsent(name, new HashMap<>());
                    clazzDatapointsErrors.get(name).putIfAbsent(datapointId + "::" + "inference", new ArrayList<>());
                    clazzDatapointsErrors.get(name).get(datapointId + "::" + "inference").add(e.getMessage());
                }
                // Iterate over the test methods to find the one the datapoint is made from
                for (MethodDeclaration testPrefix : testPrefixes) {
                    if (testPrefix == datapointPrefix) {
                        long startTime = System.currentTimeMillis();
                        prefixFound = true;
                        List<Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>>> tokenIdentifiersStack = new ArrayList<>();
                        rootTokenIdentifiersCollector = new TokenIdentifiersCollector();
                        rootTokenReferencesCollector = new TokenReferencesCollector();
                        resetDatapointState();
                        setDatapointMethod(testPrefix);
                        // Get the target assertion from the test prefix
                        String targetAssertion = datapointId + "::" + "inference";
                        logger.info("Processing test class " + (testPrefixClass.getFullyQualifiedName().isPresent() ? testPrefixClass.getFullyQualifiedName().get() : testPrefixClass.getNameAsString()));
                        // Commented if statement for debug
                        //if (targetAssertion.contains("assertEquals(\"type, Leader, Leader_recordLength, Leader_recordStatus, Leader_typeOfRecord, \" + \"Leader_bibliographicLevel, Leader_typeOfControl, Leader_characterCodingScheme, \" + \"Leader_indicatorCount, Leader_subfieldCodeCount, Leader_baseAddressOfData, \" + \"Leader_encodingLevel, Leader_descriptiveCatalogingForm, Leader_multipartResourceRecordLevel, \" + \"Leader_lengthOfTheLengthOfFieldPortion, Leader_lengthOfTheStartingCharacterPositionPortion, \" + \"Leader_lengthOfTheImplementationDefinedPortion, Leader_undefined, ControlNumber, ControlNumberIdentifier, \" + \"LatestTransactionTime, PhysicalDescription, PhysicalDescription_categoryOfMaterial, \" + \"PhysicalDescription_specificMaterialDesignation, GeneralInformation, \" + \"GeneralInformation_dateEnteredOnFile, GeneralInformation_typeOfDateOrPublicationStatus, \" + \"GeneralInformation_date1, GeneralInformation_date2, \" + \"GeneralInformation_placeOfPublicationProductionOrExecution, GeneralInformation_language, \" + \"GeneralInformation_modifiedRecord, GeneralInformation_catalogingSource, \" + \"GeneralInformation_frequency, GeneralInformation_regularity, \" + \"GeneralInformation_typeOfContinuingResource, GeneralInformation_formOfOriginalItem, \" + \"GeneralInformation_formOfItem, GeneralInformation_natureOfEntireWork, \" + \"GeneralInformation_natureOfContents, GeneralInformation_governmentPublication, \" + \"GeneralInformation_conferencePublication, \" + \"GeneralInformation_originalAlphabetOrScriptOfTitle, GeneralInformation_entryConvention, \" + \"IdIntifiedByLocal_source, IdIntifiedByLocal, IdIntifiedByLocal_agency, \" + \"Issn_levelOfInternationalInterest, Issn, \" + \"SystemControlNumber_organizationCode, \" + \"SystemControlNumber, SystemControlNumber_recordNumber, SystemControlNumber_organization, \" + \"AdminMetadata_languageOfCataloging, \" + \"AdminMetadata_descriptionConventions, AdminMetadata_transcribingAgency, AdminMetadata_catalogingAgency, \" + \"Language_translationIndication, Language, Language_sourceOfCode, Place_country, ClassificationDdc_full, \" + \"ClassificationDdc_editionType, ClassificationDdc_classificationSource, ClassificationDdc, \" + \"Classification_classificationPortion, Classification_classificationPortion_zdbs, \" + \"Classification_source, Classification_full, Title_subtitle, \" + \"Title_responsibilityStatement, Title_mainTitle, Title_titleAddedEntry, \" + \"Title_nonfilingCharacters, Title_partName, ParallelTitle_mainTitle, ParallelTitle_type, \" + \"ParallelTitle_displayText, ParallelTitle_noteAndAddedEntry, \" + \"Publication_sequenceOfPublishingStatements, Publication_agent, Publication_place, \" + \"DatesOfPublication, DatesOfPublication_format, NumberingPeculiarities, \" + \"BemerkungenZurTitelaufnahme, \" + \"RSWKKette_nummerDesKettengliedes, RSWKKette_0, RSWKKette_a, \" + \"RSWKKette_nummerDerRSWKKette, RSWKKette_D, RSWKKette_5, AddedCorporateName, AddedCorporateName_full, \" + \"AddedCorporateName_authorityRecordControlNumber, \" + \"AddedCorporateName_authorityRecordControlNumber_recordNumber, \" + \"AddedCorporateName_authorityRecordControlNumber_organization, \" + \"AddedCorporateName_authorityRecordControlNumber_organizationCode, \" + \"AddedCorporateName_entryType, AddedCorporateName_nameType, PartOf_relation, PartOf_displayConstant, \" + \"PartOf_recordControlNumber, PartOf_noteController, PartOf_recordControlNumber_recordNumber, \" + \"PartOf_recordControlNumber_organization, PartOf_recordControlNumber_organizationCode, PartOf, \" + \"PrecededBy, PrecededBy_relation, PrecededBy_recordControlNumber_organization, \" + \"PrecededBy_recordControlNumber_recordNumber, PrecededBy_typeOfRelationship, \" + \"PrecededBy_recordControlNumber, PrecededBy_recordControlNumber_organizationCode, \" + \"PrecededBy_noteController, Bestandsinformationen, Bestandsinformationen_9, \" + \"Bestandsinformationen_d, \" + \"Bestandsinformationen_artDerRessource, Bestandsinformationen_b, Bestandsinformationen_c, \" + \"Bestandsinformationen_h, Bestandsinformationen_g\", StringUtils.join(keys, \", \"))")) {
                        // Start with an empty partial snippet
                        String partialSnippet = "";
                        try {
                            // Setup error map for the test class
                            clazzDatapointsErrors.putIfAbsent(testPrefix.getNameAsString(), new HashMap<>());
                            // Setup error map for the test case
                            clazzDatapointsErrors.get(testPrefix.getNameAsString()).putIfAbsent(targetAssertion, new ArrayList<>());
                            // Setup the root token identifiers amd references collector
                            setUpRootTokenIdentifiers(tcCu, testPrefix, targetAssertion, targetPosition(splitTestCu, testPrefix, targetTestPrefix));
                            setupRootTokenReferences(rootTokenReferencesCollector, rootTokenIdentifiersCollector);
                            TokenIdentifiersCollector currentTokenIdentifiersCollector = cloneRootTokenIdentifiers();
                            TokenReferencesCollector currentTokenReferences = new TokenReferencesCollector(); //cloneRootTokenReferences();
                            rootUnsolvableTokens = new HashSet<>(unsolvableTokens);
                            tokenIdentifiersStack.add(new Triplet<>(currentTokenIdentifiersCollector, currentTokenReferences, new HashSet<>(rootUnsolvableTokens)));
                            unsolvableWarn = false;
                            // Iterate over the tokens to build the token steps
                            while (!partialSnippet.endsWith(";")) {
                                // Define a new token step builder for the current token step
                                TokenStepBuilder tokenStepBuilder = new TokenStepBuilder();
                                // Define partial oracle datapoints builder
                                PartialOracleDatapointBuilder partialOracleDatapointBuilder = new PartialOracleDatapointBuilder();
                                // Define test class datapoints builder
                                TestClazzDatapointsBuilder<PartialOracleDatapoint> testClazzDatapointsBuilder = new TestClazzDatapointsBuilder<>();
                                tokenStepBuilder.setPartialSnippet(partialSnippet);
                                // In the first step, we know that the next possible tokens are only JUnit assertion methods
                                if (partialSnippet.isEmpty()) {
                                    tokenStepBuilder.setNextPossibleJavaTokens(Arrays.stream(JUnitAssertionType.values()).map(a -> a.getAssertionMethodName()).collect(Collectors.toList()));
                                    tokenStepBuilder.setNextPossibleProjectTokens(new ArrayList<>());
                                    tokenStepBuilder.setNextPossibleGenericTokens(new ArrayList<>());
                                    tokenStepBuilder.setSyntaxCorrect(false);
                                    tokenStepBuilder.setTarget("");
                                    tokenStepBuilder.setContextualInfos(new ArrayList<>());
                                    partialOracleDatapointBuilder.setTestPrefix(targetTestPrefix);
                                    partialOracleDatapointBuilder.setTarget("");
                                    partialOracleDatapointBuilder.setDatapoints(List.of(tokenStepBuilder.build()));
                                    testClazzDatapointsBuilder.setTestClass(testClazzDatapoints.testClass());
                                    testClazzDatapointsBuilder.setFocalClass(testClazzDatapoints.focalClass());
                                    testClazzDatapointsBuilder.setJunitVersion(testClazzDatapoints.junitVersion());
                                    testClazzDatapointsBuilder.setDatapoints(List.of(partialOracleDatapointBuilder.build()));
                                    // Get the next token from the model
                                    String nextToken = getNextToken(
                                            testClazzDatapointsBuilder.build(),
                                            nextTokenPath,
                                            apiURL
                                    );
                                    if (unsolvableTokens.contains(nextToken) && !unsolvableWarn) {
                                        logger.warn("The token generated by the model is valid but cannot be further processed by the symbolic module: \" + nextToken + \" after partial snippet: \" + partialSnippet;");
                                        unsolvableWarn = true;
                                    } else if (unsolvableWarn && (Antlr4Utils.getAntlrToken(nextToken).equals(AntlrToken.DOT) || Antlr4Utils.getAntlrToken(nextToken).equals(AntlrToken.LPAREN))) {
                                        String message = "Generated an access token: " + nextToken + " after a token that is valid but cannot further processed: " + partialSnippet;
                                        clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                        throw new IllegalStateException(message);
                                    } else {
                                        unsolvableWarn = false;
                                        unsolvableTokens = new HashSet<>();
                                    }
                                    partialSnippet += nextToken;
                                    continue;
                                }
                                List<String> tokens = Antlr4Utils.tokenizeSnippet(partialSnippet);

                                // Check that the first token is a valid JUnit assertion method (with the function of
                                // the census, design item 26)
                                if (!TestUtils.startsWithJUnitAssertion(tokens)) {
                                    IllegalArgumentException e = notAJUnitAssertion(tokens);
                                    String message = "Assertion do not start with JUnit api (do not implemented yet): " + targetAssertion + " - " + e.getMessage();
                                    logger.error(message);
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                    logger.error("********************************************************************");
                                    logger.error("Stack trace:");
                                    for (StackTraceElement ste : e.getStackTrace()) {
                                        logger.error("\tat " + ste.toString());
                                    }
                                    logger.error("********************************************************************");
                                    long endTime = System.currentTimeMillis();
                                    long duration = endTime - startTime;
                                    oracleInference.add(partialSnippet);
                                    oracleInference.add("ERROR");
                                    oracleInference.add(Long.toString(duration));
                                    oracleInference.add(message);
                                    break;
                                }
                                if (detectPatternRepetition(tokens, 2, 10, 3)) {
                                    String message = "The partial oracle present a suspicious pattern repetition: " + partialSnippet + " - aborted.";
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                    throw new IllegalStateException(message);
                                }
                                // Define the list of next possible tokens, divided by type
                                List<String> adjustedNextJavaTokens = new ArrayList<>();
                                List<String> adjustedNextConcreteTokens = new ArrayList<>();
                                List<String> adjustedNextGenericTokens = new ArrayList<>();
                                // Collect the list of possible raw next tokens using ANTLR4 (they need to be processed afterward)
                                List<String> nextANTLRTokens = Antlr4Utils.parseSnippet(JUnitAssertionType.fromString(tokens.get(0)), partialSnippet, 300);
                                // If ANTLR4 returns an empty list of candidates and the token is not a semicolon
                                // (terminal symbol in Java statements), raise an exception because the expression
                                // do not follow the Java syntax imposed by the grammar
                                if (nextANTLRTokens.isEmpty()) {
                                    IllegalStateException exception = new IllegalStateException("Unexpected empty token candidates after partial snippet: " + partialSnippet);
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(exception.getMessage());
                                    long endTime = System.currentTimeMillis();
                                    long duration = endTime - startTime;
                                    oracleInference.add(partialSnippet);
                                    oracleInference.add("ERROR");
                                    oracleInference.add(Long.toString(duration));
                                    oracleInference.add(exception.getMessage());
                                    break;
                                }
                                // Process the list of raw ANTLR next tokens
                                for (int i = 0; i < nextANTLRTokens.size(); i++) {
                                    String nextANTLRToken = nextANTLRTokens.get(i);
                                    if (literalsSet.contains(nextANTLRToken)) {
                                        adjustedNextGenericTokens.add(nextANTLRToken);
                                    } else if (nextANTLRToken.equals("IDENTIFIER")) {
                                        if (!Antlr4Utils.getAntlrToken(tokens.get(tokens.size() - 1)).equals(AntlrToken.IDENTIFIER)) {
                                            adjustedNextConcreteTokens.addAll(classNameCandidates(currentTokenIdentifiersCollector));
                                            for (String packageName : new TreeSet<>(currentTokenIdentifiersCollector.packageIdentifiers.keySet())) {
                                                if (!adjustedNextConcreteTokens.contains(packageName)) {
                                                    adjustedNextConcreteTokens.add(packageName);
                                                }
                                            }
                                            adjustedNextConcreteTokens.addAll(methodCandidates(currentTokenIdentifiersCollector, tokens));
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.constructorIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.fieldIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.parameterIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.lambdaIdentifiers.keySet());
                                            adjustedNextConcreteTokens.addAll(currentTokenIdentifiersCollector.enumIdentifiers.keySet());
                                        }
                                        if (streamFlag && Antlr4Utils.getAntlrToken(tokens.get(tokens.size() - 1)).equals(AntlrToken.LPAREN) && ((tokens.size()-2) > 0) && !tokens.get(tokens.size()-2).equals("collect")) {
                                            adjustedNextConcreteTokens.add("LAMBDA_PARAM");
                                        }
                                        // The parameter of a lambda argument of a call (Step 45)
                                        if (!adjustedNextConcreteTokens.contains("LAMBDA_PARAM") && lambdaArgumentExpected(tokenIdentifiersStack)) {
                                            adjustedNextConcreteTokens.add("LAMBDA_PARAM");
                                        }
                                    } else {
                                        adjustedNextJavaTokens.add(nextANTLRToken);
                                    }
                                }
                                // Build the token step
                                tokenStepBuilder.setNextPossibleGenericTokens(adjustedNextGenericTokens);
                                tokenStepBuilder.setNextPossibleProjectTokens(adjustedNextConcreteTokens);
                                tokenStepBuilder.setNextPossibleJavaTokens(adjustedNextJavaTokens);
                                tokenStepBuilder.setSyntaxCorrect(false);
                                //tokenStepBuilder.setContextualInfos(tokenIdentifiersStack.stream().map(t -> generateTokenStepContextualInfo(t.getValue1())).collect(Collectors.toList()));
                                tokenStepBuilder.setContextualInfos(List.of(generateTokenStepContextualInfo(tokenIdentifiersStack.get(tokenIdentifiersStack.size()-1).getValue1(), true)));
                                partialOracleDatapointBuilder.setTestPrefix(targetTestPrefix);
                                partialOracleDatapointBuilder.setTarget("");
                                partialOracleDatapointBuilder.setDatapoints(List.of(tokenStepBuilder.build()));
                                testClazzDatapointsBuilder.setTestClass(testClazzDatapoints.testClass());
                                testClazzDatapointsBuilder.setFocalClass(testClazzDatapoints.focalClass());
                                testClazzDatapointsBuilder.setJunitVersion(testClazzDatapoints.junitVersion());
                                testClazzDatapointsBuilder.setDatapoints(List.of(partialOracleDatapointBuilder.build()));
                                // Get the next token from the model
                                String nextToken = getNextToken(
                                        testClazzDatapointsBuilder.build(),
                                        nextTokenPath,
                                        apiURL
                                );

                                if (unsolvableTokens.contains(nextToken) && !unsolvableWarn) {
                                    logger.warn("The token generated by the model is valid but cannot be further processed by the symbolic module: \" + nextToken + \" after partial snippet: \" + partialSnippet;");
                                    unsolvableWarn = true;
                                } else if (unsolvableWarn && (Antlr4Utils.getAntlrToken(nextToken).equals(AntlrToken.DOT) || Antlr4Utils.getAntlrToken(nextToken).equals(AntlrToken.LPAREN))) {
                                    String message = "Generated an access token: " + nextToken + " after a token that is valid but cannot further processed: " + partialSnippet;
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                    throw new IllegalStateException(message);
                                } else {
                                    unsolvableWarn = false;
                                    unsolvableTokens = new HashSet<>();
                                }

                                if (AntlrToken.isIllegalToken(Antlr4Utils.getAntlrToken(nextToken), Antlr4Utils.getAntlrToken(tokens.get(tokens.size() - 1)))) {
                                    String message = "Illegal token generated by the model: " + nextToken + " after partial snippet: " + partialSnippet;
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(message);
                                    throw new IllegalStateException(message);
                                }

                                // Update the partial snippet
                                partialSnippet = appendToken(partialSnippet, nextToken);
                                // Update the token identifiers and references collectors
                                Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> updatedCollectors = updateTokenIdentifiersAndReferences(tokenIdentifiersStack, nextToken, tokens.get(tokens.size() - 1), testPrefixClass, testPrefix.getNameAsString(), targetAssertion);
                                currentTokenIdentifiersCollector = updatedCollectors.getValue0();
                                currentTokenReferences = updatedCollectors.getValue1();
                                unsolvableTokens = updatedCollectors.getValue2();
                            }
                            if (partialSnippet.endsWith(";")) {
                                long endTime = System.currentTimeMillis();
                                long duration = endTime - startTime;
                                List<String> completed = completedInference(datapoint, partialSnippet);
                                if (!completed.get(2).isEmpty()) {
                                    logger.error(completed.get(2));
                                    clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(completed.get(2));
                                }
                                oracleInference.add(completed.get(0));
                                oracleInference.add(completed.get(1));
                                oracleInference.add(Long.toString(duration));
                                oracleInference.add(completed.get(2));
                            }
                        } catch (Exception | StackOverflowError e) {
                            long endTime = System.currentTimeMillis();
                            long duration = endTime - startTime;
                            logger.error(e.getMessage());
                            unsolvableTokens = new HashSet<>();
                            clazzDatapointsErrors.get(testPrefix.getNameAsString()).get(targetAssertion).add(e.getMessage() != null ? e.getMessage() : e.toString());
                            oracleInference.add(partialSnippet);
                            oracleInference.add("ERROR");
                            oracleInference.add(Long.toString(duration));
                            oracleInference.add(e.getMessage() != null ? e.getMessage() : e.toString());
                            logger.error("********************************************************************");
                            logger.error("Stack trace:");
                            for (StackTraceElement ste : e.getStackTrace()) {
                                logger.error("\tat " + ste.toString());
                            }
                            logger.error("********************************************************************");
                        }
                        //}
                        break;
                    }
                }
                if (!prefixFound) {
                    oracleInference.add("");
                    oracleInference.add("ERROR");
                    oracleInference.add("0");
                    oracleInference.add(prefixError);
                }
                inferenceList.add(oracleInference);
            }
            //}
        } catch (IOException e) {
            logger.error("Error reading file: " + testPrefixClassPath);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
        return new Pair<>(inferenceList, clazzDatapointsErrors);
    }



    /**
     * Clears the state of the processing of a target that is kept in static fields, so that the token steps of a target do
     * not depend on the targets processed before it (Step 36): the flag telling that the current value is a
     * {@code Stream} (set by {@code list.stream()}, cleared only by a {@code ->}, it was kept by the next targets, which
     * got the {@code LAMBDA_PARAM} placeholder and the {@code LAMBDA_CALL} contextual information) and the tokens that
     * cannot be processed further (read by the inference only; they were kept unless a later generated token cleared
     * them).
     */
    private static void resetDatapointState() {
        streamFlag = false;
        unsolvableTokens = new HashSet<>();
        unsolvableWarn = false;
    }

    /**
     * Sets the test class whose datapoints are processed (Step 56): a split test never meets its own test class. No form
     * of the class (its original name, the name of its normalized, split or prefix class) is offered as a class name
     * ({@link #isOwnTestClassName}), and the record of a form, or of a type nested in one, written into the contextual
     * information has no test method ({@link #contextClassRecord}) and no body that holds an assertion (design item 25,
     * also for the called methods and constructors: {@link #contextCallableRecord}). Before, the original test class was
     * offered to its own split tests as a class of the package, and a value of the prefix class (a local variable, the
     * result of a helper method) wrote the record of that class with the bodies of the split tests.
     *
     * @param testClass the test class record of the datapoints (named with the suffix of the split class)
     */
    private static void setOwnTestClass(TestClazz testClass) {
        Set<String> names = OwnTestClass.forms(testClass.identifier());
        String packageName = testClass.packageIdentifier() == null ? "" : testClass.packageIdentifier();
        Set<String> qualifiedNames = new LinkedHashSet<>();
        for (String name : names) {
            qualifiedNames.add(packageName.isEmpty() ? name : packageName + "." + name);
        }
        ownTestClassNames = names;
        ownTestClassQualifiedNames = qualifiedNames;
        ownTestPackage = packageName;
        datapointMethod = Optional.empty();
    }

    /**
     * Sets the method the datapoint that starts is made from (Step 56, rule (e) of
     * {@link TestClassScope#isTestMethodOfTestClass}): its test prefix. The datapoint of a method the split leaves whole
     * is made from that method, which the other datapoints of the class are offered and shown as a helper: it is left
     * out of the lists of methods and of the records of the class of that datapoint only.
     *
     * @param testPrefix the test prefix of the datapoint, a method of the prefix class
     */
    private static void setDatapointMethod(MethodDeclaration testPrefix) {
        datapointMethod = Optional.of(TestClassScope.DatapointMethod.of(testPrefix));
    }

    /** Whether a class name is the name of a form of the test class of the datapoints processed (Step 56). */
    private static boolean isOwnTestClassName(String name) {
        return ownTestClassNames.contains(name);
    }

    /**
     * The record of a class written into the contextual information of a token step: the record of a form of the test
     * class of the datapoint, or of a type nested in one, without its test methods and without the method of the
     * datapoint (Step 56), its bodies that hold an assertion hidden (design item 25); the record of any other class with
     * all its methods and bodies. Before, a type nested in the test class was another class: described whole, its test
     * methods included.
     */
    private static Clazz contextClassRecord(TypeDeclaration<?> typeDeclaration) {
        if (isDeclaredInOwnTestClass(typeDeclaration)) {
            return TestUtils.processTestClassForContextualInfo(typeDeclaration, datapointMethod);
        }
        return TestUtils.processTypeDeclarationForContextualInfo(typeDeclaration);
    }

    /**
     * The record of a called method or constructor written into the contextual information of a token step (design
     * item 25): declared in the own test class of the datapoint ({@link #isOfOwnTestClass}), without its body and its
     * Javadoc when its body holds an assertion or it is a test method, and when it has no declaration whose body can be
     * judged and its body text is not empty (fail closed); a record without body text is left as it is; the record of
     * any other method as before.
     */
    private static Callable contextCallableRecord(MethodUsage method) {
        return TestUtils.processCallable(method, isOfOwnTestClass(method.getDeclaration()));
    }

    /** The same for a called constructor. */
    private static Callable contextCallableRecord(ResolvedConstructorDeclaration constructor) {
        return TestUtils.processCallable(constructor, isOfOwnTestClass(constructor));
    }

    /**
     * Whether a declaration of a parsed file is declared in the own test class of the datapoints processed (Step 56,
     * design item 25): in a form of the class (its original, normalized, split or prefix class) or in a type declared
     * inside one, at any depth, decided by its enclosing types ({@link TestClassScope#isOfTestClass}: the outermost type
     * that contains it). Before, only a member of a form was of the class.
     */
    private static boolean isDeclaredInOwnTestClass(Node declaration) {
        return TestClassScope.isOfTestClass(declaration, ownTestClassNames, ownTestPackage);
    }

    /**
     * Whether a resolved method or constructor is declared in the own test class of the datapoints processed, by the
     * qualified name of its declaring type (it needs no declaration node): the qualified name of a form of the class, or
     * that name followed by a dot (a type nested in a form). A declaring type that cannot be named is not of the class.
     * Used for a record without a declaration ({@link #isOfOwnTestClass}).
     */
    private static boolean isDeclaredInOwnTestClass(ResolvedMethodLikeDeclaration callable) {
        Optional<String> qualifiedName = declaringTypeName(callable);
        return qualifiedName.isPresent() && ownTestClassQualifiedNames.stream().anyMatch(own -> qualifiedName.get().startsWith(own)
                && (qualifiedName.get().length() == own.length() || qualifiedName.get().charAt(own.length()) == '.'));
    }

    /**
     * Whether a method whose test-method check threw in a method collector is declared in a form of the own test class
     * itself, by the qualified name of its declaring type: such a method is left out of the lists (fix wave 2), since it
     * could be one of its test methods (rules (b) to (e) of {@link TestClassScope#isTestMethodOfTestClass} need its
     * declaration); a method of any other class is kept, as before. A method of a type nested in the class is kept too:
     * it is a test method by its test annotation only (controller's ruling A on Task 22), and the check throws for a
     * method without a method declaration, which has none (the implicit accessor of a record nested in the class,
     * whose node is the record). A declaring type that cannot be named keeps the method. The check rarely throws for a
     * method of the test class: the source roots come before the jars in the solver, so its declaration has its node;
     * the one case found is the implicit accessor of a component of a record test class (left out).
     */
    private static boolean isDeclaredInAFormOfOwnTestClass(ResolvedMethodLikeDeclaration method) {
        return declaringTypeName(method).filter(ownTestClassQualifiedNames::contains).isPresent();
    }

    /** The qualified name of the type that declares a resolved method or constructor, if it can be named. */
    private static Optional<String> declaringTypeName(ResolvedMethodLikeDeclaration callable) {
        try {
            return Optional.of(callable.declaringType().getQualifiedName());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /**
     * Whether a resolved method or constructor written into the contextual information is declared in the own test
     * class: by its declaration ({@link TestClassScope#declarationOf}, the one its record is built from) when it has
     * one, otherwise by the qualified name of its declaring type.
     */
    private static boolean isOfOwnTestClass(ResolvedMethodLikeDeclaration callable) {
        Optional<CallableDeclaration<?>> declaration = TestClassScope.declarationOf(callable);
        return declaration.isPresent() ? isDeclaredInOwnTestClass(declaration.get()) : isDeclaredInOwnTestClass(callable);
    }

    public static TokenIdentifiersCollector cloneRootTokenIdentifiers () {
        TokenIdentifiersCollector clonedTokenIdentifierCollector = new TokenIdentifiersCollector(
                new HashMap<>(rootTokenIdentifiersCollector.classPathIdentifiers),
                new HashMap<>(rootTokenIdentifiersCollector.fieldIdentifiers),
                new HashMap<>(rootTokenIdentifiersCollector.parameterIdentifiers),
                new HashMap<>(rootTokenIdentifiersCollector.lambdaIdentifiers),
                new HashMap<>(rootTokenIdentifiersCollector.methodIdentifiers),
                new HashMap<>(rootTokenIdentifiersCollector.constructorIdentifiers),
                new HashMap<>(rootTokenIdentifiersCollector.enumIdentifiers)
        );
        clonedTokenIdentifierCollector.setPackageIdentifiersMap(new HashMap<>(rootTokenIdentifiersCollector.packageIdentifiers));
        return clonedTokenIdentifierCollector;
    }

    public static TokenReferencesCollector cloneRootTokenReferences () {
        TokenReferencesCollector clonedTokenReferencesCollector = new TokenReferencesCollector(
                rootTokenReferencesCollector.contextualInfoType,
                new HashMap<>(rootTokenReferencesCollector.typeParametersReferences),
                new HashMap<>(rootTokenReferencesCollector.parametersReferences),
                new HashMap<>(rootTokenReferencesCollector.lambdaReferences),
                new HashMap<>(rootTokenReferencesCollector.currentClasses),
                new HashMap<>(rootTokenReferencesCollector.returnClasses),
                new HashMap<>(rootTokenReferencesCollector.fields),
                new HashMap<>(rootTokenReferencesCollector.methods),
                new HashMap<>(rootTokenReferencesCollector.constructors),
                new HashMap<>(rootTokenReferencesCollector.enums)
        );
        return clonedTokenReferencesCollector;
    }

    /**
     * The class names offered as candidates at a token step, in ascending order of {@code String.compareTo} (Step 55).
     * The class identifiers are a {@code HashMap}, where the names of one bucket come out in the order in which they
     * were put and removed: the order depended on the generated classes of the package of the test class, put and then
     * removed (Step 26), so on which test classes had been split.
     */
    private static List<String> classNameCandidates(TokenIdentifiersCollector collector) {
        return collector.classPathIdentifiers.keySet().stream().sorted().toList();
    }

    /**
     * The names of the methods offered as candidates after the given tokens of the partial oracle (Step 39): the void
     * methods only where a call needs no value ({@link VoidCalls#allowed}), in the order of the identifiers.
     */
    private static List<String> methodCandidates(TokenIdentifiersCollector collector, List<String> previousTokens) {
        if (VoidCalls.allowed(previousTokens)) {
            return new ArrayList<>(collector.methodIdentifiers.keySet());
        }
        List<String> names = new ArrayList<>();
        for (Map.Entry<String, List<MethodUsage>> entry : collector.methodIdentifiers.entrySet()) {
            if (!VoidCalls.allVoid(entry.getValue())) {
                names.add(entry.getKey());
            }
        }
        return names;
    }

    /**
     * Resets the token identifiers map for the given compilation units (test class and focal class) and the test prefix
     * method declaration.
     * This is useful to clear any previously collected token identifiers before processing a new test case or a new
     * expression within the same test case.
     *
     * @param tcCu the compilation unit of the test class
     * @param tp the method declaration of the test prefix
     * @param targetAssertion the target assertion to process
     * @param targetPosition the block (or switch entry) of the test prefix that contained the target
     *                       ({@link TargetScope#targetPosition}): the local variables and the parameters collected are the
     *                       ones in scope there. If empty, the local variables declared at the top level of the test
     *                       prefix and all the parameters declared within its body are collected
     */
    public static void setUpRootTokenIdentifiers (
            CompilationUnit tcCu,
            MethodDeclaration tp,
            String targetAssertion,
            Optional<Node> targetPosition
    ) {
        TargetScope.Declarations declarationsInScope = targetPosition.map(TargetScope::declarationsInScope).orElse(null);
        if (declarationsInScope == null) {
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).add(TARGET_POSITION_NOT_FOUND);
        }
        // Get the primary type of the test class to collect fields and methods defined within it
        TypeDeclaration tc = tcCu.getPrimaryType().get();
        // Collect the fields defined within the test class and the test prefix (immediately accessible)
        HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldTypeIdentifiers = new HashMap<>();
        try {
            // All the fields of the test class (package-private included) and the fields it inherits
            updateHashMapOfTestClassFieldIdentifiers(fieldTypeIdentifiers, tc);
            if (declarationsInScope != null) {
                updateHashMapOfVariableIdentifiers(fieldTypeIdentifiers, declarationsInScope.variables());
            } else {
                updateHashMapOfFieldTypeIdentifiers(fieldTypeIdentifiers, tp, 0);
            }
        } catch (Exception e) {
            String message = "Error collecting root variables type identifiers for test case: " + tp.getNameAsString() + " - " + e.getMessage();
            logger.error(message);
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).add(e.getMessage());
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
        // Collect the list of classes imported within the test class and the focal class, and the ones defined within
        // the same package of the test class or the focal class (immediately accessible)
        HashMap<String, List<Path>> typeDeclarationPathIdentifiers = new HashMap<>();
        List<List<Pair<Modifier.Keyword, Boolean>>> typeDeclModifiersRules = List.of(List.of(
                new Pair(Modifier.Keyword.PROTECTED, Boolean.valueOf(false)),
                new Pair(Modifier.Keyword.PRIVATE, Boolean.valueOf(false))
        ));
        try {
            List<String> errorMessages = new ArrayList<>();
            updateHashMapOfTypeDeclarationPathIdentifiers(typeDeclarationPathIdentifiers, List.of(repoTestPath, repoSourcePath), testPrefixClassPath, typeDeclModifiersRules, errorMessages);
            updateHashMapOfTypeDeclarationPathIdentifiers(typeDeclarationPathIdentifiers, List.of(repoSourcePath), focalClassPath, typeDeclModifiersRules, errorMessages);
            // The classes nested in the test class, java.lang (the generated classes are removed after the try)
            updateHashMapOfRootClassIdentifiers(typeDeclarationPathIdentifiers, tcCu, testPrefixClassPath);
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).addAll(errorMessages);
        } catch (Exception e) {
            String message = "Error collecting root type declaration identifiers for test case: " + tp.getNameAsString() + " - " + e.getMessage();
            logger.error(message);
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).add(e.getMessage());
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
        // No class generated by the pipeline (Step 26) and no form of the own test class (Step 56) among the class names,
        // outside the try so that it happens whatever failed before (fix wave 2: a collection that threw left them)
        typeDeclarationPathIdentifiers.keySet().removeIf(name -> isGeneratedClassName(name) || isOwnTestClassName(name));
        // Collect the parameters in scope at the position of the target (of the test method, of the enclosing catch
        // clauses and lambda expressions)
        HashMap<String, List<Type>> parameterIdentifiers = new HashMap<>();
        try {
            if (declarationsInScope != null) {
                updateHashMapOfParameterIdentifiers(parameterIdentifiers, declarationsInScope.parameters());
            } else {
                updateHashMapOfParameterIdentifiers(parameterIdentifiers, tp);
            }
        } catch (Exception e) {
            String message = "Error collecting parameter identifiers for test case: " + tp.getNameAsString() + " - " + e.getMessage();
            logger.error(message);
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).add(e.getMessage());
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
        // Collect the list of methods defined within the test class (immediately accessible)
        HashMap<String, List<MethodUsage>> methodUsageIdentifiers = new HashMap<>();
        try {
            updateHashMapOfTestClassMethodIdentifiers(methodUsageIdentifiers, tc);
        } catch (Exception e) {
            String message = "Error collecting root method usage identifiers for test case: " + tp.getNameAsString() + " - " + e.getMessage();
            logger.error(message);
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).add(e.getMessage());
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
        // Collect the members imported statically (Step 25)
        HashMap<String, List<EnumConstantDeclaration>> enumConstantIdentifiers = new HashMap<>();
        try {
            updateHashMapsOfStaticImportIdentifiers(methodUsageIdentifiers, fieldTypeIdentifiers, parameterIdentifiers, enumConstantIdentifiers, tcCu);
        } catch (Exception e) {
            String message = "Error collecting the static imports for test case: " + tp.getNameAsString() + " - " + e.getMessage();
            logger.error(message);
            clazzDatapointsErrors.get(tp.getNameAsString()).get(targetAssertion).add(message);
        }
        // Setup the token identifiers map
        rootTokenIdentifiersCollector.setClassIdentifiersMap(typeDeclarationPathIdentifiers);
        rootTokenIdentifiersCollector.setFieldIdentifiersMap(fieldTypeIdentifiers);
        rootTokenIdentifiersCollector.setMethodIdentifiersMap(methodUsageIdentifiers);
        rootTokenIdentifiersCollector.setParameterIdentifiersMap(parameterIdentifiers);
        rootTokenIdentifiersCollector.setEnumIdentifiersMap(enumConstantIdentifiers);
        // The first names of the packages, for a fully qualified class name (Step 44)
        rootTokenIdentifiersCollector.setPackageIdentifiersMap(firstPackageNames());
    }

    /** The first names of the packages of the source roots, each the name of its package (Step 44). */
    private static HashMap<String, String> firstPackageNames() {
        HashMap<String, String> packages = new HashMap<>();
        for (String name : PackageIndex.ofSolver().firstNames()) {
            packages.put(name, name);
        }
        return packages;
    }

    public static void setupRootTokenReferences (
            TokenReferencesCollector tokenReferencesCollector,
            TokenIdentifiersCollector tokenIdentifiersCollector
    ) {
        tokenReferencesCollector.setCurrentClasses(tokenIdentifiersCollector.classPathIdentifiers);
        HashMap<String,List<MethodUsage>> methods = new HashMap<>();
        updateHashMapOfMethodUsageReferencesFromIdentifiers(methods,tokenIdentifiersCollector.methodIdentifiers);
        tokenReferencesCollector.setMethods(methods);
        HashMap<String,List<ResolvedType>> parameters = new HashMap<>();
        updateHashMapOfParameterReferencesFromIdentifiers(parameters,tokenIdentifiersCollector.parameterIdentifiers);
        tokenReferencesCollector.setParameterReferences(parameters);
        HashMap<String,List<Pair<VariableDeclarator,Type>>> fields = new HashMap<>();
        updateHashMapOfFieldTypeReferencesFromIdentifiers(fields,tokenIdentifiersCollector.fieldIdentifiers);
        tokenReferencesCollector.setFields(fields);
        for (Map.Entry<String,List<Pair<VariableDeclarator,Type>>> entry: fields.entrySet()) {
            collectTypeParametersReferencesFromFieldIdentifiers(entry.getValue(), tokenReferencesCollector);
        }
        // The enum constants imported statically (Step 25)
        HashMap<String,List<EnumConstantDeclaration>> enums = new HashMap<>();
        updateHashMapOfEnumConstantReferencesFromIdentifiers(enums, tokenIdentifiersCollector.enumIdentifiers);
        tokenReferencesCollector.setEnums(enums);
    }

    private static void updateHashMapOfFieldTypeReferencesFromIdentifiers(
            HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldTypeReferences,
            HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldTypeIdentifiers
    ) {
        for (Map.Entry<String,List<Pair<VariableDeclarator,Type>>> entry: fieldTypeIdentifiers.entrySet()) {
            String fieldName = entry.getKey();
            for (Pair<VariableDeclarator,Type> fieldEntry: entry.getValue()) {
                VariableDeclarator variable = fieldEntry.getValue0();
                Type fieldType = fieldEntry.getValue1();
                String fieldKey;
                if (fieldType.isReferenceType()) {
                    try {
                        ResolvedType fieldResolvedType = fieldType.asReferenceType().resolve();
                        while (fieldResolvedType.isArray()) {
                            fieldResolvedType = fieldResolvedType.asArrayType().getComponentType();
                        }
                        if (fieldResolvedType.isReferenceType()) {
                            fieldKey = fieldResolvedType.asReferenceType().getQualifiedName() + "." + fieldName;
                        } else if (fieldResolvedType.isTypeVariable()) {
                            fieldKey = fieldResolvedType.asTypeParameter().getContainerQualifiedName() + "<" + fieldResolvedType.asTypeParameter().getName() + ">";
                        } else {
                            fieldKey = fieldName;
                        }
                    } catch (Exception e) {
                        fieldKey = fieldName;
                    }
                } else {
                    fieldKey = fieldName;
                }
                if (!fieldTypeReferences.containsKey(fieldKey)) {
                    fieldTypeReferences.put(fieldKey, new ArrayList<>());
                }
                boolean isAlreadyPresent = fieldTypeReferences.get(fieldKey).stream().anyMatch(t -> t.getValue0().equals(variable) && t.getValue1().equals(fieldType));
                if (!isAlreadyPresent) {
                    fieldTypeReferences.get(fieldKey).add(new Pair<>(variable,fieldType));
                }
            }
        }
    }

    private static void updateHashMapOfLambdaReferencesFromIdentifiers(
            HashMap<String, List<ResolvedType>> lambdaReferences,
            HashMap<String, List<ResolvedType>> lambdaIdentifiers
    ) {
        for (Map.Entry<String,List<ResolvedType>> entry: lambdaIdentifiers.entrySet()) {
            String fieldKey = entry.getKey();
            for (ResolvedType fieldEntry: entry.getValue()) {
                if (!lambdaReferences.containsKey(fieldKey)) {
                    lambdaReferences.put(fieldKey, new ArrayList<>());
                }
                boolean isAlreadyPresent = lambdaReferences.get(fieldKey).stream().anyMatch(t -> t.equals(fieldEntry));
                if (!isAlreadyPresent) {
                    lambdaReferences.get(fieldKey).add(fieldEntry);
                }
            }
        }
    }

    private static void updateHashMapOfMethodUsageReferencesFromIdentifiers(
            HashMap<String, List<MethodUsage>> methodUsageReferences,
            HashMap<String, List<MethodUsage>> methodUsageIdentifiers
    ) {
        for (Map.Entry<String,List<MethodUsage>> entry: methodUsageIdentifiers.entrySet()) {
            String methodName = entry.getKey();
            for (MethodUsage methodUsage: entry.getValue()) {
                String declaringTypeQualifiedName = methodUsage.declaringType().getQualifiedName();
                String methodKey = declaringTypeQualifiedName + "." + methodName;
                if (!methodUsageReferences.containsKey(methodKey)) {
                    methodUsageReferences.put(methodKey, new ArrayList<>());
                }
                boolean isAlreadyPresent = methodUsageReferences.get(methodKey).stream().anyMatch(t -> t.equals(methodUsage));
                if (!isAlreadyPresent) {
                    methodUsageReferences.get(methodKey).add(methodUsage);
                }
            }
        }
    }

    private static void updateHashMapOfParameterReferencesFromIdentifiers(
            HashMap<String, List<ResolvedType>> parameterReferences,
            HashMap<String, List<Type>> parameterIdentifiers
    ) {
        for (Map.Entry<String,List<Type>> entry: parameterIdentifiers.entrySet()) {
            String parameterKey = entry.getKey();
            for (Type type: entry.getValue()) {
                try {
                    ResolvedType resolvedType = LambdaTypes.parameterType(type);
                    while (resolvedType.isArray()) {
                        resolvedType = resolvedType.asArrayType().getComponentType();
                    }
                    if (resolvedType.isReferenceType()) {
                        String qualifiedName = resolvedType.asReferenceType().getQualifiedName();
                        parameterKey = qualifiedName + "." + parameterKey;
                    }
                    if (!parameterReferences.containsKey(parameterKey)) {
                        parameterReferences.put(parameterKey, new ArrayList<>());
                    }
                    final ResolvedType resolvedTypeToCompare = resolvedType;
                    boolean isAlreadyPresent = parameterReferences.get(parameterKey).stream().anyMatch(t -> t.equals(resolvedTypeToCompare));
                    if (!isAlreadyPresent) {
                        parameterReferences.get(parameterKey).add(resolvedType);
                    }
                } catch (Exception e) {
                    logger.error("Error resolving reference type " + type + " (from parameter " + parameterKey + "): " + e.getMessage() /*+ " - " + e.getStackTrace()*/);
                    logger.error("********************************************************************");
                    logger.error("Stack trace:");
                    for (StackTraceElement ste : e.getStackTrace()) {
                        logger.error("\tat " + ste.toString());
                    }
                    logger.error("********************************************************************");
                }
            }
        }
    }

    private static void updateHashMapOfEnumConstantReferencesFromIdentifiers(
            HashMap<String, List<EnumConstantDeclaration>> enumConstantReferences,
            HashMap<String, List<EnumConstantDeclaration>> enumConstantIdentifiers
    ) {
        for (Map.Entry<String,List<EnumConstantDeclaration>> entry: enumConstantIdentifiers.entrySet()) {
            for (EnumConstantDeclaration enumConstant: entry.getValue()) {
                String enumKey = entry.getKey();
                Optional<Node> parentNode = enumConstant.getParentNode();
                Optional<EnumDeclaration> enumDeclaration = Optional.empty();
                while(parentNode.isPresent() && !enumDeclaration.isPresent()) {
                    if (parentNode.get() instanceof EnumDeclaration) {
                        enumDeclaration = Optional.of((EnumDeclaration) parentNode.get());
                        break;
                    }
                    parentNode = parentNode.get().getParentNode();
                }
                if (enumDeclaration.isPresent()) {
                    enumKey = enumDeclaration.get().getNameAsString() + "." + enumKey;
                    if (enumDeclaration.get().asTypeDeclaration().getFullyQualifiedName().isPresent()) {
                        enumKey = enumDeclaration.get().asTypeDeclaration().getFullyQualifiedName().get() + "." + entry.getKey();
                    }
                }
                if (!enumConstantReferences.containsKey(enumKey)) {
                    enumConstantReferences.put(enumKey, new ArrayList<>());
                }
                boolean isAlreadyPresent = enumConstantReferences.get(enumKey).stream().anyMatch(t -> t.equals(enumConstant));
                if (!isAlreadyPresent) {
                    enumConstantReferences.get(enumKey).add(enumConstant);
                }
            }
        }
    }

    private static void updateHashMapOfResolvedConstructorReferencesFromIdentifiers(
            HashMap<String, List<ResolvedConstructorDeclaration>> constructorReferences,
            HashMap<String, List<ResolvedConstructorDeclaration>> constructorIdentifiers
    ) {
        for (Map.Entry<String,List<ResolvedConstructorDeclaration>> entry: constructorIdentifiers.entrySet()) {
            String constructorName = entry.getKey();
            for (ResolvedConstructorDeclaration constructorDeclaration: entry.getValue()) {
                String declaringTypeQualifiedName = constructorDeclaration.getQualifiedName();
                String constructorKey = declaringTypeQualifiedName;
                if (!constructorReferences.containsKey(constructorKey)) {
                    constructorReferences.put(constructorKey, new ArrayList<>());
                }
                boolean isAlreadyPresent = constructorReferences.get(constructorKey).stream().anyMatch(t -> t.equals(constructorDeclaration));
                if (!isAlreadyPresent) {
                    constructorReferences.get(constructorKey).add(constructorDeclaration);
                }
            }
        }
    }

    /**
     * The contextual information of a token step, from the references collected at the step (the dataset and the
     * inference build it with this one function). Every list is in the order of what its records say (design item 27;
     * before, in the order of the {@code HashMap}s of the collector, which moved with any change of the names in them),
     * compared with {@code String.compareTo} (the same on every machine and in every locale; a missing value counts as
     * the empty text): the called methods and constructors by name ({@code identifier}), then by {@code signature}; the
     * fields by name, then by {@code fullSignature}; the classes by simple name, then by {@code packageIdentifier}; the
     * enum constants by themselves. The records these values do not tell apart keep the order in which the maps are
     * walked: in the order of their keys, the records of one key in the order of its list (the sort is stable), so that
     * the order never depends on a hash. The maps stay {@code HashMap}s, read by key elsewhere. The keys: the simple name
     * of a class at the root of the oracle, otherwise its qualified name (current classes); the qualified name of a
     * returned class; the qualified name of the declaring class and the name of a method, or its name alone after the
     * name of the method; the qualified name of the class of a constructor and its name
     * ({@code ResolvedConstructorDeclaration.getQualifiedName()}); the qualified name of the type and the name of a
     * field; the qualified name of the enum and the name of a constant.
     *
     * @param tokenReferences the references collected at the step
     * @param light whether the current classes are left out (the tokens stage always asks for the light information)
     * @return the contextual information of the step
     */
    public static TokenStep.ContextualInfo generateTokenStepContextualInfo(TokenReferencesCollector tokenReferences, boolean light) {
        List<Clazz> currentClasses = new ArrayList<>();
        List<Clazz> returnClasses = new ArrayList<>();
        List<Callable> methods = new ArrayList<>();
        List<Callable> constructors = new ArrayList<>();
        List<TokenStep.FieldContextualInfo> fields = new ArrayList<>();
        List<String> enumConstants = new ArrayList<>();

        if (!light) {
            for (Map.Entry<String, List<Path>> entry : new TreeMap<>(tokenReferences.currentClasses).entrySet()) {
                String classNameKey = entry.getKey();
                String className = simpleClassName(classNameKey);
                List<Path> classPaths = entry.getValue();
                for (final Path classPath : classPaths) {
                    try {
                        CompilationUnit cu = JavaParserUtils.sharedCompilationUnit(classPath);
                        List<TypeDeclaration> matchedTypeDeclarations = JavaParserUtils.getTypeDeclarationsFromCompilationUnitAndName(cu, className);
                        for (TypeDeclaration typeDeclaration : matchedTypeDeclarations) {
                            currentClasses.add(contextClassRecord(typeDeclaration));
                        }
                    } catch (IOException e) {
                        logger.error("Error reading compilation unit from file: " + classPath);
                        logger.error("********************************************************************");
                        logger.error("Stack trace:");
                        for (StackTraceElement ste : e.getStackTrace()) {
                            logger.error("\tat " + ste.toString());
                        }
                        logger.error("********************************************************************");
                    }
                }
            }
        }

        for (Map.Entry<String,List<Path>> entry: new TreeMap<>(tokenReferences.returnClasses).entrySet()) {
            String classNameKey = entry.getKey();
            String className = simpleClassName(classNameKey);
            List<Path> classPaths = entry.getValue();
            for (final Path classPath: classPaths) {
                try {
                    CompilationUnit cu = JavaParserUtils.sharedCompilationUnit(classPath);
                    List<TypeDeclaration> matchedTypeDeclarations = JavaParserUtils.getTypeDeclarationsFromCompilationUnitAndName(cu, className);
                    for (TypeDeclaration typeDeclaration: matchedTypeDeclarations) {
                        returnClasses.add(contextClassRecord(typeDeclaration));
                    }
                } catch (IOException e) {
                    logger.error("Error reading compilation unit from file: " + classPath);
                    logger.error("********************************************************************");
                    logger.error("Stack trace:");
                    for (StackTraceElement ste : e.getStackTrace()) {
                        logger.error("\tat " + ste.toString());
                    }
                    logger.error("********************************************************************");
                }
            }
        }

        for (List<MethodUsage> methodsUsage : new TreeMap<>(tokenReferences.methods).values()) {
            for (MethodUsage method : methodsUsage) {
                methods.add(contextCallableRecord(method));
            }
        }

        for (List<ResolvedConstructorDeclaration> constructorDeclarations : new TreeMap<>(tokenReferences.constructors).values()) {
            for (ResolvedConstructorDeclaration constructor : constructorDeclarations) {
                constructors.add(contextCallableRecord(constructor));
            }
        }

        for (List<Pair<VariableDeclarator,Type>> fieldPairs : new TreeMap<>(tokenReferences.fields).values()) {
            for (Pair<VariableDeclarator,Type> field : fieldPairs) {
                VariableDeclarator variableDeclarator = field.getValue0();
                Type fieldType = field.getValue1();
                while (fieldType.isArrayType()) {
                    fieldType = fieldType.asArrayType().getComponentType();
                }
                if (fieldType.isReferenceType()) {
                    try {
                        Optional<Node> fieldTypeDeclaration = fieldType.asReferenceType().resolve().asReferenceType().getTypeDeclaration().get().toAst();
                        if (fieldTypeDeclaration.isPresent() && fieldTypeDeclaration.get() instanceof TypeDeclaration) {
                            TypeDeclaration typeDeclaration = (TypeDeclaration) fieldTypeDeclaration.get();

                            Optional<Node> fieldNode = variableDeclarator.getParentNode();
                            Optional<FieldDeclaration> fieldDeclaration = Optional.empty();

                            while (fieldNode.isPresent() && !(fieldNode.get() instanceof  FieldDeclaration)) {
                                fieldNode = fieldNode.get().getParentNode();
                            }

                            if (fieldNode.isPresent() && fieldNode.get() instanceof FieldDeclaration) {
                                fieldDeclaration = Optional.of((FieldDeclaration) fieldNode.get());
                            }
                            List<String> fieldModifiers = fieldDeclaration.isPresent() ? JavaParserUtils.getModifiersAsStrings(fieldDeclaration.get().getModifiers()) : new ArrayList<>();
                            //Path classFilePath = typeDeclaration.getFullyQualifiedName().isPresent() ? repoSourcePath.resolve(FilesUtils.getFQNPath((String) typeDeclaration.getFullyQualifiedName().get())) : Path.of("");
                            // A field or a local variable of the prefix class is named as in the split class (Step 56)
                            UnaryOperator<String> names = TestUtils.prefixClassRenaming(variableDeclarator).orElse(UnaryOperator.identity());
                            TokenStep.FieldContextualInfo fieldContextualInfo = new TokenStep.FieldContextualInfo(
                                    names.apply(variableDeclarator.getNameAsString()),
                                    names.apply(JavaParserUtils.getSignatureFromVariableDeclarator(fieldModifiers, variableDeclarator)),
                                    names.apply(variableDeclarator.toString()),
                                    fieldModifiers,
                                    contextClassRecord(typeDeclaration)
                            );
                            fields.add(fieldContextualInfo);
                        }
                    } catch (Exception e) {
                        String message = "Error processing field type declaration for field: " + variableDeclarator.getNameAsString() + " - " + e.getMessage();
                        logger.error(message);
                        logger.error("********************************************************************");
                        logger.error("Stack trace:");
                        for (StackTraceElement ste : e.getStackTrace()) {
                            logger.error("\tat " + ste.toString());
                        }
                        logger.error("********************************************************************");
                    }
                }
            }
        }

        for (List<EnumConstantDeclaration> enumConstantDeclarations : new TreeMap<>(tokenReferences.enums).values()) {
            for (EnumConstantDeclaration enumConstant : enumConstantDeclarations) {
                enumConstants.add(enumConstant.getNameAsString());
            }
        }

        // The order of what the records say (design item 27); the records it does not tell apart keep the order of the
        // walk above, in the order of the keys (List.sort is stable)
        currentClasses.sort(CONTEXT_CLASS_ORDER);
        returnClasses.sort(CONTEXT_CLASS_ORDER);
        methods.sort(CONTEXT_CALLABLE_ORDER);
        constructors.sort(CONTEXT_CALLABLE_ORDER);
        fields.sort(CONTEXT_FIELD_ORDER);
        enumConstants.sort(Comparator.comparing(TokensUtils::orderText));

        return new TokenStep.ContextualInfo(
                tokenReferences.contextualInfoType,
                currentClasses,
                returnClasses,
                methods,
                constructors,
                fields,
                enumConstants
        );
    }

    /** A value of a record compared for the order of the lists of the contextual information: a missing value is the empty text. */
    private static String orderText(String value) {
        return value == null ? "" : value;
    }

    /** The order of the called methods and constructors of the contextual information: by name, then by signature. */
    private static final Comparator<Callable> CONTEXT_CALLABLE_ORDER = Comparator
            .comparing((Callable callable) -> orderText(callable.identifier()))
            .thenComparing(callable -> orderText(callable.signature()));

    /** The order of the fields of the contextual information: by name, then by signature. */
    private static final Comparator<TokenStep.FieldContextualInfo> CONTEXT_FIELD_ORDER = Comparator
            .comparing((TokenStep.FieldContextualInfo field) -> orderText(field.identifier()))
            .thenComparing(field -> orderText(field.fullSignature()));

    /** The order of the classes of the contextual information: by simple name, then by package. */
    private static final Comparator<Clazz> CONTEXT_CLASS_ORDER = Comparator
            .comparing((Clazz clazz) -> orderText(clazz.identifier()))
            .thenComparing(clazz -> orderText(clazz.packageIdentifier()));

    public static Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> updateTokenIdentifiersAndReferences(
            List<Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>>> tokenIdentifiersStack,
            final String token,
            final String previousToken,
            TypeDeclaration tc,
            String testPrefixName,
            String targetAssertion
    ) {
        // Get the action associated with the current token
        AntlrTokenAction tokenAction = AntlrTokenMapper.getTokenAction(token);
        // Get the type of the current token and the previous token
        AntlrToken tokenType = Antlr4Utils.getAntlrToken(token);
        AntlrToken previousTokenType = Antlr4Utils.getAntlrToken(previousToken);
        // Retrieve the current token identifiers and references collectors from the top of the stack
        Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> currentTokenIdentifiersAndReferences = tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1);
        TokenIdentifiersCollector tokenIdentifiersCollector = currentTokenIdentifiersAndReferences.getValue0();
        TokenReferencesCollector tokenReferences = currentTokenIdentifiersAndReferences.getValue1();
        // Define the hash maps to collect the updated identifiers and references
        HashMap<String, List<Path>> classIdentifiers = new HashMap<>();
        HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers = new HashMap<>();
        HashMap<String, List<Type>> parameterIdentifiers = new HashMap<>();
        HashMap<String, List<ResolvedType>> lambdaIdentifiers = new HashMap<>();
        HashMap<String, List<MethodUsage>> methodIdentifiers = new HashMap<>();
        HashMap<String, List<ResolvedConstructorDeclaration>> constructorIdentifiers = new HashMap<>();
        HashMap<String, List<EnumConstantDeclaration>> enumIdentifiers = new HashMap<>();
        HashMap<String, List<Path>> currentClassReferences = new HashMap<>();
        HashMap<String, List<Path>> returnClassReferences = new HashMap<>();
        HashMap<String, List<ResolvedType>> typeParameterReferences = new HashMap<>();
        HashMap<String, List<ResolvedType>> parameterReferences = new HashMap<>();
        HashMap<String, List<ResolvedType>> lambdaReferences = new HashMap<>();
        HashMap<String,List<Pair<VariableDeclarator,Type>>> fieldReferences = new HashMap<>();
        HashMap<String, List<MethodUsage>> methodReferences = new HashMap<>();
        HashMap<String, List<ResolvedConstructorDeclaration>> constructorReferences = new HashMap<>();
        HashMap<String, List<EnumConstantDeclaration>> enumReferences = new HashMap<>();
        TokenIdentifiersCollector newTokenIdentifiersCollector = cloneRootTokenIdentifiers();
        TokenReferencesCollector newTokenReferencesCollector = cloneRootTokenReferences();
        // The tokens of the current frame, to recognize the type of a cast when it is closed (Step 32)
        if (tokenAction != AntlrTokenAction.REMOVE_CURRENT) {
            tokenReferences.groupTokens.add(token);
        }
        // The value of a parenthesized expression closed by the previous token (Step 44), only for this token
        Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> parenthesizedValue = tokenReferences.parenthesizedValue;
        tokenReferences.parenthesizedValue = null;
        // The type arguments of the class created by `new` (Step 45): a frame opened by `<`, closed by its `>`
        if (tokenType == AntlrToken.LT && tokenReferences.afterNew) {
            TokenIdentifiersCollector typeArgumentIdentifiers = typeArgumentIdentifiers();
            TokenReferencesCollector typeArgumentReferences = cloneRootTokenReferences();
            typeArgumentReferences.typeArguments = true;
            tokenIdentifiersStack.add(new Triplet<>(typeArgumentIdentifiers, typeArgumentReferences, new HashSet<>(rootUnsolvableTokens)));
            return tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1);
        }
        if (tokenReferences.typeArguments) {
            switch (tokenType) {
                case GT:
                    if (tokenReferences.typeArgumentsDepth == 0) {
                        // The class created follows: its constructor and the members of the value created
                        tokenIdentifiersStack.remove(currentTokenIdentifiersAndReferences);
                        return tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1);
                    }
                    tokenReferences.typeArgumentsDepth--;
                    copyIdentifiers(typeArgumentIdentifiers(), tokenIdentifiersCollector);
                    return currentTokenIdentifiersAndReferences;
                case LT:
                    tokenReferences.typeArgumentsDepth++;
                    copyIdentifiers(typeArgumentIdentifiers(), tokenIdentifiersCollector);
                    return currentTokenIdentifiersAndReferences;
                case COMMA:
                case QUESTION:
                case EXTENDS:
                case SUPER:
                case BITAND:
                    // Another type argument, a wildcard, a bound: a class follows
                    copyIdentifiers(typeArgumentIdentifiers(), tokenIdentifiersCollector);
                    return currentTokenIdentifiersAndReferences;
                default:
                    break;
            }
        }
        // `new X(`: the arguments of a constructor, not a parenthesized expression (Step 45: after `new X<T>`)
        final boolean constructorArguments = tokenType == AntlrToken.LPAREN && tokenReferences.afterNew;
        // The name of the class created by `new` goes on until another token than a name or a dot (Step 44)
        if (tokenType == AntlrToken.NEW) {
            tokenReferences.afterNew = true;
        } else if (tokenType != AntlrToken.IDENTIFIER && tokenType != AntlrToken.DOT) {
            tokenReferences.afterNew = false;
        }
        // Update the token identifiers and references collectors based on the action associated with the current token
        switch (tokenAction) {
            case ADD_ROOT:
                if (tokenType == AntlrToken.LPAREN && previousTokenType == AntlrToken.IDENTIFIER) {
                    boolean methodsMatch = tokenReferences.methods.values().stream().anyMatch(l -> l.stream().anyMatch(m -> m.getName().equals(previousToken)));
                    boolean fieldsMatch = tokenReferences.fields.values().stream().anyMatch(l -> l.stream().anyMatch(f -> f.getValue0().getNameAsString().equals(previousToken)));
                    boolean constructorsMatch = tokenReferences.constructors.values().stream().anyMatch(l -> l.stream().anyMatch(c -> c.getName().equals(previousToken)));
                    if (methodsMatch || fieldsMatch) {
                        if (streamFlag) {
                            tokenReferences.setContextualInfoType(ContextualInfoType.LAMBDA_CALL);
                        } else {
                            tokenReferences.setContextualInfoType(ContextualInfoType.METHOD_CALL);
                        }
                    } else if (constructorsMatch) {
                        tokenReferences.setContextualInfoType(ContextualInfoType.CONSTRUCTOR_CALL);
                    }
                }
                if (streamFlag) {
                    newTokenIdentifiersCollector.setLambdaIdentifiersMap(tokenIdentifiersCollector.lambdaIdentifiers);
                    newTokenReferencesCollector.setLambdaReferences(tokenReferences.lambdaReferences);
                    newTokenReferencesCollector.setTypeParameterReferences(tokenReferences.typeParametersReferences);
                }
                newTokenReferencesCollector.parenthesizedExpression = tokenType == AntlrToken.LPAREN && !OPENS_A_CALL_OR_A_STATEMENT.contains(previousTokenType) && !constructorArguments;
                // The arguments of a call (Step 45), and the parameters of the enclosing lambdas, still in scope
                if (tokenType == AntlrToken.LPAREN && previousTokenType == AntlrToken.IDENTIFIER) {
                    newTokenReferencesCollector.callName = previousToken;
                }
                inheritLambdaScope(tokenReferences.lambdaScope, newTokenIdentifiersCollector, newTokenReferencesCollector);
                // `name((` or `name(x, (`: the parameter list of a lambda, if the method takes there a functional
                // interface with a parameter (Step 47; a parenthesized expression otherwise, told apart by its content)
                if (tokenType == AntlrToken.LPAREN && tokenReferences.callName != null && tokenReferences.groupTokens.size() == 1
                        && !lambdaParameterTypes(tokenIdentifiersStack).isEmpty()) {
                    newTokenReferencesCollector.lambdaParameterList = true;
                }
                tokenIdentifiersStack.add(new Triplet<>(newTokenIdentifiersCollector, newTokenReferencesCollector, new HashSet<>(rootUnsolvableTokens)));
                break;
            case SET_TO_ROOT:
                // Reset the current token identifiers and references collectors to the root state
                tokenIdentifiersStack.remove(currentTokenIdentifiersAndReferences);
                tokenIdentifiersStack.add(new Triplet<>(newTokenIdentifiersCollector, newTokenReferencesCollector, new HashSet<>(rootUnsolvableTokens)));
                // The same argument of the same call goes on, or the next one after a comma (Step 45)
                newTokenReferencesCollector.callName = tokenReferences.callName;
                newTokenReferencesCollector.argumentIndex = tokenReferences.argumentIndex + (tokenType == AntlrToken.COMMA ? 1 : 0);
                if (tokenType == AntlrToken.COMMA && tokenReferences.lambdaParameterList) {
                    // The next parameter of the parameter list of a lambda (Step 47)
                    newTokenReferencesCollector.lambdaParameterList = true;
                    newTokenReferencesCollector.lambdaParameterPosition = tokenReferences.lambdaParameterPosition + 1;
                    newTokenReferencesCollector.declaredLambdaParameters = new HashMap<>(tokenReferences.declaredLambdaParameters);
                }
                if (tokenType == AntlrToken.COMMA) {
                    // The lambdas of the argument end: the scope of the enclosing frame
                    HashMap<String, List<ResolvedType>> enclosingScope = tokenIdentifiersStack.size() > 1
                            ? tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 2).getValue1().lambdaScope
                            : new HashMap<>();
                    inheritLambdaScope(enclosingScope, newTokenIdentifiersCollector, newTokenReferencesCollector);
                } else {
                    inheritLambdaScope(tokenReferences.lambdaScope, newTokenIdentifiersCollector, newTokenReferencesCollector);
                }
                if (tokenType == AntlrToken.ARROW) {
                    streamFlag = false;
                    tokenReferences.setContextualInfoType(ContextualInfoType.LAMBDA_BODY);
                    // The parameters of the lambda join the scope (Step 45: the whole body, after an operator too)
                    HashMap<String, List<ResolvedType>> scope = new HashMap<>(newTokenReferencesCollector.lambdaScope);
                    scope.putAll(tokenReferences.lambdaReferences);
                    newTokenReferencesCollector.lambdaScope = scope;
                    newTokenIdentifiersCollector.setLambdaIdentifiersMap(new HashMap<>(scope));
                }
                break;
            case KEEP_CURRENT:
                if (tokenType == AntlrToken.DOT && parenthesizedValue != null) {
                    // `(value).`: the members of the value (Step 44)
                    carryValue(parenthesizedValue, currentTokenIdentifiersAndReferences);
                    break;
                }
                // Do nothing, keep the current token identifiers and references collectors unless the token is a dot that
                // access the type of a field
                if (tokenType == AntlrToken.DOT && (tokenReferences.contextualInfoType == ContextualInfoType.FIELD_CALL || tokenReferences.contextualInfoType == ContextualInfoType.PARAMETER_CALL)) {
                    processReturnClass(
                            tc,
                            tokenReferences,
                            fieldIdentifiers,
                            methodIdentifiers,
                            constructorIdentifiers,
                            enumIdentifiers,
                            fieldReferences,
                            methodReferences,
                            constructorReferences,
                            enumReferences
                    );
                    currentClassReferences = tokenReferences.returnClasses;
                    tokenReferences.setCurrentClasses(currentClassReferences);
                    tokenReferences.setReturnClasses(new HashMap<>());
                    tokenReferences.setMethods(methodReferences);
                    tokenReferences.setFields(fieldReferences);
                    tokenReferences.setConstructors(constructorReferences);
                    tokenReferences.setEnums(enumReferences);
                    if (tokenReferences.contextualInfoType == ContextualInfoType.FIELD_CALL) {
                        tokenReferences.setContextualInfoType(ContextualInfoType.FIELD_RETURN);
                    } else {
                        tokenReferences.setContextualInfoType(ContextualInfoType.PARAMETER_RETURN);
                    }
                }
                break;
            case REMOVE_CURRENT:
                // Pop the current token identifiers and references collectors from the stack
                tokenIdentifiersStack.remove(currentTokenIdentifiersAndReferences);
                if (tokenType == AntlrToken.RPAREN) {
                    TokenReferencesCollector closedReferences = tokenReferences;
                    tokenReferences = tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1).getValue1();
                    if (closedReferences.lambdaParameterList && !closedReferences.declaredLambdaParameters.isEmpty()) {
                        // `(a, b)`: the parameters of the lambda, whose body follows `->` (Step 47)
                        HashMap<String, List<ResolvedType>> parameters = new HashMap<>(tokenReferences.lambdaReferences);
                        parameters.putAll(closedReferences.declaredLambdaParameters);
                        tokenReferences.setLambdaReferences(parameters);
                    }
                    if (isCastType(closedReferences)) {
                        // `(T)`: the type of a cast, kept by the enclosing frame until it is closed (Step 32)
                        tokenReferences.castClasses = new HashMap<>(closedReferences.currentClasses);
                    } else if (closedReferences.parenthesizedExpression && !closedReferences.castClasses.isEmpty()) {
                        // `((T) expression)`: the members of T follow (Step 32)
                        applyCast(closedReferences.castClasses, tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1), tc, testPrefixName, targetAssertion);
                        break;
                    } else if (closedReferences.parenthesizedExpression) {
                        // `(value)`: a parenthesized expression without an operator (an operator resets the frame), a
                        // single value: if a dot follows, its members, as after the value itself (`(new X()).`, Step
                        // 44). Not before: the group can be a type (`(int) x`, a primitive cast)
                        tokenReferences.parenthesizedValue = currentTokenIdentifiersAndReferences;
                    }
                    if (tokenReferences.contextualInfoType == ContextualInfoType.CONSTRUCTOR_CALL) {
                        tokenReferences.setContextualInfoType(ContextualInfoType.CONSTRUCTOR_RETURN);
                        tokenReferences.setConstructors(new HashMap<>());
                    } else if (tokenReferences.contextualInfoType == ContextualInfoType.METHOD_CALL) {
                        tokenReferences.setContextualInfoType(ContextualInfoType.METHOD_RETURN);
                        tokenReferences.setMethods(new HashMap<>());
                    }
                }
                if (
                        tokenReferences.contextualInfoType == ContextualInfoType.METHOD_RETURN ||
                        tokenReferences.contextualInfoType == ContextualInfoType.CONSTRUCTOR_RETURN
                ) {
                    processReturnClass(
                            tc,
                            tokenReferences,
                            fieldIdentifiers,
                            methodIdentifiers,
                            constructorIdentifiers,
                            enumIdentifiers,
                            fieldReferences,
                            methodReferences,
                            constructorReferences,
                            enumReferences
                    );
                    currentClassReferences = tokenReferences.returnClasses;
                    tokenReferences.setCurrentClasses(currentClassReferences);
                    tokenReferences.setReturnClasses(new HashMap<>());
                    tokenReferences.setMethods(methodReferences);
                    tokenReferences.setFields(fieldReferences);
                    tokenReferences.setConstructors(constructorReferences);
                    tokenReferences.setEnums(enumReferences);
                    if (currentClassReferences.containsKey(streamClassReference)) {
                        streamFlag = true;
                        if (tokenReferences.contextualInfoType == ContextualInfoType.LAMBDA_BODY) {
                            tokenReferences.setContextualInfoType(ContextualInfoType.LAMBDA_RETURN);
                            tokenReferences.setLambdaReferences(new HashMap<>());
                        }
                    }
                }
                break;
            case UPDATE_CURRENT:
                switch (tokenType){
                    case FINAL:
                        // `(final Item a) ->`: the type of a parameter of a lambda follows, the classes stay (Step 47)
                        if (tokenReferences.lambdaParameterList) {
                            break;
                        }
                        // fall through: no name follows a modifier elsewhere
                    case ABSTRACT:
                    case BOOLEAN:
                    case BREAK:
                    case BYTE:
                    case CATCH:
                    case CHAR:
                    case CLASS:
                    case CONST:
                    case CONTINUE:
                    case DEFAULT:
                    case DO:
                    case DOUBLE:
                    case ELSE:
                    case ENUM:
                    case FINALLY:
                    case FLOAT:
                    case FOR:
                    case IF:
                    case GOTO:
                    case INT:
                    case LONG:
                    case PACKAGE:
                    case SHORT:
                    case TRY:
                    case VOID:
                    case WHILE:
                    case MODULE:
                    case OPEN:
                    case REQUIRES:
                    case EXPORTS:
                    case INTERFACE:
                    case IMPORT:
                    case OPENS:
                    case TO:
                    case USES:
                    case PROVIDES:
                    case WITH:
                    case TRANSITIVE:
                    case VAR:
                    case RECORD:
                    case SEALED:
                    case NON_SEALED:
                    case DECIMAL_LITERAL:
                    case HEX_LITERAL:
                    case OCT_LITERAL:
                    case BINARY_LITERAL:
                    case FLOAT_LITERAL:
                    case HEX_FLOAT_LITERAL:
                    case BOOL_LITERAL:
                    case CHAR_LITERAL:
                    case NULL_LITERAL:
                        // In case of unusual unexpected tokens within the oracle expression, remove all the references
                        // cause no classes, methods, fields or constructors can be suggested in this state
                        tokenIdentifiersCollector.setClassIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                        tokenReferences.setContextualInfoType(ContextualInfoType.DEFINITION);
                        tokenReferences.setCurrentClasses(new HashMap<>());
                        tokenReferences.setReturnClasses(new HashMap<>());
                        tokenReferences.setMethods(new HashMap<>());
                        tokenReferences.setFields(new HashMap<>());
                        tokenReferences.setConstructors(new HashMap<>());
                        tokenReferences.setEnums(new HashMap<>());
                        break;
                    case STRING_LITERAL:
                    case TEXT_BLOCK:
                        // A string: the members of String follow (`"a".equals(x)`, Step 44)
                        Path stringPath = javaLangClasses().get("String");
                        if (stringPath != null) {
                            HashMap<String, List<Path>> stringClass = new HashMap<>();
                            stringClass.put("java.lang.String", List.of(stringPath));
                            applyValueType(stringClass, currentTokenIdentifiersAndReferences, tc, testPrefixName, targetAssertion, ContextualInfoType.LITERAL_RETURN);
                        } else {
                            tokenIdentifiersCollector.setClassIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                            tokenReferences.setContextualInfoType(ContextualInfoType.DEFINITION);
                            tokenReferences.setCurrentClasses(new HashMap<>());
                            tokenReferences.setReturnClasses(new HashMap<>());
                            tokenReferences.setMethods(new HashMap<>());
                            tokenReferences.setFields(new HashMap<>());
                            tokenReferences.setConstructors(new HashMap<>());
                            tokenReferences.setEnums(new HashMap<>());
                        }
                        break;
                    case IMPLEMENTS:
                    case INSTANCEOF:
                        // A type follows: the classes visible in the test class, as at the root (Step 26; before, the
                        // classes of the previous step were kept, the context of the expression tested)
                        tokenIdentifiersCollector.setClassIdentifiersMap(new HashMap<>(rootTokenIdentifiersCollector.classPathIdentifiers));
                        tokenIdentifiersCollector.setPackageIdentifiersMap(new HashMap<>(rootTokenIdentifiersCollector.packageIdentifiers));
                        tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                        tokenReferences.setContextualInfoType(ContextualInfoType.DEFINITION);
                        tokenReferences.setReturnClasses(new HashMap<>());
                        tokenReferences.setMethods(new HashMap<>());
                        tokenReferences.setConstructors(new HashMap<>());
                        tokenReferences.setFields(new HashMap<>());
                        tokenReferences.setEnums(new HashMap<>());
                        break;
                    case NATIVE:
                    case NEW:
                    case EXTENDS:
                    case PRIVATE:
                    case PROTECTED:
                    case PUBLIC:
                    case RETURN:
                    case STATIC:
                    case STRICTFP:
                    case SYNCHRONIZED:
                    case TRANSIENT:
                    case VOLATILE:
                        // These tokens can only be associated with declarations, so no classes, methods, fields or constructors
                        // should be suggested in this state
                        tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                        tokenReferences.setContextualInfoType(ContextualInfoType.DEFINITION);
                        tokenReferences.setReturnClasses(new HashMap<>());
                        tokenReferences.setMethods(new HashMap<>());
                        tokenReferences.setConstructors(new HashMap<>());
                        tokenReferences.setFields(new HashMap<>());
                        tokenReferences.setEnums(new HashMap<>());
                        break;
                    case COLONCOLON:
                        // `X::`, a method reference on a class: its static methods and its instance methods (the
                        // receiver is the first argument), not its fields (Step 37; after `X.`, its static members only).
                        // After a value (`x::`), its members are kept
                        if (tokenReferences.contextualInfoType == ContextualInfoType.CLASS_CALL) {
                            for (Map.Entry<String, List<Path>> classReference : tokenReferences.currentClasses.entrySet()) {
                                String simpleName = classReference.getKey().substring(classReference.getKey().lastIndexOf('.') + 1);
                                for (Path classPath : classReference.getValue()) {
                                    try {
                                        CompilationUnit cu = JavaParserUtils.getCompilationUnit(classPath);
                                        for (TypeDeclaration typeDeclaration : JavaParserUtils.getTypeDeclarationsFromCompilationUnitAndName(cu, simpleName)) {
                                            updateHashMapOfMethodUsageIdentifiers(methodIdentifiers, typeDeclaration, MemberAccess.ofValue(tc), List.of(new Pair("Test", Boolean.valueOf(false))));
                                        }
                                    } catch (Exception e) {
                                        String message = "Unable to collect the methods referenced after " + classReference.getKey() + ":: - " + e.getMessage();
                                        logger.error(message);
                                        clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                    }
                                }
                            }
                            tokenIdentifiersCollector.setClassIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setMethodIdentifiersMap(methodIdentifiers);
                            tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                            updateHashMapOfMethodUsageReferencesFromIdentifiers(methodReferences, methodIdentifiers);
                            tokenReferences.setMethods(methodReferences);
                            tokenReferences.setFields(new HashMap<>());
                            tokenReferences.setEnums(new HashMap<>());
                        }
                        break;
                    case THIS:
                        try {
                            // Retrieve the fields of the test class and the ones it inherits
                            updateHashMapOfTestClassFieldIdentifiers(fieldIdentifiers, tc);
                            // Retrieve the methods of the test class and the ones it inherits (excluding test methods)
                            updateHashMapOfTestClassMethodIdentifiers(methodIdentifiers, tc);
                            // This keyword excludes constructors
                            constructorIdentifiers = new HashMap<>();
                            // Retrieve the enum constants defined within the test class (in case)
                            updateHashMapOfEnumConstantDeclarationIdentifiers(enumIdentifiers, tc);
                        } catch (Exception e) {
                            String message = "Error collecting variable type identifiers for test case: " + testPrefixName + " - " + e.getMessage();
                            logger.error(message);
                            clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(e.getMessage());
                            logger.error("********************************************************************");
                            logger.error("Stack trace:");
                            for (StackTraceElement ste : e.getStackTrace()) {
                                logger.error("\tat " + ste.toString());
                            }
                            logger.error("********************************************************************");
                        }
                        tokenIdentifiersCollector.setClassIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setMethodIdentifiersMap(methodIdentifiers);
                        tokenIdentifiersCollector.setConstructorIdentifiersMap(constructorIdentifiers);
                        tokenIdentifiersCollector.setFieldIdentifiersMap(fieldIdentifiers);
                        tokenIdentifiersCollector.setEnumIdentifiersMap(enumIdentifiers);
                        tokenReferences.setContextualInfoType(ContextualInfoType.THIS);
                        currentClassReferences.put(tc.getFullyQualifiedName().isPresent() ? (String) tc.getFullyQualifiedName().get() : tc.getNameAsString(), List.of(testPrefixClassPath));
                        tokenReferences.setCurrentClasses(currentClassReferences);
                        updateHashMapOfFieldTypeReferencesFromIdentifiers(fieldReferences, fieldIdentifiers);
                        tokenReferences.setFields(fieldReferences);
                        updateHashMapOfMethodUsageReferencesFromIdentifiers(methodReferences, methodIdentifiers);
                        tokenReferences.setMethods(methodReferences);
                        updateHashMapOfResolvedConstructorReferencesFromIdentifiers(constructorReferences, constructorIdentifiers);
                        tokenReferences.setConstructors(constructorIdentifiers);
                        updateHashMapOfEnumConstantReferencesFromIdentifiers(enumReferences, enumIdentifiers);
                        tokenReferences.setEnums(enumReferences);
                        break;
                    case THROW:
                    case THROWS:
                        // In case of "throw" or "throws", we are likely dealing with exceptions, so we need to filter the
                        // collected class identifiers to keep only the ones that extend Exception or one of its subclasses
                        // No methods, fields, constructors or enums should be suggested in this state
                        HashMap<String, List<Path>> typeDeclarationPathIdentifiers = new HashMap<>();
                        for (String key: tokenIdentifiersCollector.classPathIdentifiers.keySet()) {
                            List<Path> keyValues = tokenIdentifiersCollector.classPathIdentifiers.get(key);
                            // Iterate over the list of paths to check if the class extends Exception or one of its subclasses
                            for (Path path: keyValues) {
                                try {
                                    // Get the compilation unit of the matched class
                                    CompilationUnit cu = JavaParserUtils.getCompilationUnit(path);
                                    // Get the type declarations from the compilation unit that match the token
                                    for (TypeDeclaration typeDeclaration: cu.getTypes()) {
                                        String fullyQualifiedName = (String) typeDeclaration.getFullyQualifiedName().orElse(typeDeclaration.getNameAsString());
                                        if (fullyQualifiedName.equals(key)) {
                                            if (typeDeclaration instanceof ClassOrInterfaceDeclaration) {
                                                // Check if the class extends Exception or one of its subclasses
                                                List<ClassOrInterfaceType> extendedTypes = ((ClassOrInterfaceDeclaration) typeDeclaration).getExtendedTypes();
                                                if (extendedTypes.stream().anyMatch(t -> t.getNameAsString().endsWith("Exception"))) {
                                                    // If the class extends Exception or one of its subclasses, add it to the filtered map
                                                    if (!typeDeclarationPathIdentifiers.containsKey(key)) {
                                                        typeDeclarationPathIdentifiers.put(key, new ArrayList<>());
                                                    }
                                                    boolean isAlreadyPresent = typeDeclarationPathIdentifiers.get(key).stream().anyMatch(p -> p.toString().equals(path.toString()));
                                                    if (!isAlreadyPresent) {
                                                        typeDeclarationPathIdentifiers.get(key).add(path);
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch (IOException e) {
                                    logger.error("Error reading compilation unit from file: " + path);
                                    logger.error("********************************************************************");
                                    logger.error("Stack trace:");
                                    for (StackTraceElement ste : e.getStackTrace()) {
                                        logger.error("\tat " + ste.toString());
                                    }
                                    logger.error("********************************************************************");
                                    if (!typeDeclarationPathIdentifiers.containsKey(key)) {
                                        typeDeclarationPathIdentifiers.put(key, new ArrayList<>());
                                    }
                                    boolean isAlreadyPresent = typeDeclarationPathIdentifiers.get(key).stream().anyMatch(p -> p.toString().equals(path.toString()));
                                    if (!isAlreadyPresent) {
                                        typeDeclarationPathIdentifiers.get(key).add(path);
                                    }
                                }
                            }
                        }
                        // Set the filtered class identifiers map and clear all other maps
                        tokenIdentifiersCollector.setClassIdentifiersMap(typeDeclarationPathIdentifiers);
                        tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                        tokenReferences.setContextualInfoType(ContextualInfoType.THROW);
                        // Set the filtered class references and clear all other references
                        tokenReferences.setCurrentClasses(typeDeclarationPathIdentifiers);
                        tokenReferences.setReturnClasses(new HashMap<>());
                        tokenReferences.setFields(new HashMap<>());
                        tokenReferences.setMethods(new HashMap<>());
                        tokenReferences.setConstructors(new HashMap<>());
                        tokenReferences.setEnums(new HashMap<>());
                        break;
                    case IDENTIFIER:
                        // Check if the token matches any of the collected identifiers
                        boolean classesMatch = tokenIdentifiersCollector.classPathIdentifiers.containsKey(token);
                        boolean methodsMatch = tokenIdentifiersCollector.methodIdentifiers.containsKey(token);
                        boolean fieldsMatch = tokenIdentifiersCollector.fieldIdentifiers.containsKey(token);
                        boolean parametersMatch = tokenIdentifiersCollector.parameterIdentifiers.containsKey(token);
                        boolean lambdasMatch = tokenIdentifiersCollector.lambdaIdentifiers.containsKey(token);
                        // An enum constant: imported statically, or after the name of its enum (Step 25)
                        boolean enumConstantsMatch = tokenIdentifiersCollector.enumIdentifiers.containsKey(token);
                        ContextualInfoType contextualInfoType = ContextualInfoType.IDENTIFIER;
                        List<ResolvedType> resolvedTypes = new ArrayList<>();

                        int matchCount = 0;
                        if (classesMatch) matchCount++;
                        if (methodsMatch) matchCount++;
                        if (fieldsMatch) matchCount++;
                        if (lambdasMatch) matchCount++;
                        if (parametersMatch) matchCount++;
                        if (enumConstantsMatch) matchCount++;
                        // The name of a package, in a fully qualified class name: its subpackages and its public
                        // classes follow (Step 44). A variable or a class of the same name obscures it (JLS 6.4.2)
                        if (!classesMatch && !methodsMatch && !fieldsMatch && !lambdasMatch && !parametersMatch && !enumConstantsMatch
                                && tokenIdentifiersCollector.packageIdentifiers.containsKey(token)) {
                            String packageName = tokenIdentifiersCollector.packageIdentifiers.get(token);
                            PackageIndex packageIndex = PackageIndex.ofSolver();
                            HashMap<String, List<Path>> packageClasses = new HashMap<>();
                            for (Map.Entry<String, Path> packageClass : packageIndex.publicClassesOf(packageName).entrySet()) {
                                // Not the classes generated by the pipeline, as at the root (Steps 26 and 55), nor
                                // the own test class of the datapoint (Step 56)
                                if (!isGeneratedClassName(packageClass.getKey()) && !isOwnTestClassName(packageClass.getKey())) {
                                    packageClasses.put(packageClass.getKey(), new ArrayList<>(List.of(packageClass.getValue())));
                                }
                            }
                            HashMap<String, String> subpackages = new HashMap<>();
                            for (String subpackage : packageIndex.subpackagesOf(packageName)) {
                                subpackages.put(subpackage, packageName + "." + subpackage);
                            }
                            tokenIdentifiersCollector.setClassIdentifiersMap(packageClasses);
                            tokenIdentifiersCollector.setPackageIdentifiersMap(subpackages);
                            tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setParameterIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setLambdaIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                            tokenReferences.setContextualInfoType(ContextualInfoType.IDENTIFIER);
                            tokenReferences.setCurrentClasses(new HashMap<>());
                            tokenReferences.setReturnClasses(new HashMap<>());
                            tokenReferences.setMethods(new HashMap<>());
                            tokenReferences.setConstructors(new HashMap<>());
                            tokenReferences.setEnums(new HashMap<>());
                            tokenReferences.setFields(new HashMap<>());
                            break;
                        }
                        // If the token does not match any identifier, clear all maps to avoid suggesting irrelevant tokens
                        // TODO: Manage tokens that could refer to lambda expressions or generics
                        if (!classesMatch && !methodsMatch && !fieldsMatch && !lambdasMatch && !parametersMatch && !enumConstantsMatch) {
                            tokenIdentifiersCollector.setClassIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setMethodIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setLambdaIdentifiersMap(new HashMap<>());
                            tokenIdentifiersCollector.setEnumIdentifiersMap(new HashMap<>());
                            tokenReferences.setCurrentClasses(new HashMap<>());
                            tokenReferences.setReturnClasses(new HashMap<>());
                            tokenReferences.setMethods(new HashMap<>());
                            tokenReferences.setConstructors(new HashMap<>());
                            tokenReferences.setEnums(new HashMap<>());
                            tokenReferences.setFields(new HashMap<>());
                            tokenReferences.setLambdaReferences(new HashMap<>());
                            if (tokenReferences.lambdaParameterList) {
                                // A name of the parameter list of a lambda (Step 47): the type of the parameter of the
                                // functional interface at its position (also when declared, `(Item a)`: Java requires
                                // the same type)
                                tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                                List<ResolvedType> parameterTypes = lambdaParameterTypes(tokenIdentifiersStack, tokenIdentifiersStack.size() - 2, tokenReferences.lambdaParameterPosition);
                                if (!parameterTypes.isEmpty()) {
                                    tokenReferences.declaredLambdaParameters.put(token, parameterTypes);
                                }
                            } else if (streamFlag) {
                                String streamTypeParameterKey = streamClassReference + "<" + streamTypeParameter + ">";
                                for (String key: tokenReferences.typeParametersReferences.keySet()) {
                                    if (key.startsWith(streamClassReference)) {
                                        streamTypeParameterKey = key;
                                    }
                                }
                                if (tokenReferences.typeParametersReferences.containsKey(streamTypeParameterKey)) {
                                    if (!lambdaReferences.containsKey(token)) {
                                        lambdaReferences.put(token, new ArrayList<>());
                                    }
                                    List<ResolvedType> lambdaParametersTypes = tokenReferences.typeParametersReferences.get(streamTypeParameterKey);
                                    for(ResolvedType lambdaParameterType : lambdaParametersTypes) {
                                        boolean isAlreadyPresent = lambdaReferences.get(token).stream().anyMatch(p -> p.equals(lambdaParameterType));
                                        if (!isAlreadyPresent) {
                                            lambdaReferences.get(token).add(lambdaParameterType);
                                        }
                                    }
                                    tokenReferences.setLambdaReferences(lambdaReferences);
                                    resolvedTypes.addAll(lambdaParametersTypes);
                                    for (ResolvedType lambdaParameterType :lambdaParametersTypes) {
                                        if (lambdaParameterType.isReferenceType()) {
                                            String qualifiedName = lambdaParameterType.asReferenceType().getQualifiedName();
                                            Optional<Path> lambdaParameterTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(qualifiedName, repoSourcePath);
                                            if (!lambdaParameterTypePath.isPresent()) {
                                                lambdaParameterTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(qualifiedName, repoTestPath);
                                            }
                                            if (lambdaParameterTypePath.isPresent()) {
                                                if (!currentClassReferences.containsKey(qualifiedName)) {
                                                    currentClassReferences.put(qualifiedName, new ArrayList<>());
                                                }
                                                final Path lambdaParameterTypePathToCompare = lambdaParameterTypePath.get();
                                                boolean isAlreadyPresent = currentClassReferences.get(qualifiedName).stream().anyMatch(p -> p.toString().equals(lambdaParameterTypePathToCompare.toString()));
                                                if (!isAlreadyPresent) {
                                                    currentClassReferences.get(qualifiedName).add(lambdaParameterTypePath.get());
                                                }
                                            } else {
                                                logger.error("Declaring type path not found for while processing a lambda parameter (" + token + "): " + qualifiedName);

                                            }
                                        }
                                    }
                                    tokenReferences.setCurrentClasses(currentClassReferences);
                                } else {
                                    tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                                }
                            } else {
                                tokenIdentifiersCollector.setFieldIdentifiersMap(new HashMap<>());
                                // The parameter of a lambda written as the argument of a call (Step 45): its type is
                                // the parameter of the functional interface the method takes there
                                if (tokenReferences.groupTokens.size() == 1) {
                                    List<ResolvedType> lambdaParameterTypes = lambdaParameterTypes(tokenIdentifiersStack);
                                    if (!lambdaParameterTypes.isEmpty()) {
                                        lambdaReferences.put(token, lambdaParameterTypes);
                                        tokenReferences.setLambdaReferences(lambdaReferences);
                                    }
                                }
                            }
                            break;
                        }

                        if (matchCount > 1) {
                            String message = "Multiple identifier matches for token: " + token + " (classes (or constructors): " + classesMatch + ", methods: " + methodsMatch + ", fields: " + fieldsMatch + ", lambdas: " + lambdasMatch + ", enum constants: " + enumConstantsMatch + ")";
                            logger.warn(message);
                            clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                        }

                        // If the token matches a class name, collect its members (fields and methods or constructors)
                        if (classesMatch) {
                            // The class created by `new`: its name follows `new`, or is qualified by a package or by
                            // its outer class (`new java.util.Random(`, `new Outer.Inner(`, Step 44)
                            final boolean createdClass = tokenReferences.afterNew;
                            // Get the list of class paths for the matched class name
                            List<Path> classPaths = tokenIdentifiersCollector.classPathIdentifiers.get(token);
                            // Get the compilation unit of the test class to get its package declaration
                            // It's important to collect protected members from classes in the same package
                            CompilationUnit testCu = (CompilationUnit) tc.getParentNode().get();

                            for (final Path sourcePath: classPaths) {
                                // The delomboked copy of a class annotated with Lombok, with the members Lombok generates
                                // (a builder, the constructors, Step 43)
                                final Path classPath = DelombokCopies.copyOf(sourcePath);
                                try {
                                    // Get the compilation unit of the matched class
                                    CompilationUnit cu = JavaParserUtils.getCompilationUnit(classPath);
                                    // Get the type declarations from the compilation unit that match the token
                                    List<TypeDeclaration> matchedTypeDeclarations = JavaParserUtils.getTypeDeclarationsFromCompilationUnitAndName(cu, token);
                                    // Get the package declaration of the matched class and the test class
                                    Optional<PackageDeclaration> matchedPackageDeclaration = cu.getPackageDeclaration();
                                    Optional<PackageDeclaration> testPackageDeclaration = testCu.getPackageDeclaration();
                                    // For each matched type declaration, collect its inner types as possible next class identifiers
                                    for (TypeDeclaration targetTypeDeclaration: matchedTypeDeclarations) {
                                        // Set up an initial list of modifiers rules for searching inner class members
                                        List<List<Pair<Modifier.Keyword,Boolean>>> modifiers = new ArrayList<>();
                                        modifiers.add(List.of(new Pair(Modifier.Keyword.PUBLIC, Boolean.valueOf(true))));
                                        modifiers.add(List.of(new Pair(Modifier.Keyword.PRIVATE, Boolean.valueOf(false))));
                                        // Check if the matched class is in the same package as the test class
                                        if (matchedPackageDeclaration.isPresent() && testPackageDeclaration.isPresent()) {
                                            String matchedPackageName = matchedPackageDeclaration.get().getNameAsString();
                                            String testPackageName = testPackageDeclaration.get().getNameAsString();
                                            // If the matched class is in the same package as the test class, add protected members to the search
                                            if (testPackageName.equals(matchedPackageName)) {
                                                modifiers.add(List.of(new Pair(Modifier.Keyword.PROTECTED, Boolean.valueOf(true))));
                                            }
                                        }
                                        // Add the inner types as possible next class identifiers (not one with the name
                                        // of a form of the own test class of the datapoint, Step 56)
                                        targetTypeDeclaration.getMembers().stream()
                                                .filter(m -> ((BodyDeclaration) m).isTypeDeclaration())
                                                .filter(t -> !isOwnTestClassName(((TypeDeclaration) t).getNameAsString()))
                                                .forEach(t -> classIdentifiers.put(((TypeDeclaration) t).getNameAsString(), List.of(classPath)));
                                        // Collect the references to the matched class
                                        String fullyQualifiedName = (String) targetTypeDeclaration.getFullyQualifiedName().orElse(targetTypeDeclaration.getNameAsString());
                                        if (!currentClassReferences.containsKey(fullyQualifiedName)) {
                                            currentClassReferences.put(fullyQualifiedName, new ArrayList<>());
                                        }
                                        boolean isAlreadyPresent = currentClassReferences.get(fullyQualifiedName).stream().anyMatch(p -> p.toString().equals(classPath.toString()));
                                        if (!isAlreadyPresent) {
                                            currentClassReferences.get(fullyQualifiedName).add(classPath);
                                        }
                                    }
                                    // If the previous token is "new", we are likely dealing with a constructor call
                                    if (createdClass) {
                                        for (TypeDeclaration targetTypeDeclaration: matchedTypeDeclarations) {
                                            // Collect the constructors from the matched type declaration according to the modifiers rules
                                            updateHashMapOfResolvedConstructorDeclarationIdentifiers(constructorIdentifiers, targetTypeDeclaration);
                                            updateHashMapOfResolvedConstructorReferencesFromIdentifiers(constructorReferences, constructorIdentifiers);
                                        }
                                    }
                                    // If the previous token is not "new", we are likely dealing with a class reference
                                    // Iterate over the matched type declarations and collect their members,
                                    // according to the modifiers rules
                                    for (TypeDeclaration targetTypeDeclaration: matchedTypeDeclarations) {
                                        // The members the test class can access (Step 37): after `X.`, the static ones;
                                        // after `new X`, the ones of the value created (offered after `new X().`)
                                        MemberAccess modifiers = createdClass ? MemberAccess.ofValue(tc) : MemberAccess.ofClassName(tc);
                                        // Add all possible enum constant declarations if the type is an enum
                                        updateHashMapOfEnumConstantDeclarationIdentifiers(enumIdentifiers, targetTypeDeclaration);
                                        updateHashMapOfEnumConstantReferencesFromIdentifiers(enumReferences, enumIdentifiers);
                                        // Collect method usages and field type identifiers from the matched type declaration
                                        // Methods and fields must be static and public or protected (if in the same package)
                                        updateHashMapOfMethodUsageIdentifiers(methodIdentifiers, targetTypeDeclaration, modifiers, List.of(new Pair("Test", Boolean.valueOf(false))));
                                        updateHashMapOfMethodUsageReferencesFromIdentifiers(methodReferences, methodIdentifiers);
                                        updateHashMapOfFieldTypeIdentifiers(fieldIdentifiers, targetTypeDeclaration.getFields(), modifiers, TypeDeclaration.class, 0);
                                        updateHashMapOfFieldTypeReferencesFromIdentifiers(fieldReferences, fieldIdentifiers);
                                    }
                                } catch (IOException e) {
                                    logger.error("Error reading compilation unit from file: " + classPath);
                                    logger.error("********************************************************************");
                                    logger.error("Stack trace:");
                                    for (StackTraceElement ste : e.getStackTrace()) {
                                        logger.error("\tat " + ste.toString());
                                    }
                                    logger.error("********************************************************************");
                                }
                            }
                            tokenReferences.setReturnClasses(new HashMap<>());
                            contextualInfoType = createdClass ? ContextualInfoType.CONSTRUCTOR_CALL : ContextualInfoType.CLASS_CALL;
                        }

                        if (lambdasMatch) {
                            List<ResolvedType> lambdaFields = tokenIdentifiersCollector.lambdaIdentifiers.get(token);
                            for (ResolvedType lambdaField: lambdaFields) {
                                try {
                                    resolvedTypes.add(lambdaField);

                                    if (lambdaField.isReferenceType()) {
                                        String qualifiedName = lambdaField.asReferenceType().getQualifiedName();

                                        if (!currentClassReferences.containsKey(qualifiedName)) {
                                            Optional<Path> declaringTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(qualifiedName, repoSourcePath);
                                            if (!declaringTypePath.isPresent()) {
                                                declaringTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(qualifiedName, repoTestPath);
                                            }
                                            if (declaringTypePath.isPresent()) {
                                                currentClassReferences.put(qualifiedName, List.of(declaringTypePath.get()));
                                            }
                                        }

                                        List<com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType>> typeParameters =  lambdaField.asReferenceType().getTypeParametersMap();

                                        for(com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType> typeParameterPair: typeParameters) {
                                            ResolvedTypeParameterDeclaration typeParameterDeclaration = typeParameterPair.a;
                                            String typeParameterKey = typeParameterDeclaration.getContainerQualifiedName() + "<" + typeParameterDeclaration.getName() + ">";
                                            // A type variable stands for the resolved values recorded for its type parameter, not for the first one (Step 21)
                                            for (ResolvedType typeParameterValue : TypeParameterValues.valuesOf(typeParameterPair.b, tokenReferences.typeParametersReferences)) {
                                                if (!typeParameterReferences.containsKey(typeParameterKey)) {
                                                    typeParameterReferences.put(typeParameterKey, new ArrayList<>());
                                                }
                                                final ResolvedType typeParameterValueToCompare = typeParameterValue;
                                                boolean isAlreadyPresent = typeParameterReferences.get(typeParameterKey).stream().anyMatch(t -> t.toString().equals(typeParameterValueToCompare.toString()));
                                                if (!isAlreadyPresent) {
                                                    typeParameterReferences.get(typeParameterKey).add(typeParameterValue);
                                                }
                                            }
                                        }
                                    }
                                } catch (Exception e) {
                                    logger.error("Error resolving reference type from lambda field: " + lambdaField);
                                    logger.error("********************************************************************");
                                    logger.error("Stack trace:");
                                    for (StackTraceElement ste : e.getStackTrace()) {
                                        logger.error("\tat " + ste.toString());
                                    }
                                    logger.error("********************************************************************");
                                }
                            }
                            updateHashMapOfLambdaReferencesFromIdentifiers(lambdaReferences, lambdaIdentifiers);
                        }

                        if (methodsMatch) {
                            // The values of the type variables of the receiver, for the lambdas of the arguments (Step 45)
                            tokenReferences.receiverTypeParameters = new HashMap<>(tokenReferences.typeParametersReferences);
                            // Get the list of method usages for the matched method name
                            List<MethodUsage> methodUsages = tokenIdentifiersCollector.methodIdentifiers.get(token);
                            methodReferences.put(token, methodUsages);
                            // Collect the return types of the matched methods as possible next class identifiers
                            for (MethodUsage methodUsage: methodUsages) {
                                // Get the return type of the method usage
                                ResolvedType resolvedType = methodUsage.getDeclaration().getReturnType();
                                boolean isAlreadyPresent = resolvedTypes.stream().anyMatch(r -> r.equals(resolvedType));
                                if (!isAlreadyPresent) {
                                    resolvedTypes.add(resolvedType);
                                    // Get the declaring type of the method usage
                                    ResolvedReferenceTypeDeclaration declaringType = methodUsage.getDeclaration().declaringType();
                                    String declaringTypeQualifiedName = declaringType.getQualifiedName();
                                    List<ResolvedReferenceType> ancestors = new ArrayList<>();
                                    try {
                                        ancestors = declaringType.asReferenceType().getAllAncestors();
                                    } catch (Exception e) {
                                        String message = "Error resolving ancestors of reference type: " + declaringTypeQualifiedName;
                                        logger.error(message);
                                        clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                        logger.error("********************************************************************");
                                        logger.error("Stack trace:");
                                        for (StackTraceElement ste : e.getStackTrace()) {
                                            logger.error("\tat " + ste.toString());
                                        }
                                        logger.error("********************************************************************");
                                    }
                                    processDeclaringType(tokenReferences, declaringTypeQualifiedName, currentClassReferences, typeParameterReferences, resolvedType, ancestors);
                                }
                            }
                            // Collect the references to the matched methods
                            updateHashMapOfMethodUsageReferencesFromIdentifiers(methodReferences, methodIdentifiers);
                            contextualInfoType = ContextualInfoType.METHOD_CALL;
                        }

                        if (fieldsMatch || parametersMatch) {
                            if (fieldsMatch) {
                                List<Pair<VariableDeclarator,Type>> fields = tokenIdentifiersCollector.fieldIdentifiers.get(token);
                                HashMap<String, List<Pair<VariableDeclarator, Type>>> tempFieldIdentifiers = new HashMap<>();
                                tempFieldIdentifiers.put(token, fields);
                                for (Pair<VariableDeclarator,Type> field: fields) {
                                    try {
                                        VariableDeclarator variableDeclarator = field.getValue0();
                                        Type varType = field.getValue1();
                                        // The field `length` of the arrays has no parent to resolve its type (Step 32)
                                        ResolvedType resolvedType = variableDeclarator == ARRAY_LENGTH ? ResolvedPrimitiveType.INT : resolveVariableType(variableDeclarator, varType);
                                        resolvedTypes.add(resolvedType);
                                        Optional<Node> parentNode = variableDeclarator.getParentNode();
                                        Optional<TypeDeclaration> declaringTypeDeclaration = Optional.empty();

                                        while (parentNode.isPresent() && declaringTypeDeclaration.isEmpty()) {
                                            if (parentNode.get() instanceof TypeDeclaration) {
                                                declaringTypeDeclaration = Optional.of((TypeDeclaration) parentNode.get());
                                                break;
                                            }
                                            parentNode = parentNode.get().getParentNode();
                                        }

                                        if (declaringTypeDeclaration.isPresent()) {
                                            TypeDeclaration typeDeclaration = declaringTypeDeclaration.get();
                                            String declaringTypeQualifiedName = typeDeclaration.getNameAsString();
                                            if (typeDeclaration.getFullyQualifiedName().isPresent()) {
                                                declaringTypeQualifiedName = (String) typeDeclaration.getFullyQualifiedName().get();
                                            }
                                            List<ResolvedReferenceType> ancestors = new ArrayList<>();
                                            try {
                                                ancestors = typeDeclaration.resolve().getAllAncestors();
                                            } catch (Exception e) {
                                                String message = "Unable to resolve test class in the form of type declaration: " + testPrefixClassPath;
                                                logger.error(message);
                                                clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                                logger.error("********************************************************************");
                                                logger.error("Stack trace:");
                                                for (StackTraceElement ste : e.getStackTrace()) {
                                                    logger.error("\tat " + ste.toString());
                                                }
                                                logger.error("********************************************************************");
                                            }
                                            processDeclaringType(tokenReferences, declaringTypeQualifiedName, currentClassReferences, typeParameterReferences, resolvedType, ancestors);
                                        }
                                    }  catch (Exception e) {
                                        unsolvableTokens.add(token);
                                        String message = "Unable to process field " + token;
                                        logger.error(message);
                                        clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                        logger.error("********************************************************************");
                                        logger.error("Stack trace:");
                                        for (StackTraceElement ste : e.getStackTrace()) {
                                            logger.error("\tat " + ste.toString());
                                        }
                                        logger.error("********************************************************************");
                                    }
                                    contextualInfoType = ContextualInfoType.FIELD_CALL;
                                    updateHashMapOfFieldTypeReferencesFromIdentifiers(fieldReferences, tempFieldIdentifiers);
                                }
                            } else {
                                if (tokenIdentifiersCollector.parameterIdentifiers.containsKey(token)) {
                                    String parameterKey = token;
                                    List<Type> parameterTypes = tokenIdentifiersCollector.parameterIdentifiers.get(token);
                                    for (Type type: parameterTypes) {
                                        try {
                                            ResolvedType resolvedType = LambdaTypes.parameterType(type);
                                            while (resolvedType.isArray()) {
                                                resolvedType = resolvedType.asArrayType().getComponentType();
                                            }
                                            if (resolvedType.isReferenceType()) {
                                                String qualifiedName = resolvedType.asReferenceType().getQualifiedName();
                                                parameterKey = qualifiedName + "." + parameterKey;
                                            }
                                            resolvedTypes.addAll(tokenReferences.parametersReferences.get(parameterKey));
                                        } catch (Exception e) {
                                            String message = "Unable to retrieve parameter reference from qualified name, for parameter " + token;
                                            logger.error(message);
                                            clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                            logger.error("********************************************************************");
                                            logger.error("Stack trace:");
                                            for (StackTraceElement ste : e.getStackTrace()) {
                                                logger.error("\tat " + ste.toString());
                                            }
                                            logger.error("********************************************************************");
                                        }
                                    }
                                } else {
                                    String message = "Unexpected parameter " + token + " not found in parameter reference hashmap.";
                                    logger.error(message);
                                    clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                }
                                currentClassReferences.put(tc.getFullyQualifiedName().isPresent() ? (String) tc.getFullyQualifiedName().get() : tc.getNameAsString(), List.of(testPrefixClassPath));
                                HashMap<String, List<Type>> tempParamtersIdentifiers = new HashMap<>();
                                tempParamtersIdentifiers.put(token, tokenIdentifiersCollector.parameterIdentifiers.containsKey(token) ? tokenIdentifiersCollector.parameterIdentifiers.get(token) : new ArrayList<>());
                                contextualInfoType = ContextualInfoType.PARAMETER_CALL;
                                updateHashMapOfParameterReferencesFromIdentifiers(parameterReferences,tempParamtersIdentifiers);
                            }
                        }

                        if (enumConstantsMatch) {
                            // The members of an enum constant are the ones of its enum
                            for (EnumConstantDeclaration enumConstant : tokenIdentifiersCollector.enumIdentifiers.get(token)) {
                                Optional<EnumDeclaration> enumDeclaration = enumConstant.findAncestor(EnumDeclaration.class);
                                if (enumDeclaration.isEmpty()) {
                                    continue;
                                }
                                try {
                                    ResolvedReferenceTypeDeclaration enumType = enumDeclaration.get().resolve();
                                    ResolvedType resolvedType = new ReferenceTypeImpl(enumType);
                                    if (resolvedTypes.stream().noneMatch(r -> r.equals(resolvedType))) {
                                        resolvedTypes.add(resolvedType);
                                        processDeclaringType(tokenReferences, enumType.getQualifiedName(), currentClassReferences, typeParameterReferences, resolvedType, new ArrayList<>());
                                    }
                                } catch (Exception e) {
                                    unsolvableTokens.add(token);
                                    String message = "Unable to process enum constant " + token + " - " + e.getMessage();
                                    logger.error(message);
                                    clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                                }
                            }
                            HashMap<String, List<EnumConstantDeclaration>> matchedEnumConstants = new HashMap<>();
                            matchedEnumConstants.put(token, tokenIdentifiersCollector.enumIdentifiers.get(token));
                            updateHashMapOfEnumConstantReferencesFromIdentifiers(enumReferences, matchedEnumConstants);
                            contextualInfoType = ContextualInfoType.FIELD_CALL;
                        }

                        // The types whose members follow: a type variable stands for the resolved values recorded for its type
                        // parameter, not for the first one (Step 21)
                        List<ResolvedType> memberTypes = new ArrayList<>();
                        for (ResolvedType resolvedType: resolvedTypes) {
                            // A type variable first stands for its values: an array can be one of them
                            // (`List<String[]>`: `rows.get(0).` ▸ `length`, Step 40)
                            for (ResolvedType value : TypeParameterValues.valuesOf(resolvedType, tokenReferences.typeParametersReferences)) {
                                if (!value.isArray()) {
                                    memberTypes.add(value);
                                    continue;
                                }
                                // The field `length` of an array (Step 31). The members of the component type stay
                                // offered: the access to an element (`values[0].`) is not tracked
                                addArrayLength(fieldIdentifiers);
                                while (value.isArray()) {
                                    value = value.asArrayType().getComponentType();
                                }
                                memberTypes.addAll(TypeParameterValues.valuesOf(value, tokenReferences.typeParametersReferences));
                            }
                        }
                        collectMembersOfTypes(memberTypes, tc, tokenReferences, methodIdentifiers, fieldIdentifiers, returnClassReferences, typeParameterReferences, token, testPrefixName, targetAssertion);
                        tokenIdentifiersCollector.setClassIdentifiersMap(classIdentifiers);
                        tokenIdentifiersCollector.setMethodIdentifiersMap(methodIdentifiers);
                        tokenIdentifiersCollector.setFieldIdentifiersMap(fieldIdentifiers);
                        tokenIdentifiersCollector.setParameterIdentifiersMap(parameterIdentifiers);
                        tokenIdentifiersCollector.setLambdaIdentifiersMap(lambdaIdentifiers);
                        tokenIdentifiersCollector.setConstructorIdentifiersMap(new HashMap<>());
                        tokenIdentifiersCollector.setEnumIdentifiersMap(enumIdentifiers);
                        tokenReferences.setContextualInfoType(contextualInfoType);
                        tokenReferences.setCurrentClasses(currentClassReferences);
                        tokenReferences.setReturnClasses(returnClassReferences);
                        tokenReferences.setMethods(methodReferences);
                        tokenReferences.setFields(fieldReferences);
                        tokenReferences.setParameterReferences(parameterReferences);
                        tokenReferences.setConstructors(constructorReferences);
                        if (streamFlag) {
                            typeParameterReferences = tokenReferences.typeParametersReferences;
                        }
                        tokenReferences.setTypeParameterReferences(typeParameterReferences);
                        updateHashMapOfEnumConstantReferencesFromIdentifiers(enumReferences, enumIdentifiers);
                        tokenReferences.setEnums(enumReferences);
                        if (currentClassReferences.containsKey(streamClassReference) && !(token.equals("collect") && contextualInfoType.equals(ContextualInfoType.METHOD_CALL))) {
                            streamFlag = true;
                        }
                }
        }
        return tokenIdentifiersStack.get(tokenIdentifiersStack.size() - 1);
    }

    public static void updateHashMapOfJavaAPITypeDeclarationPathIdentifiers(
            HashMap<String, List<Path>> pathIdentifiers,
            Path basePath,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules
    ) {
        final Path javaLibPath = basePath.resolve("lib");
        try {
            Files.walk(javaLibPath)
                    .filter(Files::isRegularFile) // Only process files, not directories
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.toString().endsWith("module-info.java"))// Match pattern
                    .forEach(filePath -> {
                        try {
                            updateHashMapOfTypeDeclarationPathsIdentifiers(pathIdentifiers, List.of(javaLibPath), filePath, modifiersRules, false, false, null);
                        } catch (Exception e) {
                            logger.error("Failed to process compilation unit from file " + filePath);
                            logger.error("********************************************************************");
                            logger.error("Stack trace:");
                            for (StackTraceElement ste : e.getStackTrace()) {
                                logger.error("\tat " + ste.toString());
                            }
                            logger.error("********************************************************************");
                        }
                    });
        } catch (IOException e) {
            logger.error("Failed to walk through java classes in the java lib folder" + javaLibPath);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
    }

    /**
     * Collects the members (methods and fields) of the given types, the paths of the types and the values of their type
     * parameters (and of their ancestors'): the members offered after a value of these types (a variable, a field, a
     * parameter, the result of a call, a cast).
     */
    private static void collectMembersOfTypes(
            List<ResolvedType> memberTypes,
            TypeDeclaration tc,
            TokenReferencesCollector tokenReferences,
            HashMap<String, List<MethodUsage>> methodIdentifiers,
            HashMap<String, List<Pair<VariableDeclarator, Type>>> fieldIdentifiers,
            HashMap<String, List<Path>> returnClassReferences,
            HashMap<String, List<ResolvedType>> typeParameterReferences,
            String token,
            String testPrefixName,
            String targetAssertion
    ) {
        for (ResolvedType resolvedType: memberTypes) {
            // The members the test class can access (Step 37)
            MemberAccess modifiers = MemberAccess.ofValue(tc);

            if (resolvedType.isReferenceType()) {

                // Get the declaring type of the method usage. An anonymous class has no file: the class of the context is
                // its supertype, as when JavaParser typed the variable with it (Step 54)
                String qualifiedName = resolvedType.asReferenceType().getTypeDeclaration()
                        .filter(declaration -> declaration instanceof NamedAnonymousClassDeclaration)
                        .map(declaration -> ((NamedAnonymousClassDeclaration) declaration).getSuperTypeDeclaration().getQualifiedName())
                        .orElse(resolvedType.asReferenceType().getQualifiedName());
                Optional<Path> resolvedTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(qualifiedName, repoSourcePath);
                if (!resolvedTypePath.isPresent()) {
                    resolvedTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(qualifiedName, repoTestPath);
                }
                if (resolvedTypePath.isPresent()) {
                    if (!returnClassReferences.containsKey(qualifiedName)) {
                        returnClassReferences.put(qualifiedName, new ArrayList<>());
                    }
                    final Path resolvedTypePathToCompare = resolvedTypePath.get();
                    boolean isAlreadyPresent = returnClassReferences.get(qualifiedName).stream().anyMatch(p -> p.toString().equals(resolvedTypePathToCompare.toString()));
                    if (!isAlreadyPresent) {
                        returnClassReferences.get(qualifiedName).add(resolvedTypePath.get());
                    }
                } else {
                    logger.error("Declaring type path not found for while processing a field match (" + token + " of type " + resolvedType.asReferenceType().getQualifiedName() + "): " + qualifiedName);
                }

                List<com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType>> typeParameters =  resolvedType.asReferenceType().getTypeParametersMap();

                List<ResolvedReferenceType> ancestors = new ArrayList<>();

                try {
                    // The values of the type parameters of the ancestors too (Step 31: the result was
                    // discarded, so `E` of `ArrayList<E>` was unknown after a variable of a class
                    // extending `ArrayList<Node>`)
                    ancestors = resolvedType.asReferenceType().getAllAncestors();
                } catch (Exception e) {
                    String message = "Error resolving ancestors of reference type: " + resolvedType.asReferenceType().getQualifiedName();
                    logger.error(message);
                    clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                    logger.error("********************************************************************");
                    logger.error("Stack trace:");
                    for (StackTraceElement ste : e.getStackTrace()) {
                        logger.error("\tat " + ste.toString());
                    }
                    logger.error("********************************************************************");
                }

                for (ResolvedReferenceType ancestor: ancestors) {
                    typeParameters.addAll(ancestor.getTypeParametersMap());
                }
                for(com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType> typeParameterPair: typeParameters) {
                    ResolvedTypeParameterDeclaration typeParameterDeclaration = typeParameterPair.a;
                    String typeParameterKey = typeParameterDeclaration.getContainerQualifiedName() + "<" + typeParameterDeclaration.getName() + ">";
                    // A type variable stands for the resolved values recorded for its type parameter, not for the first one (Step 21)
                    for (ResolvedType typeParameterValue : TypeParameterValues.valuesOf(typeParameterPair.b, tokenReferences.typeParametersReferences)) {
                        if (!typeParameterReferences.containsKey(typeParameterKey)) {
                            typeParameterReferences.put(typeParameterKey, new ArrayList<>());
                        }
                        final ResolvedType typeParameterValueToCompare = typeParameterValue;
                        boolean isAlreadyPresent = typeParameterReferences.get(typeParameterKey).stream().anyMatch(t -> t.equals(typeParameterValueToCompare));
                        if (!isAlreadyPresent) {
                            typeParameterReferences.get(typeParameterKey).add(typeParameterValue);
                        }
                    }
                }

                try {
                    try {
                        collectMethodUsages(
                                methodIdentifiers,
                                resolvedType.asReferenceType().getTypeDeclaration().get().getAllMethods(),
                                modifiers,
                                List.of(new Pair("Test", Boolean.valueOf(false)))
                        );
                    } catch (Exception e) {
                        String message = "Error resolving reference type: " + resolvedType + " - " + e.getMessage();
                        logger.error(message);
                        clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                        // The methods whose signatures can be resolved, inherited ones included, with their return
                        // types (Step 33; before, the names of the declared methods only), then the names of the others
                        try {
                            collectMethodUsages(
                                    methodIdentifiers,
                                    resolvableMethods(resolvedType.asReferenceType().getTypeDeclaration().get()),
                                    modifiers,
                                    List.of(new Pair("Test", Boolean.valueOf(false)))
                            );
                        } catch (Exception resolvableMethodsException) {
                            logger.error("Unable to collect the resolvable methods of " + resolvedType + " - " + resolvableMethodsException.getMessage());
                        }
                        collectResolvedMethodDeclaration(
                                methodIdentifiers,
                                resolvedType.asReferenceType().getTypeDeclaration().get().getDeclaredMethods(),
                                modifiers,
                                List.of(new Pair("Test", Boolean.valueOf(false)))
                        );
                        logger.error("********************************************************************");
                        logger.error("Stack trace:");
                        for (StackTraceElement ste : e.getStackTrace()) {
                            logger.error("\tat " + ste.toString());
                        }
                        logger.error("********************************************************************");
                    }
                    // An interface has the public methods of Object (JLS 9.2), which the symbol solver does not list
                    // among its methods (Step 40: `pair.` ▸ `toString`)
                    if (resolvedType.asReferenceType().getTypeDeclaration().get().isInterface()) {
                        collectMethodUsages(methodIdentifiers, publicObjectMethods(), modifiers, List.of(new Pair("Test", Boolean.valueOf(false))));
                    }
                    //updateHashMapOfMethodUsageReferencesFromIdentifiers(methodReferences, methodIdentifiers);
                    // The fields declared in the type, not in the classes nested in it (Step 50)
                    List<FieldDeclaration> fieldDeclarations = declaredFields(resolvedType.asReferenceType().getTypeDeclaration().get().toAst().get());
                    updateHashMapOfFieldTypeIdentifiers(fieldIdentifiers, fieldDeclarations, modifiers, TypeDeclaration.class, 0);
                    // The inherited fields, those the test class can access (Step 44: `structEval.` ▸ `threadMemo`, a
                    // package-private field of a superclass in the package of the test class)
                    for (ResolvedReferenceType ancestor : ancestors) {
                        Optional<Node> ancestorDeclaration = ancestor.getTypeDeclaration().flatMap(declaration -> declaration.toAst());
                        if (ancestorDeclaration.isPresent()) {
                            updateHashMapOfFieldTypeIdentifiers(fieldIdentifiers, declaredFields(ancestorDeclaration.get()), modifiers, TypeDeclaration.class, 0);
                        }
                    }
                    //updateHashMapOfFieldTypeReferencesFromIdentifiers(fieldReferences, fieldIdentifiers);
                } catch (Exception e) {
                    String message = "Error resolving reference type: " + resolvedType + " - " + e.getMessage();
                    logger.error(message);
                    clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                    logger.error("********************************************************************");
                    logger.error("Stack trace:");
                    for (StackTraceElement ste : e.getStackTrace()) {
                        logger.error("\tat " + ste.toString());
                    }
                    logger.error("********************************************************************");
                }
            }
        }
    }

    /**
     * The fields declared in a type (Step 50): not the fields of the classes nested in it (static, inner, local or
     * anonymous), which a value of the type cannot reach. For an anonymous class (its node is the creation, Step 54), the
     * fields of its body. Empty when the node is neither.
     */
    static List<FieldDeclaration> declaredFields(Node typeDeclaration) {
        if (typeDeclaration instanceof TypeDeclaration<?> declaration) {
            return declaration.getFields();
        }
        if (typeDeclaration instanceof ObjectCreationExpr creation && creation.getAnonymousClassBody().isPresent()) {
            return creation.getAnonymousClassBody().get().stream()
                    .filter(BodyDeclaration::isFieldDeclaration)
                    .map(BodyDeclaration::asFieldDeclaration)
                    .toList();
        }
        return List.of();
    }

    /**
     * The public instance methods of {@code Object}: the members every interface has (JLS 9.2). Empty when
     * {@code Object} cannot be resolved.
     */
    private static Set<MethodUsage> publicObjectMethods() {
        Set<MethodUsage> methods = new HashSet<>();
        Optional<ResolvedReferenceTypeDeclaration> object = JavaParserUtils.solveType("java.lang.Object");
        if (object.isEmpty()) {
            return methods;
        }
        for (ResolvedMethodDeclaration method : object.get().getDeclaredMethods()) {
            if (method.accessSpecifier() == AccessSpecifier.PUBLIC && !method.isStatic()) {
                methods.add(new MethodUsage(method));
            }
        }
        return methods;
    }

    /**
     * The tokens before a parenthesis that opens the arguments of a call ({@code foo(}, {@code this(}, {@code super(}) or
     * the condition of a statement: the other parentheses open a parenthesized expression or the type of a cast (Step 32).
     */
    private static final Set<AntlrToken> OPENS_A_CALL_OR_A_STATEMENT = Set.of(
            AntlrToken.IDENTIFIER, AntlrToken.THIS, AntlrToken.SUPER, AntlrToken.IF, AntlrToken.WHILE, AntlrToken.FOR,
            AntlrToken.SWITCH, AntlrToken.CATCH, AntlrToken.SYNCHRONIZED, AntlrToken.TRY
    );

    /**
     * Whether a frame just closed is the type of a cast, {@code (T)} or {@code (Outer.T)}: a parenthesized expression
     * whose tokens are names separated by dots, the last one a class (Step 32). Generic types and arrays
     * ({@code (List<T>)}, {@code (byte[])}) are not recognized.
     */
    private static boolean isCastType(TokenReferencesCollector closedReferences) {
        List<String> tokens = closedReferences.groupTokens;
        if (!closedReferences.parenthesizedExpression || tokens.size() % 2 == 0 ||
                closedReferences.contextualInfoType != ContextualInfoType.CLASS_CALL || closedReferences.currentClasses.isEmpty()) {
            return false;
        }
        for (int i = 0; i < tokens.size(); i++) {
            AntlrToken expected = i % 2 == 0 ? AntlrToken.IDENTIFIER : AntlrToken.DOT;
            if (Antlr4Utils.getAntlrToken(tokens.get(i)) != expected) {
                return false;
            }
        }
        return true;
    }

    /** The names where a type argument starts: the classes and the first names of the packages (Step 45). */
    private static TokenIdentifiersCollector typeArgumentIdentifiers() {
        TokenIdentifiersCollector identifiers = new TokenIdentifiersCollector();
        identifiers.setClassIdentifiersMap(new HashMap<>(rootTokenIdentifiersCollector.classPathIdentifiers));
        identifiers.setPackageIdentifiersMap(new HashMap<>(rootTokenIdentifiersCollector.packageIdentifiers));
        return identifiers;
    }

    private static void copyIdentifiers(TokenIdentifiersCollector from, TokenIdentifiersCollector to) {
        to.setClassIdentifiersMap(from.classPathIdentifiers);
        to.setPackageIdentifiersMap(from.packageIdentifiers);
        to.setMethodIdentifiersMap(from.methodIdentifiers);
        to.setFieldIdentifiersMap(from.fieldIdentifiers);
        to.setParameterIdentifiersMap(from.parameterIdentifiers);
        to.setLambdaIdentifiersMap(from.lambdaIdentifiers);
        to.setConstructorIdentifiersMap(from.constructorIdentifiers);
        to.setEnumIdentifiersMap(from.enumIdentifiers);
    }

    /**
     * A new frame inside the body of lambdas (Step 45): their parameters stay names of the frame (after an operator,
     * in the arguments of a call of the body), until the end of the argument that holds the lambda.
     */
    private static void inheritLambdaScope(
            HashMap<String, List<ResolvedType>> scope,
            TokenIdentifiersCollector identifiers,
            TokenReferencesCollector references
    ) {
        references.lambdaScope = new HashMap<>(scope);
        if (!scope.isEmpty()) {
            HashMap<String, List<ResolvedType>> lambdaIdentifiers = new HashMap<>(identifiers.lambdaIdentifiers);
            lambdaIdentifiers.putAll(scope);
            identifiers.setLambdaIdentifiersMap(lambdaIdentifiers);
        }
    }

    /**
     * The types of the first parameter of a lambda written as the current argument of a call (Step 45).
     */
    private static List<ResolvedType> lambdaParameterTypes(List<Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>>> stack) {
        return lambdaParameterTypes(stack, stack.size() - 1, 0);
    }

    /**
     * The types of a parameter of a lambda written as an argument of a call (Step 45; any position since Step 47): for
     * each method of that name in the frame of the call (the frame below the one of the argument), the parameter at the
     * position of the argument (the last one, if variable arity), when it is a functional interface whose method has a
     * parameter at that position: its type (the bound of a wildcard, the values recorded for a type variable). Empty
     * when the frame is not the argument of a call, or no method takes there a lambda with a parameter at that position.
     *
     * @param argumentFrame the index in the stack of the frame of the argument
     * @param position the position of the parameter of the lambda
     */
    private static List<ResolvedType> lambdaParameterTypes(
            List<Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>>> stack,
            int argumentFrame,
            int position
    ) {
        List<ResolvedType> types = new ArrayList<>();
        if (argumentFrame < 1 || argumentFrame >= stack.size()) {
            return types;
        }
        TokenReferencesCollector argument = stack.get(argumentFrame).getValue1();
        TokenReferencesCollector call = stack.get(argumentFrame - 1).getValue1();
        if (argument.callName == null || call.methods == null || !call.methods.containsKey(argument.callName)) {
            return types;
        }
        for (MethodUsage method : call.methods.get(argument.callName)) {
            try {
                int parameters = method.getNoParams();
                int index = argument.argumentIndex;
                if (parameters == 0 || (index >= parameters && !method.getDeclaration().hasVariadicParameter())) {
                    continue;
                }
                ResolvedType parameterType = method.getParamType(Math.min(index, parameters - 1));
                if (index >= parameters - 1 && method.getDeclaration().hasVariadicParameter() && parameterType.isArray()) {
                    parameterType = parameterType.asArrayType().getComponentType();
                }
                Optional<MethodUsage> functionalMethod = com.github.javaparser.resolution.logic.FunctionalInterfaceLogic.getFunctionalMethod(parameterType);
                if (functionalMethod.isEmpty() || functionalMethod.get().getNoParams() <= position) {
                    continue;
                }
                // The functional method as declared by the interface (`test(T)` of `Predicate<T>`): the type
                // arguments of the parameter replace the type parameters of the interface
                ResolvedType declaredParameter = functionalMethod.get().getParamType(position);
                if (parameterType.isReferenceType()) {
                    declaredParameter = typeArgumentApplied(parameterType.asReferenceType(), declaredParameter);
                }
                ResolvedType lambdaParameter = LambdaTypes.withoutWildcard(declaredParameter);
                HashMap<String, List<ResolvedType>> typeVariableValues = new HashMap<>(call.receiverTypeParameters);
                call.typeParametersReferences.forEach((key, values) -> typeVariableValues.merge(key, values, (receiver, call2) -> {
                    List<ResolvedType> merged = new ArrayList<>(receiver);
                    call2.stream().filter(value -> !merged.contains(value)).forEach(merged::add);
                    return merged;
                }));
                for (ResolvedType value : TypeParameterValues.valuesOf(lambdaParameter, typeVariableValues)) {
                    if (types.stream().noneMatch(type -> type.equals(value))) {
                        types.add(value);
                    }
                }
            } catch (RuntimeException e) {
                logger.warn("Parameter of a lambda argument of " + argument.callName + " not resolved - " + e.getMessage());
            }
        }
        return types;
    }

    /**
     * A type of the method of a functional interface with the type arguments of the interface applied: a type parameter
     * of the interface is replaced by the type argument at its position (JavaParser's
     * {@code useThisTypeParametersOnTheGivenType} gives the type parameter back when the type argument is a type
     * variable of the same name: {@code T} of {@code Predicate<? super T>} in a class {@code Nodes<T>}); another type by
     * {@code useThisTypeParametersOnTheGivenType}.
     */
    private static ResolvedType typeArgumentApplied(ResolvedReferenceType functionalInterface, ResolvedType declared) {
        if (declared.isTypeVariable() && functionalInterface.getTypeDeclaration().isPresent()) {
            List<ResolvedTypeParameterDeclaration> typeParameters = functionalInterface.getTypeDeclaration().get().getTypeParameters();
            List<ResolvedType> typeArguments = functionalInterface.typeParametersValues();
            for (int i = 0; i < typeParameters.size() && i < typeArguments.size(); i++) {
                ResolvedTypeParameterDeclaration typeParameter = typeParameters.get(i);
                if (typeParameter.getName().equals(declared.asTypeParameter().getName())
                        && typeParameter.getContainerQualifiedName().equals(declared.asTypeParameter().getContainerQualifiedName())) {
                    return typeArguments.get(i);
                }
            }
        }
        return functionalInterface.useThisTypeParametersOnTheGivenType(declared);
    }

    /**
     * Whether the next token can be the name of a parameter of a lambda argument of a call: the argument starts (Step
     * 45), or a parameter of a parameter list starts, or follows its type (`(Item a, ` ▸ `b`, `(Item ` ▸ `a`, Step 47),
     * and the functional interface has a parameter at that position.
     */
    private static boolean lambdaArgumentExpected(List<Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>>> stack) {
        TokenReferencesCollector argument = stack.get(stack.size() - 1).getValue1();
        if (argument.lambdaParameterList) {
            List<String> group = argument.groupTokens;
            boolean nameExpected = group.isEmpty() || (group.size() == 1 && LAMBDA_PARAMETER_TYPES.contains(Antlr4Utils.getAntlrToken(group.get(0)))
                    && !argument.declaredLambdaParameters.containsKey(group.get(0)))
                    || (group.size() == 2 && Antlr4Utils.getAntlrToken(group.get(0)) == AntlrToken.FINAL
                    && LAMBDA_PARAMETER_TYPES.contains(Antlr4Utils.getAntlrToken(group.get(1))));
            return nameExpected && !lambdaParameterTypes(stack, stack.size() - 2, argument.lambdaParameterPosition).isEmpty();
        }
        return argument.callName != null && argument.groupTokens.isEmpty() && !lambdaParameterTypes(stack).isEmpty();
    }

    /** The tokens that can be the type of a parameter of a lambda, before its name (a class name, a primitive, `var`). */
    private static final Set<AntlrToken> LAMBDA_PARAMETER_TYPES = Set.of(
            AntlrToken.IDENTIFIER, AntlrToken.VAR, AntlrToken.BOOLEAN, AntlrToken.BYTE, AntlrToken.CHAR, AntlrToken.SHORT,
            AntlrToken.INT, AntlrToken.LONG, AntlrToken.FLOAT, AntlrToken.DOUBLE
    );

    /**
     * Whether the token at a position is the name of a parameter in the parameter list of a lambda (Step 47): a comma or
     * the closing parenthesis follows it, and the closing parenthesis of the list is followed by {@code ->}.
     */
    private static boolean namesALambdaParameter(List<String> tokens, int index) {
        if (index + 1 >= tokens.size() || !(tokens.get(index + 1).equals(",") || tokens.get(index + 1).equals(")"))) {
            return false;
        }
        int depth = 0;
        for (int j = index + 1; j < tokens.size(); j++) {
            String token = tokens.get(j);
            if (token.equals("(")) {
                depth++;
            } else if (token.equals(")")) {
                if (depth == 0) {
                    return j + 1 < tokens.size() && tokens.get(j + 1).equals("->");
                }
                depth--;
            }
        }
        return false;
    }

    /**
     * After {@code ((T) expression)}: the members of T are offered, as after a value of type T (Step 32).
     */
    private static void applyCast(
            HashMap<String, List<Path>> castClasses,
            Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> frame,
            TypeDeclaration tc,
            String testPrefixName,
            String targetAssertion
    ) {
        applyValueType(castClasses, frame, tc, testPrefixName, targetAssertion, ContextualInfoType.CAST_RETURN);
    }

    /**
     * After the closing parenthesis of {@code (value)}, a parenthesized expression without an operator: the enclosing
     * frame takes the identifiers and the references of the value, so that the members offered after {@code (value).}
     * are the ones offered after {@code value.} (Step 44). The fields of the enclosing frame that describe its own group
     * (a parenthesized expression, its tokens, its cast) are kept.
     */
    private static void carryValue(
            Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> closed,
            Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> enclosing
    ) {
        TokenIdentifiersCollector from = closed.getValue0();
        TokenIdentifiersCollector to = enclosing.getValue0();
        to.setClassIdentifiersMap(from.classPathIdentifiers);
        to.setPackageIdentifiersMap(from.packageIdentifiers);
        to.setMethodIdentifiersMap(from.methodIdentifiers);
        to.setFieldIdentifiersMap(from.fieldIdentifiers);
        to.setParameterIdentifiersMap(from.parameterIdentifiers);
        to.setLambdaIdentifiersMap(from.lambdaIdentifiers);
        to.setConstructorIdentifiersMap(from.constructorIdentifiers);
        to.setEnumIdentifiersMap(from.enumIdentifiers);
        TokenReferencesCollector fromReferences = closed.getValue1();
        TokenReferencesCollector toReferences = enclosing.getValue1();
        toReferences.setContextualInfoType(fromReferences.contextualInfoType);
        toReferences.setTypeParameterReferences(fromReferences.typeParametersReferences);
        toReferences.setParameterReferences(fromReferences.parametersReferences);
        toReferences.setLambdaReferences(fromReferences.lambdaReferences);
        toReferences.setCurrentClasses(fromReferences.currentClasses);
        toReferences.setReturnClasses(fromReferences.returnClasses);
        toReferences.setFields(fromReferences.fields);
        toReferences.setMethods(fromReferences.methods);
        toReferences.setConstructors(fromReferences.constructors);
        toReferences.setEnums(fromReferences.enums);
    }

    /**
     * The members of the given classes are offered, as after a value of their type: after a cast (Step 32), after a
     * string literal (Step 44).
     */
    private static void applyValueType(
            HashMap<String, List<Path>> castClasses,
            Triplet<TokenIdentifiersCollector, TokenReferencesCollector, Set<String>> frame,
            TypeDeclaration tc,
            String testPrefixName,
            String targetAssertion,
            ContextualInfoType contextualInfoType
    ) {
        TokenIdentifiersCollector tokenIdentifiers = frame.getValue0();
        TokenReferencesCollector tokenReferences = frame.getValue1();
        List<ResolvedType> castTypes = new ArrayList<>();
        for (Map.Entry<String, List<Path>> castClass : castClasses.entrySet()) {
            String qualifiedName = castClass.getKey();
            String className = qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1);
            for (Path classPath : castClass.getValue()) {
                try {
                    // Read only (the types of the cast are resolved): the shared tree of the file
                    CompilationUnit cu = JavaParserUtils.sharedCompilationUnit(classPath);
                    for (TypeDeclaration typeDeclaration : JavaParserUtils.getTypeDeclarationsFromCompilationUnitAndName(cu, className)) {
                        if (qualifiedName.equals(typeDeclaration.getFullyQualifiedName().orElse(typeDeclaration.getNameAsString()))) {
                            ResolvedType castType = new ReferenceTypeImpl(typeDeclaration.resolve());
                            if (castTypes.stream().noneMatch(t -> t.equals(castType))) {
                                castTypes.add(castType);
                            }
                        }
                    }
                } catch (Exception e) {
                    String message = "Unable to resolve the type of a cast: " + qualifiedName + " - " + e.getMessage();
                    logger.error(message);
                    clazzDatapointsErrors.get(testPrefixName).get(targetAssertion).add(message);
                }
            }
        }
        HashMap<String, List<MethodUsage>> methodIdentifiers = new HashMap<>();
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fieldIdentifiers = new HashMap<>();
        HashMap<String, List<Path>> returnClassReferences = new HashMap<>();
        HashMap<String, List<ResolvedType>> typeParameterReferences = new HashMap<>();
        collectMembersOfTypes(castTypes, tc, tokenReferences, methodIdentifiers, fieldIdentifiers, returnClassReferences, typeParameterReferences, "cast", testPrefixName, targetAssertion);
        tokenIdentifiers.setClassIdentifiersMap(new HashMap<>());
        tokenIdentifiers.setMethodIdentifiersMap(methodIdentifiers);
        tokenIdentifiers.setFieldIdentifiersMap(fieldIdentifiers);
        tokenIdentifiers.setParameterIdentifiersMap(new HashMap<>());
        tokenIdentifiers.setLambdaIdentifiersMap(new HashMap<>());
        tokenIdentifiers.setConstructorIdentifiersMap(new HashMap<>());
        tokenIdentifiers.setEnumIdentifiersMap(new HashMap<>());
        // The contextual information, as after the result of a call: the class and its static members
        HashMap<String, List<Pair<VariableDeclarator, Type>>> fieldReferences = new HashMap<>();
        HashMap<String, List<MethodUsage>> methodReferences = new HashMap<>();
        HashMap<String, List<ResolvedConstructorDeclaration>> constructorReferences = new HashMap<>();
        HashMap<String, List<EnumConstantDeclaration>> enumReferences = new HashMap<>();
        tokenReferences.setReturnClasses(returnClassReferences);
        processReturnClass(tc, tokenReferences, new HashMap<>(), new HashMap<>(), new HashMap<>(), new HashMap<>(), fieldReferences, methodReferences, constructorReferences, enumReferences);
        tokenReferences.setContextualInfoType(contextualInfoType);
        tokenReferences.setCurrentClasses(returnClassReferences);
        tokenReferences.setReturnClasses(new HashMap<>());
        tokenReferences.setMethods(methodReferences);
        tokenReferences.setFields(fieldReferences);
        tokenReferences.setConstructors(constructorReferences);
        tokenReferences.setEnums(enumReferences);
        tokenReferences.setTypeParameterReferences(typeParameterReferences);
    }

    /** The field {@code length} of the arrays ({@code int length}, JLS 10.7), with no declaring class. */
    private static final VariableDeclarator ARRAY_LENGTH = new VariableDeclarator(PrimitiveType.intType(), "length");

    /**
     * The type of a variable or field. For a variable declared with {@code var} whose initializer the symbol solver
     * cannot type as a whole, the type determined from the parts of the initializer, when it is not ambiguous (Step 34).
     * A variable is never {@code void}: when the symbol solver types its initializer {@code void}, it has chosen a void
     * method of an overload ({@code assertDoesNotThrow(Executable)} for {@code assertDoesNotThrow(() -> value)}), and
     * the type is determined from the parts of the initializer too (Step 42). A variable declared with {@code var} whose
     * initializer creates an anonymous class has the type of the anonymous class, whose members are the ones declared in
     * its body and the inherited ones; JavaParser types the creation as the type written after {@code new} (Step 54).
     */
    private static ResolvedType resolveVariableType(VariableDeclarator variableDeclarator, Type type) {
        if (type.isVarType()) {
            Optional<ResolvedType> anonymousClass = anonymousClassType(variableDeclarator);
            if (anonymousClass.isPresent()) {
                return anonymousClass.get();
            }
        }
        RuntimeException failure;
        try {
            ResolvedType resolved = type.resolve();
            if (!type.isVarType() || !resolved.isVoid()) {
                return resolved;
            }
            failure = new IllegalStateException("The initializer of the variable " + variableDeclarator.getNameAsString() + " is typed void");
        } catch (RuntimeException e) {
            if (!type.isVarType()) {
                throw e;
            }
            failure = e;
        }
        Optional<ResolvedType> fromInitializer = VarTypes.fromInitializer(variableDeclarator);
        if (fromInitializer.isPresent()) {
            return fromInitializer.get();
        }
        throw failure;
    }

    /**
     * The type of the anonymous class created by the initializer of a variable, with the same name at each run
     * ({@link NamedAnonymousClassDeclaration}); empty when the initializer creates no anonymous class or when its
     * supertype cannot be resolved (the type of JavaParser is used then, as before). Step 54.
     */
    private static Optional<ResolvedType> anonymousClassType(VariableDeclarator variableDeclarator) {
        Optional<Expression> initializer = variableDeclarator.getInitializer();
        if (initializer.isEmpty() || !initializer.get().isObjectCreationExpr()) {
            return Optional.empty();
        }
        ObjectCreationExpr creation = initializer.get().asObjectCreationExpr();
        if (creation.getAnonymousClassBody().isEmpty() || JavaParserUtils.getRepoTypeSolver().isEmpty()) {
            return Optional.empty();
        }
        try {
            // The constructor of JavaParser resolves the supertype: it fails here when the supertype cannot be resolved
            return Optional.of(new ReferenceTypeImpl(new NamedAnonymousClassDeclaration(creation, JavaParserUtils.getRepoTypeSolver().get())));
        } catch (RuntimeException e) {
            logger.error("Unable to resolve the anonymous class of the variable " + variableDeclarator.getNameAsString() + ": " + e.getMessage());
            return Optional.empty();
        }
    }

    /** Adds the field {@code length} of the arrays to the field identifiers (Step 31). */
    static void addArrayLength(HashMap<String, List<Pair<VariableDeclarator, Type>>> fieldIdentifiers) {
        List<Pair<VariableDeclarator, Type>> fields = fieldIdentifiers.computeIfAbsent(ARRAY_LENGTH.getNameAsString(), name -> new ArrayList<>());
        if (fields.stream().noneMatch(field -> field.getValue0() == ARRAY_LENGTH)) {
            fields.add(new Pair<>(ARRAY_LENGTH, ARRAY_LENGTH.getType()));
        }
    }

    private static void processReturnClass(
            TypeDeclaration tc,
            TokenReferencesCollector tokenReferences,
            HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers,
            HashMap<String, List<MethodUsage>> methodIdentifiers,
            HashMap<String, List<ResolvedConstructorDeclaration>> constructorIdentifiers,
            HashMap<String, List<EnumConstantDeclaration>> enumIdentifiers,
            HashMap<String,List<Pair<VariableDeclarator,Type>>> fieldReferences,
            HashMap<String, List<MethodUsage>> methodReferences,
            HashMap<String, List<ResolvedConstructorDeclaration>> constructorReferences,
            HashMap<String, List<EnumConstantDeclaration>> enumReferences
    ) {
        // Get the compilation unit of the test class to get its package declaration
        // It's important to collect protected members from classes in the same package
        CompilationUnit testCu = (CompilationUnit) tc.getParentNode().get();
        for (Map.Entry<String, List<Path>> returnClassReference : tokenReferences.returnClasses.entrySet()) {
            String classNameKey = returnClassReference.getKey();
            List<Path> classPaths = returnClassReference.getValue();
            for (final Path classPath: classPaths) {
                try {
                    // Get the compilation unit of the matched class (read only: the shared tree of the file)
                    CompilationUnit cu = JavaParserUtils.sharedCompilationUnit(classPath);
                    // Get the package declaration of the matched class and the test class
                    Optional<PackageDeclaration> matchedPackageDeclaration = cu.getPackageDeclaration();
                    Optional<PackageDeclaration> testPackageDeclaration = testCu.getPackageDeclaration();
                    String className = simpleClassName(classNameKey);
                    List<TypeDeclaration> matchedTypeDeclarations = JavaParserUtils.getTypeDeclarationsFromCompilationUnitAndName(cu, className);
                    // For each matched type declaration, collect its inner types as possible next class identifiers
                    for (TypeDeclaration targetTypeDeclaration: matchedTypeDeclarations) {
                        updateHashMapOfResolvedConstructorDeclarationIdentifiers(constructorIdentifiers, targetTypeDeclaration);
                        updateHashMapOfResolvedConstructorReferencesFromIdentifiers(constructorReferences, constructorIdentifiers);
                        // A value (the result of a call, of a constructor, a field, a cast): the members the test
                        // class can access (Step 37)
                        MemberAccess modifiers = MemberAccess.ofValue(tc);
                        // Add all possible enum constant declarations if the type is an enum
                        updateHashMapOfEnumConstantDeclarationIdentifiers(enumIdentifiers, targetTypeDeclaration);
                        updateHashMapOfEnumConstantReferencesFromIdentifiers(enumReferences, enumIdentifiers);
                        // Collect method usages and field type identifiers from the matched type declaration
                        updateHashMapOfMethodUsageIdentifiers(methodIdentifiers, targetTypeDeclaration, modifiers, List.of(new Pair("Test", Boolean.valueOf(false))));
                        updateHashMapOfMethodUsageReferencesFromIdentifiers(methodReferences, methodIdentifiers);
                        updateHashMapOfFieldTypeIdentifiers(fieldIdentifiers, targetTypeDeclaration.getFields(), modifiers, TypeDeclaration.class, 0);
                        updateHashMapOfFieldTypeReferencesFromIdentifiers(fieldReferences, fieldIdentifiers);
                    }
                } catch (IOException e) {
                    logger.error("Error reading compilation unit from file: " + classPath);
                    logger.error("********************************************************************");
                    logger.error("Stack trace:");
                    for (StackTraceElement ste : e.getStackTrace()) {
                        logger.error("\tat " + ste.toString());
                    }
                    logger.error("********************************************************************");
                }
            }
        }
    }

    private static void processDeclaringType(
            TokenReferencesCollector tokenReferences,
            String declaringTypeQualifiedName,
            HashMap<String,List<Path>> currentClassReferences,
            HashMap<String,List<ResolvedType>> typeParameterReferences,
            ResolvedType resolvedType,
            List<ResolvedReferenceType> ancestors
    ) {
        Optional<Path> declaringTypePath = JavaParserUtils.retrieveFilePathFromFullyQualifiedName(declaringTypeQualifiedName, repoSourcePath);
        if (!declaringTypePath.isPresent()) {
            declaringTypePath =JavaParserUtils.retrieveFilePathFromFullyQualifiedName(declaringTypeQualifiedName, repoTestPath);
        }
        if (declaringTypePath.isPresent()) {
            if (!currentClassReferences.containsKey(declaringTypeQualifiedName)) {
                currentClassReferences.put(declaringTypeQualifiedName, new ArrayList<>());
            }
            final Path declaringTypePathToCompare = declaringTypePath.get();
            boolean isAlreadyPresent = currentClassReferences.get(declaringTypeQualifiedName).stream().anyMatch(p -> p.toString().equals(declaringTypePathToCompare.toString()));
            if (!isAlreadyPresent) {
                currentClassReferences.get(declaringTypeQualifiedName).add(declaringTypePath.get());
            }
        } else {
            logger.error("Declaring type path not found for while processing: " + declaringTypeQualifiedName);
        }

        if (resolvedType.isReferenceType()) {
            List<com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType>> typeParameters =  resolvedType.asReferenceType().getTypeParametersMap();
            for (ResolvedReferenceType ancestor: ancestors) {
                typeParameters.addAll(ancestor.getTypeParametersMap());
            }
            for(com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType> typeParameterPair: typeParameters) {
                ResolvedTypeParameterDeclaration typeParameterDeclaration = typeParameterPair.a;
                String typeParameterKey = typeParameterDeclaration.getContainerQualifiedName() + "<" + typeParameterDeclaration.getName() + ">";

                // A type variable stands for the resolved values recorded for its type parameter, not for the first one (Step 21)
                for (ResolvedType typeParameterValue : TypeParameterValues.valuesOf(typeParameterPair.b, tokenReferences.typeParametersReferences)) {
                    if (!typeParameterReferences.containsKey(typeParameterKey)) {
                        typeParameterReferences.put(typeParameterKey, new ArrayList<>());
                    }
                    boolean isAlreadyPresent = typeParameterReferences.get(typeParameterKey).contains(typeParameterValue);
                    if (!isAlreadyPresent) {
                        typeParameterReferences.get(typeParameterKey).add(typeParameterValue);
                    }
                }
            }
        }
    }


    public static void updateHashMapOfJavaAPITypeDeclarationIdentifiers(
            HashMap<String, List<TypeDeclaration>> typeDeclarationIdentifiers,
            Path basePath,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules
    ) {
        final Path javaLibPath = basePath.resolve("lib");
        try {
            Files.walk(javaLibPath)
                    .filter(Files::isRegularFile) // Only process files, not directories
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.toString().endsWith("module-info.java"))// Match pattern
                    .forEach(filePath -> {
                        try {
                            CompilationUnit javaFileCu = JavaParserUtils.getCompilationUnit(filePath);
                            updateHashMapOfTypeDeclarationIdentifiers(typeDeclarationIdentifiers, List.of(javaLibPath), javaFileCu, modifiersRules, false, false);
                        } catch (Exception e) {
                            logger.error("Failed to process compilation unit from file " + filePath);
                            logger.error("********************************************************************");
                            logger.error("Stack trace:");
                            for (StackTraceElement ste : e.getStackTrace()) {
                                logger.error("\tat " + ste.toString());
                            }
                            logger.error("********************************************************************");
                        }
                    });
        } catch (IOException e) {
            logger.error("Failed to walk through java classes in the java lib folder" + javaLibPath);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
    }

    public static void updateHashMapOfTypeDeclarationIdentifiers(
            HashMap<String, List<TypeDeclaration>> typeDeclarationIdentifiers,
            List<Path> repoSourcePaths,
            CompilationUnit cu,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules
    ) {
        updateHashMapOfTypeDeclarationIdentifiers(typeDeclarationIdentifiers, repoSourcePaths, cu, modifiersRules, true, true);
    }

    public static void updateHashMapOfTypeDeclarationPathIdentifiers(
            HashMap<String, List<Path>> pathIdentifiers,
            List<Path> repoSourcePaths,
            Path cuFilePath,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules
    ) {
        updateHashMapOfTypeDeclarationPathsIdentifiers(pathIdentifiers, repoSourcePaths, cuFilePath, modifiersRules, true, true, null);
    }

    public static void updateHashMapOfTypeDeclarationPathIdentifiers(
            HashMap<String, List<Path>> pathIdentifiers,
            List<Path> repoSourcePaths,
            Path cuFilePath,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules,
            List<String> errorMessages
    ) {
        updateHashMapOfTypeDeclarationPathsIdentifiers(pathIdentifiers, repoSourcePaths, cuFilePath, modifiersRules, true, true, errorMessages);
    }

    public static void updateHashMapOfTypeDeclarationPathsIdentifiers(
            HashMap<String, List<Path>> typeDeclarationPathIdentifiers,
            List<Path> repoSourcePaths,
            Path cuFilePath,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules,
            boolean collectImportedClasses,
            boolean collectClassesInSamePackage,
            List<String> errorMessages
    ) {
        try {
            CompilationUnit cu = JavaParserUtils.sharedCompilationUnit(cuFilePath);
            NodeList<TypeDeclaration<?>> typeDeclarations = cu.getTypes();
            for (TypeDeclaration typeDeclaration : typeDeclarations) {
                if (!typeDeclarationPathIdentifiers.containsKey(typeDeclaration.getNameAsString())) {
                    typeDeclarationPathIdentifiers.put(typeDeclaration.getNameAsString(), new ArrayList<>());
                }
                boolean isAlreadyPresent = typeDeclarationPathIdentifiers.get(typeDeclaration.getNameAsString()).stream()
                        .anyMatch(t -> t.equals(cuFilePath));
                if (!isAlreadyPresent) {
                    typeDeclarationPathIdentifiers.get(typeDeclaration.getNameAsString()).add(cuFilePath);
                }
            }

            if (collectImportedClasses) {
                JavaParserUtils.collectPathsOfImportedClasses(typeDeclarationPathIdentifiers, repoSourcePaths, cu, List.of(
                        List.of(new Pair(Modifier.Keyword.PUBLIC, Boolean.valueOf(true)))
                ));
            }

            if (collectClassesInSamePackage) {
                for (Path path : repoSourcePaths) {
                    JavaParserUtils.collectPathsOfClassesInSamePackage(typeDeclarationPathIdentifiers, path, cu, modifiersRules, errorMessages);
                }
            }
        } catch (IOException e) {
            logger.error("Failed to process compilation unit from file " + cuFilePath, e);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
    }

    public static void updateHashMapOfEnumConstantDeclarationIdentifiers(
            HashMap<String, List<EnumConstantDeclaration>> updatedEnumConstantDeclarations,
            TypeDeclaration typeDeclaration
    ) {
        if (typeDeclaration instanceof EnumDeclaration) {
            for (EnumConstantDeclaration enumConstant : typeDeclaration.asEnumDeclaration().getEntries()) {
                if (!updatedEnumConstantDeclarations.containsKey(enumConstant.getNameAsString())) {
                    updatedEnumConstantDeclarations.put(enumConstant.getNameAsString(), new ArrayList<>());
                }
                boolean isAlreadyPresent = updatedEnumConstantDeclarations.get(enumConstant.getNameAsString()).stream()
                        .anyMatch(e -> e.equals(enumConstant));
                if (!isAlreadyPresent) {
                    updatedEnumConstantDeclarations.get(enumConstant.getNameAsString()).add(enumConstant);
                }
            }
        }
    }

    public static void updateHashMapOfTypeDeclarationIdentifiers(
            HashMap<String, List<TypeDeclaration>> typeDeclarationIdentifiers,
            List<Path> repoSourcePaths,
            CompilationUnit cu,
            List<List<Pair<Modifier.Keyword, Boolean>>> modifiersRules,
            boolean collectImportedClasses,
            boolean collectClassesInSamePackage
    ) {
        NodeList<TypeDeclaration<?>> typeDeclarations = cu.getTypes();
        for (TypeDeclaration typeDeclaration : typeDeclarations) {
            if (!typeDeclarationIdentifiers.containsKey(typeDeclaration.getNameAsString())) {
                typeDeclarationIdentifiers.put(typeDeclaration.getNameAsString(), new ArrayList<>());
            }
            boolean isAlreadyPresent = typeDeclarationIdentifiers.get(typeDeclaration.getNameAsString()).stream()
                    .anyMatch(t -> t.equals(typeDeclaration));
            if (!isAlreadyPresent) {
                typeDeclarationIdentifiers.get(typeDeclaration.getNameAsString()).add(typeDeclaration);
            }
        }

        if (collectImportedClasses) {
            JavaParserUtils.collectImportedClasses(typeDeclarationIdentifiers, repoSourcePaths, cu, List.of(
                    List.of(new Pair(Modifier.Keyword.PUBLIC, Boolean.valueOf(true)))
            ));
        }

        if (collectClassesInSamePackage) {
            for (Path path : repoSourcePaths) {
                JavaParserUtils.collectClassesInSamePackage(typeDeclarationIdentifiers, path, cu, modifiersRules);
            }
        }
    }

    public static void updateHashMapOfMethodUsageIdentifiers(
            HashMap<String, List<MethodUsage>> methodUsageIdentifiers,
            TypeDeclaration typeDeclaration,
            MemberAccess access,
            List<Pair<String, Boolean>> annotations
    ) {
        // Collect callable methods from type declaration
        try {
            Set<MethodUsage> methodUsages = typeDeclaration.resolve().getAllMethods();
            collectMethodUsages(methodUsageIdentifiers, methodUsages, access, annotations);
        } catch (Exception e) {
            logger.error("Unable to resolve type declaration " + (typeDeclaration.getFullyQualifiedName().isPresent() ? typeDeclaration.getFullyQualifiedName().get() : typeDeclaration.getNameAsString()) + " and collect methods from it: " + e.getMessage() /*+ " - " + e.getStackTrace()*/);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
            // Often a type of a dependency in the signature of one method: the lookup of all the methods fails as a
            // whole. The methods whose signatures can be resolved, with their return types, then the names of the
            // others, as for the members of an instance (Step 33; before, no method at all)
            ResolvedReferenceTypeDeclaration resolvedTypeDeclaration;
            try {
                resolvedTypeDeclaration = typeDeclaration.resolve();
            } catch (Exception resolutionException) {
                unsolvableTokens.add(typeDeclaration.getNameAsString());
                return;
            }
            try {
                collectMethodUsages(methodUsageIdentifiers, resolvableMethods(resolvedTypeDeclaration), access, annotations);
            } catch (Exception resolvableMethodsException) {
                logger.error("Unable to collect the resolvable methods of " + resolvedTypeDeclaration.getQualifiedName() + " - " + resolvableMethodsException.getMessage());
            }
            try {
                collectResolvedMethodDeclaration(methodUsageIdentifiers, resolvedTypeDeclaration.getDeclaredMethods(), access, annotations);
            } catch (Exception declaredMethodsException) {
                unsolvableTokens.add(typeDeclaration.getNameAsString());
            }
        }
    }

    /**
     * The methods of a type and of its ancestors whose signatures can be resolved, one by one (Step 33): the lookup of
     * all the methods ({@code getAllMethods()}) fails as a whole when one signature holds a type that cannot be resolved
     * (a type of a dependency). A method of an ancestor overridden by a method collected is left out (same signature).
     * The type parameters of the ancestors are not replaced by their values: a type variable returned stands for the
     * values recorded for its type parameter (Step 21).
     */
    static Set<MethodUsage> resolvableMethods(ResolvedReferenceTypeDeclaration type) {
        Set<MethodUsage> methods = new HashSet<>();
        collectResolvableMethods(type, methods, new HashSet<>(), new HashSet<>());
        return methods;
    }

    private static void collectResolvableMethods(
            ResolvedReferenceTypeDeclaration type,
            Set<MethodUsage> methods,
            Set<String> signatures,
            Set<String> visitedTypes
    ) {
        if (!visitedTypes.add(type.getQualifiedName())) {
            return;
        }
        try {
            for (ResolvedMethodDeclaration declaration : MemberOrder.methodDeclarations(type.getDeclaredMethods())) {
                try {
                    MethodUsage usage = new MethodUsage(declaration);
                    if (signatures.add(usage.getSignature())) {
                        methods.add(usage);
                    }
                } catch (Exception e) {
                    // A type of its signature cannot be resolved: left out
                }
            }
        } catch (Exception e) {
            return;
        }
        List<ResolvedReferenceType> ancestors;
        try {
            // The ancestors that can be resolved
            ancestors = type.getAncestors(true);
        } catch (Exception e) {
            return;
        }
        for (ResolvedReferenceType ancestor : ancestors) {
            ancestor.getTypeDeclaration().ifPresent(declaration -> collectResolvableMethods(declaration, methods, signatures, visitedTypes));
        }
    }

    /**
     * Whether a method has an annotation, by simple name (a qualified annotation too); {@code "Test"} stands for a test
     * method: one annotated as a test method of JUnit ({@code @ParameterizedTest}, ..., Step 46:
     * {@link TestClassScope#isTestMethod}), and, declared in a form of the own test class of the datapoint, one of its
     * test methods (Step 56: {@link #isTestMethodOfOwnTestClass}).
     */
    private static boolean hasAnnotation(MethodDeclaration method, String name) {
        if (name.equals("Test")) {
            return TestClassScope.isTestMethod(method) || isTestMethodOfOwnTestClass(method);
        }
        return method.getAnnotations().stream().anyMatch(a -> a.getName().getIdentifier().equals(name));
    }

    /**
     * Whether a method is declared in the test class of the datapoints processed (a form of it, or a type nested in one:
     * {@link #isDeclaredInOwnTestClass(Node)}) and is one of its test methods ({@link TestClassScope#isTestMethodOfTestClass}
     * with the method of the datapoint, Step 56; in a type nested in the class, an annotated test method only): a test case
     * overriding one of the superclass with {@code @Override} only, its split copies and its stub are left out with the
     * annotated test methods, and so is the method the datapoint is made from (a method the split leaves whole, which the
     * other datapoints of the class are offered as a helper). Every list of methods of the stage read from the members
     * of a class (the methods callable without a receiver, after {@code this.}, after a class name, after a value, after
     * {@code X::}) takes this filter, and the method records of the contextual information come only from the lists of
     * methods. The methods imported statically by the test class ({@link #updateHashMapsOfStaticImportIdentifiers}) are
     * added to the methods callable without a receiver without it: only static methods are imported that way, and a test
     * method is not static in valid JUnit code. The methods of another class are judged by their annotations only, as
     * before (a method of a type nested in the test class too, which is a test method by its annotation only).
     */
    private static boolean isTestMethodOfOwnTestClass(MethodDeclaration method) {
        return isDeclaredInOwnTestClass(method) && TestClassScope.isTestMethodOfTestClass(method, datapointMethod);
    }

    private static void collectResolvedMethodDeclaration(
            HashMap<String, List<MethodUsage>> methodUsageIdentifiers,
            Set<ResolvedMethodDeclaration> resolvedMethodDeclarations,
            MemberAccess access,
            List<Pair<String, Boolean>> annotations
    ) {
        // In a fixed order: the order of the set depends on the identity hash codes of the methods (Step 24)
        for (ResolvedMethodDeclaration resolvedMethodDeclaration : MemberOrder.methodDeclarations(resolvedMethodDeclarations)) {
            // The members the test class can access (Step 37)
            if (!access.allows(resolvedMethodDeclaration)) {
                continue;
            }
            try {
                MethodDeclaration methodDeclaration = (MethodDeclaration) resolvedMethodDeclaration.toAst().get();
                // Check if the method has the required annotations
                boolean annotationCheck = true;
                for (Pair<String, Boolean> annotation : annotations) {
                    boolean hasAnnotation = hasAnnotation(methodDeclaration, annotation.getValue0());
                    if (hasAnnotation != annotation.getValue1()) {
                        annotationCheck = false;
                        break;
                    }
                }
                if (!annotationCheck) {
                    continue;
                }
            } catch (Exception e) {
                // Consider methods that cannot be resolved to check the annotations (they are not test methods), but
                // not a method of the own test class (fix wave 2: the filter of its test methods fails closed)
                if (isDeclaredInAFormOfOwnTestClass(resolvedMethodDeclaration)) {
                    continue;
                }
            }

            if (!methodUsageIdentifiers.containsKey(resolvedMethodDeclaration.getName())) {
                methodUsageIdentifiers.put(resolvedMethodDeclaration.getName(), new ArrayList<>());
            }
        }
    }

    private static void collectMethodUsages(
            HashMap<String, List<MethodUsage>> methodUsageIdentifiers,
            Set<MethodUsage> methodUsages,
            MemberAccess access,
            List<Pair<String, Boolean>> annotations
    ) {
        // In a fixed order: the order of the set depends on the identity hash codes of the methods (Step 21)
        for (MethodUsage methodUsage : TypeParameterValues.inFixedOrder(methodUsages)) {
            // The members the test class can access (Step 37)
            if (!access.allows(methodUsage.getDeclaration())) {
                continue;
            }
            try {
                MethodDeclaration methodDeclaration = (MethodDeclaration) methodUsage.getDeclaration().toAst().get();
                // Check if the method has the required annotations
                boolean annotationCheck = true;
                for (Pair<String, Boolean> annotation : annotations) {
                    boolean hasAnnotation = hasAnnotation(methodDeclaration, annotation.getValue0());
                    if (hasAnnotation != annotation.getValue1()) {
                        annotationCheck = false;
                        break;
                    }
                }
                if (!annotationCheck) {
                    continue;
                }
            } catch (Exception e) {
                // Consider methods that cannot be resolved to check the annotations (they are not test methods), but
                // not a method of the own test class (fix wave 2: the filter of its test methods fails closed)
                if (isDeclaredInAFormOfOwnTestClass(methodUsage.getDeclaration())) {
                    continue;
                }
            }

            if (!methodUsageIdentifiers.containsKey(methodUsage.getName())) {
                methodUsageIdentifiers.put(methodUsage.getName(), new ArrayList<>());
            }
            // Check if the method usage is already present in the map
            boolean isAlreadyPresent = methodUsageIdentifiers.get(methodUsage.getName()).stream()
                    .anyMatch(m -> m.equals(methodUsage));
            if (!isAlreadyPresent) {
                methodUsageIdentifiers.get(methodUsage.getName()).add(methodUsage);
            }
        }
    }

    private static void collectTypeParametersReferencesFromFieldIdentifiers(
            List<Pair<VariableDeclarator,Type>> fieldIdentifiers,
            TokenReferencesCollector tokenReferencesCollector
    ) {
        HashMap<String, List<ResolvedType>> typeParametersReferences = tokenReferencesCollector.typeParametersReferences;
        for (Pair<VariableDeclarator,Type> entry: fieldIdentifiers) {
            Type type = entry.getValue1();
            if (type.isClassOrInterfaceType()) {
                try {
                    List<com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType>> typeParametersMap = type.asClassOrInterfaceType().resolve().asReferenceType().getTypeParametersMap();
                    for (com.github.javaparser.utils.Pair<ResolvedTypeParameterDeclaration, ResolvedType> typeParameter : typeParametersMap) {
                        String referenceKey = type.resolve().asReferenceType().getQualifiedName() + "<" + typeParameter.a.getName() + ">";
                        ResolvedType typeParameterResolvedType = typeParameter.b;
                        if (!typeParametersReferences.containsKey(referenceKey)) {
                            typeParametersReferences.put(referenceKey, new ArrayList<>());
                        }
                        boolean isAlreadyPresent = typeParametersReferences.get(referenceKey).stream().anyMatch(v -> v.equals(typeParameterResolvedType));
                        if (!isAlreadyPresent) {
                            typeParametersReferences.get(referenceKey).add(typeParameterResolvedType);
                        }
                    }
                } catch (Exception e) {
                    unsolvableTokens.add(entry.getValue0().getNameAsString());
                    String message = "Unable to successfully resolve the type of the field to extract type parameters: " + e.getMessage() /*+ " - " + e.getStackTrace()*/;
                    logger.error(message);
                    logger.error("********************************************************************");
                    logger.error("Stack trace:");
                    for (StackTraceElement ste : e.getStackTrace()) {
                        logger.error("\tat " + ste.toString());
                    }
                    logger.error("********************************************************************");
                }
            }
        }
    }

    /**
     * Updates the map of resolved constructor declaration identifiers with the constructors from the given type declaration.
     * If a constructor name already exists in the map, it adds the new constructor to the list of existing ones.
     *
     * @param resolvedConstructorIdentifiers The map to update with resolved constructor declarations
     * @param typeDeclaration The type declaration from which to collect constructors
     */
    public static void updateHashMapOfResolvedConstructorDeclarationIdentifiers(
            HashMap<String, List<ResolvedConstructorDeclaration>> resolvedConstructorIdentifiers,
            TypeDeclaration typeDeclaration
    ) {
        try {
            List<ResolvedConstructorDeclaration> resolvedConstructors = typeDeclaration.resolve().getConstructors();
            for (ResolvedConstructorDeclaration resolvedConstructor : resolvedConstructors) {
                if (!resolvedConstructorIdentifiers.containsKey(resolvedConstructor.getName())) {
                    resolvedConstructorIdentifiers.put(resolvedConstructor.getName(), new ArrayList<>());
                }
                boolean isAlreadyPresent = resolvedConstructorIdentifiers.get(resolvedConstructor.getName()).stream()
                        .anyMatch(c -> c.equals(resolvedConstructor));
                if (!isAlreadyPresent) {
                    resolvedConstructorIdentifiers.get(resolvedConstructor.getName()).add(resolvedConstructor);
                }
            }
        } catch (Exception e) {
            unsolvableTokens.add(typeDeclaration.getNameAsString());
            logger.error("Unable to resolve the type declaration " + typeDeclaration.getFullyQualifiedName() + " to extract constructors from it: " + e.getMessage() /*+ " - " + e.getStackTrace()*/);
            logger.error("********************************************************************");
            logger.error("Stack trace:");
            for (StackTraceElement ste : e.getStackTrace()) {
                logger.error("\tat " + ste.toString());
            }
            logger.error("********************************************************************");
        }
    }

    /**
     * Updates the map of variable declarator identifiers tokens with the types of the variable declarators
     * from the given type declaration. If a variable name already exists in the map, it adds the new variable
     * declarator to the list of existing ones.
     *
     * @param variableDeclaratorIdentifiers The map to update with variable declarators
     * @param fieldDeclarations The list of fields from which to extract the types of variable declarators
     * @param modifiersRules The modifiers to filter the variables (e.g., public, private)
     * @param scope The reference element that defines a block statement where to stop the research (can be a class, a method,
     *              a try/catch, etc.)
     * @param hierarchicalLevel The count of how many inner blocks where the variable is defined from the scope is accepted
     */
    public static void updateHashMapOfFieldTypeIdentifiers(
            HashMap<String, List<Pair<VariableDeclarator,Type>>> variableDeclaratorIdentifiers,
            List<FieldDeclaration> fieldDeclarations,
            MemberAccess access,
            Class scope,
            int hierarchicalLevel
    ) {
        // By identity, in the order of the declarations: not in the order of the identity hash codes (Step 24)
        Set<VariableDeclarator> tcVariablesMap = new LinkedIdentitySet<>();
        // The fields the test class can access (Step 37)
        List<FieldDeclaration> accessibleFields = fieldDeclarations.stream().filter(access::allows).toList();
        JavaParserUtils.collectExistingVariables(tcVariablesMap, accessibleFields, List.of(), scope, hierarchicalLevel);

        tcVariablesMap.forEach(variableDeclarator -> {
            String variableName = variableDeclarator.getNameAsString();
            Type variableType = variableDeclarator.getType();
            if (!variableDeclaratorIdentifiers.containsKey(variableName)) {
                variableDeclaratorIdentifiers.put(variableName, new ArrayList<>());
            }
            boolean isAlreadyPresent = variableDeclaratorIdentifiers.get(variableName).stream().anyMatch(v -> v.getValue0().equals(variableDeclarator) && v.getValue1().equals(variableType));
            if (!isAlreadyPresent) {
                variableDeclaratorIdentifiers.get(variableName).add(new Pair(variableDeclarator, variableType));
            }
        });
    }

    /**
     * Updates the map of variable declarator identifiers tokens with the variable declarators from the given method declaration.
     * If a variable name already exists in the map, it adds the new variable declarator to the list of existing ones.
     *
     * @param fieldTypeIdentifiers The map to update with variable declarators
     * @param methodDeclaration The method declaration from which to collect variable declarators
     * @param hierarchicalLevel The count of how many inner blocks where the variable is defined from the scope is accepted
     */
    public static void updateHashMapOfFieldTypeIdentifiers(
            HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldTypeIdentifiers,
            MethodDeclaration methodDeclaration,
            int hierarchicalLevel
    ) {
        // By identity, in the order of the declarations: not in the order of the identity hash codes (Step 24)
        Set<VariableDeclarator> tpVariablesMap = new LinkedIdentitySet<>();
        JavaParserUtils.collectExistingVariables(tpVariablesMap, methodDeclaration.getBody().get(), MethodDeclaration.class, hierarchicalLevel);

        tpVariablesMap.forEach(variableDeclarator -> {
            String variableName = variableDeclarator.getNameAsString();
            Type variableType = variableDeclarator.getType();
            if (!fieldTypeIdentifiers.containsKey(variableName)) {
                fieldTypeIdentifiers.put(variableName, new ArrayList<>());
            }
            boolean isAlreadyPresent = fieldTypeIdentifiers.get(variableName).stream().anyMatch(v -> v.getValue0().equals(variableDeclarator) && v.getValue1().equals(variableType));
            if (!isAlreadyPresent) {
                fieldTypeIdentifiers.get(variableName).add(new Pair(variableDeclarator, variableType));
            }
        });
    }

    /**
     * Updates the map of parameters identifiers tokens with the resolved type from the given method declaration.
     * If a variable name already exists in the map, it adds the new variable declarator to the list of existing ones.
     *
     * @param parameterTypeIdentifiers The map to update with parameters
     * @param methodDeclaration The method declaration from which to collect variable declarators
     */
    public static void updateHashMapOfParameterIdentifiers(
            HashMap<String, List<Type>> parameterTypeIdentifiers,
            MethodDeclaration methodDeclaration
    ) {
        if (methodDeclaration.getBody().isPresent()) {
            List<Parameter> parameters = methodDeclaration.getBody().get().findAll(Parameter.class);
            for (Parameter parameter : parameters) {
                String parameterName = parameter.getNameAsString();
                if (!parameterTypeIdentifiers.containsKey(parameterName)) {
                    parameterTypeIdentifiers.put(parameterName, new ArrayList<>());
                }
                boolean isAlreadyPresent = parameterTypeIdentifiers.get(parameterName).stream().anyMatch(p -> p.equals(parameter.getType()));
                if (!isAlreadyPresent) {
                    parameterTypeIdentifiers.get(parameterName).add(parameter.getType());
                }
            }
        }
    }

    /**
     * Parses the class of the split test cases (with their targets), or returns an empty optional if it cannot be parsed
     * (the targets are then not located: {@link #setUpRootTokenIdentifiers} falls back to the top level of the prefix).
     */
    private static Optional<CompilationUnit> parseSplitTestClass(Path splitTestClassPath) {
        try {
            return Optional.of(JavaParserUtils.getCompilationUnit(splitTestClassPath));
        } catch (Exception e) {
            logger.error("Error parsing the split test class " + splitTestClassPath + ": " + e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * The method of the prefix class that a datapoint is made from (its test prefix), for both entry points of the stage:
     * the method with the name of the test prefix of the datapoint. When several methods of the prefix class have that
     * name (a helper of that name or the stub of an overriding test case declared with the method of a datapoint left
     * whole, two test cases of one name), the one whose signature is the {@code signature} of the test prefix, the
     * signature of the method of the prefix class written as the split class writes it ({@link JavaParserUtils#getCallableSignature},
     * then {@link TestUtils#prefixClassRenaming}: the oracles stage reads the test prefix from the split class, printed
     * from the same text); the first of them if several have it. A method alone with its name is taken without comparing
     * the signatures. Before, the first method with the name: the split puts the test cases at the end of the prefix
     * class, so the datapoint of a method left whole was processed with a helper of the same name as its test prefix,
     * rule (e) hid that helper and not the method of the datapoint, which was described to it with its target; and the
     * second of two test cases of one name was processed with the prefix of the first (final review 2, probes A and F).
     *
     * @param methods the methods of the prefix class, in their order
     * @param testPrefix the test prefix of the datapoint
     * @return the method; empty if no method has the name of the test prefix
     * @throws IllegalStateException if several methods have the name and none has the signature of the test prefix
     */
    static Optional<MethodDeclaration> testPrefixMethod(List<MethodDeclaration> methods, Callable testPrefix) {
        List<MethodDeclaration> named = methods.stream()
                .filter(method -> method.getNameAsString().equals(testPrefix.identifier()))
                .toList();
        if (named.size() <= 1) {
            return named.stream().findFirst();
        }
        for (MethodDeclaration method : named) {
            if (signatureAsTheSplitClassWritesIt(method).equals(testPrefix.signature())) {
                return Optional.of(method);
            }
        }
        throw new IllegalStateException("Test prefix not found: " + named.size() + " methods of the prefix class are named "
                + testPrefix.identifier() + ", none with the signature " + testPrefix.signature());
    }

    /**
     * The signature of a method of the split or the prefix class as the split class writes it, the text of the
     * {@code signature} of a test prefix of the oracles dataset ({@link JavaParserUtils#getCallableSignature}): for a
     * method of the prefix class, the name of the prefix class renamed into the name of the split class
     * ({@link TestUtils#prefixClassRenaming}); for a method of the split class, the signature as it is (no renaming
     * applies to a node of the file of a split class).
     */
    private static String signatureAsTheSplitClassWritesIt(MethodDeclaration method) {
        String signature = JavaParserUtils.getCallableSignature(method);
        return TestUtils.prefixClassRenaming(method).map(names -> names.apply(signature)).orElse(signature);
    }

    /**
     * Locates the position of the target of a test prefix ({@link TargetScope#targetPosition}), from the split test case
     * of the datapoint: the method of the split class with the name of the test prefix; when several have that name, the
     * one whose signature is the {@code signature} of the test prefix record of the datapoint (as {@link #testPrefixMethod}
     * compares it; fix wave 2, item 8). Before, the method with the name only: with two methods of the name in the split
     * class (two test cases of one name) the position was not found, and the stage fell back to the local variables of
     * the top level of the test prefix ({@link #TARGET_POSITION_NOT_FOUND}). (The target of a method left whole is never
     * located: the prefix class keeps that method whole, its target included.)
     *
     * @param splitTestCu the split class, if it could be parsed
     * @param testPrefix the method of the prefix class the datapoint is made from
     * @param datapointTestPrefix the test prefix record of the datapoint
     * @return the block (or switch entry) of the test prefix that contained the target; empty when the split class is
     * missing, when no method of the split class has the name, when several have it and not exactly one has the
     * signature, or when {@link TargetScope#targetPosition} does not locate it
     */
    static Optional<Node> targetPosition(Optional<CompilationUnit> splitTestCu, MethodDeclaration testPrefix, Callable datapointTestPrefix) {
        Optional<TypeDeclaration<?>> splitTestClass = splitTestCu.flatMap(CompilationUnit::getPrimaryType);
        if (splitTestClass.isEmpty()) {
            return Optional.empty();
        }
        List<MethodDeclaration> splitTestCases = splitTestClass.get().getMethodsByName(testPrefix.getNameAsString());
        if (splitTestCases.size() > 1) {
            splitTestCases = splitTestCases.stream()
                    .filter(method -> signatureAsTheSplitClassWritesIt(method).equals(datapointTestPrefix.signature()))
                    .toList();
        }
        if (splitTestCases.size() != 1) {
            return Optional.empty();
        }
        return TargetScope.targetPosition(splitTestCases.get(0), testPrefix);
    }

    /**
     * Updates the map of variable identifiers with the given variables (the variables in scope at the position of the
     * target). If a variable name already exists in the map, it adds the new variable declarator to the list of existing
     * ones.
     */
    private static void updateHashMapOfVariableIdentifiers(
            HashMap<String, List<Pair<VariableDeclarator,Type>>> variableIdentifiers,
            List<VariableDeclarator> variables
    ) {
        for (VariableDeclarator variableDeclarator : variables) {
            String variableName = variableDeclarator.getNameAsString();
            Type variableType = variableDeclarator.getType();
            variableIdentifiers.putIfAbsent(variableName, new ArrayList<>());
            boolean isAlreadyPresent = variableIdentifiers.get(variableName).stream().anyMatch(v -> v.getValue0().equals(variableDeclarator) && v.getValue1().equals(variableType));
            if (!isAlreadyPresent) {
                variableIdentifiers.get(variableName).add(new Pair<>(variableDeclarator, variableType));
            }
        }
    }

    /**
     * Updates the map of parameter identifiers with the given parameters (the parameters in scope at the position of the
     * target). If a parameter name already exists in the map, it adds the new type to the list of existing ones.
     */
    private static void updateHashMapOfParameterIdentifiers(
            HashMap<String, List<Type>> parameterTypeIdentifiers,
            List<Parameter> parameters
    ) {
        for (Parameter parameter : parameters) {
            parameterTypeIdentifiers.putIfAbsent(parameter.getNameAsString(), new ArrayList<>());
            boolean isAlreadyPresent = parameterTypeIdentifiers.get(parameter.getNameAsString()).stream().anyMatch(p -> p.equals(parameter.getType()));
            if (!isAlreadyPresent) {
                parameterTypeIdentifiers.get(parameter.getNameAsString()).add(parameter.getType());
            }
        }
    }

    /**
     * Updates the map of field identifiers with the fields visible within the test class: all the fields declared in
     * it, whatever their access modifier, then the fields it inherits from its ancestors ({@link TestClassScope}).
     */
    private static void updateHashMapOfTestClassFieldIdentifiers(
            HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers,
            TypeDeclaration<?> testClass
    ) {
        updateHashMapOfFieldTypeIdentifiers(fieldIdentifiers, testClass.getFields(), MemberAccess.ANY, ClassOrInterfaceDeclaration.class, 0);
        updateHashMapOfVariableIdentifiers(fieldIdentifiers, TestClassScope.inheritedFields(testClass));
    }

    /**
     * Updates the map of method identifiers with the methods callable within the test class, excluding the test
     * methods. If the test class cannot be resolved as a whole (the signature of one of its methods, or of an inherited
     * one, cannot be resolved), the methods are collected one by one ({@link TestClassScope#methodsOneByOne}): a method
     * whose signature cannot be resolved is offered by its name.
     */
    private static void updateHashMapOfTestClassMethodIdentifiers(
            HashMap<String, List<MethodUsage>> methodIdentifiers,
            TypeDeclaration<?> testClass
    ) {
        Set<MethodUsage> allMethods;
        try {
            allMethods = testClass.resolve().getAllMethods();
        } catch (Exception e) {
            unsolvableTokens.add(testClass.getNameAsString());
            logger.warn("Unable to resolve the methods of the test class " + testClass.getNameAsString() + " as a whole, collecting them one by one: " + e.getMessage());
            for (TestClassScope.Method method : TestClassScope.methodsOneByOne(testClass, datapointMethod)) {
                List<MethodUsage> usages = methodIdentifiers.computeIfAbsent(method.name(), name -> new ArrayList<>());
                method.usage().filter(usage -> usages.stream().noneMatch(usage::equals)).ifPresent(usages::add);
            }
            return;
        }
        // The methods Java gives the test class, not the private ones of its superclasses (Step 48)
        collectMethodUsages(methodIdentifiers, allMethods, MemberAccess.ofTestClass(testClass), List.of(new Pair<>("Test", Boolean.FALSE)));
    }

    /**
     * The suffixes of the names of the classes generated by the pipeline from a test class, the one of the prefix class
     * (the longest) first.
     */
    private static final List<String> GENERATED_CLASS_SUFFIXES = List.of(
            NamingConvention.TEST_PREFIX_SPLIT_CLASS.getConventionName(),
            NamingConvention.TEST_SPLIT_CLASS.getConventionName(),
            NamingConvention.NORMALIZED_TEST_CLASS.getConventionName());

    /** The public classes of java.lang, by simple name, for the list of JDK source files they were read from. */
    private static List<Path> javaLangSourceFiles = List.of();
    private static Map<String, Path> javaLangClasses = Map.of();

    /** Whether a class name is the one of a class generated by the pipeline (split test, normalized test, prefix). */
    static boolean isGeneratedClassName(String name) {
        return GENERATED_CLASS_SUFFIXES.stream().anyMatch(name::endsWith);
    }

    /**
     * Completes the class identifiers of the root of a datapoint (Step 26) with the classes visible by their simple name
     * that were missing: the member types declared in the test class (at any depth), and the public classes of
     * {@code java.lang}, unless a class of the same name is already visible (declared, imported or in the same package:
     * it shadows the one of java.lang). The classes generated by the pipeline and the forms of the own test class of
     * the datapoint (Step 56: a class of the package, or imported, it was offered to its own split tests) are removed by
     * the caller after the collection, also when a collection throws ({@link #setUpRootTokenIdentifiers}; before fix
     * wave 2 they were removed here, and a collection that threw before left them among the class names).
     */
    private static void updateHashMapOfRootClassIdentifiers(
            HashMap<String, List<Path>> classIdentifiers,
            CompilationUnit testCu,
            Path testClassPath
    ) {
        for (TypeDeclaration<?> type : testCu.findAll(TypeDeclaration.class)) {
            if (!type.isTopLevelType() && JavaParserUtils.isMemberOrTopLevelType(type)) {
                List<Path> paths = classIdentifiers.computeIfAbsent(type.getNameAsString(), name -> new ArrayList<>());
                if (!paths.contains(testClassPath)) {
                    paths.add(testClassPath);
                }
            }
        }
        for (Map.Entry<String, Path> javaLangClass : javaLangClasses().entrySet()) {
            classIdentifiers.computeIfAbsent(javaLangClass.getKey(), name -> new ArrayList<>(List.of(javaLangClass.getValue())));
        }
    }

    /** The public classes of java.lang in the JDK sources of the repository (read once per JDK selection). */
    private static Map<String, Path> javaLangClasses() {
        List<Path> files = JavaUtils.javaLangSourceFiles();
        if (!files.equals(javaLangSourceFiles)) {
            Map<String, Path> classes = new LinkedHashMap<>();
            for (Path file : files) {
                String name = file.getFileName().toString().replace(".java", "");
                if (classes.containsKey(name)) {
                    continue;
                }
                try {
                    CompilationUnit cu = JavaParserUtils.getCompilationUnit(file);
                    boolean isPublic = cu.getTypes().stream()
                            .anyMatch(type -> type.getNameAsString().equals(name) && type.hasModifier(Modifier.Keyword.PUBLIC));
                    if (isPublic) {
                        classes.put(name, file);
                    }
                } catch (Exception e) {
                    logger.warn("Source of java.lang not parsed: " + file + " - " + e.getMessage());
                }
            }
            javaLangClasses = classes;
            javaLangSourceFiles = files;
        }
        return javaLangClasses;
    }

    /**
     * Updates the maps of identifiers with the members imported statically by the test class ({@link StaticImports}).
     * The declarations of the test class shadow them (JLS 6.4.1): an imported method is not added if the test class
     * has a method of the same name, an imported field or enum constant if a variable (field, local variable or
     * parameter) of the same name is in scope.
     */
    private static void updateHashMapsOfStaticImportIdentifiers(
            HashMap<String, List<MethodUsage>> methodIdentifiers,
            HashMap<String, List<Pair<VariableDeclarator,Type>>> fieldIdentifiers,
            HashMap<String, List<Type>> parameterIdentifiers,
            HashMap<String, List<EnumConstantDeclaration>> enumConstantIdentifiers,
            CompilationUnit testCu
    ) {
        StaticImports.Members imported = StaticImports.of(testCu);
        Set<String> testClassMethods = new HashSet<>(methodIdentifiers.keySet());
        Set<String> variablesInScope = new HashSet<>(fieldIdentifiers.keySet());
        variablesInScope.addAll(parameterIdentifiers.keySet());
        for (MethodUsage method : imported.methods()) {
            if (!testClassMethods.contains(method.getName())) {
                List<MethodUsage> usages = methodIdentifiers.computeIfAbsent(method.getName(), name -> new ArrayList<>());
                if (usages.stream().noneMatch(method::equals)) {
                    usages.add(method);
                }
            }
        }
        updateHashMapOfVariableIdentifiers(fieldIdentifiers, imported.fields().stream()
                .filter(variable -> !variablesInScope.contains(variable.getNameAsString()))
                .toList());
        for (EnumConstantDeclaration constant : imported.enumConstants()) {
            if (!variablesInScope.contains(constant.getNameAsString())) {
                List<EnumConstantDeclaration> constants = enumConstantIdentifiers.computeIfAbsent(constant.getNameAsString(), name -> new ArrayList<>());
                if (constants.stream().noneMatch(c -> c == constant)) {
                    constants.add(constant);
                }
            }
        }
    }

}
