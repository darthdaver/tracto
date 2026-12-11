package star.tracto.preprocessing.utils;

import org.javatuples.Pair;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.SelectionConfig;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The selection of the assertions of a project before the split: the census of the assertions of the normalized test
 * classes, ranked with the seeded keys of the configuration. It is the only public door to the census, the ranking and
 * the "new tests" file, which stay package-private.
 */
public final class OracleSelection {

    private final SelectionConfig selection;
    private final boolean newTestsGiven;
    private final OracleCensus.Census census;
    private final List<CensusRow> rows;
    /** The original file of a class (written like the {@code file} of a row) by its normalized file. */
    private final Map<Path, String> originalFileOfNormalized = new HashMap<>();

    private OracleSelection(SelectionConfig selection, boolean newTestsGiven, OracleCensus.Census census,
                            List<CensusRow> rows) {
        this.selection = selection;
        this.newTestsGiven = newTestsGiven;
        this.census = census;
        this.rows = rows;
    }

    /**
     * Lists the assertions of the normalized test classes and ranks them.
     *
     * @param config                     the configuration, with a {@code selection}
     * @param repoRootPath               the root of the repository
     * @param normalizedAndOriginalPaths the pairs (normalized class file, original class file)
     * @param newTestsPath               the "new tests" file; when present only its test cases are eligible and all of
     *                                   their assertions are selected, otherwise the ranks up to the {@code max-rank}
     * @param projectIdentifier          the identifier of the project (part of the seeded key)
     * @return the selection
     */
    public static OracleSelection of(OraclesDatasetConfig config, Path repoRootPath,
                                     List<Pair<Path, Path>> normalizedAndOriginalPaths, Optional<Path> newTestsPath,
                                     String projectIdentifier) {
        SelectionConfig selection = config.selection();
        if (selection == null) {
            throw new IllegalArgumentException("The configuration has no \"selection\".");
        }
        Optional<Set<String>> newTests = newTestsPath.map(NewTests::read);
        OracleCensus.Census census = OracleCensus.list(config, repoRootPath, normalizedAndOriginalPaths, newTests);
        Integer maxRank = newTestsPath.isPresent() ? null : selection.maxRank();
        List<CensusRow> ranked = OracleRanking.rank(census.rows(), selection.seed(), projectIdentifier, maxRank);
        OracleSelection result = new OracleSelection(selection, newTestsPath.isPresent(), census, ranked);
        for (Pair<Path, Path> pair : normalizedAndOriginalPaths) {
            result.originalFileOfNormalized.put(pair.getValue0(),
                    "/" + repoRootPath.relativize(pair.getValue1()).toString().replace('\\', '/'));
        }
        return result;
    }

    /** Writes the census (the ranked rows) as JSON Lines. */
    public void write(Path censusFile) {
        OracleCensus.write(censusFile, rows);
    }

    /**
     * The selected split points of a class, for {@link TestUtils#splitTest}.
     *
     * @param normalizedTestClassPath the normalized file of the class
     * @return the selected indices by test ordinal; empty when the class has no selected assertion (it is not split)
     */
    public Map<Integer, Set<Integer>> selectedOf(Path normalizedTestClassPath) {
        String file = originalFileOfNormalized.get(normalizedTestClassPath);
        Map<Integer, Set<Integer>> selected = new TreeMap<>();
        if (file == null) {
            return selected;
        }
        for (CensusRow row : rows) {
            if (row.selected() && row.file().equals(file)) {
                selected.computeIfAbsent(row.testOrdinal(), ordinal -> new TreeSet<>()).add(row.index());
            }
        }
        return selected;
    }

    /**
     * The numbers of the selection, for the statistics of the stage: the selection itself, the assertions listed,
     * eligible and selected, the groups of the eligible ones, the test cases and new tests not listed, and the classes
     * the census could not read.
     */
    public Map<String, Object> statistics() {
        Map<String, Object> selectionStatistics = new LinkedHashMap<>();
        selectionStatistics.put("seed", selection.seed());
        selectionStatistics.put("maxRank", newTestsGiven ? null : selection.maxRank());
        selectionStatistics.put("rules", selection.rules());
        Set<String> groups = new HashSet<>();
        int eligible = 0;
        int selected = 0;
        for (CensusRow row : rows) {
            if (row.eligible()) {
                eligible++;
                groups.add(row.group());
            }
            if (row.selected()) {
                selected++;
            }
        }
        Map<String, Object> statistics = new LinkedHashMap<>();
        statistics.put("selection", selectionStatistics);
        statistics.put("assertionsListed", rows.size());
        statistics.put("assertionsEligible", eligible);
        statistics.put("groups", groups.size());
        statistics.put("assertionsSelected", selected);
        statistics.put("testCasesNotListed", census.testCasesNotListed());
        statistics.put("newTestsNotListed", census.newTestsNotListed().size());
        statistics.put("classesNotListed", new ArrayList<>(census.classesNotListed()));
        return statistics;
    }

    /**
     * The selected assertions that did not become a datapoint.
     *
     * @param datapoints the names {@code <class>#<test>_split_<index>} of the datapoints generated
     * @return the names of the selected assertions without a datapoint, sorted
     */
    public List<String> selectedWithoutDatapoint(Set<String> datapoints) {
        return OracleCensus.withoutDatapoint(rows, datapoints);
    }
}
