package star.tracto.preprocessing;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static star.tracto.preprocessing.TokensFixture.candidatesAfter;
import static star.tracto.preprocessing.TokensFixture.targetAfter;

/**
 * End-to-end test of a project whose classes are declared without a {@code package} (the default package), design item
 * A3 of the JavaParser corrections: the oracles stage processes the test class and the tokens stage builds the token
 * steps of its datapoints, a field whose type is a class of the default package with its record (the empty package,
 * the name of the class). Before, the record of such a class took its package as its qualified name up to the last
 * dot, which the name does not have ({@code substring(0, -1)}): the test class failed as a whole in the oracles stage.
 */
class DefaultPackageTokensTest {

    @TempDir
    Path tempDir;

    @Test
    void theTokenStepsOfAProjectWithoutPackagesAreBuilt() throws IOException {
        TokensFixture fixture = new TokensFixture(tempDir);
        fixture.write("src/main/java/Part.java", """
                public class Part {
                    public int size() {
                        return 1;
                    }
                }
                """);
        fixture.write("src/main/java/Counter.java", """
                public class Counter {
                    public Part part = new Part();

                    public int value() {
                        return 3;
                    }
                }
                """);
        fixture.write("src/test/java/CounterTest.java", """
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CounterTest {
                    @Test
                    public void testValue() {
                        Counter counter = new Counter();
                        assertEquals(3, counter.value());
                    }

                    @Test
                    public void testPart() {
                        Counter counter = new Counter();
                        assertNotNull(counter.part);
                    }
                }
                """);

        fixture.generate();

        assertEquals(Map.of(), fixture.unexpectedTokens());
        Map<String, JsonNode> datapoints = fixture.tokensDatapoints();
        assertEquals(Set.of("testValue_split_0", "testPart_split_0"), datapoints.keySet());
        JsonNode value = datapoints.get("testValue_split_0");
        JsonNode part = datapoints.get("testPart_split_0");
        assertTrue(candidatesAfter(value, "assertEquals(3,counter.").containsAll(List.of("value", "part")),
                candidatesAfter(value, "assertEquals(3,counter.").toString());
        assertEquals("IDENTIFIER:value", targetAfter(value, "assertEquals(3,counter."));
        assertEquals("IDENTIFIER:part", targetAfter(part, "assertNotNull(counter."));
        // The field part has its record, with the record of its class Part; every record of a class of the project
        // has the empty package
        List<String> fieldRecords = new ArrayList<>();
        Set<String> classRecords = new TreeSet<>();
        for (JsonNode datapoint : List.of(value, part)) {
            for (JsonNode step : datapoint.get("tokenSteps")) {
                for (JsonNode contextualInfo : step.get("contextualInfos")) {
                    for (JsonNode field : contextualInfo.path("fields")) {
                        fieldRecords.add(field.get("fullSignature").asText() + " of " + record(field.get("clazz")));
                        classRecords.add(record(field.get("clazz")));
                    }
                    for (String list : List.of("currentClasses", "returnClasses")) {
                        contextualInfo.path(list).forEach(clazz -> classRecords.add(record(clazz)));
                    }
                }
            }
        }
        assertTrue(fieldRecords.contains("public Part part = new Part(); of \"\".Part"), fieldRecords.toString());
        for (String record : classRecords) {
            if (PROJECT_CLASSES.stream().anyMatch(record::endsWith)) {
                assertTrue(record.startsWith("\"\"."), classRecords.toString());
            }
        }
    }

    /** The classes of the project, and the classes the stages generate from its test class. */
    private static final List<String> PROJECT_CLASSES = List.of(".Part", ".Counter", ".CounterTest", ".CounterTest_NormalizedTest",
            ".CounterTest_SplitTest", ".CounterTest_SplitTestPrefix");

    /** The package and the name of a class record, the package in quotes: {@code "".Part}. */
    private static String record(JsonNode clazz) {
        return "\"" + clazz.get("packageIdentifier").asText() + "\"." + clazz.get("identifier").asText();
    }
}
