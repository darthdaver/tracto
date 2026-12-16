package star.tracto.preprocessing;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MappingIterator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import star.tracto.preprocessing.components.OracleDatapoint;
import star.tracto.preprocessing.components.TestClazzDatapoints;
import star.tracto.preprocessing.utils.TokensUtils;
import star.tracto.utils.FilesUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end test of the check of the tokens stage on the first token of a target (design item 26): a target whose first
 * token is not the name of a JUnit assertion gets the message "Assertion do not start with JUnit api" and no tokens
 * datapoint, in the dataset (without a selection the oracles stage still writes such a target) and at inference (a
 * partial oracle of the model); a JUnit assertion written with its package gets its tokens datapoint. The census and the
 * two checks judge the first token with one function ({@code TestUtils.startsWithJUnitAssertion}).
 */
class NotAJUnitAssertionTokensTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MESSAGE = "Assertion do not start with JUnit api (do not implemented yet): ";

    @TempDir
    Path tempDir;

    private TokensFixture fixture;

    @BeforeEach
    void setUp() throws IOException {
        fixture = new TokensFixture(tempDir);
        fixture.write("src/main/java/com/acme/Counter.java", """
                package com.acme;

                public class Counter {
                    public int value() {
                        return 3;
                    }
                }
                """);
        fixture.write("src/test/java/com/acme/CounterTest.java", """
                package com.acme;

                import org.junit.jupiter.api.Test;

                public class CounterTest {
                    @Test
                    public void testValue() {
                        Counter counter = new Counter();
                        assert counter.value() == 3;
                        org.junit.jupiter.api.Assertions.assertEquals(3, counter.value());
                    }
                }
                """);
    }

    /**
     * The message is the one of before design item 26 (with the text of the exception of
     * {@code JUnitAssertionType.fromString}); before it, the qualified JUnit assertion was refused as well (its target
     * was {@code org.junit.jupiter.api.assertEquals(…)}).
     */
    @Test
    void aTargetThatIsNotAJUnitAssertionGetsTheMessageAndNoTokensDatapoint() throws IOException {
        fixture.generate();

        assertEquals(Map.of("testValue_split_0",
                        List.of(MESSAGE + "assert counter.value() == 3; - No constant with assertionMethodName assert found")),
                fixture.messages("Assertion do not start"));
        Map<String, JsonNode> datapoints = fixture.tokensDatapoints();
        assertEquals(Set.of("testValue_split_1"), datapoints.keySet());
        assertEquals("assertEquals(3, counter.value());", datapoints.get("testValue_split_1").get("target").asText());
        assertEquals(Map.of(), fixture.unexpectedTokens());
    }

    /**
     * A target without any token (the empty string: the oracles stage writes none, so the test gives it to the tokens
     * stage directly): the check lets the {@code IndexOutOfBoundsException} of the first token go to the catch of the
     * datapoint, as the check before design item 26 did ({@code tokens.get(0)}). The message of that exception is the
     * error of the target, without the message "Assertion do not start with JUnit api"; no datapoint is written.
     */
    @Test
    void aTargetWithoutTokenGetsTheErrorOfTheFirstTokenAndNoDatapoint() throws IOException {
        fixture.generate();
        TestClazzDatapoints<OracleDatapoint> testClass = oraclesTestClass("CounterTest_SplitTest");
        OracleDatapoint datapoint = testClass.datapoints().stream()
                .filter(d -> d.testPrefix().identifier().equals("testValue_split_1")).findFirst().orElseThrow();
        OracleDatapoint withoutToken = new OracleDatapoint(datapoint.testPrefix(), "", datapoint.assignment());

        var result = TokensUtils.generateTokenSteps(fixture.repoRoot(),
                new TestClazzDatapoints<>(testClass.junitVersion(), testClass.testClass(), testClass.focalClass(), List.of(withoutToken)));

        assertEquals(List.of(), result.getValue0().datapoints());
        assertEquals(Map.of("", List.of("Index 0 out of bounds for length 0"), "targetFound", List.of(), "targetMissing", List.of()),
                result.getValue1().get("testValue_split_1"));
        assertEquals(Set.of("testValue_split_1"), result.getValue1().keySet());
    }

    /** At inference: a first token of the model that is not a JUnit assertion ends the oracle with the message. */
    @Test
    void aPartialOracleThatIsNotAJUnitAssertionEndsTheInferenceWithTheMessage() throws Exception {
        fixture.generate();
        TestClazzDatapoints<OracleDatapoint> testClass = oraclesTestClass("CounterTest_SplitTest");
        OracleDatapoint datapoint = testClass.datapoints().stream()
                .filter(d -> d.testPrefix().identifier().equals("testValue_split_1")).findFirst().orElseThrow();
        Path nextTokenPath = Files.createDirectories(tempDir.resolve("next-token"));
        // The model answers "this" to the first step, then ";"
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = (requests.getAndIncrement() == 0 ? "this" : ";").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var result = TokensUtils.generateInference(fixture.repoRoot(), nextTokenPath,
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/",
                    new TestClazzDatapoints<>(testClass.junitVersion(), testClass.testClass(), testClass.focalClass(), List.of(datapoint)));

            String target = "CounterTest_SplitTest-testValue_split_1-0::inference";
            String message = MESSAGE + target + " - No constant with assertionMethodName this found";
            assertEquals(1, result.getValue0().size());
            List<String> row = result.getValue0().get(0);
            assertEquals(11, row.size(), row.toString());
            assertEquals(List.of("this", "ERROR"), row.subList(7, 9), row.toString());
            assertEquals(message, row.get(10));
            assertEquals(List.of(message), result.getValue1().get("testValue_split_1").get(target));
            assertEquals(1, requests.get());
        } finally {
            server.stop(0);
        }
    }

    /** The test class record of the oracles dataset with the given identifier. */
    private TestClazzDatapoints<OracleDatapoint> oraclesTestClass(String identifier) throws IOException {
        JavaType type = MAPPER.getTypeFactory().constructParametricType(TestClazzDatapoints.class, OracleDatapoint.class);
        List<Path> files;
        try (Stream<Path> listing = Files.list(fixture.outputPath().resolve("raw-oracles-dataset-training/fixture"))) {
            files = listing.sorted().toList();
        }
        for (Path file : files) {
            try (MappingIterator<TestClazzDatapoints<OracleDatapoint>> it = FilesUtils.readJSONArray(file, type)) {
                while (it.hasNextValue()) {
                    TestClazzDatapoints<OracleDatapoint> testClass = it.nextValue();
                    if (testClass.testClass().identifier().equals(identifier)) {
                        return testClass;
                    }
                }
            }
        }
        throw new AssertionError("no test class " + identifier + " in the oracles dataset");
    }
}
