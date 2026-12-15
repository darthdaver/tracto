package star.tracto.preprocessing.utils;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class OracleRankingTest {

    private static final long SEED = 20261211L;
    private static final String PROJECT = "1029084";

    private static CensusRow row(String clazz, String test, int index, String group, String variant, boolean eligible) {
        return row("/" + clazz.replace('.', '/') + ".java", clazz, test, index, group, variant, eligible);
    }

    private static CensusRow row(String file, String clazz, String test, int index, String group, String variant,
                                 boolean eligible) {
        return new CensusRow(clazz, file, test, 0, index, "assertTrue(x)", group, variant, eligible, null, null, null, null, false);
    }

    private static CensusRow row(int index, String group, String variant) {
        return row("a.T", "t", index, group, variant, true);
    }

    private static String id(CensusRow r) {
        return r.file() + "/" + r.clazz() + "/" + r.testOrdinal() + "/" + r.index();
    }

    /**
     * The vector is the output of {@code shasum -a 256} on the UTF-8 text
     * {@code 20261211\n1029084\n/curator-client/src/test/java/org/apache/curator/utils/TestZKPaths.java\n
     * org.apache.curator.utils.TestZKPaths\n0\ntestMakePath\n0} (no final line feed).
     */
    @Test
    void theKeyIsTheSha256OfTheRowAndTheSeed() {
        assertEquals("233997be2ca9d30d12afc9bb0bef76a576031e0e0416b76a2150aadf528c46e4",
                OracleRanking.key(20261211L, "1029084", "/curator-client/src/test/java/org/apache/curator/utils/TestZKPaths.java",
                        "org.apache.curator.utils.TestZKPaths", 0, "testMakePath", 0));
    }

    @Test
    void twoRowsThatDifferOnlyByTheirFileHaveTwoKeysAndRanksThatDoNotDependOnTheOrder() {
        assertNotEquals(OracleRanking.key(SEED, PROJECT, "/m1/a/T.java", "a.T", 0, "t", 0),
                OracleRanking.key(SEED, PROJECT, "/m2/a/T.java", "a.T", 0, "t", 0));
        // A class name in two files: the same test, the same index, the same group and variant in both
        List<CensusRow> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            rows.add(row("/m1/a/T.java", "a.T", "t", i, "g", "V", true));
            rows.add(row("/m2/a/T.java", "a.T", "t", i, "g", "V", true));
        }
        Map<String, Integer> expected = new HashMap<>();
        for (CensusRow r : OracleRanking.rank(rows, SEED, PROJECT, 5)) expected.put(id(r), r.rank());
        assertEquals(12, expected.size());
        assertEquals(range(12), expected.values().stream().sorted().toList());
        for (long shuffle = 0; shuffle < 5; shuffle++) {
            List<CensusRow> shuffled = new ArrayList<>(rows);
            Collections.shuffle(shuffled, new java.util.Random(shuffle));
            for (CensusRow r : OracleRanking.rank(shuffled, SEED, PROJECT, 5)) {
                assertEquals(expected.get(id(r)), r.rank(), id(r));
                assertEquals(r.rank() <= 5, r.selected(), id(r));
            }
        }
    }

    @Test
    void theFirstOfEachVariantComeFirst() {
        List<CensusRow> rows = new ArrayList<>();
        for (int i = 0; i < 3; i++) rows.add(row(i, "g", "A"));
        rows.add(row(3, "g", "B"));
        rows.add(row(4, "g", "C"));
        List<CensusRow> ranked = OracleRanking.rank(rows, SEED, PROJECT, null);
        List<CensusRow> byRank = new ArrayList<>(ranked);
        byRank.sort((x, y) -> Integer.compare(x.rank(), y.rank()));
        List<CensusRow> firsts = byRank.subList(0, 3);
        assertEquals(List.of("A", "B", "C"), firsts.stream().map(CensusRow::variant).sorted().toList());
        // the first A is the A with the smallest key; the three are in key order
        CensusRow firstA = ranked.stream().filter(r -> r.variant().equals("A"))
                .min((x, y) -> x.key().compareTo(y.key())).get();
        assertTrue(firsts.contains(firstA));
        assertEquals(firsts.stream().map(CensusRow::key).sorted().toList(), firsts.stream().map(CensusRow::key).toList());
        List<CensusRow> rest = byRank.subList(3, 5);
        assertEquals(List.of("A", "A"), rest.stream().map(CensusRow::variant).toList());
        assertTrue(rest.get(0).key().compareTo(rest.get(1).key()) < 0);
        assertFalse(rest.contains(firstA));
    }

    @Test
    void theRanksDoNotDependOnTheOrderOfTheRows() {
        List<CensusRow> rows = new ArrayList<>();
        for (int i = 0; i < 9; i++) rows.add(row(i, "g", i % 3 == 0 ? "A" : i % 3 == 1 ? "B" : "C"));
        for (int i = 9; i < 14; i++) rows.add(row(i, "h", "A"));
        Map<String, Integer> expected = new HashMap<>();
        for (CensusRow r : OracleRanking.rank(rows, SEED, PROJECT, 4)) expected.put(id(r), r.rank());
        List<CensusRow> shuffled = new ArrayList<>(rows);
        Collections.shuffle(shuffled, new java.util.Random(7));
        List<CensusRow> ranked = OracleRanking.rank(shuffled, SEED, PROJECT, 4);
        for (int i = 0; i < shuffled.size(); i++) {
            assertEquals(id(shuffled.get(i)), id(ranked.get(i)));
            assertEquals(expected.get(id(ranked.get(i))), ranked.get(i).rank());
        }
    }

    @Test
    void eachGroupHasItsOwnRanks() {
        List<CensusRow> ranked = OracleRanking.rank(List.of(
                row(0, "g1", "A"), row(1, "g1", "A"), row(2, "g2", "A"), row(3, "g2", "A")), SEED, PROJECT, null);
        assertEquals(List.of(1, 2), List.of(ranked.get(0).rank(), ranked.get(1).rank()).stream().sorted().toList());
        assertEquals(List.of(1, 2), List.of(ranked.get(2).rank(), ranked.get(3).rank()).stream().sorted().toList());
    }

    @Test
    void aRowThatIsNotEligibleHasNoKeyNoRankAndIsNotSelected() {
        List<CensusRow> ranked = OracleRanking.rank(List.of(
                row("a.T", "t", 0, "g", "A", false), row("a.T", "t", 1, "g", "A", true)), SEED, PROJECT, null);
        assertNull(ranked.get(0).key());
        assertNull(ranked.get(0).rank());
        assertFalse(ranked.get(0).selected());
        assertFalse(ranked.get(0).eligible());
        assertNotNull(ranked.get(1).key());
        assertEquals(1, ranked.get(1).rank());
        assertTrue(ranked.get(1).selected());
    }

    @Test
    void theLimitSelectsTheFirstRanks() {
        List<CensusRow> rows = new ArrayList<>();
        for (int i = 0; i < 12; i++) rows.add(row(i, "g", "V" + (i % 4)));
        List<CensusRow> ranked = OracleRanking.rank(rows, SEED, PROJECT, 10);
        assertEquals(10, ranked.stream().filter(CensusRow::selected).count());
        for (CensusRow r : ranked) assertEquals(r.rank() <= 10, r.selected());
        assertEquals(range(12), ranked.stream().map(CensusRow::rank).sorted().collect(Collectors.toList()));
    }

    private static List<Integer> range(int n) {
        List<Integer> l = new ArrayList<>();
        for (int i = 1; i <= n; i++) l.add(i);
        return l;
    }

    @Test
    void withoutALimitEveryEligibleRowIsSelected() {
        List<CensusRow> rows = new ArrayList<>();
        for (int i = 0; i < 25; i++) rows.add(row(i, "g", "A"));
        assertTrue(OracleRanking.rank(rows, SEED, PROJECT, null).stream().allMatch(CensusRow::selected));
    }

    @Test
    void anotherSeedGivesAnotherKey() {
        assertNotEquals(OracleRanking.key(1L, PROJECT, "/a/T.java", "a.T", 0, "t", 0),
                OracleRanking.key(2L, PROJECT, "/a/T.java", "a.T", 0, "t", 0));
    }

    @Test
    void theRowIsWrittenWithTheFourteenNamesInOrderAndReadBack() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        CensusRow absent = new CensusRow("a.T", "a/T.java", "t", 2, 3, "assertTrue(x)", "g", "v", false, null, null, null, null, false);
        assertEquals("{\"class\":\"a.T\",\"file\":\"a/T.java\",\"test\":\"t\",\"testOrdinal\":2,\"index\":3,"
                + "\"target\":\"assertTrue(x)\",\"group\":\"g\",\"variant\":\"v\",\"eligible\":false,\"excluded\":null,"
                + "\"inlinedFrom\":null,\"key\":null,\"rank\":null,\"selected\":false}", mapper.writeValueAsString(absent));
        assertEquals(absent, mapper.readValue(mapper.writeValueAsString(absent), CensusRow.class));
        CensusRow present = new CensusRow("a.T", "a/T.java", "t", 2, 3, "assertTrue(x)", "g", "v", true, null, null, "ab", 4, true);
        assertEquals(present, mapper.readValue(mapper.writeValueAsString(present), CensusRow.class));
    }

    @Test
    void anExcludedRowHasNoRankAndFreesItsPlace() {
        CensusRow first = row("a.T", "t", 0, "g", "A", false);
        CensusRow excluded = new CensusRow(first.clazz(), first.file(), first.test(), 0, 0, "assertTrue(T.x())", "g", "A",
                false, OwnTestClass.REASON, "check(int)", null, null, false);
        List<CensusRow> rows = List.of(excluded, row(1, "g", "A"), row(2, "g", "A"));

        List<CensusRow> ranked = OracleRanking.rank(rows, SEED, PROJECT, null);

        assertEquals(excluded, ranked.get(0));
        assertNull(ranked.get(0).key());
        assertNull(ranked.get(0).rank());
        assertFalse(ranked.get(0).selected());
        assertEquals(Set.of(1, 2), Set.of(ranked.get(1).rank(), ranked.get(2).rank()));
    }
}
