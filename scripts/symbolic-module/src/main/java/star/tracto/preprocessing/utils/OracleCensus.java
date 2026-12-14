package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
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
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The census of a project: one row per assertion of its normalized test classes for which a full run would try to
 * build a datapoint, listed before the split so that the rows can be ranked and only the selected ones split. The test
 * cases are read with the treatment of the split ({@link TestCaseSplitter#treatmentOf}): an ignored test case gives no
 * row; a split test case gives one row per split point ({@link TestCaseSplitter#splitPoints}), printed as the split
 * does; a test case left whole gives one row for its last assertion, found and printed as the datapoint step does
 * ({@code TestUtils.processSplitTestClass}), with the index {@link CensusRow#WHOLE_TEST_CASE}. A row whose target names
 * the test class of its own is excluded ({@link OwnTestClass}) and not eligible.
 */
final class OracleCensus {

    private static final Logger logger = LoggerFactory.getLogger(OracleCensus.class);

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
     * @param assertionsExcluded  by reason, the number of excluded rows that today's rule alone would make eligible
     *                            (every excluded row without a "new tests" file; with one, the excluded rows of its test
     *                            cases); empty when no row is excluded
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
     * @param newTests                    when present, the {@code <class>#<test>} lines whose rows are eligible; when
     *                                    empty, every row is eligible
     * @return the census
     */
    static Census list(OraclesDatasetConfig config, Path repoRootPath,
                       List<Pair<Path, Path>> normalizedAndOriginalPaths, Optional<Set<String>> newTests) {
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
                List<MethodDeclaration> testCases = TestUtils.distributeMethods(type.getMethods()).getValue0();
                for (int ordinal = 0; ordinal < testCases.size(); ordinal++) {
                    MethodDeclaration testCase = testCases.get(ordinal);
                    TestCaseSplitter.Treatment treatment = TestCaseSplitter.treatmentOf(testCase);
                    if (treatment == TestCaseSplitter.Treatment.IGNORED) {
                        continue;
                    }
                    try {
                        rows.addAll(treatment == TestCaseSplitter.Treatment.LEFT_WHOLE
                                ? rowOfWhole(clazz, file, normalizedName, testCase, ordinal, newTests)
                                : rowsOf(config, clazz, file, normalizedName, testCase, ordinal, newTests));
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

    /** The rows of a test case that is split: one per split point. The split points belong to a copy, changed here. */
    private static List<CensusRow> rowsOf(OraclesDatasetConfig config, String clazz, String file, String normalizedName,
                                          MethodDeclaration testCase, int ordinal, Optional<Set<String>> newTests) {
        List<Statement> splitPoints = TestCaseSplitter.splitPoints(testCase, config);
        List<CensusRow> rows = new ArrayList<>();
        for (int index = 0; index < splitPoints.size(); index++) {
            rows.add(row(clazz, file, normalizedName, testCase.getNameAsString(), ordinal, index, splitPoints.get(index), newTests));
        }
        return rows;
    }

    /**
     * The row of a test case left whole: its last assertion, found as the datapoint step finds the target of the test
     * case ({@link JavaParserUtils#getLastAssertionInMethodDeclaration}), on a copy; none if it has no last assertion
     * (the datapoint step builds no datapoint then).
     */
    private static List<CensusRow> rowOfWhole(String clazz, String file, String normalizedName, MethodDeclaration testCase, int ordinal,
                                              Optional<Set<String>> newTests) {
        Optional<Statement> lastAssertion = JavaParserUtils.getLastAssertionInMethodDeclaration(testCase.clone());
        return lastAssertion.map(assertion -> List.of(row(clazz, file, normalizedName, testCase.getNameAsString(), ordinal,
                CensusRow.WHOLE_TEST_CASE, assertion, newTests))).orElse(List.of());
    }

    /**
     * The row of a target statement, which belongs to a copy and is changed here. The target is printed with the name
     * of the split class where the assertion names its own test class (the split renames the class in its text); the
     * group, the variant and the other fields come from the statement before the renaming.
     */
    private static CensusRow row(String clazz, String file, String normalizedName, String test, int ordinal, int index, Statement target,
                                 Optional<Set<String>> newTests) {
        // The same steps as the generation of the datapoints: comments out, assigned assertion, printing
        target.getAllContainedComments().forEach(Node::remove);
        target.getOrphanComments().forEach(Node::remove);
        target.getComment().ifPresent(Node::remove);
        Statement assertion = AssignedAssertions.split(target).map(AssignedAssertions.Split::assertion).orElse(target);
        String printed = TestUtils.renameTestClass(TestUtils.printTarget(assertion), normalizedName,
                NamingConvention.TEST_SPLIT_CLASS);
        // An assertion that names its own test class is excluded: it can never be selected (see OwnTestClass)
        String excluded = OwnTestClass.namedIn(printed, normalizedName) ? OwnTestClass.REASON : null;
        boolean eligible = inNewTests(newTests, clazz, test) && excluded == null;
        return new CensusRow(clazz, file, test, ordinal, index, printed,
                AssertionKinds.group(assertion), AssertionKinds.variant(assertion), eligible, excluded, null, null, false);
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
