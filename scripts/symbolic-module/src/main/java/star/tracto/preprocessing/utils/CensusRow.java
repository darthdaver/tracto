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
 * @param excluded    the reason why the row can never be selected ({@link OwnTestClass#REASON}); {@code null} when the
 *                    row is not excluded. An excluded row is not eligible
 * @param key         the seeded key of the row; {@code null} when the row is not eligible
 * @param rank        the rank of the row in its group, from 1; {@code null} when the row is not eligible
 * @param selected    whether the row is selected for the split
 */
@JsonPropertyOrder({"class", "file", "test", "testOrdinal", "index", "target", "group", "variant", "eligible",
        "excluded", "key", "rank", "selected"})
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
        @JsonProperty("key") String key,
        @JsonProperty("rank") Integer rank,
        @JsonProperty("selected") boolean selected
) {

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
