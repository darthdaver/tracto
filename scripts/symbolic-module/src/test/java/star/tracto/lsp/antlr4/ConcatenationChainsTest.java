package star.tracto.lsp.antlr4;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import star.tracto.data.enums.JUnitAssertionType;

import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The candidate Java tokens after a long chain of {@code +} (a JSON document written as a concatenation of dozens of
 * string literals). The time the grammar takes to collect the candidates doubles with every operand of a chain
 * anywhere in the partial oracle: in the large run of December 2026 a step took 10 s after 21 operators, 84 s after
 * 23, and reached the limit of 600 s (the oracle is then dropped) after 27, on that machine. The candidates do not
 * depend on the length of the chain, so a chain longer than {@link Antlr4Utils#MAX_CONCATENATION_OPERANDS} operands is
 * cut to its last operands before the grammar is asked.
 */
class ConcatenationChainsTest {

    /** {@code a<first>+...+a<last>}. */
    private static String operands(int first, int last) {
        return IntStream.rangeClosed(first, last).mapToObj(i -> "a" + i).collect(Collectors.joining("+"));
    }

    /** A chain like the ones of the run: string literals, constants and calls. */
    private static String jsonChain(int operands) {
        return IntStream.range(0, operands)
                .mapToObj(i -> i % 3 == 0 ? "\"{ \\\"k\\\" : (1+2), \"" : i % 3 == 1 ? "NEW_LINE" : "entry.id()")
                .collect(Collectors.joining("+"));
    }

    @Test
    void aChainUpToTheLimitIsKeptAsItIs() {
        for (String snippet : List.of("assertEquals(x,a+b", "assertEquals(x," + operands(1, 8), "assertEquals(" + operands(1, 8) + ",actual.",
                "assertTrue(a", "fail(")) {
            assertEquals(snippet, Antlr4Utils.reduceConcatenations(snippet));
        }
    }

    @Test
    void aLongChainKeepsItsLastOperands() {
        assertEquals("assertEquals(x," + operands(5, 12), Antlr4Utils.reduceConcatenations("assertEquals(x," + operands(1, 12)));
        // The operand being written, and the operator before the next one
        assertEquals("assertEquals(x," + operands(5, 12) + ".", Antlr4Utils.reduceConcatenations("assertEquals(x," + operands(1, 12) + "."));
        assertEquals("assertEquals(x," + operands(5, 12) + ".get(0", Antlr4Utils.reduceConcatenations("assertEquals(x," + operands(1, 12) + ".get(0"));
        assertEquals("assertEquals(x," + operands(6, 12) + "+", Antlr4Utils.reduceConcatenations("assertEquals(x," + operands(1, 12) + "+"));
        // A chain that is complete, in an argument before the one being written, and within a call
        assertEquals("assertEquals(" + operands(5, 12) + ",actual.", Antlr4Utils.reduceConcatenations("assertEquals(" + operands(1, 12) + ",actual."));
        assertEquals("assertThat(json,is(" + operands(13, 20) + "))", Antlr4Utils.reduceConcatenations("assertThat(json,is(" + operands(1, 20) + "))"));
        // A cast belongs to its operand
        assertEquals("assertEquals(x," + operands(5, 12), Antlr4Utils.reduceConcatenations("assertEquals(x,(String)" + operands(1, 12)));
        // Each chain on its own
        assertEquals("assertEquals(" + operands(3, 10) + ",f(" + operands(2, 9), Antlr4Utils.reduceConcatenations("assertEquals(" + operands(1, 10) + ",f(" + operands(1, 9)));
    }

    @Test
    void theOperandsAreWholeExpressions() {
        // A `+` within a string, a character or the arguments of a call is not an operator of the chain
        String operand = "\"a+b, (c\"+'+'+f(x+y,z)+g[i+1]";
        String chain = IntStream.range(0, 5).mapToObj(i -> operand).collect(Collectors.joining("+"));
        // 20 operands (four per group): the last eight stay
        assertEquals("assertEquals(x," + operand + "+" + operand, Antlr4Utils.reduceConcatenations("assertEquals(x," + chain));
    }

    @Test
    void aChainWithAnythingElseThanOperandsAndPlusIsKeptAsItIs() {
        for (String snippet : List.of(
                "assertEquals(x," + operands(1, 6) + "-" + operands(7, 12),
                "assertEquals(x," + operands(1, 6) + "*" + operands(7, 12),
                "assertTrue(" + operands(1, 6) + "==" + operands(7, 12),
                "assertTrue(c?" + operands(1, 12),
                "assertEquals(x,list.map(v->" + operands(1, 12),
                "assertEquals(x," + operands(1, 6) + "+ +" + operands(7, 12),
                "assertEquals(x,-" + operands(1, 12))) {
            assertEquals(snippet, Antlr4Utils.reduceConcatenations(snippet));
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "ASSERT_EQUALS|assertEquals(x,|",
            "ASSERT_EQUALS|assertEquals(x,|+",
            "ASSERT_EQUALS|assertEquals(x,|+b.",
            "ASSERT_EQUALS|assertEquals(x,|+b.c(",
            "ASSERT_EQUALS|assertEquals(x,|+b.c(d)",
            "ASSERT_EQUALS|assertEquals(x,|+\"s\"",
            "ASSERT_EQUALS|assertEquals(x,|)",
            "ASSERT_EQUALS|assertEquals(|,",
            "ASSERT_EQUALS|assertEquals(|,actual.get(",
            "ASSERT_THAT|assertThat(json,is(|",
            "ASSERT_THAT|assertThat(json,is(|)",
            "ASSERT_THAT|assertThat(json,is(|))",
            "ASSERT_TRUE|assertTrue(f(|+b[0]",
            "ASSERT_NULL|assertNull(value,|",
    })
    void theCandidatesAfterTheCutChainAreThoseAfterTheWholeChain(JUnitAssertionType type, String head, String tail) throws Exception {
        // Lengths the grammar still answers in a moment with the whole chain
        for (int operands = Antlr4Utils.MAX_CONCATENATION_OPERANDS + 1; operands <= Antlr4Utils.MAX_CONCATENATION_OPERANDS + 4; operands++) {
            String whole = head + jsonChain(operands) + (tail == null ? "" : tail);
            String cut = Antlr4Utils.reduceConcatenations(whole);
            assertFalse(whole.equals(cut), "not cut: " + whole);
            assertEquals(new TreeSet<>(Antlr4Utils.collectCandidates(type, whole, 120)), new TreeSet<>(Antlr4Utils.collectCandidates(type, cut, 120)),
                    "candidates after " + whole);
        }
    }

    @Test
    void aChainOfFortyOperandsIsAnsweredAtOnceWithTheCandidatesOfAShortChain() throws Exception {
        // Forty operands: the whole chain would take the grammar days
        assertEquals(new TreeSet<>(Antlr4Utils.parseSnippet(JUnitAssertionType.ASSERT_THAT, "assertThat(json,is(" + jsonChain(3) + "+entry.", 20)),
                new TreeSet<>(Antlr4Utils.parseSnippet(JUnitAssertionType.ASSERT_THAT, "assertThat(json,is(" + jsonChain(42) + "+entry.", 20)));
    }
}
