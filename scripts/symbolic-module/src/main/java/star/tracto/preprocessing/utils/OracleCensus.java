package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.stmt.Statement;
import org.javatuples.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.data.enums.NamingConvention;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * The census of a project: one row per assertion of its normalized test classes for which a full run would try to
 * build a datapoint, listed before the split so that the rows can be ranked and only the selected ones split. The test
 * cases are read with the treatment of the split ({@link TestCaseSplitter#treatmentOf}): an ignored test case gives no
 * row; a split test case gives one row per split point ({@link TestCaseSplitter#splitPoints}), printed as the split
 * does; a test case left whole gives one row for its last assertion, found and printed as the datapoint step does
 * ({@code TestUtils.processSplitTestClass}), with the index {@link CensusRow#WHOLE_TEST_CASE}. The origin of a row (the
 * helper method its statement was copied from, {@link CensusRow#inlinedFrom}) comes from the origins of the normalized
 * class in memory ({@link OracleOrigins}). A row with a risk of leak is excluded with its reason and not eligible
 * ({@link #excluded}): a test case left whole, a target that names the test class of its own ({@link OwnTestClass}), a
 * statement copied from a helper method or of unknown origin, a text shown by a method of the class.
 */
final class OracleCensus {

    private static final Logger logger = LoggerFactory.getLogger(OracleCensus.class);

    private static final Pattern WHITE_SPACE = Pattern.compile("\\s+");

    private OracleCensus() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * The result of the census.
     *
     * @param rows                the rows, not ranked, sorted by file, test ordinal and index
     * @param testCasesNotListed  the test cases that gave no row because of an error (for example the splitter refuses
     *                            them), named {@code <file>#<test>}; sorted
     * @param newTestsNotListed   the lines of the "new tests" that gave no row, sorted
     * @param assertionsExcluded  by reason ({@link #excluded}), the number of excluded rows that today's rule alone would
     *                            make eligible (every excluded row without a "new tests" file; with one, the excluded rows
     *                            of its test cases); empty when no row is excluded
     * @param classesNotListed    the original files of the classes the census could not read (all their assertions are
     *                            missing), written like the {@code file} of a row; sorted, without duplicates. A class
     *                            read normally that has no assertion is not in the list
     */
    record Census(List<CensusRow> rows, List<String> testCasesNotListed, Set<String> newTestsNotListed,
                  Map<String, Integer> assertionsExcluded, List<String> classesNotListed) {
    }

    /**
     * Lists the assertions of the normalized test classes of a project.
     *
     * @param config                      the configuration of the dataset
     * @param repoRootPath                the root of the repository
     * @param normalizedAndOriginalPaths  the pairs (normalized class file, original class file)
     * @param origins                     the origins of the rows of each normalized class, by normalized file (the
     *                                    first element of a pair), computed by the normalization
     *                                    ({@link TestUtils#normalizeTestClass}); the rows of a test case on which they do
     *                                    not agree with the census (no entry for the class or the test case, another
     *                                    name, another number of rows) have the origin {@link OracleOrigins#UNKNOWN}
     * @param newTests                    when present, the {@code <class>#<test>} lines whose rows are eligible; when
     *                                    empty, every row is eligible
     * @return the census
     */
    static Census list(OraclesDatasetConfig config, Path repoRootPath, List<Pair<Path, Path>> normalizedAndOriginalPaths,
                       Map<Path, List<OracleOrigins.TestCase>> origins, Optional<Set<String>> newTests) {
        Objects.requireNonNull(origins, "The origins of the normalized classes are required.");
        List<Pair<Path, Path>> pairs = new ArrayList<>(normalizedAndOriginalPaths);
        pairs.sort(Comparator.comparing(pair -> pair.getValue1().toString()));
        List<CensusRow> rows = new ArrayList<>();
        List<String> notListed = new ArrayList<>();
        Set<String> classesNotListed = new TreeSet<>();
        for (Pair<Path, Path> pair : pairs) {
            Path original = pair.getValue1();
            String file = original.toString();
            try {
                file = fileOf(repoRootPath, original);
                CompilationUnit cu = JavaParserUtils.getCompilationUnit(pair.getValue0());
                TypeDeclaration<?> type = cu.getPrimaryType()
                        .orElseThrow(() -> new IllegalStateException("Primary type not found in " + pair.getValue0()));
                String packageName = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
                String simpleName = original.getFileName().toString().replaceFirst("\\.java$", "");
                String clazz = packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
                String normalizedName = type.getNameAsString();
                List<OracleOrigins.TestCase> originsOfClass = origins.get(pair.getValue0());
                List<String> shownBodies = shownBodies(type);
                List<MethodDeclaration> testCases = TestUtils.distributeMethods(type.getMethods()).getValue0();
                for (int ordinal = 0; ordinal < testCases.size(); ordinal++) {
                    MethodDeclaration testCase = testCases.get(ordinal);
                    TestCaseSplitter.Treatment treatment = TestCaseSplitter.treatmentOf(testCase);
                    if (treatment == TestCaseSplitter.Treatment.IGNORED) {
                        continue;
                    }
                    try {
                        boolean whole = treatment == TestCaseSplitter.Treatment.LEFT_WHOLE;
                        List<Statement> targets = targetsOf(testCase, treatment, config);
                        List<String> inlinedFrom = inlinedFrom(originsOfClass, ordinal, testCase.getNameAsString(), targets.size(), clazz);
                        List<CensusRow> rowsOfTestCase = new ArrayList<>();
                        for (int index = 0; index < targets.size(); index++) {
                            rowsOfTestCase.add(row(clazz, file, normalizedName, testCase.getNameAsString(), ordinal,
                                    whole ? CensusRow.WHOLE_TEST_CASE : index, targets.get(index), inlinedFrom.get(index),
                                    shownBodies, newTests));
                        }
                        rows.addAll(rowsOfTestCase);
                    } catch (RuntimeException | StackOverflowError e) {
                        notListed.add(file + "#" + testCase.getNameAsString());
                        logger.error("Test case {}#{} not listed in the census: {}", clazz, testCase.getNameAsString(), e.toString());
                    }
                }
            } catch (IOException | RuntimeException | StackOverflowError e) {
                classesNotListed.add(file);
                logger.error("Class {} not listed in the census: {}", pair.getValue0(), e.toString());
            }
        }
        rows.sort(Comparator.comparing(CensusRow::file).thenComparingInt(CensusRow::testOrdinal)
                .thenComparingInt(CensusRow::index));
        Set<String> notListedNewTests = new TreeSet<>();
        newTests.ifPresent(notListedNewTests::addAll);
        for (CensusRow row : rows) {
            notListedNewTests.remove(row.clazz() + "#" + row.test());
        }
        Map<String, Integer> excluded = new TreeMap<>();
        for (CensusRow row : rows) {
            if (row.excluded() != null && inNewTests(newTests, row.clazz(), row.test())) {
                excluded.merge(row.excluded(), 1, Integer::sum);
            }
        }
        notListed.sort(null);
        return new Census(List.copyOf(rows), List.copyOf(notListed), notListedNewTests, Collections.unmodifiableMap(excluded),
                List.copyOf(classesNotListed));
    }

    /** Today's rule of eligibility: every test case without a "new tests" file, otherwise the test cases listed in it. */
    private static boolean inNewTests(Optional<Set<String>> newTests, String clazz, String test) {
        return newTests.map(set -> set.contains(clazz + "#" + test)).orElse(true);
    }

    /**
     * The file of a test class as the census and the statistics write it: its path relative to the root of the
     * repository, with a leading {@code /} and {@code /} as separator.
     *
     * @throws IllegalArgumentException if the path cannot be made relative to the root (the class is then not listed)
     */
    static String fileOf(Path repoRootPath, Path originalTestClassPath) {
        return "/" + repoRootPath.relativize(originalTestClassPath).toString().replace('\\', '/');
    }

    /**
     * The statements the census builds the rows of a test case from, one per row, in the order of the rows, by the
     * treatment of the split: none for an ignored test case; the split points of a split test case
     * ({@link TestCaseSplitter#splitPoints}); for a test case left whole, its last assertion, found as the datapoint step
     * finds the target of the test case ({@link JavaParserUtils#getLastAssertionInMethodDeclaration}), or none if it has
     * no last assertion (the datapoint step builds no datapoint then). The statements belong to copies of the test case,
     * which keep the data of its nodes. The census and the origins of a class ({@link OracleOrigins#ofClass}) both read
     * the rows of a test case from here, so that they agree by construction.
     *
     * @param testCase  a test case of a normalized class
     * @param treatment its treatment ({@link TestCaseSplitter#treatmentOf})
     * @param config    the configuration of the dataset
     * @return the statements of the rows of the test case
     */
    static List<Statement> targetsOf(MethodDeclaration testCase, TestCaseSplitter.Treatment treatment, OraclesDatasetConfig config) {
        return switch (treatment) {
            case IGNORED -> List.of();
            case LEFT_WHOLE -> JavaParserUtils.getLastAssertionInMethodDeclaration(testCase.clone()).map(List::of).orElse(List.of());
            case SPLIT -> TestCaseSplitter.splitPoints(testCase, config);
        };
    }

    /**
     * The origins of the rows of a test case ({@link CensusRow#inlinedFrom}): those of the element at its ordinal in the
     * origins of its class, when that element has the name of the test case and one origin per row; otherwise
     * {@link OracleOrigins#UNKNOWN} for every row (the other test cases of the class are judged on their own).
     *
     * @param originsOfClass the origins of the class, or {@code null} when the class has none
     * @param ordinal        the position of the test case among the test cases of its class
     * @param test           the name of the test case
     * @param rows           the number of rows of the test case
     * @param clazz          the class, for the log
     */
    private static List<String> inlinedFrom(List<OracleOrigins.TestCase> originsOfClass, int ordinal, String test, int rows,
                                            String clazz) {
        OracleOrigins.TestCase testCase = originsOfClass != null && ordinal < originsOfClass.size() ? originsOfClass.get(ordinal) : null;
        if (testCase != null && testCase.name().equals(test) && testCase.origins() != null && testCase.origins().size() == rows) {
            return testCase.origins();
        }
        if (rows > 0) {
            logger.warn("Origins of the {} rows of {}#{} (test case {}) unknown: {}", rows, clazz, test, ordinal,
                    testCase == null ? "no origins"
                            : "origins of " + testCase.name() + ", " + (testCase.origins() == null ? "refused" : testCase.origins().size() + " rows"));
        }
        return Collections.nCopies(rows, OracleOrigins.UNKNOWN);
    }

    /**
     * The row of a target statement, which belongs to a copy and is changed here. The target is printed with the name
     * of the split class where the assertion names its own test class (the split renames the class in its text); the
     * group, the variant and the other fields come from the statement before the renaming.
     *
     * @param inlinedFrom the origin of the row ({@link CensusRow#inlinedFrom})
     * @param shownBodies the texts of the bodies of the methods of the class that the datasets show ({@link #shownBodies})
     */
    private static CensusRow row(String clazz, String file, String normalizedName, String test, int ordinal, int index, Statement target,
                                 String inlinedFrom, List<String> shownBodies, Optional<Set<String>> newTests) {
        // The same steps as the generation of the datapoints: comments out, assigned assertion, printing
        removeComments(target);
        Statement assertion = AssignedAssertions.split(target).map(AssignedAssertions.Split::assertion).orElse(target);
        String printed = TestUtils.renameTestClass(TestUtils.printTarget(assertion), normalizedName,
                NamingConvention.TEST_SPLIT_CLASS);
        String excluded = excluded(index, OwnTestClass.namedIn(printed, normalizedName), inlinedFrom,
                () -> isShown(assertion, shownBodies));
        boolean eligible = inNewTests(newTests, clazz, test) && excluded == null;
        return new CensusRow(clazz, file, test, ordinal, index, printed, AssertionKinds.group(assertion),
                AssertionKinds.variant(assertion), eligible, excluded, inlinedFrom, null, null, false);
    }

    /**
     * The reason why a row is excluded, the first that applies, or {@code null}: an oracle with a risk of leak is not
     * generated (its row stays, with the reason).
     * <ol>
     *   <li>{@link CensusRow#TEST_CASE_LEFT_WHOLE}: the row of a test case left whole;</li>
     *   <li>{@link CensusRow#NAMES_OWN_TEST_CLASS}: the target names its own test class ({@link OwnTestClass});</li>
     *   <li>{@link CensusRow#INLINED_FROM_HELPER_METHOD}: the origin is a helper method;</li>
     *   <li>{@link CensusRow#ORIGIN_UNKNOWN}: the origin is {@link OracleOrigins#UNKNOWN};</li>
     *   <li>{@link CensusRow#SHOWN_BY_METHOD_OF_TEST_CLASS}: the text of the assertion is in the body of a method of the
     *       class that the datasets show (asked only when no other reason applies).</li>
     * </ol>
     */
    private static String excluded(int index, boolean namesOwnTestClass, String inlinedFrom, BooleanSupplier shown) {
        if (index == CensusRow.WHOLE_TEST_CASE) {
            return CensusRow.TEST_CASE_LEFT_WHOLE;
        }
        if (namesOwnTestClass) {
            return CensusRow.NAMES_OWN_TEST_CLASS;
        }
        if (inlinedFrom != null && !inlinedFrom.equals(OracleOrigins.UNKNOWN)) {
            return CensusRow.INLINED_FROM_HELPER_METHOD;
        }
        if (OracleOrigins.UNKNOWN.equals(inlinedFrom)) {
            return CensusRow.ORIGIN_UNKNOWN;
        }
        if (shown.getAsBoolean()) {
            return CensusRow.SHOWN_BY_METHOD_OF_TEST_CLASS;
        }
        return null;
    }

    /**
     * The texts of the bodies of the methods of a normalized class that the datasets show (design item 24): every method
     * with a body that is a member of the class or of a type declared inside it (at any depth of member types) and is
     * not a test method of the class for the tokens stage ({@link TestClassScope#isTestMethodOfTestClass} without a
     * datapoint): a helper, a set-up method, a test without a test annotation, a hook left whole. The text of a body is
     * printed from a copy of the method without its comments, without white space.
     */
    private static List<String> shownBodies(TypeDeclaration<?> type) {
        List<String> bodies = new ArrayList<>();
        for (BodyDeclaration<?> member : type.getMembers()) {
            if (member instanceof MethodDeclaration method) {
                if (method.getBody().isPresent() && !TestClassScope.isTestMethodOfTestClass(method, Optional.empty())) {
                    MethodDeclaration copy = method.clone();
                    removeComments(copy);
                    bodies.add(withoutWhiteSpace(copy.getBody().orElseThrow().toString()));
                }
            } else if (member instanceof TypeDeclaration<?> memberType) {
                bodies.addAll(shownBodies(memberType));
            }
        }
        return bodies;
    }

    /**
     * Whether the text of an assertion (without comments, printed without white space and without its final semicolon)
     * is contained in one of the texts of the shown bodies: {@code assertEquals(a,b)} is found in
     * {@code Assert.assertEquals(a,b);}.
     */
    private static boolean isShown(Statement assertion, List<String> shownBodies) {
        String text = withoutWhiteSpace(assertion.toString());
        String withoutSemicolon = text.endsWith(";") ? text.substring(0, text.length() - 1) : text;
        return shownBodies.stream().anyMatch(body -> body.contains(withoutSemicolon));
    }

    /** Removes the comments of a node: its own, the orphan ones and those of the nodes it contains. */
    private static void removeComments(Node node) {
        node.getAllContainedComments().forEach(Node::remove);
        node.getOrphanComments().forEach(Node::remove);
        node.getComment().ifPresent(Node::remove);
    }

    private static String withoutWhiteSpace(String text) {
        return WHITE_SPACE.matcher(text).replaceAll("");
    }

    /**
     * Writes the rows as JSON Lines: UTF-8, {@code \n}, one row per line (a line break within a value is escaped).
     */
    static void write(Path file, List<CensusRow> rows) {
        ObjectMapper mapper = new ObjectMapper();
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                for (CensusRow row : rows) {
                    writer.write(mapper.writeValueAsString(row));
                    writer.write('\n');
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Error when writing file " + file, e);
        }
    }

    /**
     * The selected rows that have no datapoint, counted by name ({@link CensusRow#name()}): a class name can exist in
     * two files, and two test cases of a class can have one name.
     *
     * @param rows    the rows of the census, ranked
     * @param written the number of datapoints written by name {@code <file>#<identifier>}
     * @return the name of each selected row without a datapoint, as many times as the selected rows of that name
     * exceed its datapoints; sorted
     */
    static List<String> withoutDatapoint(List<CensusRow> rows, Map<String, Integer> written) {
        Map<String, Integer> selected = new TreeMap<>();
        for (CensusRow row : rows) {
            if (row.selected()) {
                selected.merge(row.name(), 1, Integer::sum);
            }
        }
        List<String> missing = new ArrayList<>();
        selected.forEach((name, count) -> {
            for (int i = written.getOrDefault(name, 0); i < count; i++) {
                missing.add(name);
            }
        });
        return missing;
    }
}
