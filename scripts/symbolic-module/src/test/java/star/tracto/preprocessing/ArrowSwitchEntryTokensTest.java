package star.tracto.preprocessing;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end test of a test case with an assertion that is the body of an arrow switch entry
 * ({@code case 1 -> assertEquals(1, x);}). In the large run of December 2026 the class of the split test prefixes of
 * such a test class could not be parsed again (an arrow entry without a body: its file held only {@code ???}), and the
 * tokens stage of the whole repository stopped on it (incus-spawn, mateclaw, floci-gcp).
 */
class ArrowSwitchEntryTokensTest {

    @TempDir
    Path tempDir;

    private TokensFixture fixture;

    @BeforeEach
    void setUp() throws IOException {
        fixture = new TokensFixture(tempDir);
        fixture.write("src/main/java/com/acme/Counter.java", """
                package com.acme;

                public class Counter {
                    private int value;

                    public void add(int amount) {
                        value += amount;
                    }

                    public int value() {
                        return value;
                    }
                }
                """);
        fixture.write("src/main/java/com/acme/Gauge.java", """
                package com.acme;

                public class Gauge {
                    public int level() {
                        return 3;
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/CounterTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class CounterTest {
                    @Test
                    public void testArrow() {
                        Counter counter = new Counter();
                        counter.add(1);
                        switch (counter.value()) {
                            case 1 -> assertEquals(1, counter.value());
                            default -> fail("unexpected");
                        }
                        assertNotNull(counter);
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/GaugeTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.*;

                public class GaugeTest {
                    @Test
                    public void testLevel() {
                        Gauge gauge = new Gauge();
                        assertEquals(3, gauge.level());
                    }
                }
                """);
    }

    @Test
    void theTargetsInTheArrowSwitchEntriesHaveTokensDatapointsWithTheVariablesInScope() throws IOException {
        fixture.generate();

        Map<String, JsonNode> datapoints = fixture.tokensDatapoints();
        assertEquals(Set.of("testArrow_split_0", "testArrow_split_1", "testArrow_split_2", "testLevel_split_0"), datapoints.keySet());
        assertEquals(Map.of(), fixture.unexpectedTokens());
        // The position of the target is found in its arrow entry: the variable declared before the switch is in scope
        assertTrue(TokensFixture.candidatesAfter(datapoints.get("testArrow_split_0"), "assertEquals(1,").contains("counter"));
    }

    @Test
    void aTestClassWhoseSplitTestPrefixesCannotBeParsedIsSkippedWithoutStoppingTheTokensStage() throws IOException {
        fixture.generateOracles();
        // What the oracles stage of the large run left for such a class: the print of an unparsable compilation unit
        fixture.write("src/test/java/com/acme/CounterTestSTARSplitTestPrefix.java", "???\n");

        assertDoesNotThrow(() -> fixture.generateTokens());

        assertEquals(Set.of("testLevel_split_0"), fixture.tokensDatapoints().keySet());
    }
}
