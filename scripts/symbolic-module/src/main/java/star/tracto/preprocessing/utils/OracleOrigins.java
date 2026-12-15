package star.tracto.preprocessing.utils;

import com.github.javaparser.ast.DataKey;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.stmt.Statement;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.utils.javaParser.JavaParserUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * The origin of an oracle: the helper method of the test class its statement was copied from by the normalization
 * ({@link TestUtils#normalizeTestClass}, which replaces a call to an auxiliary method with a copy of its body). The
 * normalization marks every statement of a copy with the signature of the helper ({@link #mark}); the mark is a data
 * of the node, kept by a copy of the node and by a move to another block, lost when the class is printed and parsed
 * again. So the origins of the rows of a class are computed on the normalized class in memory, before it is printed
 * ({@link #ofClass}), with the functions the census uses on the normalized file ({@link OracleCensus}), which checks
 * that the two agree.
 */
public final class OracleOrigins {

    /** The origin of the rows of a test case on which the origins of its class and the census do not agree. */
    static final String UNKNOWN = "<unknown>";

    /** The signature of the helper method a statement was copied from. */
    private static final DataKey<String> INLINED_FROM = new DataKey<>() { };

    private OracleOrigins() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * The origins of the rows of one test case of a normalized class.
     *
     * @param name    the name of the test case
     * @param origins one element per row the census builds for the test case, in the order of the rows: the signature
     *                of the helper method the statement of the row was copied from, or {@code null} for a statement
     *                written in the test case; empty for a test case without row; {@code null} when the splitter refuses
     *                the test case
     */
    public record TestCase(String name, List<String> origins) {
    }

    /**
     * Marks the statements of a copy of the body of a helper method: every statement inside the node (at any depth, the
     * node itself included) that has no mark yet gets the signature. A statement already marked keeps its mark: it was
     * copied from a helper called by this one, whose body holds it (the innermost helper).
     *
     * @param copy      the statements copied from the helper, once normalized
     * @param signature the signature of the helper ({@code check(Invocation)})
     */
    static void mark(Node copy, String signature) {
        for (Statement statement : copy.findAll(Statement.class)) {
            if (!statement.containsData(INLINED_FROM)) {
                statement.setData(INLINED_FROM, signature);
            }
        }
    }

    /** The mark of the statement itself ({@link #mark}): the helper it was copied from, if any. */
    static Optional<String> of(Statement statement) {
        return statement.findData(INLINED_FROM);
    }

    /**
     * The origins of the rows of a normalized class, by test case: the test cases of the class
     * ({@link TestUtils#distributeMethods}), in that order, each with the origins of the rows the census builds for it
     * ({@link TestCaseSplitter#treatmentOf}: no row for an ignored test case; one row per split point of a split test
     * case, {@link TestCaseSplitter#splitPoints}; one row for the last assertion of a test case left whole, if it has
     * one, {@link JavaParserUtils#getLastAssertionInMethodDeclaration}). The origin of a row is the mark of its
     * statement. The class is not changed: the splitter and the last assertion work on copies, which keep the marks.
     *
     * @param normalizedClass the normalized class in memory, its normalized test cases among its members
     * @param config          the configuration of the dataset
     * @return the origins of the test cases, in the order of the test cases of the class
     */
    static List<TestCase> ofClass(TypeDeclaration<?> normalizedClass, OraclesDatasetConfig config) {
        List<TestCase> testCases = new ArrayList<>();
        for (MethodDeclaration testCase : TestUtils.distributeMethods(normalizedClass.getMethods()).getValue0()) {
            String name = testCase.getNameAsString();
            TestCaseSplitter.Treatment treatment = TestCaseSplitter.treatmentOf(testCase);
            if (treatment == TestCaseSplitter.Treatment.IGNORED) {
                testCases.add(new TestCase(name, List.of()));
                continue;
            }
            try {
                List<Statement> statements = treatment == TestCaseSplitter.Treatment.LEFT_WHOLE
                        ? JavaParserUtils.getLastAssertionInMethodDeclaration(testCase.clone()).map(List::of).orElse(List.of())
                        : TestCaseSplitter.splitPoints(testCase, config);
                List<String> origins = new ArrayList<>(statements.size());
                for (Statement statement : statements) {
                    origins.add(of(statement).orElse(null));
                }
                testCases.add(new TestCase(name, Collections.unmodifiableList(origins)));
            } catch (RuntimeException | StackOverflowError e) {
                // The census does not list the test case either (testCasesNotListed); if it does, its rows are unknown
                testCases.add(new TestCase(name, null));
            }
        }
        return List.copyOf(testCases);
    }
}
