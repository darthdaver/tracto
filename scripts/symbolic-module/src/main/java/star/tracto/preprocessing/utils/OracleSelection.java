package star.tracto.preprocessing.utils;

import org.javatuples.Pair;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.data.records.SelectionConfig;
import star.tracto.preprocessing.components.OracleDatapoint;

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
 * classes, ranked with the seeded keys of the configuration, and the datapoints of the selected rows. It is the only
 * public door to the census, the ranking and the "new tests" file, which stay package-private.
 *
 * <p>A row and a datapoint are named by the file of their class, {@code <file>#<identifier>} ({@link CensusRow#name()}):
 * a class name can exist in two files of a project. The file of a datapoint is the original file of its normalized
 * class.</p>
 */
public final class OracleSelection {

    private final SelectionConfig selection;
    /** The number of new tests given; {@code null} without a "new tests" file. */
    private final Integer newTestsGiven;
    private final OracleCensus.Census census;
    private final List<CensusRow> rows;
    /** The original file of a class (written like the {@code file} of a row) by its normalized file; lookups only. */
    private final Map<Path, String> originalFileOfNormalized = new HashMap<>();
    /** The rows of each file, in the order of the census; lookups only. */
    private final Map<String, List<CensusRow>> rowsOfFile = new HashMap<>();
    /** The number of datapoints written by name ({@code <file>#<identifier>}); lookups only. */
    private final Map<String, Integer> written = new HashMap<>();
    private final List<String> datapointsNotSelected = new ArrayList<>();
    private final List<String> targetMismatches = new ArrayList<>();
    private final Map<String, String> classFailures = new TreeMap<>();

    private OracleSelection(SelectionConfig selection, Integer newTestsGiven, OracleCensus.Census census,
                            List<CensusRow> rows) {
        this.selection = selection;
        this.newTestsGiven = newTestsGiven;
        this.census = census;
        this.rows = rows;
        for (CensusRow row : rows) {
            rowsOfFile.computeIfAbsent(row.file(), file -> new ArrayList<>()).add(row);
        }
    }

    /**
     * Lists the assertions of the normalized test classes and ranks them.
     *
     * @param config                     the configuration, with a {@code selection}
     * @param repoRootPath               the root of the repository
     * @param normalizedAndOriginalPaths the pairs (normalized class file, original class file)
     * @param origins                    the origins of the rows of each normalized class, by normalized file, as the
     *                                   normalization computed them ({@link TestUtils.NormalizedTest#origins()}): the
     *                                   census records them and counts the rows copied from a helper method and those of
     *                                   a test case the origins do not cover ({@link OracleCensus#list})
     * @param newTestsPath               the "new tests" file; when present only its test cases are eligible and all of
     *                                   their assertions are selected, otherwise the ranks up to the {@code max-rank}
     * @param projectIdentifier          the identifier of the project (part of the seeded key)
     * @return the selection
     */
    public static OracleSelection of(OraclesDatasetConfig config, Path repoRootPath,
                                     List<Pair<Path, Path>> normalizedAndOriginalPaths,
                                     Map<Path, List<OracleOrigins.TestCase>> origins, Optional<Path> newTestsPath,
                                     String projectIdentifier) {
        SelectionConfig selection = config.selection();
        if (selection == null) {
            throw new IllegalArgumentException("The configuration has no \"selection\".");
        }
        Optional<Set<String>> newTests = newTestsPath.map(NewTests::read);
        OracleCensus.Census census = OracleCensus.list(config, repoRootPath, normalizedAndOriginalPaths, origins, newTests);
        Integer maxRank = newTestsPath.isPresent() ? null : selection.maxRank();
        List<CensusRow> ranked = OracleRanking.rank(census.rows(), selection.seed(), projectIdentifier, maxRank);
        OracleSelection result = new OracleSelection(selection, newTests.map(Set::size).orElse(null), census, ranked);
        for (Pair<Path, Path> pair : normalizedAndOriginalPaths) {
            try {
                result.originalFileOfNormalized.put(pair.getValue0(), OracleCensus.fileOf(repoRootPath, pair.getValue1()));
            } catch (IllegalArgumentException e) {
                // The census does not list the class either (classesNotListed): it has no row and is not split
            }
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
     * @return the selected indices by test ordinal (the index of a test case left whole is
     * {@link CensusRow#WHOLE_TEST_CASE}); empty when the class has no selected assertion (it is not split)
     */
    public Map<Integer, Set<Integer>> selectedOf(Path normalizedTestClassPath) {
        Map<Integer, Set<Integer>> selected = new TreeMap<>();
        for (CensusRow row : rowsOf(normalizedTestClassPath)) {
            if (row.selected()) {
                selected.computeIfAbsent(row.testOrdinal(), ordinal -> new TreeSet<>()).add(row.index());
            }
        }
        return selected;
    }

    /**
     * The datapoints of a split class that are datapoints of selected rows, in their order; the others are dropped and
     * named in {@code datapointsNotSelected}. The target of a kept datapoint is compared with the target of its row, a
     * difference is named in {@code targetMismatches} (the datapoint is kept). See {@link #match}.
     *
     * @param normalizedTestClassPath the normalized file of the class
     * @param datapoints              the datapoints built from its split class
     * @return the datapoints to write
     */
    public List<OracleDatapoint> keep(Path normalizedTestClassPath, List<OracleDatapoint> datapoints) {
        String file = originalFileOfNormalized.getOrDefault(normalizedTestClassPath, normalizedTestClassPath.toString());
        Matched matched = match(file, rowsOfFile.getOrDefault(file, List.of()), datapoints);
        for (OracleDatapoint datapoint : matched.kept()) {
            written.merge(file + "#" + datapoint.testPrefix().identifier(), 1, Integer::sum);
        }
        datapointsNotSelected.addAll(matched.notSelected());
        targetMismatches.addAll(matched.targetMismatches());
        return matched.kept();
    }

    /**
     * Records a class that failed as a whole in the split or in the datapoint step: its selected rows have no
     * datapoint, and this is their reason.
     *
     * @param normalizedTestClassPath the normalized file of the class
     * @param message                 the message of the failure
     */
    public void classFailed(Path normalizedTestClassPath, String message) {
        classFailures.put(originalFileOfNormalized.getOrDefault(normalizedTestClassPath, normalizedTestClassPath.toString()), message);
    }

    /**
     * The datapoints of a class matched to the rows of its file.
     *
     * @param kept             the datapoints of selected rows, in their order
     * @param notSelected      the names of the other datapoints (no row, or a row that is not selected), in their order
     * @param targetMismatches the names of the kept datapoints whose target is not the target of their row
     */
    record Matched(List<OracleDatapoint> kept, List<String> notSelected, List<String> targetMismatches) {
    }

    /**
     * Matches the datapoints of a class to the rows of its file by identifier ({@link CensusRow#identifier()}). A
     * datapoint of a split test case can only be the datapoint of a selected row (the split copies only those); a
     * datapoint of a test case left whole can be the one of any row of that test case (the split keeps them all). Among
     * the rows of one identifier (test cases with one name), a datapoint takes the first row, in the order of the
     * class, with its target, else the first row left: a datapoint of the class order then takes the row of its test
     * case.
     *
     * @param file       the file of the class
     * @param rowsOfFile the rows of the file, in the order of the census
     * @param datapoints the datapoints of the class, in their order
     * @return the datapoints kept, the names of the ones dropped, and the names of the kept ones with another target
     */
    static Matched match(String file, List<CensusRow> rowsOfFile, List<OracleDatapoint> datapoints) {
        Map<String, List<CensusRow>> candidates = new HashMap<>();
        for (CensusRow row : rowsOfFile) {
            if (row.selected() || row.index() == CensusRow.WHOLE_TEST_CASE) {
                candidates.computeIfAbsent(row.identifier(), identifier -> new ArrayList<>()).add(row);
            }
        }
        List<OracleDatapoint> kept = new ArrayList<>();
        List<String> notSelected = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        for (OracleDatapoint datapoint : datapoints) {
            String identifier = datapoint.testPrefix().identifier();
            String name = file + "#" + identifier;
            List<CensusRow> left = candidates.getOrDefault(identifier, new ArrayList<>());
            CensusRow row = left.stream().filter(r -> r.target().equals(datapoint.target())).findFirst()
                    .orElse(left.isEmpty() ? null : left.get(0));
            if (row != null) {
                left.remove(row);
            }
            if (row == null || !row.selected()) {
                notSelected.add(name);
                continue;
            }
            if (!row.target().equals(datapoint.target())) {
                mismatches.add(name);
            }
            kept.add(datapoint);
        }
        return new Matched(kept, notSelected, mismatches);
    }

    /**
     * The numbers of the selection, for the statistics of the stage: the selection itself, the assertions listed,
     * eligible, excluded (by reason, see {@link CensusRow#excluded}; those that today's rule alone would make eligible),
     * copied from a helper method and of unknown origin (counted alike, {@link OracleCensus.Census}) and selected, the
     * groups of the eligible ones, the test cases not listed (with their names), the new tests given (with a "new tests"
     * file only) and not listed, and the classes the census could not read.
     */
    public Map<String, Object> statistics() {
        Map<String, Object> selectionStatistics = new LinkedHashMap<>();
        selectionStatistics.put("seed", selection.seed());
        selectionStatistics.put("maxRank", newTestsGiven != null ? null : selection.maxRank());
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
        statistics.put("assertionsExcluded", new TreeMap<>(census.assertionsExcluded()));
        statistics.put("assertionsFromHelperMethods", census.assertionsFromHelperMethods());
        statistics.put("assertionsOfUnknownOrigin", census.assertionsOfUnknownOrigin());
        statistics.put("groups", groups.size());
        statistics.put("assertionsSelected", selected);
        statistics.put("testCasesNotListed", census.testCasesNotListed().size());
        statistics.put("testCasesNotListedNames", new ArrayList<>(census.testCasesNotListed()));
        if (newTestsGiven != null) {
            statistics.put("newTestsGiven", newTestsGiven);
        }
        statistics.put("newTestsNotListed", census.newTestsNotListed().size());
        statistics.put("classesNotListed", new ArrayList<>(census.classesNotListed()));
        return statistics;
    }

    /**
     * The numbers of the datapoints, for the statistics of the stage once every class is processed: the selected rows
     * without a datapoint ({@link OracleCensus#withoutDatapoint}), the datapoints dropped because no selected row is
     * theirs, the kept datapoints whose target is not the one of their row (sorted lists of names), and the classes
     * that failed as a whole (file to message).
     */
    public Map<String, Object> datapointStatistics() {
        Map<String, Object> statistics = new LinkedHashMap<>();
        statistics.put("selectedWithoutDatapoint", OracleCensus.withoutDatapoint(rows, written));
        statistics.put("datapointsNotSelected", datapointsNotSelected.stream().sorted().toList());
        statistics.put("targetMismatches", targetMismatches.stream().sorted().toList());
        statistics.put("classFailures", new TreeMap<>(classFailures));
        return statistics;
    }

    private List<CensusRow> rowsOf(Path normalizedTestClassPath) {
        String file = originalFileOfNormalized.get(normalizedTestClassPath);
        return file == null ? List.of() : rowsOfFile.getOrDefault(file, List.of());
    }
}
