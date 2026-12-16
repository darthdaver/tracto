package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * One assertion of a project's tests, as listed in the census before the split.
 *
 * @param clazz       the fully qualified name of the test class
 * @param file        the path of the file of the class
 * @param test        the name of the test case
 * @param testOrdinal the position of the test case among the test cases of its class (0-based); it tells two test
 *                    cases with one name apart
 * @param index       the position of the assertion in the test case, the N of {@code <test>_split_N}; or
 *                    {@link #WHOLE_TEST_CASE} for the last assertion of a test case that the split leaves whole
 * @param target      the assertion text
 * @param group       the group of the assertion (see {@link AssertionKinds})
 * @param variant     the variant of the assertion (see {@link AssertionKinds})
 * @param eligible    whether the row takes part in the ranking
 * @param excluded    the reason why the row can never be selected, the first that applies of {@link #TEST_CASE_LEFT_WHOLE},
 *                    {@link #NAMES_OWN_TEST_CLASS} and {@link #NOT_A_JUNIT_ASSERTION}; {@code null} when the row is not
 *                    excluded. An excluded row is not eligible
 * @param inlinedFrom the signature of the helper method of the test class the statement of the row was copied from by
 *                    the normalization ({@code check(Invocation)}, see {@link OracleOrigins}); {@code null} for a
 *                    statement written in the test case; {@link OracleOrigins#UNKNOWN} when the origins of the class and
 *                    the census do not agree on the test case. Filled whatever the reason of {@code excluded}; it
 *                    excludes nothing (design item 25: the datapoints hide the body of the helper)
 * @param key         the seeded key of the row; {@code null} when the row is not eligible
 * @param rank        the rank of the row in its group, from 1; {@code null} when the row is not eligible
 * @param selected    whether the row is selected for the split
 */
@JsonPropertyOrder({"class", "file", "test", "testOrdinal", "index", "target", "group", "variant", "eligible",
        "excluded", "inlinedFrom", "key", "rank", "selected"})
record CensusRow(
        @JsonProperty("class") String clazz,
        @JsonProperty("file") String file,
        @JsonProperty("test") String test,
        @JsonProperty("testOrdinal") int testOrdinal,
        @JsonProperty("index") int index,
        @JsonProperty("target") String target,
        @JsonProperty("group") String group,
        @JsonProperty("variant") String variant,
        @JsonProperty("eligible") boolean eligible,
        @JsonProperty("excluded") String excluded,
        @JsonProperty("inlinedFrom") String inlinedFrom,
        @JsonProperty("key") String key,
        @JsonProperty("rank") Integer rank,
        @JsonProperty("selected") boolean selected
) {

    // The reasons of an excluded row (excluded), in their order: when several apply, the first is written. An oracle
    // with a risk of leak, or that the tokens stage cannot build, is not generated, and its row keeps the reason (design
    // of 2026-12-11, items 13, 22, 25 and 26)

    /** The row of a test case the split leaves whole ({@link #WHOLE_TEST_CASE}): a hook called by the tests of a base class. */
    static final String TEST_CASE_LEFT_WHOLE = "test-case-left-whole";
    /** The target names its own test class ({@link OwnTestClass}). */
    static final String NAMES_OWN_TEST_CLASS = "names-own-test-class";
    /**
     * The target does not start with the name of a JUnit assertion ({@link TestUtils#startsWithJUnitAssertion}): the
     * tokens stage builds no datapoint for it (design item 26).
     */
    static final String NOT_A_JUNIT_ASSERTION = "not-a-junit-assertion";

    /**
     * The index of the row of a test case that the split leaves whole ({@link TestCaseSplitter.Treatment#LEFT_WHOLE}):
     * its datapoint is built for its last assertion and named after the test case.
     */
    static final int WHOLE_TEST_CASE = -1;

    /**
     * The identifier of the datapoint of the row (the identifier of its test prefix): {@code <test>_split_<index>}, or
     * {@code <test>} for a test case left whole.
     */
    String identifier() {
        return index == WHOLE_TEST_CASE ? test : test + "_split_" + index;
    }

    /**
     * The name of the row in the statistics, {@code <file>#<identifier>}: a class name can exist in two files of a
     * project, a file only once.
     */
    String name() {
        return file + "#" + identifier();
    }
}
