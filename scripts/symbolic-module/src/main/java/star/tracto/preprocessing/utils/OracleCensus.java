package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.stmt.Statement;
import org.javatuples.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The census of a project: one row per assertion of its normalized test classes, listed before the split so that the
 * rows can be ranked and only the selected ones split. The rows are the split points of the splitter
 * ({@link TestCaseSplitter#splitPoints}), printed as the split does.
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
     * @param testCasesNotListed  the number of test cases that gave no row because of an error (for example the
     *                            splitter refuses them)
     * @param newTestsNotListed   the lines of the "new tests" that gave no row, sorted
     * @param classesNotListed    the original files of the classes the census could not read (all their assertions are
     *                            missing), written like the {@code file} of a row; sorted, without duplicates. A class
     *                            read normally that has no assertion is not in the list
     */
    record Census(List<CensusRow> rows, int testCasesNotListed, Set<String> newTestsNotListed,
                  List<String> classesNotListed) {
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
        int notListed = 0;
        Set<String> classesNotListed = new TreeSet<>();
        for (Pair<Path, Path> pair : pairs) {
            Path original = pair.getValue1();
            String file = original.toString();
            try {
                file = "/" + repoRootPath.relativize(original).toString().replace('\\', '/');
                CompilationUnit cu = JavaParserUtils.getCompilationUnit(pair.getValue0());
                TypeDeclaration<?> type = cu.getPrimaryType()
                        .orElseThrow(() -> new IllegalStateException("Primary type not found in " + pair.getValue0()));
                String packageName = cu.getPackageDeclaration().map(p -> p.getNameAsString()).orElse("");
                String simpleName = original.getFileName().toString().replaceFirst("\\.java$", "");
                String clazz = packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
                List<MethodDeclaration> testCases = TestUtils.distributeMethods(type.getMethods()).getValue0();
                for (int ordinal = 0; ordinal < testCases.size(); ordinal++) {
                    MethodDeclaration testCase = testCases.get(ordinal);
                    if (isIgnored(testCase)) {
                        continue;
                    }
                    try {
                        rows.addAll(rowsOf(config, clazz, file, testCase, ordinal, newTests));
                    } catch (RuntimeException e) {
                        notListed++;
                        logger.error("Test case {}#{} not listed in the census: {}", clazz, testCase.getNameAsString(), e.toString());
                    }
                }
            } catch (IOException | RuntimeException e) {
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
        return new Census(List.copyOf(rows), notListed, notListedNewTests, List.copyOf(classesNotListed));
    }

    /** The rows of one test case: one per split point. The split points belong to a copy, which is changed here. */
    private static List<CensusRow> rowsOf(OraclesDatasetConfig config, String clazz, String file,
                                          MethodDeclaration testCase, int ordinal, Optional<Set<String>> newTests) {
        String test = testCase.getNameAsString();
        boolean eligible = newTests.map(set -> set.contains(clazz + "#" + test)).orElse(true);
        List<Statement> splitPoints = TestCaseSplitter.splitPoints(testCase, config);
        List<CensusRow> rows = new ArrayList<>();
        for (int index = 0; index < splitPoints.size(); index++) {
            Statement splitPoint = splitPoints.get(index);
            // The same steps as the generation of the datapoints: comments out, assigned assertion, printing
            splitPoint.getAllContainedComments().forEach(Node::remove);
            splitPoint.getOrphanComments().forEach(Node::remove);
            splitPoint.getComment().ifPresent(Node::remove);
            Statement assertion = AssignedAssertions.split(splitPoint)
                    .map(AssignedAssertions.Split::assertion).orElse(splitPoint);
            rows.add(new CensusRow(clazz, file, test, ordinal, index, TestUtils.printTarget(assertion),
                    AssertionKinds.group(assertion), AssertionKinds.variant(assertion), eligible, null, null, false));
        }
        return rows;
    }

    private static boolean isIgnored(MethodDeclaration testCase) {
        for (AnnotationExpr annotation : testCase.getAnnotations()) {
            String name = annotation.getName().getIdentifier();
            if (name.equals("Ignore") || name.equals("Disabled")) {
                return true;
            }
        }
        return false;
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
     * The selected rows that have no datapoint, named as their split test case, {@code <class>#<test>_split_<index>}.
     *
     * @param rows       the rows of the census, ranked
     * @param datapoints the names {@code <class>#<test>_split_<index>} of the datapoints generated
     * @return the names of the selected rows not in {@code datapoints}, sorted
     */
    static List<String> withoutDatapoint(List<CensusRow> rows, Set<String> datapoints) {
        return rows.stream()
                .filter(CensusRow::selected)
                .map(row -> row.clazz() + "#" + row.test() + "_split_" + row.index())
                .filter(name -> !datapoints.contains(name))
                .sorted()
                .toList();
    }
}
