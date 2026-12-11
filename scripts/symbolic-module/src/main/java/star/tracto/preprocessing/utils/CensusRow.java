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
 * @param index       the position of the assertion in the test case
 * @param target      the assertion text
 * @param group       the group of the assertion (see {@link AssertionKinds})
 * @param variant     the variant of the assertion (see {@link AssertionKinds})
 * @param eligible    whether the row takes part in the ranking
 * @param key         the seeded key of the row; {@code null} when the row is not eligible
 * @param rank        the rank of the row in its group, from 1; {@code null} when the row is not eligible
 * @param selected    whether the row is selected for the split
 */
@JsonPropertyOrder({"class", "file", "test", "testOrdinal", "index", "target", "group", "variant", "eligible",
        "key", "rank", "selected"})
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
        @JsonProperty("key") String key,
        @JsonProperty("rank") Integer rank,
        @JsonProperty("selected") boolean selected
) {
}
