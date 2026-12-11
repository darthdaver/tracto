package star.tracto.data.records;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The optional {@code selection} key of the configuration of the oracles dataset: the assertions are ranked within
 * their groups with a seeded key, and the ones up to a maximum rank are selected for the split.
 *
 * @param seed    the seed of the keys of the rows
 * @param maxRank the highest rank (from 1) that is selected in a group
 * @param rules   the name of the rules that give the group and the variant of an assertion
 */
public record SelectionConfig(
        @JsonProperty("seed") long seed,
        @JsonProperty("max-rank") int maxRank,
        @JsonProperty("rules") String rules
) {

    /** The name of the rules, written in the configuration, the statistics and the manifest. */
    public static final String RULES = "kinds-v1";

    public SelectionConfig {
        if (maxRank < 1) {
            throw new IllegalArgumentException("Key \"max-rank\" of the selection must be at least 1, found " + maxRank + ".");
        }
        if (!RULES.equals(rules)) {
            throw new IllegalArgumentException("Key \"rules\" of the selection must be \"" + RULES + "\", found \"" + rules + "\".");
        }
    }
}
