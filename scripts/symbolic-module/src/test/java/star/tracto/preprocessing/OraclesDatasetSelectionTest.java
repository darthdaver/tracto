package star.tracto.preprocessing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.data.records.OraclesDatasetConfig;
import star.tracto.utils.FilesUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end tests of the selection of the oracles stage: the census, the seeded ranks and the split of the selected
 * assertions only, on a small repository.
 */
class OraclesDatasetSelectionTest {

    private static final Path COMMITTED_SELECTION_CONFIG = Path.of("src/main/resources/dataset/oracles-dataset_config-selection.json");
    private static final Path COMMITTED_CONFIG = Path.of("src/main/resources/dataset/oracles-dataset_config.json");
    private static final String PROJECT = "fixture";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** The datapoint of the test case left whole of the fixture. */
    private static final String WHOLE = "com.acme.ShapeTest#onValue";

    @TempDir
    Path tempDir;

    /** A fixture repository with its own output folder. */
    private record Run(Path repo, Path output) {
        Path census() {
            return output.resolve("oracles-census/fixture/census-fixture.jsonl");
        }

        Path statistics() {
            return output.resolve("statistics-oracles-dataset-training/fixture/statistics-fixture.json");
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Tests
    // ---------------------------------------------------------------------------------------------------------

    @Test
    void withoutASelectionThereIsNoCensusAndTheDatapointsAreThoseOfToday() throws IOException {
        Run today = run("today", COMMITTED_CONFIG, Optional.empty());
        Run everything = run("everything", config("everything", 1000), Optional.empty());

        assertFalse(Files.exists(today.output().resolve("oracles-census")), "No census without a selection");
        JsonNode statistics = readJson(today.statistics());
        for (String key : List.of("selection", "assertionsListed", "assertionsEligible", "assertionsExcluded",
                "assertionsFromHelperMethods", "assertionsOfUnknownOrigin", "groups", "assertionsSelected",
                "testCasesNotListed", "testCasesNotListedNames", "newTestsGiven", "newTestsNotListed", "classesNotListed",
                "selectedWithoutDatapoint", "datapointsNotSelected", "targetMismatches", "classFailures")) {
            assertFalse(statistics.has(key), "Key " + key + " only with a selection");
        }
        assertFalse(datapointNames(today).isEmpty());
        // With every assertion selected the datapoints are those of today, but for the excluded rows (Task 20: the test
        // case left whole of the fixture is excluded, a full run generates it)
        Set<String> excluded = readCensus(everything).stream().filter(row -> !row.get("excluded").isNull())
                .map(OraclesDatasetSelectionTest::name).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(Set.of(WHOLE), excluded);
        assertTrue(datapointNames(today).containsAll(excluded));
        Set<String> todayButExcluded = new TreeSet<>(datapointNames(today));
        todayButExcluded.removeAll(excluded);
        assertEquals(todayButExcluded, datapointNames(everything));
    }

    @Test
    void onlyTheRanksUpToTheLimitBecomeDatapoints() throws IOException {
        Run run = run("run", COMMITTED_SELECTION_CONFIG, Optional.empty());

        List<JsonNode> rows = readCensus(run);
        Set<String> selectedNames = selectedNames(rows);
        // The group of the twelve assertEquals(<number>, calc.add(...)): exactly ten of its rows are selected
        String group = rows.stream().filter(row -> row.get("target").asText().matches("assertEquals\\(\\d+, calc\\.add\\(.*"))
                .map(row -> row.get("group").asText()).findFirst().orElseThrow();
        long selectedInGroup = rows.stream()
                .filter(row -> row.get("group").asText().equals(group) && row.get("selected").asBoolean()).count();
        assertEquals(10, selectedInGroup);
        assertTrue(rows.size() > selectedNames.size(), "The census has every assertion, the selection fewer");
        assertEquals(selectedNames, datapointNames(run));
        assertEquals(readJson(run.statistics()).get("oracleDatapoints").asInt(), selectedNames.size());
    }

    @Test
    void aSelectedDatapointIsTheDatapointOfAFullRun() throws IOException {
        Run full = run("full", COMMITTED_CONFIG, Optional.empty());
        Run selecting = run("selecting", COMMITTED_SELECTION_CONFIG, Optional.empty());

        Map<String, JsonNode> fullDatapoints = datapoints(full);
        Map<String, JsonNode> selectedDatapoints = datapoints(selecting);
        Set<String> selectedNames = selectedNames(readCensus(selecting));
        assertFalse(selectedNames.isEmpty());
        for (String name : selectedNames) {
            assertTrue(fullDatapoints.containsKey(name), "The full run has " + name);
            assertEquals(fullDatapoints.get(name).toString(), selectedDatapoints.get(name).toString(), name);
        }
    }

    @Test
    void theCensusTargetIsTheTargetOfItsDatapoint() throws IOException {
        Run run = run("run", config("all", 1000), Optional.empty());

        Map<String, String> targetsOfRows = new LinkedHashMap<>();
        for (JsonNode row : readCensus(run)) {
            targetsOfRows.put(name(row), row.get("target").asText());
        }
        Map<String, JsonNode> datapoints = datapoints(run);
        assertFalse(datapoints.isEmpty());
        for (Map.Entry<String, JsonNode> datapoint : datapoints.entrySet()) {
            assertEquals(targetsOfRows.get(datapoint.getKey()), datapoint.getValue().get("target").asText(), datapoint.getKey());
        }
        // The shapes of the fixture are all there
        for (String test : List.of("testLoop", "testThrows", "testSwitch", "testLambda")) {
            assertTrue(datapoints.keySet().stream().anyMatch(name -> name.contains("#" + test + "_split_")), "Datapoint of " + test);
        }
    }

    @Test
    void anOracleThatNamesItsOwnTestClassIsNotGenerated() throws IOException {
        Run run = run("run", config("all", 1000), Optional.empty(), repo -> {
            write(repo, "src/main/java/com/acme/Counter.java", """
                    package com.acme;

                    public class Counter {
                        public int value() {
                            return 3;
                        }
                    }
                    """);
            write(repo, "src/test/java/com/acme/CounterTest.java", """
                    package com.acme;

                    import org.junit.jupiter.api.Test;
                    import static org.junit.jupiter.api.Assertions.*;

                    public class CounterTest {
                        static int three() {
                            return 3;
                        }

                        @Test
                        public void testValue() {
                            Counter counter = new Counter();
                            assertEquals(3, CounterTest.three());
                            assertEquals(3, counter.value());
                        }
                    }
                    """);
        });

        // The old test of this place (the target of an oracle that names its own test class is not a mismatch) described
        // the behaviour before the exclusion: such an oracle was generated. It is replaced by this one.
        assertEquals(Set.of("com.acme.CounterTest#testValue_split_1"),
                datapointNames(run).stream().filter(name -> name.startsWith("com.acme.CounterTest#")).collect(Collectors.toSet()));
        JsonNode excluded = readCensus(run).stream().filter(row -> name(row).equals("com.acme.CounterTest#testValue_split_0"))
                .findFirst().orElseThrow();
        assertEquals("names-own-test-class", excluded.get("excluded").asText());
        assertFalse(excluded.get("eligible").asBoolean());
        JsonNode statistics = readJson(run.statistics());
        assertEquals(1, statistics.get("assertionsExcluded").get("names-own-test-class").asInt());
        // The test case left whole of the fixture is excluded too (Task 20)
        assertEquals(1, statistics.get("assertionsExcluded").get("test-case-left-whole").asInt());
        assertEquals(2, statistics.get("assertionsExcluded").size());
        // The fixture has 22 other assertions, all eligible but the one of the test case left whole (see
        // theStatisticsCountTheSelection)
        assertEquals(22, statistics.get("assertionsEligible").asInt());
        assertEquals(24, statistics.get("assertionsListed").asInt());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size());
        assertEquals(0, statistics.get("targetMismatches").size());
    }

    /**
     * Design item 26: an oracle that does not start with a JUnit assertion is excluded and not generated, and a group
     * whose only rows are such oracles is no group of the selection; a JUnit assertion written with its package is
     * selected and generated, its target without the qualifier.
     */
    @Test
    void anOracleThatIsNotAJUnitAssertionIsNotGeneratedAndItsGroupIsNotCounted() throws IOException {
        Run base = run("base", config("base", 1000), Optional.empty());
        Run run = run("run", config("all", 1000), Optional.empty(), repo -> {
            write(repo, "src/main/java/com/acme/Counter.java", """
                    package com.acme;

                    public class Counter {
                        public int value() {
                            return 3;
                        }
                    }
                    """);
            write(repo, "src/test/java/com/acme/CounterTest.java", """
                    package com.acme;

                    import org.junit.jupiter.api.Test;

                    public class CounterTest {
                        @Test
                        public void testValue() {
                            Counter counter = new Counter();
                            assert counter.value() == 3;
                            org.junit.jupiter.api.Assertions.assertNotNull(counter);
                        }
                    }
                    """);
        });

        assertEquals(Set.of("com.acme.CounterTest#testValue_split_1"),
                datapointNames(run).stream().filter(name -> name.startsWith("com.acme.CounterTest#")).collect(Collectors.toSet()));
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        readCensus(run).stream().filter(row -> row.get("class").asText().equals("com.acme.CounterTest"))
                .forEach(row -> rows.put(name(row), row));
        assertEquals(List.of("com.acme.CounterTest#testValue_split_0", "com.acme.CounterTest#testValue_split_1"),
                List.copyOf(rows.keySet()));
        JsonNode excluded = rows.get("com.acme.CounterTest#testValue_split_0");
        assertEquals("assert counter.value() == 3;", excluded.get("target").asText());
        assertEquals("not-a-junit-assertion", excluded.get("excluded").asText());
        assertFalse(excluded.get("eligible").asBoolean());
        assertTrue(excluded.get("key").isNull());
        assertTrue(excluded.get("rank").isNull());
        assertFalse(excluded.get("selected").asBoolean());
        JsonNode qualified = rows.get("com.acme.CounterTest#testValue_split_1");
        assertEquals("assertNotNull(counter);", qualified.get("target").asText());
        assertTrue(qualified.get("excluded").isNull());
        assertTrue(qualified.get("selected").asBoolean());
        // The excluded row is the only row of its group, and the fixture alone has neither group: only the group of the
        // qualified JUnit assertion is a new group of the selection
        String excludedGroup = excluded.get("group").asText();
        String qualifiedGroup = qualified.get("group").asText();
        assertEquals(1, readCensus(run).stream().filter(row -> row.get("group").asText().equals(excludedGroup)).count());
        assertTrue(readCensus(base).stream().map(row -> row.get("group").asText())
                .noneMatch(group -> group.equals(excludedGroup) || group.equals(qualifiedGroup)));
        JsonNode statistics = readJson(run.statistics());
        JsonNode baseStatistics = readJson(base.statistics());
        assertEquals(baseStatistics.get("groups").asInt() + 1, statistics.get("groups").asInt());
        assertEquals(baseStatistics.get("assertionsListed").asInt() + 2, statistics.get("assertionsListed").asInt());
        assertEquals(baseStatistics.get("assertionsEligible").asInt() + 1, statistics.get("assertionsEligible").asInt());
        assertEquals(1, statistics.get("assertionsExcluded").get("not-a-junit-assertion").asInt());
        // The test case left whole of the fixture is excluded too (Task 20)
        assertEquals(1, statistics.get("assertionsExcluded").get("test-case-left-whole").asInt());
        assertEquals(2, statistics.get("assertionsExcluded").size());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size());
        assertEquals(0, statistics.get("targetMismatches").size());
    }

    @Test
    void withNewTestsEveryOracleOfThemIsGeneratedAndNoOther() throws IOException {
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "com.acme.CalcTest#testMany\ncom.acme.CalcTest#gone\n");
        Run run = run("run", COMMITTED_SELECTION_CONFIG, Optional.of(newTests));

        Set<String> names = datapointNames(run);
        assertEquals(14, names.size());
        assertTrue(names.stream().allMatch(name -> name.startsWith("com.acme.CalcTest#testMany_split_")), names.toString());
        JsonNode statistics = readJson(run.statistics());
        assertTrue(statistics.get("selection").get("maxRank").isNull());
        assertEquals(2, statistics.get("newTestsGiven").asInt());
        assertEquals(1, statistics.get("newTestsNotListed").asInt());
    }

    @Test
    void twoRunsGiveTheSameCensusBytes() throws IOException {
        Run first = run("first", COMMITTED_SELECTION_CONFIG, Optional.empty());
        Run second = run("second", COMMITTED_SELECTION_CONFIG, Optional.empty());

        assertTrue(Files.size(first.census()) > 0);
        assertEquals(-1, Files.mismatch(first.census(), second.census()));
    }

    @Test
    void aClassWithoutSelectedRowIsNotSplit() throws IOException {
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "com.acme.CalcTest#testMany\n");
        Run selecting = run("selecting", COMMITTED_SELECTION_CONFIG, Optional.of(newTests));
        Run full = run("full", COMMITTED_CONFIG, Optional.empty());

        assertTrue(splitFileNames(full).contains("OtherTest_SplitTest.java"), "The full split writes the class");
        assertTrue(splitFileNames(selecting).contains("CalcTest_SplitTest.java"));
        assertFalse(splitFileNames(selecting).contains("OtherTest_SplitTest.java"));
    }

    @Test
    void theStatisticsCountTheSelection() throws IOException {
        Run run = run("run", COMMITTED_SELECTION_CONFIG, Optional.empty());

        List<JsonNode> rows = readCensus(run);
        JsonNode statistics = readJson(run.statistics());
        // Counted by hand in the fixture: 14 (testMany) + 1 (testLoop) + 1 (testThrows) + 2 (testSwitch: the
        // assertEquals of the case and the fail() of the default) + 1 (testLambda) + 1 (OtherTest) + 2 (ShapeTest: the
        // last assertion of onValue, left whole, and the one of testArea)
        assertEquals(22, statistics.get("assertionsListed").asInt());
        assertEquals(rows.size(), statistics.get("assertionsListed").asInt());
        assertEquals(rows.stream().filter(row -> row.get("eligible").asBoolean()).count(), statistics.get("assertionsEligible").asInt());
        assertEquals(rows.stream().filter(row -> row.get("eligible").asBoolean()).map(row -> row.get("group").asText()).distinct().count(),
                statistics.get("groups").asInt());
        assertEquals(rows.stream().filter(row -> row.get("selected").asBoolean()).count(), statistics.get("assertionsSelected").asInt());
        assertEquals(0, statistics.get("testCasesNotListed").asInt());
        assertEquals(0, statistics.get("testCasesNotListedNames").size());
        assertFalse(statistics.has("newTestsGiven"));
        assertEquals(0, statistics.get("newTestsNotListed").asInt());
        assertEquals(0, statistics.get("classesNotListed").size());
        assertEquals(20261211L, statistics.get("selection").get("seed").asLong());
        assertEquals(10, statistics.get("selection").get("maxRank").asInt());
        assertEquals("kinds-v1", statistics.get("selection").get("rules").asText());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size());
        // The row of the test case left whole is excluded (Task 20; before, it was selected): the split keeps the test
        // case whole in the split class of ShapeTest, whose testArea is selected, and its datapoint is built, not written
        assertEquals("[\"/src/test/java/com/acme/ShapeTest.java#onValue\"]", statistics.get("datapointsNotSelected").toString());
        assertEquals(1, statistics.get("assertionsExcluded").get("test-case-left-whole").asInt());
        assertEquals(1, statistics.get("assertionsExcluded").size());
        assertEquals(0, statistics.get("targetMismatches").size());
        assertEquals(0, statistics.get("classFailures").size());
    }

    /**
     * Before Task 20 the row of a test case left whole was eligible and its selected datapoint was the one of a full run
     * ({@code aTestCaseLeftWholeHasOneRowAndItsSelectedDatapointIsTheOneOfAFullRun}); now it is excluded.
     */
    @Test
    void aTestCaseLeftWholeHasOneExcludedRowAndNoDatapoint() throws IOException {
        Run full = run("full", COMMITTED_CONFIG, Optional.empty());
        Run selecting = run("selecting", config("all", 1000), Optional.empty());

        List<JsonNode> rows = readCensus(selecting).stream().filter(row -> row.get("test").asText().equals("onValue")).toList();
        assertEquals(1, rows.size());
        assertEquals(-1, rows.get(0).get("index").asInt());
        assertEquals("assertEquals(1, v);", rows.get(0).get("target").asText());
        assertEquals("test-case-left-whole", rows.get(0).get("excluded").asText());
        assertTrue(rows.get(0).get("inlinedFrom").isNull());
        assertFalse(rows.get(0).get("eligible").asBoolean());
        assertFalse(rows.get(0).get("selected").asBoolean());
        assertNotNull(datapoints(full).get(WHOLE), "The full run has a datapoint for the test case left whole");
        // The split keeps the test case whole in its class: its datapoint is built and not written
        assertNull(datapoints(selecting).get(WHOLE));
        JsonNode statistics = readJson(selecting.statistics());
        assertEquals("[\"/src/test/java/com/acme/ShapeTest.java#onValue\"]", statistics.get("datapointsNotSelected").toString());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size());
    }

    /**
     * Design item 25: an oracle copied from a helper method is selectable and generated, and the datapoints of its class
     * (of a full run as well) describe the helper, which holds an assertion, without its body. Before, the oracle was
     * excluded and not generated (Task 20).
     */
    @Test
    void anOracleCopiedFromAHelperIsGeneratedAndTheHelperHasNoBody() throws IOException {
        ExtraFiles counter = repo -> {
            write(repo, "src/main/java/com/acme/Counter.java", """
                    package com.acme;

                    public class Counter {
                        public int value() {
                            return 3;
                        }
                    }
                    """);
            write(repo, "src/test/java/com/acme/CounterTest.java", """
                    package com.acme;

                    import org.junit.jupiter.api.Test;
                    import static org.junit.jupiter.api.Assertions.*;

                    public class CounterTest {
                        private void check(Counter counter) {
                            assertEquals(3, counter.value());
                        }

                        private Counter make() {
                            return new Counter();
                        }

                        @Test
                        public void testValue() {
                            Counter counter = new Counter();
                            check(counter);
                            assertNotNull(counter);
                        }
                    }
                    """);
        };
        Run run = run("run", config("all", 1000), Optional.empty(), counter);
        Run full = run("full", COMMITTED_CONFIG, Optional.empty(), counter);

        List<String> lines = Files.readAllLines(run.census());
        assertFalse(lines.isEmpty());
        for (String line : lines) {
            assertTrue(line.contains(",\"inlinedFrom\":"), line);
        }
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        readCensus(run).stream().filter(row -> row.get("class").asText().equals("com.acme.CounterTest"))
                .forEach(row -> rows.put(name(row), row));
        assertEquals(List.of("com.acme.CounterTest#testValue_split_0", "com.acme.CounterTest#testValue_split_1"),
                List.copyOf(rows.keySet()));
        JsonNode copied = rows.get("com.acme.CounterTest#testValue_split_0");
        assertEquals("assertEquals(3, counter.value());", copied.get("target").asText());
        assertEquals("check(Counter)", copied.get("inlinedFrom").asText());
        assertTrue(copied.get("excluded").isNull());
        assertTrue(copied.get("eligible").asBoolean());
        assertTrue(copied.get("selected").asBoolean());
        JsonNode written = rows.get("com.acme.CounterTest#testValue_split_1");
        assertTrue(written.get("inlinedFrom").isNull());
        assertTrue(written.get("excluded").isNull());
        assertTrue(written.get("selected").asBoolean());
        // The selection writes both oracles of the test, as a full run does, and the datapoints are the same
        Set<String> both = Set.of("com.acme.CounterTest#testValue_split_0", "com.acme.CounterTest#testValue_split_1");
        assertEquals(both, datapointNames(run).stream().filter(name -> name.startsWith("com.acme.CounterTest#")).collect(Collectors.toSet()));
        assertEquals(both, datapointNames(full).stream().filter(name -> name.startsWith("com.acme.CounterTest#")).collect(Collectors.toSet()));
        for (String name : both) {
            assertEquals(datapoints(full).get(name).toString(), datapoints(run).get(name).toString(), name);
        }
        // In the class record of the datapoints the helper with an assertion has no body, the one without has its body
        for (Run generated : List.of(run, full)) {
            JsonNode auxiliary = testClasses(generated).get("com.acme.CounterTest").get("auxiliaryMethods");
            Map<String, JsonNode> methods = new LinkedHashMap<>();
            auxiliary.forEach(method -> methods.put(method.get("identifier").asText(), method));
            assertEquals(Set.of("check", "make"), methods.keySet());
            assertTrue(methods.get("check").get("body").isNull(), methods.get("check").toString());
            assertEquals("", methods.get("check").get("javadoc").asText());
            assertEquals("private void check(Counter counter)", methods.get("check").get("signature").asText());
            assertEquals("private Counter make(){\n    return new Counter();\n}", methods.get("make").get("body").asText());
        }
        JsonNode statistics = readJson(run.statistics());
        // The only excluded row is the one of the test case left whole of the fixture (ShapeTest#onValue)
        assertEquals("{\"test-case-left-whole\":1}", statistics.get("assertionsExcluded").toString());
        assertEquals(1, statistics.get("assertionsFromHelperMethods").asInt());
        assertEquals(0, statistics.get("assertionsOfUnknownOrigin").asInt());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size());
        assertEquals(0, statistics.get("targetMismatches").size());
    }

    /**
     * Design item A3 of the JavaParser corrections: a test class and its focal class declared without a {@code package}
     * (the default package) are processed as the classes of a package, with a selection and in a full run: the census
     * has the rows of the test class, its datapoints are written (the first calls a method of the focal class), and the
     * records of the test class and of the focal class have the empty package and the name of their class. Before, the
     * record of such a class took its package as its qualified name up to the last dot, which the name does not have
     * ({@code substring(0, -1)}): the class failed as a whole and gave no datapoint.
     */
    @Test
    void aTestClassAndAFocalClassWithoutAPackageGiveTheirDatapoints() throws IOException {
        ExtraFiles counter = repo -> {
            write(repo, "src/main/java/Counter.java", """
                    public class Counter {
                        public int value() {
                            return 3;
                        }
                    }
                    """);
            write(repo, "src/test/java/CounterTest.java", """
                    import org.junit.jupiter.api.Test;
                    import static org.junit.jupiter.api.Assertions.*;

                    public class CounterTest {
                        @Test
                        public void testValue() {
                            Counter counter = new Counter();
                            assertEquals(3, counter.value());
                            assertNotNull(counter);
                        }
                    }
                    """);
        };
        Run run = run("run", config("all", 1000), Optional.empty(), counter);
        Run full = run("full", COMMITTED_CONFIG, Optional.empty(), counter);

        // The census: the rows of the class, named without a package
        Map<String, JsonNode> rows = new LinkedHashMap<>();
        readCensus(run).stream().filter(row -> row.get("class").asText().equals("CounterTest"))
                .forEach(row -> rows.put(name(row), row));
        Set<String> both = Set.of("CounterTest#testValue_split_0", "CounterTest#testValue_split_1");
        assertEquals(both, rows.keySet());
        assertEquals("assertEquals(3, counter.value());", rows.get("CounterTest#testValue_split_0").get("target").asText());
        assertEquals("assertNotNull(counter);", rows.get("CounterTest#testValue_split_1").get("target").asText());
        for (JsonNode row : rows.values()) {
            assertTrue(row.get("selected").asBoolean(), row.toString());
        }
        JsonNode statistics = readJson(run.statistics());
        assertFalse(statistics.get("classFailures").has("/src/test/java/CounterTest.java"), statistics.get("classFailures").toString());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size(), statistics.get("selectedWithoutDatapoint").toString());
        assertEquals(0, statistics.get("targetMismatches").size(), statistics.get("targetMismatches").toString());
        // The datapoints, with a selection and in a full run, the same; the records of the classes
        for (Run generated : List.of(run, full)) {
            assertEquals(both, datapointNames(generated).stream().filter(name -> name.startsWith("CounterTest#")).collect(Collectors.toSet()));
            JsonNode entry = entries(generated).get("CounterTest");
            assertNotNull(entry, "No entry of CounterTest in the dataset");
            assertEquals("", entry.get("testClass").get("packageIdentifier").asText());
            assertEquals("CounterTest_SplitTest", entry.get("testClass").get("identifier").asText());
            assertEquals("", entry.get("focalClass").get("packageIdentifier").asText());
            assertEquals("Counter", entry.get("focalClass").get("identifier").asText());
            List<String> focalMethods = new ArrayList<>();
            entry.get("focalClass").get("methods").forEach(method -> focalMethods.add(method.get("identifier").asText()));
            assertEquals(List.of("value"), focalMethods);
        }
        for (String name : both) {
            assertEquals(datapoints(full).get(name).toString(), datapoints(run).get(name).toString(), name);
        }
    }

    @Test
    void aTestCaseLeftWholeThatIsNotSelectedGivesNoDatapointAndIsNamed() throws IOException {
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "com.acme.ShapeTest#testArea\n");
        Run run = run("run", COMMITTED_SELECTION_CONFIG, Optional.of(newTests));

        assertEquals(Set.of("com.acme.ShapeTest#testArea_split_0"), datapointNames(run));
        JsonNode statistics = readJson(run.statistics());
        assertEquals("[\"/src/test/java/com/acme/ShapeTest.java#onValue\"]", statistics.get("datapointsNotSelected").toString());
        assertEquals(0, statistics.get("selectedWithoutDatapoint").size());
        assertEquals(1, statistics.get("oracleDatapoints").asInt());
    }

    @Test
    void aClassThatFailsIsNamedWithItsMessageAndItsSelectedRowsAreNamedByFile() throws IOException {
        Run run = run("run", COMMITTED_SELECTION_CONFIG, Optional.empty(), OraclesDatasetSelectionTest::writeFailingClass);

        JsonNode statistics = readJson(run.statistics());
        String file = "/src/test/java/com/acme/BrokenTest.java";
        assertEquals("[\"" + file + "#testBroken_split_0\",\"" + file + "#testBroken_split_1\"]",
                statistics.get("selectedWithoutDatapoint").toString());
        JsonNode failures = statistics.get("classFailures");
        assertEquals(List.of(file), iterate(failures.fieldNames()));
        String message = failures.get(file).asText();
        assertTrue(message.contains("Test class or focal class null"), message);
        assertFalse(message.contains(run.repo().toString()), "The message does not hold the path of the machine: " + message);
        assertTrue(message.contains("/src/test/java/com/acme/BrokenTest_SplitTest.java"), message);
    }

    /**
     * A Java file of the project whose name ends like the one of a generated class, there before the stage runs, is
     * listed in the statistics ({@code generatedNamesAlreadyPresent}, with or without a selection); the files the stage
     * generates itself are not.
     */
    @Test
    void aClassOfTheProjectWithAGeneratedNameIsReported() throws IOException {
        ExtraFiles odd = repo -> write(repo, "src/test/java/com/acme/Odd_SplitTest.java", """
                package com.acme;

                public class Odd_SplitTest {
                }
                """);
        for (Path config : List.of(COMMITTED_SELECTION_CONFIG, COMMITTED_CONFIG)) {
            String label = config.getFileName().toString().replace(".json", "");
            Run reported = run("odd-" + label, config, Optional.empty(), odd);
            Run plain = run("plain-" + label, config, Optional.empty());

            JsonNode listed = readJson(reported.statistics()).get("generatedNamesAlreadyPresent");
            assertNotNull(listed, "no generatedNamesAlreadyPresent in the statistics of " + label);
            assertEquals("[\"/src/test/java/com/acme/Odd_SplitTest.java\"]", listed.toString(), label);
            JsonNode none = readJson(plain.statistics()).get("generatedNamesAlreadyPresent");
            assertNotNull(none, "no generatedNamesAlreadyPresent in the statistics of " + label);
            assertEquals("[]", none.toString(), label);
            assertTrue(splitFileNames(plain).contains("CalcTest_SplitTest.java"), "The stage generated its files: " + label);
        }
    }

    @Test
    void aSelectionNeedsTheSplitAndTheTargetOfAssertions() throws IOException {
        for (String[] keys : new String[][]{{"statement", "assertion"}, {"assertion", "statement"}}) {
            Path config = tempDir.resolve("config-" + keys[0] + "-" + keys[1] + ".json");
            Files.writeString(config, configJson(keys[0], keys[1], true, 10));
            Path repo = tempDir.resolve("repo-" + keys[0] + "-" + keys[1]);
            Path output = tempDir.resolve("out-" + keys[0] + "-" + keys[1]);
            writeFixture(repo);
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                    OraclesDataset.generate(repo, Optional.empty(), config, output, PROJECT, noLibs().toString()));
            assertTrue(e.getMessage().contains("\"split\"") && e.getMessage().contains("\"target\""), e.getMessage());
        }
    }

    @Test
    void aSelectionIsRefusedWithTheStatementsAfterTheLastAssertionBeforeAnythingIsWritten() throws IOException {
        Path config = tempDir.resolve("config-keep.json");
        Files.writeString(config, configJson("assertion", "assertion", true, 10)
                .replace("\"keep-statements-after-last-assertion\":false", "\"keep-statements-after-last-assertion\":true"));
        Path repo = tempDir.resolve("repo-keep");
        Path output = tempDir.resolve("output-keep");
        writeFixture(repo);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                OraclesDataset.generate(repo, Optional.empty(), config, output, PROJECT, noLibs().toString()));

        assertTrue(e.getMessage().contains("\"keep-statements-after-last-assertion\""), e.getMessage());
        assertFalse(Files.exists(output), "Nothing written");
    }

    @Test
    void aSelectionIsRefusedInTheInferenceModeBeforeAnythingIsWritten() throws IOException {
        Path track = Files.writeString(tempDir.resolve("track.json"), "{\"track\":{}}");
        Path repo = tempDir.resolve("repo-track");
        Path output = tempDir.resolve("output-track");
        writeFixture(repo);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                OraclesDataset.generate(repo, Optional.of(track), COMMITTED_SELECTION_CONFIG, output, PROJECT, noLibs().toString()));

        assertTrue(e.getMessage().contains("repository track"), e.getMessage());
        assertFalse(Files.exists(output), "Nothing written");
    }

    @Test
    void theTwoCommittedConfigurationsAreEqualApartFromTheSelection() throws IOException {
        JsonNode plain = MAPPER.readTree(COMMITTED_CONFIG.toFile());
        com.fasterxml.jackson.databind.node.ObjectNode selecting = (com.fasterxml.jackson.databind.node.ObjectNode) MAPPER.readTree(COMMITTED_SELECTION_CONFIG.toFile());

        assertFalse(plain.has("selection"));
        assertTrue(selecting.has("selection"));
        selecting.remove("selection");
        assertEquals(plain, selecting);
    }

    @Test
    void aNewTestsFileWithoutASelectionIsRefused() throws IOException {
        Path newTests = Files.writeString(tempDir.resolve("new-tests.txt"), "com.acme.CalcTest#testMany\n");
        Path repo = tempDir.resolve("repo-refused");
        Path output = tempDir.resolve("output-refused");
        writeFixture(repo);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                OraclesDataset.generate(repo, Optional.empty(), COMMITTED_CONFIG, output, PROJECT, noLibs().toString(), Optional.of(newTests)));

        assertTrue(e.getMessage().contains("selection"), e.getMessage());
        assertTrue(e.getMessage().contains("new tests"), e.getMessage());
        assertFalse(Files.exists(output.resolve("raw-oracles-dataset-training/fixture")), "No dataset written");
        assertFalse(Files.exists(output.resolve("oracles-census")), "No census written");
    }

    @Test
    void theCommittedConfigurationHasTheSelectionOfTheSpecification() {
        OraclesDatasetConfig config = FilesUtils.readJSON(COMMITTED_SELECTION_CONFIG, OraclesDatasetConfig.class);

        assertNotNull(config.selection());
        assertEquals(20261211L, config.selection().seed());
        assertEquals(10, config.selection().maxRank());
        assertEquals("kinds-v1", config.selection().rules());
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------------------------

    /** Writes a configuration with a selection of the given max rank; the name keeps the files apart. */
    private Path config(String name, int maxRank) throws IOException {
        Path file = tempDir.resolve("config-" + name + ".json");
        Files.writeString(file, configJson("assertion", "assertion", true, maxRank));
        return file;
    }

    private static String configJson(String split, String target, boolean selection, int maxRank) {
        return "{\"split\":\"" + split + "\",\"try-catch-finally\":\"to-assert-throws\","
                + "\"assertion-lambda-blocks\":\"move-to-prefix\",\"statement\":\"keep\",\"condition\":\"keep\","
                + "\"assertion\":\"mask\",\"target\":\"" + target + "\",\"mask-placeholder\":\"<MASK_PLACEHOLDER>\","
                + "\"no-assertion-target-placeholder\":\"<NO_ASSERTION>\",\"integrate-auxiliary-methods\":true,"
                + "\"keep-statements-after-last-assertion\":false"
                + (selection ? ",\"selection\":{\"seed\":20261211,\"max-rank\":" + maxRank + ",\"rules\":\"kinds-v1\"}" : "")
                + "}";
    }

    private Path noLibs() throws IOException {
        return Files.createDirectories(tempDir.resolve("no-libs"));
    }

    /** Runs the stage on a fresh copy of the fixture. */
    private Run run(String name, Path config, Optional<Path> newTests) throws IOException {
        return run(name, config, newTests, repo -> {});
    }

    /** Writes more files in the fixture repository. */
    private interface ExtraFiles {
        void write(Path repo) throws IOException;
    }

    /** Runs the stage on a fresh copy of the fixture with more files. */
    private Run run(String name, Path config, Optional<Path> newTests, ExtraFiles extra) throws IOException {
        Path repo = tempDir.resolve("repo-" + name);
        Path output = tempDir.resolve("output-" + name);
        writeFixture(repo);
        extra.write(repo);
        OraclesDataset.generate(repo, Optional.empty(), config, output, PROJECT, noLibs().toString(), newTests);
        return new Run(repo, output);
    }

    /**
     * A test class whose datapoints cannot be built as a whole: its source class has no primary type (the file declares
     * another class), so that {@code processSplitTestClass} throws.
     */
    private static void writeFailingClass(Path repo) throws IOException {
        write(repo, "src/main/java/com/acme/Broken.java", """
                package com.acme;

                class SomethingElse {
                    int value() {
                        return 1;
                    }
                }
                """);
        write(repo, "src/test/java/com/acme/BrokenTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class BrokenTest {
                    @Test
                    public void testBroken() {
                        int x = 1;
                        assertEquals(1, x);
                        assertNotNull("x");
                    }
                }
                """);
    }

    private static void writeFixture(Path repo) throws IOException {
        write(repo, "src/main/java/com/acme/Calc.java", """
                package com.acme;

                public class Calc {
                    private int total;

                    public int add(int a, int b) {
                        return a + b;
                    }

                    public boolean isZero() {
                        return total == 0;
                    }

                    public int get() {
                        return total;
                    }

                    public void explode() {
                        throw new IllegalStateException("boom");
                    }
                }
                """);
        write(repo, "src/test/java/com/acme/CalcTest.java", """
                package com.acme;

                import java.util.List;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CalcTest {
                    @Test
                    public void testMany() {
                        Calc calc = new Calc();
                        assertEquals(1, calc.add(0, 1));
                        assertEquals(2, calc.add(0, 2));
                        assertEquals(3, calc.add(0, 3));
                        assertEquals(4, calc.add(0, 4));
                        assertEquals(5, calc.add(0, 5));
                        assertEquals(6, calc.add(0, 6));
                        assertEquals(7, calc.add(0, 7));
                        assertEquals(8, calc.add(0, 8));
                        assertEquals(9, calc.add(0, 9));
                        assertEquals(10, calc.add(0, 10));
                        assertEquals(11, calc.add(0, 11));
                        assertEquals(12, calc.add(0, 12));
                        assertTrue(calc.isZero());
                        assertTrue(calc.isZero());
                    }

                    @Test
                    public void testLoop() {
                        Calc calc = new Calc();
                        for (int i = 0; i < 3; i++) {
                            assertEquals(i, calc.add(i, 0));
                        }
                    }

                    @Test
                    public void testThrows() {
                        Calc calc = new Calc();
                        IllegalStateException e = assertThrows(IllegalStateException.class, () -> calc.explode());
                    }

                    @Test
                    public void testSwitch() {
                        Calc calc = new Calc();
                        int k = 1;
                        switch (k) {
                            case 1 -> assertEquals(1, calc.get());
                            default -> fail();
                        }
                    }

                    @Test
                    public void testLambda() {
                        Calc calc = new Calc();
                        List<Integer> values = List.of(1, 2);
                        values.forEach(v -> {
                            assertTrue(v > 0);
                        });
                    }
                }
                """);
        write(repo, "src/main/java/com/acme/Other.java", """
                package com.acme;

                public class Other {
                    public boolean ok() {
                        return true;
                    }
                }
                """);
        write(repo, "src/main/java/com/acme/Listener.java", """
                package com.acme;

                public interface Listener {
                    void onValue(int v);
                }
                """);
        write(repo, "src/main/java/com/acme/Shape.java", """
                package com.acme;

                public class Shape {
                    public int area() {
                        return 4;
                    }
                }
                """);
        // onValue overrides a method with a parameter: the split leaves it whole, a full run builds one datapoint for
        // its last assertion
        write(repo, "src/test/java/com/acme/ShapeTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class ShapeTest implements Listener {
                    @Override
                    public void onValue(int v) {
                        assertTrue(v > 0);
                        assertEquals(1, v);
                    }

                    @Test
                    public void testArea() {
                        Shape shape = new Shape();
                        assertEquals(4, shape.area());
                    }
                }
                """);
        write(repo, "src/test/java/com/acme/OtherTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class OtherTest {
                    @Test
                    public void testOk() {
                        Other other = new Other();
                        assertTrue(other.ok());
                    }
                }
                """);
    }

    private static void write(Path repo, String relativePath, String source) throws IOException {
        Path file = repo.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private static JsonNode readJson(Path file) throws IOException {
        assertTrue(Files.exists(file), "Expected file " + file);
        return MAPPER.readTree(file.toFile());
    }

    private static List<JsonNode> readCensus(Run run) throws IOException {
        assertTrue(Files.exists(run.census()), "Expected the census " + run.census());
        List<JsonNode> rows = new ArrayList<>();
        for (String line : Files.readAllLines(run.census())) {
            rows.add(MAPPER.readTree(line));
        }
        return rows;
    }

    /** The name of the datapoint of a row: {@code <class>#<test>_split_<index>}, or {@code <class>#<test>} for index -1. */
    private static String name(JsonNode row) {
        int index = row.get("index").asInt();
        return row.get("class").asText() + "#" + row.get("test").asText() + (index == -1 ? "" : "_split_" + index);
    }

    private static List<String> iterate(java.util.Iterator<String> names) {
        List<String> list = new ArrayList<>();
        names.forEachRemaining(list::add);
        return list;
    }

    private static Set<String> selectedNames(List<JsonNode> rows) {
        Set<String> names = new TreeSet<>();
        rows.stream().filter(row -> row.get("selected").asBoolean()).forEach(row -> names.add(name(row)));
        return names;
    }

    /** The datapoints of the dataset by name, {@code <class>#<test prefix identifier>}. */
    private static Map<String, JsonNode> datapoints(Run run) throws IOException {
        Map<String, JsonNode> datapoints = new LinkedHashMap<>();
        Path dataset = run.output().resolve("raw-oracles-dataset-training/fixture");
        List<Path> files;
        try (Stream<Path> list = Files.list(dataset)) {
            files = list.sorted().collect(Collectors.toList());
        }
        for (Path file : files) {
            for (JsonNode testClass : readJson(file)) {
                JsonNode clazz = testClass.get("testClass");
                String pkg = clazz.get("packageIdentifier").asText();
                String simple = clazz.get("identifier").asText().replace("_SplitTest", "");
                String qualified = pkg.isEmpty() ? simple : pkg + "." + simple;
                for (JsonNode datapoint : testClass.get("datapoints")) {
                    datapoints.put(qualified + "#" + datapoint.get("testPrefix").get("identifier").asText(), datapoint);
                }
            }
        }
        return datapoints;
    }

    /** The class records of the dataset by qualified name of the test class (the name of the split class without its suffix). */
    private static Map<String, JsonNode> testClasses(Run run) throws IOException {
        Map<String, JsonNode> testClasses = new LinkedHashMap<>();
        Path dataset = run.output().resolve("raw-oracles-dataset-training/fixture");
        List<Path> files;
        try (Stream<Path> list = Files.list(dataset)) {
            files = list.sorted().collect(Collectors.toList());
        }
        for (Path file : files) {
            for (JsonNode testClass : readJson(file)) {
                JsonNode clazz = testClass.get("testClass");
                String pkg = clazz.get("packageIdentifier").asText();
                String simple = clazz.get("identifier").asText().replace("_SplitTest", "");
                testClasses.put(pkg.isEmpty() ? simple : pkg + "." + simple, clazz);
            }
        }
        return testClasses;
    }

    /** The entries of the dataset (test class, focal class, datapoints) by qualified name of the test class, as {@link #testClasses}. */
    private static Map<String, JsonNode> entries(Run run) throws IOException {
        Map<String, JsonNode> entries = new LinkedHashMap<>();
        Path dataset = run.output().resolve("raw-oracles-dataset-training/fixture");
        List<Path> files;
        try (Stream<Path> list = Files.list(dataset)) {
            files = list.sorted().collect(Collectors.toList());
        }
        for (Path file : files) {
            for (JsonNode entry : readJson(file)) {
                JsonNode clazz = entry.get("testClass");
                String pkg = clazz.get("packageIdentifier").asText();
                String simple = clazz.get("identifier").asText().replace("_SplitTest", "");
                entries.put(pkg.isEmpty() ? simple : pkg + "." + simple, entry);
            }
        }
        return entries;
    }

    private static Set<String> datapointNames(Run run) throws IOException {
        return new TreeSet<>(new LinkedHashSet<>(datapoints(run).keySet()));
    }

    /** The names of the split test class files generated in the repository. */
    private static Set<String> splitFileNames(Run run) throws IOException {
        try (Stream<Path> files = Files.walk(run.repo())) {
            return files.map(file -> file.getFileName().toString()).filter(name -> name.endsWith("_SplitTest.java"))
                    .collect(Collectors.toSet());
        }
    }
}
