package star.tracto.preprocessing.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The seeded ranks of the census rows. The key of a row is a hash of the seed and of the row alone, so it does not
 * depend on the order in which the classes are read, on the other rows, or on the machine. Inside one group the
 * eligible rows are ordered by key, each gets a round (how many rows before it have the same variant), and the rank
 * is the position when ordering by round and then by key: the first of each variant come first.
 */
final class OracleRanking {

    private OracleRanking() {
        throw new UnsupportedOperationException("This class cannot be instantiated.");
    }

    /**
     * The key of a row: the lowercase hexadecimal SHA-256 of the UTF-8 bytes of the seed, the project id, the class,
     * the position of the test, the name of the test and the index, each followed by a line feed except the last.
     */
    static String key(long seed, String projectId, String clazz, int testOrdinal, String test, int index) {
        String text = seed + "\n" + projectId + "\n" + clazz + "\n" + testOrdinal + "\n" + test + "\n" + index;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available.", e);
        }
    }

    /**
     * Gives key, rank and selected to the eligible rows. The result has the same rows in the same order as the input;
     * a row that is not eligible is returned with no key, no rank and not selected.
     *
     * @param maxRank the last selected rank of each group; {@code null} selects every eligible row
     */
    static List<CensusRow> rank(List<CensusRow> rows, long seed, String projectId, Integer maxRank) {
        String[] keys = new String[rows.size()];
        Map<String, List<Integer>> positionsByGroup = new TreeMap<>();
        for (int i = 0; i < rows.size(); i++) {
            CensusRow row = rows.get(i);
            if (row.eligible()) {
                keys[i] = key(seed, projectId, row.clazz(), row.testOrdinal(), row.test(), row.index());
                positionsByGroup.computeIfAbsent(row.group(), g -> new ArrayList<>()).add(i);
            }
        }
        Integer[] ranks = new Integer[rows.size()];
        for (List<Integer> positions : positionsByGroup.values()) {
            // A key is the hash of the identity of the row: ties are not expected, the identity breaks them anyway.
            positions.sort(Comparator.<Integer, String>comparing(p -> keys[p])
                    .thenComparing(p -> rows.get(p).clazz())
                    .thenComparingInt(p -> rows.get(p).testOrdinal())
                    .thenComparingInt(p -> rows.get(p).index()));
            Map<String, Integer> seen = new HashMap<>();
            int[] round = new int[rows.size()];
            for (int p : positions) {
                round[p] = seen.merge(rows.get(p).variant(), 1, Integer::sum) - 1;
            }
            // The sort is stable: inside a round the order by key is kept.
            List<Integer> ordered = new ArrayList<>(positions);
            ordered.sort(Comparator.comparingInt(p -> round[p]));
            for (int r = 0; r < ordered.size(); r++) {
                ranks[ordered.get(r)] = r + 1;
            }
        }
        List<CensusRow> result = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            CensusRow row = rows.get(i);
            if (!row.eligible()) {
                result.add(new CensusRow(row.clazz(), row.file(), row.test(), row.testOrdinal(), row.index(),
                        row.target(), row.group(), row.variant(), false, null, null, false));
            } else {
                result.add(new CensusRow(row.clazz(), row.file(), row.test(), row.testOrdinal(), row.index(),
                        row.target(), row.group(), row.variant(), true, keys[i], ranks[i],
                        maxRank == null || ranks[i] <= maxRank));
            }
        }
        return result;
    }
}
