package star.tracto.data.records;
import com.fasterxml.jackson.annotation.JsonProperty;
import star.tracto.data.enums.*;

/**
 * The record class maps a JSON object representing the configuration choices
 * for the oracles dataset into a Java object.
 */
public record OraclesDatasetConfig(
        /* The split strategy: statement or assertion. */
        @JsonProperty("split") SplitStrategyType splitStrategy,
        /* The try-catch-finally strategy: keep-try-catch or to-assert-throws. Required. */
        @JsonProperty("try-catch-finally") TryCatchFinallyStrategyType tryCatchFinallyStrategy,
        /* The strategy for the lambda blocks of assertThrows, assertThrowsExactly and assertDoesNotThrow: move-to-prefix
           or skip. Required. */
        @JsonProperty("assertion-lambda-blocks") AssertionLambdaBlocksStrategyType assertionLambdaBlocksStrategy,
        /* The statement strategy: keep, mask, or remove. */
        @JsonProperty("statement") StatementStrategyType statementStrategy,
        /* The condition strategy: keep, mask, or remove. */
        @JsonProperty("condition") AssertionStrategyType conditionStrategy,
        /* The assertion strategy for the oracles dataset: keep, mask, or remove. */
        @JsonProperty("assertion") AssertionStrategyType assertionStrategy,
        /* The target of the dataset: statement or assertion. */
        @JsonProperty("target") TargetStrategyType targetStrategy,
        /* The mask label in case the assertion strategy is set to mask. Can be null */
        @JsonProperty("mask-placeholder") String mask,
        /* The no-assertion target in case the split strategy is set to statement. Can be null */
        @JsonProperty("no-assertion-target-placeholder") String noAssertionTarget,
        /* Boolean flag for the integration of the statements of auxiliary methods called within the test cases */
        @JsonProperty("integrate-auxiliary-methods") boolean integrateAuxiliaryMethods,
        /* Boolean flag for the integration of the statements after the last assertion */
        @JsonProperty("keep-statements-after-last-assertion") boolean keepStatementsAfterLastAssertion,
        /* Policy to assert that the number of split test cases is equal to the number of assertions found in the original test case */
        @JsonProperty("num-assertions-match") NumAssertionsMatchStrategyType numAssertionsMatchStrategy,
        /* The selection of the assertions to split (ranking within groups). Optional: null when the key is absent */
        @JsonProperty("selection") SelectionConfig selection
) {
    public OraclesDatasetConfig {
        if (tryCatchFinallyStrategy == null) {
            throw new IllegalArgumentException("Missing key \"try-catch-finally\" in the configuration of the oracles dataset (values: \"keep-try-catch\", \"to-assert-throws\").");
        }
        if (assertionLambdaBlocksStrategy == null) {
            throw new IllegalArgumentException("Missing key \"assertion-lambda-blocks\" in the configuration of the oracles dataset (values: \"move-to-prefix\", \"skip\").");
        }
    }
}
