# Oracles dataset configuration

This document describes the configuration file of the oracles dataset generation: what each key means, which values
it accepts, where the code reads it, and its current status.

**File:** `src/main/resources/dataset/oracles-dataset_config.json`
**Loaded into:** the record `star.tracto.data.records.OraclesDatasetConfig` (via Jackson, `FilesUtils.readJSON`)
**Passed by:** `bash/oracles-dataset.sh`, as the 7th argument of the jar (`oracles <id> <repo> <output> <base> <java> <config>`)
**Second committed file:** `src/main/resources/dataset/oracles-dataset_config-selection.json`, the same keys plus
`selection` (below); a test checks that the two files differ only by that key.

Last reviewed: 2026-11-02, on branch `22-test-processing-refactoring` (the `try-catch-finally` key was redefined in Step 9,
the `assertion-lambda-blocks` key was added in Step 19). The optional `selection` key was added on 2026-12-11.

## How the file is loaded

Verified by loading test files with the real loader:

| Situation | Result |
|-----------|--------|
| Unknown or misspelled key (e.g. `"assert-throws"`) | **Error** at startup (`UnrecognizedPropertyException`, listing the valid keys) |
| Invalid value (e.g. `"split": "assertions"`) | **Error** at startup (`IllegalArgumentException: Unknown value: assertions`) |
| Missing key | **No error.** The value becomes `null` (enums and strings) or `false` (the two booleans). What `null` means depends on the key (see the table below): usually it silently selects one of the branches. |

Values are case-sensitive and lower case (`"assertion"`, not `"ASSERTION"`).

## Current committed configuration

```json
{
  "split": "assertion",
  "try-catch-finally": "to-assert-throws",
  "assertion-lambda-blocks": "move-to-prefix",
  "statement": "keep",
  "condition": "keep",
  "assertion": "mask",
  "target": "assertion",
  "mask-placeholder": "<MASK_PLACEHOLDER>",
  "no-assertion-target-placeholder": "<NO_ASSERTION>",
  "integrate-auxiliary-methods": true,
  "keep-statements-after-last-assertion": false
}
```

The file changed on 2026-10-26 (Step 9: `try-catch-finally` from `standard` to `to-assert-throws`) and on 2026-11-02
(Step 19: `assertion-lambda-blocks` added). One key is missing: `num-assertions-match` (→ `null`, the check is
disabled). The key `assertThrows` was removed in Step 10.

## Summary of the keys

| Key | Values | Default when missing | Status |
|-----|--------|----------------------|--------|
| `split` | `assertion`, `statement` | `null` → the splitter creates no split points, so no datapoints | Used |
| `target` | `assertion`, `statement` | `null` → every target is the `no-assertion-target-placeholder` | Used |
| `assertion` | `keep`, `mask`, `remove` | `null` → behaves as `remove` | Used |
| `statement` | `keep`, `mask`, `remove` | `null` → behaves as `remove` | Used only with `split = statement` and `target = statement` |
| `assertThrows` | — | — | **Removed** in Step 10 (see below): a configuration containing it is rejected |
| `integrate-auxiliary-methods` | `true`, `false` | `false` | Used |
| `keep-statements-after-last-assertion` | `true`, `false` | `false` | Used |
| `num-assertions-match` | `strict`, `loose` | `null` → no check | Used |
| `mask-placeholder` | any string | `null` | Used (with `mask`) |
| `no-assertion-target-placeholder` | any string | `null` | Used |
| `try-catch-finally` | `to-assert-throws`, `keep-try-catch` | **error** at startup (required since Step 9) | Used |
| `assertion-lambda-blocks` | `move-to-prefix`, `skip` | **error** at startup (required since Step 19) | Used |
| `condition` | `keep`, `mask`, `remove` | `null` | **Never used** (not implemented) |
| `selection` | `{"seed": …, "max-rank": …, "rules": "kinds-v1"}` | no selection: every assertion is split, as before | Used (since 2026-12-11) |

## How a datapoint is built

To understand the keys, it helps to know the three phases of `OraclesDataset.generate`:

1. **Normalization** (`TestUtils.normalizeTest`): rewrites each test case. Local variables get unique names,
   auxiliary methods are inlined (if `integrate-auxiliary-methods` is `true`), and the try/catch/fail pattern is
   converted into `assertThrows`.
2. **Splitting** (`TestUtils.splitTest`): each normalized test case is split into several *split test cases*, each one
   ending at a split point (an assertion, or every statement, depending on `split`).
3. **Datapoints** (`TestUtils.processSplitTestClass`): for each split test case, the last statement (or assertion)
   becomes the **target** (what the model must generate), and the rest becomes the **test prefix** (the model input),
   together with contextual information about the test class, the focal class and the invoked methods.

**Line endings** (since 2026-12-16, design items A1 and A2 of `docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md`).
Every class the oracles stage generates (the normalized, split and prefix classes, in the repository and under
`test-normalize`/`test-split`, and the reports) is written with LF line endings whatever the line endings of its
source (`FilesUtils.writeJavaFile` passes the printed text through `JavaParserUtils.withoutCarriageReturns`), where
before it had the line endings JavaParser detected in the text it read, which for a CRLF source depended on where its
reads fell in the text. On the macOS and Linux machines of the runs no text of a datapoint or of a record holds a
carriage return: the Javadoc, the one text taken raw from a source, is taken with LF line endings (before, the Javadoc
of a CRLF source kept its CR), every other text is printed by the module with the default line ending of JavaParser's
printer, the line separator of the platform (LF there, CRLF on Windows), and `tools/gen/cr_check.py` counts the
carriage returns of the generated files and of the datasets of a run.

**Which methods of a test class are test cases** (`TestUtils.distributeMethods` and `TestUtils.isTestCase`). The three
phases sort the methods of the test class into three lists, which are also the three lists of the class record
(`testCases`, `setupTearDownMethods`, `auxiliaryMethods`), asking in this order: a method with a test annotation
(`@Test`, `@ParameterizedTest`, `@RepeatedTest`, `@TestFactory`, `@TestTemplate`) and a body is a test case, whatever
its other annotations; a method with one of the eight life-cycle annotations (`@Before`, `@BeforeEach`, `@BeforeAll`,
`@BeforeClass`, `@After`, `@AfterEach`, `@AfterAll`, `@AfterClass`: `JUnitAnnotationType.isLifecycleAnnotation`) is a
set-up or tear-down method, whatever its other annotations, its name and its body; a method with `@Override` and a body
is a test case (it overrides a test case of the superclass without its own test annotation) when its name holds `test`
or it has an assertion, and an auxiliary method otherwise, whatever its other annotations (`@Tag`, `@DisplayName`,
`@Disabled`, …: an `@Override @Disabled` test case is an ignored test case); a method with another JUnit annotation that
is not a test annotation (`@Disabled`, `@Tag`, …, without `@Override`) is a set-up or tear-down method; every other
method is an auxiliary method. Since 2026-12-16 (design item 28) the life-cycle annotations are asked before
`@Override`: before, a method like druid's `RunAllFullyWidgetTest.tearDown()` (`@AfterEach @Override`, with assertions)
was a test case, split and listed by the census. The other JUnit annotations are asked after `@Override`, as before, so
an overriding test case with one of them is classified as before. Only the test cases are
normalized, split and listed by the census; the tokens stage leaves them out of the candidates and of the context of
their own class (`TestClassScope.isTestMethodOfTestClass` asks `isTestCase`), while a set-up or tear-down method is
offered and described, without its body when it holds an assertion (below).

**What a datapoint shows of its own test class** (design item 25, since 2026-12-15; with or without a selection). The
record of a method or constructor of the test class is written **without its body and without its Javadoc**
(`"body": null`, `"javadoc": ""`, as the records of library methods already are; every other field as before) when it
is a test method of the class (a test case, its split copies, the stub the split leaves for an overriding test case:
`TestClassScope.isTestMethodOfTestClass`) or when it holds an assertion (a call named like a JUnit assertion, `fail`
included, or an `assert` statement, anywhere inside it, lambdas and anonymous classes included:
`TestClassScope.holdsAssertion`). In the class record, every record of `testCases` is written so; a record of
`setupTearDownMethods` or `auxiliaryMethods` when that rule applies (a helper or a set-up method with an assertion, a
test whose test annotation is commented out, the stub of the split, which is then a record with `@Override`, `void`,
no parameter and no body). In the `invokedMethods` of a test prefix, the rule applies to a method or constructor
declared in a form of the test class (original, normalized, split or prefix class, in the package of the test class)
or in a type nested in it at any depth (`TestClassScope.isOfTestClass`); it is judged on the split class before the
targets are removed from it, and applied after the removal of the duplicates (the records and their order are those
of before). Helpers and set-up methods without assertion are written in full.

The token steps (the tokens dataset, and inference) follow the same rule in their contextual information: the record
of a method or constructor declared in a form of the test class or in a type nested in it is written without body and
Javadoc by the same predicate (`TestClassScope.bodyIsHidden`) in `invokedMethods`, in `invokedConstructors` and in the
`methods` and `constructors` of the class records of `currentClasses`, `returnClasses` and `fields[].clazz`; a callable
of the test class whose declaration cannot be read is written without body. The test methods of the class are left out
of the context and of the candidates altogether (item 15); in a type nested in the test class only its methods with a
test annotation are (a `@Test` of a `@Nested` class); its other methods stay, without body when they hold an assertion.

So a datapoint shows no body of a method of its own test class (or of a type nested in it) that is a test method or
holds an assertion, in particular not the helper an oracle was copied from by the normalization. What this does **not**
cover:

- the initializers of the fields: the `fields` records of a class record write each field with its initializer
  (`declarator`), and so do those of the context; none is hidden (on the corpus none holds an assertion; the check tool
  counts them, `tools/gen/candidates_check.py`, a note);
- the methods of an ancestor of the test class or of another test class: they are context like the methods of any
  other class, with their bodies, assertions included (the normalization copies no oracle from them);
- a text that is only in a method of another class (JUnit's own code, a utility class, a base class: texts like
  `assertEquals(expected, actual)`).

A test case the split leaves whole (`@Override` only, with parameters or a returned value) is excluded by the census
(`"excluded": "test-case-left-whole"`, design item 22): with a selection no datapoint is built for it. A full run
without a selection still builds its datapoint, as before.

How it is checked on one folder, without an earlier output: `tools/gen/candidates_check.py` (a folder compared with
itself) fails on a class record that shows a body of `testCases` or a body with an assertion
(`classRecordBodyWithAssertion`) and on a datapoint that shows, in its test prefix or its token steps, a body that
holds an assertion for a method that its class record has without body (`ownHiddenBodyShown`);
`tools/gen/selection_check.py`, line `origins`, fails when the helper of a selected oracle (`inlinedFrom`) is not a
record of the class record without body. What these checks do not see: a method that the split leaves whole, has
`test` in its name and holds no assertion is listed in `testCases` without body and is rightly described with its body
in the token steps, so a shown body without assertion is not counted (a test method shown is caught by the older
guard `ownTestMethodRecords`); the records the tool compares with are those of the three lists of the class record,
so a constructor of the test class and a method of a type nested in it, which the module also writes without body
when they hold an assertion, are not matched by `ownHiddenBodyShown`; and the number of field declarators with an
assertion that the tool prints for the datapoints counts the local variables of the test prefix too
(`E e = assertThrows(…)`), not only fields.

## Keys in detail

### `split`: where test cases are split

Read in `TestCaseSplitter.split` (since Step 10) and `TestUtils.processSplitTestClass`.

| Value | Meaning |
|-------|---------|
| `assertion` | A split test case ends at every assertion. A test case with *n* assertions produces *n* split test cases. The target is the last assertion of each split test case. |
| `statement` | A split test case ends at every statement. The target is the last statement of each split test case. |

Example with `split = assertion`, for a test case `a(); assertX(); b(); assertY();`:
split 0 = `a(); assertX();`, split 1 = `a(); assertX(); b(); assertY();`.

### `target`: what the model must generate

Read in `TestUtils.processSplitTestClass` and `processInvokedMethods`.

| Value | Meaning |
|-------|---------|
| `assertion` | The target is the assertion (with the `Assert.` / `Assertions.` qualifiers removed, with their package for `org.junit.Assert.` and `org.junit.jupiter.api.Assertions.`, and `MatcherAssert.` before the `assertThat` of Hamcrest, Step 30; printed without comments, on one line). With `split = statement`, a split test case whose last statement is not an assertion gets the target `no-assertion-target-placeholder`: the model must learn *whether* an assertion goes here. |
| `statement` | The target is the last statement, whatever it is (qualifiers are not removed). |

A `fail(...)` is a target like any other assertion, as it is written (`fail("negative sum");`). Until Step 14 a target
starting with `fail` became the label `THROW EXCEPTION` (until Step 10 the label was also produced by
`assertThrows = flat`, see below), which the tokens stage offered as a special first token instead of an assertion
name; the label was removed (decision of 2026-10-26), in `TokensUtils` and in the Python utilities too.

### `assertion` and `statement`: what happens to the target in the test prefix

Read in `TestUtils.processSplitTestClass`. `assertion` applies when the target is an assertion
(`target = assertion`); `statement` applies only to the combination `split = statement`, `target = statement`.

| Value | Test prefix |
|-------|-------------|
| `keep` | The target stays in the prefix (the input contains the answer). |
| `mask` | The target is removed and replaced by a block comment with the `mask-placeholder` text, e.g. `/*<MASK_PLACEHOLDER>*/`, at the end of the block where the target was. |
| `remove` | The target is removed, without a placeholder. |

Verified example (`split = assertion`, `target = assertion`, `assertion = mask`):

```
prefix : Calc calc = new Calc(); int x = -1; /*<MASK_PLACEHOLDER>*/
target : assertThrows(IllegalArgumentException.class, () -> calc.sqrt(x));
```

### `assertThrows`: removed in Step 10

Since Step 10 (`docs/fixes/step-10-splitter-by-truncation.md`) an `assertThrows` is an assertion like the others: it is a
split point and the target of its datapoint, whether it is written in the test case or generated by the normalization
(`E e = assertThrows(...)`, or a plain `assertThrows(...)` when the catch block does not use the exception, since
Step 14). For `Calc calc = new Calc(); int x = -1; assertThrows(IllegalArgumentException.class, () -> calc.sqrt(x));`
the datapoint has prefix `Calc calc = new Calc(); int x = -1; <mask>` and target
`assertThrows(IllegalArgumentException.class, () -> calc.sqrt(x));`.

Until Step 10 the key selected between this behaviour (`standard`) and `flat`, the default when the key was missing (so
every dataset generated before Step 10 used it): the call inside the `assertThrows` was written as a plain statement at
the end of the prefix, the target was `THROW EXCEPTION`, and the expected exception was added to the `throws` clause of
the split test case (revealing it in the model input). `flat` failed on the `E e = assertThrows(...)` generated by the
normalization of the try statements, so those test cases produced no datapoints (D9).

### `try-catch-finally`: how try statements are normalized

Read in `TestUtils.parseNormalizeTestStatementsBlock` (since Step 9, `docs/fixes/step-09-try-statement-classification.md`).
The key is required: a configuration without it, or with one of the old values (`standard`, `flat`, `assert_throws`),
is rejected when it is loaded.

Every try statement reached by the normalization is first classified (`TryStatementClassifier`). Three shapes are
supported; a test case containing a try statement of any other shape is **discarded**: it is removed from the
normalized test class (so it produces no datapoints), saved in `discarded/normalized/...`, and the reason is recorded in
its statistics (`discardReason` in `test-stats-<project>.json`, total `discardedTestCases` in `statistics-<project>.json`).
A try statement of an unsupported shape within an auxiliary method does not discard the test case: the auxiliary
method is not inlined (since Step 12).

| Shape | Example | Supported |
|-------|---------|-----------|
| `RESOURCES_WITHOUT_CATCH` | `try (R r = open()) { ... }` | yes |
| `FINALLY_WITHOUT_CATCH` | `try { ... } finally { ... }` | yes |
| `EXPECTED_EXCEPTION` | `try { ...; call(); fail(); } catch (E e) { ... }` (one catch clause, resources and finally allowed; the statement before `fail()` must be a method call or an object creation, possibly assigned to a variable) | yes |
| `MULTI_CATCH` | more than one catch clause | no |
| `UNION_CATCH` | `catch (A \| B e)` | no |
| `FAIL_NOT_LAST` | `fail()` in the try block, but not as its last statement | no |
| `UNSUPPORTED_FAILING_STATEMENT` | the statement before `fail()` is not a call (`if`, loop, `a / b`, …) or is missing | no |
| `MUST_NOT_THROW` | `fail()` in the catch block | no |
| `CATCH_WITHOUT_FAIL` | no `fail()`, non-empty catch block | no |
| `EMPTY_CATCH` | no `fail()`, empty catch block | no |

The two values decide what happens to the supported shapes:

| Value | Meaning |
|-------|---------|
| `to-assert-throws` (committed config) | The try statement is flattened: the resources, then the statements of the try block, then those of the finally block. An expected exception becomes `E e = assertThrows(E.class, () -> call(), ...)` followed by the statements of the catch block. A local variable used in the call and reassigned within the test case (a loop variable, for example) is captured through a final copy, `final int finalI = i;`, defined before the `assertThrows` (since Step 13); the other variables and the fields are captured as they are. |
| `keep-try-catch` | The structure is kept (resources, catch parameters), and the statements of the try, catch and finally blocks are normalized. Since Step 10 the splitter splits within the try statements: the `fail(...)` call and the assertions of the try, catch and finally blocks are split points. |

History: until commit `6db6ac15` (2026-03-09) the key had the values `standard`, `flat` and `assert_throws`, read by
the splitter; that commit moved the handling of try statements into the normalization and left the key unused until
Step 9. The old `flat` behaviour (the origin of the `THROW EXCEPTION` target and of the `throws` clause of the split test
cases) is dropped.

### `assertion-lambda-blocks`: assertions whose lambda expression is a block

Read in `TestUtils.parseNormalizeTestStatementsBlock` and `TestCaseSplitter.split` (since Step 19,
`docs/fixes/step-19-assertion-lambda-blocks.md`). The key is required.

It applies to an `assertThrows`, `assertThrowsExactly` or `assertDoesNotThrow` written as a statement (or as the
initializer of a variable, `E e = assertThrows(...)`) whose lambda expression is a block of **at least one**
statement (since Step 29; before, a block of one statement was left as it was and the target was printed on several
lines). An expression lambda, a method reference and an assertion nested in another call are left as they are. Each
assertion in scope is classified by the last statement of its block (`AssertionLambdaBlockClassifier`):

| Shape | Last statement | `move-to-prefix`: `assertThrows`, `assertThrowsExactly` | `move-to-prefix`: `assertDoesNotThrow` |
|-------|----------------|----------------------------------------------------------|-----------------------------------------|
| `LAST_CALL` | a call or an object creation, possibly assigned, declared or returned | the statements before it move before the assertion; only the call stays in the lambda | same |
| `LAST_ASSERTION` | an assertion (`assert`, a JUnit assertion, `fail()`) | no datapoint | the block replaces the assertion (unwrapped): its assertions become targets |
| `LAST_COMPOUND` | try, loop, `if`, `switch`, `synchronized`, labeled statement, block | no datapoint | no datapoint |
| `LAST_THROW` | `throw` | no datapoint | no datapoint |
| `LAST_OTHER` | anything else (a bare `return`, `int r = 1 / a;`, `return v;`) | no datapoint | no datapoint |
| `EARLY_RETURN` | a `return` of the lambda precedes the last statement (it would end the test case once moved) | no datapoint | no datapoint |

| Value | Meaning |
|-------|---------|
| `move-to-prefix` (committed config) | As in the table. Example: `assertThrows(E.class, () -> { a(); b(); })` becomes `a(); assertThrows(E.class, () -> b());`, and a block of one call `assertThrows(E.class, () -> { b(); })` becomes `assertThrows(E.class, () -> b());` (nothing moves, no `throws` added), so `a()` is part of the test prefix and the target is the short assertion. The moved statements are normalized like the others (helpers inlined, try statements converted, nested lambda blocks moved in turn); a variable of the block hiding a field is renamed (`count2`), a reassigned variable used by the remaining call gets a final copy (`finalI`), and the test case declares `throws Exception` (unless it declares `Exception` or `Throwable`), since the lambda absorbed the checked exceptions of the moved statements. |
| `skip` | Conservative: no assertion in scope produces a datapoint, whatever its shape, since the statement that throws (or must not throw) is not known. The test case is not changed. |

"No datapoint" means that the assertion is not a split point (with both `split` values); it stays in the prefixes of the
following assertions as an ordinary statement, it is not counted by `num-assertions-match`, and it does not end the
extra split test case of `keep-statements-after-last-assertion`. The other datapoints of the test case are kept. The
outcome of each assertion is counted in the statistics: `assertionLambdaBlocks` in `test-stats-<project>.json` (per test
case) and in `statistics-<project>.json` (total), with the keys `moved-to-prefix`, `expression-lambda` (a block of one
call, Step 29), `unwrapped` and `skipped-<shape>` (for example `skipped-last-statement-assertion`).

**A target is always a single statement** (Step 29, whatever the strategy): the model never generates a block of
statements. Besides the assertions in scope above, any assertion that still contains a block of statements after the
normalization (a lambda block, as in `assertTimeoutPreemptively(d, () -> { ... })`, `assertAll(() -> { ... })` or
`allMatch(v -> { return ...; })`, or the body of an anonymous class) produces no datapoint, with the same meaning as
above (`AssertionLambdaBlockClassifier.producesNoDatapoint`). These assertions are not counted in `assertionLambdaBlocks`.
`assertTimeout`/`assertTimeoutPreemptively` are not normalized like `assertThrows`: moving statements out of their
block would change what the timeout measures. The target is printed without its comments (Step 30): a line comment
within its arguments (`contains( //`) would otherwise print it on several lines.

The move rests on the same assumption as the conversion of try/catch/fail: in a passing test the statements after the
one that throws never run, so the last statement is the one that throws (unless the test contains dead code). For
`assertDoesNotThrow` no statement of the block throws in a passing test, so moving them does not change what runs.

### `integrate-auxiliary-methods`: inline helper methods

Read in `TestUtils.normalizeTest` (passed to `parseNormalizeTestStatementsBlock`).

| Value | Meaning |
|-------|---------|
| `true` | A call to an auxiliary method of the test class (a method that is not a test, setup or teardown method) used as a statement, `helper(x);`, is replaced by the body of the method (`AuxiliaryMethodInliner`, since Step 12). A parameter is replaced by the variable passed as argument when this keeps the semantics of the call; otherwise it is declared as a local variable named after the parameter (`int v = x;`; the arguments of a varargs parameter are collected in an array). The local variables of the helper are renamed when their names are in use in the test case (`count2`), and a field the test case would hide is qualified (`this.base`). A helper with early `return` statements is inlined as a labeled block (`helper: { ... break helper; ... }`). The inlined statements are normalized like the test case: the helpers they call are inlined (a recursive call is kept), their try statements are converted; a helper containing a try statement the dataset does not support is not inlined. Calls whose returned value is used (`T v = helper(x);`) are not inlined. |
| `false` | Auxiliary methods are not inlined; the rest of the normalization (variable renaming, try/catch conversion) still runs. |

History: in the March baseline (`7a583a0`) the check was inverted (`if (!config.integrateAuxiliaryMethods())`), so with
the committed value `true` the **whole** normalization was skipped. The refactoring fixed it; Steps 1–5 made the inlining
work (`docs/fixes/`).

### `keep-statements-after-last-assertion`

Read in `TestCaseSplitter.split` (since Step 10).

| Value | Meaning |
|-------|---------|
| `true` | The statements after the last assertion of a test case (including an `else` branch or the rest of a loop after it) form one more split test case: the whole test case. |
| `false` | They are dropped. |

From reading the code (not verified): with `split = assertion` the extra split test case has no assertion as last
statement, so `processSplitTestClass` logs "No assertion found" and produces no datapoint for it.

### `num-assertions-match`

Read in `TestCaseSplitter.split` (since Step 10), only with `split = assertion`: the number of split points of the test
case is compared with the number of assertions it contains (until Step 10 the comparison was made for each block).

| Value | When the numbers differ |
|-------|-------------------------|
| `strict` | The test case is dropped (an exception is thrown and logged). |
| `loose` | A warning is logged and the split test cases are kept. |
| missing (`null`, current config) | Nothing happens. |

The numbers differ, for example, with AssertJ/Truth chains (`assertThat(x).isEqualTo(y)`), which are counted as
assertions but are not split points.

### `mask-placeholder`

The text of the comment that replaces the target in the prefix when `assertion` (or `statement`) is `mask`. Currently
`<MASK_PLACEHOLDER>`, printed as `/*<MASK_PLACEHOLDER>*/`.

### `no-assertion-target-placeholder`

The target used when there is no assertion to predict: with `split = statement` and `target = assertion`, for a split
test case whose last statement is not an assertion. It is also the initial value of every target, so a missing
`target` key makes every target equal to this placeholder. Currently `<NO_ASSERTION>`.

### `condition`: never implemented

Declared in `OraclesDatasetConfig` but never read (there is a `// TODO: MANAGE CONDITIONS` in `processSplitTestClass`).
The record declares it with type `AssertionStrategyType`, although an enum `ConditionStrategyType` with the same values
exists. Presumably meant to keep, mask or remove the conditions of `if`/loops in the prefix.

### `selection`: the assertions selected before the split

Read in `OraclesDataset.generate` and `OracleSelection` (design: `docs/superpowers/specs/2026-12-11-selection-before-split-design.md`).
Without the key the stage runs as before, file for file and byte for byte. With it, the assertions of the normalized
test classes are listed in a census, ranked inside their group with a seed, and only the selected ones are split and
become datapoints.

```json
"selection": { "seed": 20261211, "max-rank": 10, "rules": "kinds-v1" }
```

| Key | Meaning | When missing or wrong |
|-----|---------|-----------------------|
| `seed` | the seed of the keys of the rows (an integer) | **error** at startup (absent or `null`) |
| `max-rank` | the last selected rank of each group, from 1 | **error** at startup (missing or below 1) |
| `rules` | the name of the rules of the group and the variant of an assertion; only `kinds-v1` exists | **error** at startup (any other value) |

A selection is refused, before anything is written, with `split` or `target` other than `assertion`, with
`keep-statements-after-last-assertion: true`, and with a repository track (the inference mode).

**The new tests.** The jar takes one more optional argument after the configuration, `--new-tests=<file>`, in any order
with the repository track: a file with one `<qualified class>#<method>` per line (written by `tools/gen/new_tests.py`
from `walk/targets.csv`). Then only the assertions of these test cases are eligible, and every eligible one is
selected (`max-rank` is not used). The file is refused without a `selection`, and when given twice.

**The census** is written before the split, to `oracles-census/<id>/census-<id>.jsonl` in the output folder: one JSON
object per line, UTF-8, one row per assertion for which a full run would try to build a datapoint, sorted by file,
test position and index. Its fields: `class`, `file` (the path in the repository, with a leading `/`), `test`,
`testOrdinal` (the position of the test case in its class: it tells two test cases with one name apart), `index` (the
N of `<test>_split_N`), `target`, `group`, `variant`, `eligible`, `excluded`, `inlinedFrom`, `key`, `rank`, `selected`.
An ignored test case (`@Ignore`, `@Disabled`) has no row, and neither has a set-up or tear-down method, also when it is
annotated with `@Override` and a life-cycle annotation and holds an assertion (it is no test case, see "Which methods of
a test class are test cases" above). A test case annotated with `@Override` that is not `void` or
has parameters is not split: a full run builds one datapoint for its last assertion, named `<test>`; the census lists
that assertion as one row with the index `-1` (excluded, see below).

`inlinedFrom` is the origin of the assertion (information only: it excludes nothing, since the datapoints do not show
the body of the helper, see "What a datapoint shows of its own test class" above): the signature of the helper method
of the test class it was copied from by the normalization (which replaces a call to an auxiliary method with a copy of
its body), for example `"check(Invocation)"`; for a helper called by a helper, the innermost one, whose body holds the
statement. It is `null` for an assertion written in the test case, also inside an argument of the call to a helper (a
lambda passed to the helper is bound to a variable before the copy of its body: it is the text of the caller, not of
the helper). The normalization marks the statements it copies in memory only, and only with a selection (the
normalized class is written as before, with or without it), and the census reads the normalized file: when the origins
computed on the class in memory and the census do not agree on a test case (its name, the number of its rows), every
row of that test case has `"inlinedFrom": "<unknown>"`.

An assertion with a risk of leak, or whose target the tokens stage cannot build, is excluded: it keeps its row, with
the reason in `excluded` (otherwise `null`), it is not eligible and has no key and no rank, so it is never selected and
no datapoint is built for it (in a fine-tuning project and in an experiment or validation project alike). When several
reasons apply, the first of this order is written, and `inlinedFrom` is filled whatever the reason:

1. `test-case-left-whole`: the row of a test case left whole (index `-1`): such a method is a hook that the tests of a
   base class call, not a test (its datapoint could not offer the parameters of the method);
2. `names-own-test-class`: the assertion names its own test class in code. The rule looks at the target as the row
   prints it: an identifier equal to the name of the test class, or to that name followed by the suffix of a
   normalized, split or split prefix class, counts; the same text inside a string, a character literal, a text block or
   a comment does not, and neither does a longer identifier that only contains the name;
3. `not-a-junit-assertion`: the first token of the target, as the row prints it and as the tokens stage splits it, is
   not the name of a JUnit assertion the module knows (`assertEquals`, …, `assertThat`, `fail`): the tokens stage
   builds no tokens datapoint for such a target (it writes the error "Assertion do not start with JUnit api"; design
   item 26). For example a Java `assert` statement, a call on `this` or on a variable (`softly.assertThat(…)`), the
   call of an assertion of another class (`DruidExceptionMatcher.assertThat(…)`, also when the normalization copied it
   from a helper method of the test class). A JUnit assertion written with its package
   (`org.junit.Assert.assertEquals(…)`, `org.junit.jupiter.api.Assertions.assertEquals(…)`) is printed without its
   qualifier, `assertEquals(…)`, and is not excluded.

An assertion copied from a helper method, of unknown origin, or whose text is also in another method of its class is
not excluded (design item 25, which replaced the three reasons of these cases of the first version of 2026-12-15):
the datapoints do not show the bodies of those methods.

**The rank.** The key of an eligible row is the SHA-256 (lowercase hexadecimal) of the seed, the project id, the file,
the class, the test position, the test name and the index, separated by line feeds. Inside a group the eligible rows
are ordered by key; the round of a row is the number of rows before it with its variant; the rank is the position when
ordering by round and then by key, from 1. A row is selected when its rank is at most `max-rank` (with new tests: every
eligible row).

**The statistics** (`statistics-<id>.json`) get these keys, only with a selection. A file is written, here and in the
keys `classesNotNormalized` and `generatedNamesAlreadyPresent` below, as its path from the root of the repository with a
leading `/` (`/src/test/java/com/acme/CalcTest.java`). A row or a datapoint is named `<file>#<identifier>`, the
identifier being `<test>_split_<index>`, or `<test>` for a test case left whole.

| Key | Content |
|-----|---------|
| `selection` | `seed`, `maxRank` (`null` with new tests), `rules` |
| `assertionsListed`, `assertionsEligible`, `assertionsSelected` | numbers of rows |
| `assertionsExcluded` | by reason (the three reasons of `excluded` above), the number of excluded rows that would be eligible otherwise (with new tests: the excluded rows of the new tests); `{}` when none |
| `assertionsFromHelperMethods` | the number of rows whose `inlinedFrom` is a signature (copied from a helper method), excluded or not, among the same rows as `assertionsExcluded` (with new tests: the rows of the new tests); `0` when none |
| `assertionsOfUnknownOrigin` | the number of rows whose `inlinedFrom` is `<unknown>`, counted alike; `0` when none |
| `groups` | the number of groups of the eligible rows |
| `testCasesNotListed`, `testCasesNotListedNames` | the test cases the census could not read (for example refused by the splitter): their number, and their names `<file>#<test>` |
| `newTestsGiven` | the number of new tests given (the distinct lines of the file); absent without a file |
| `newTestsNotListed` | the number of new tests with no row in the census |
| `classesNotListed` | the files of the classes the census could not read |
| `selectedWithoutDatapoint` | each selected row without a datapoint, as many times as missing, sorted |
| `datapointsNotSelected` | the datapoints built but not written, because they are not of a selected row (a test case left whole is kept in its split class even when its row is not selected), sorted |
| `targetMismatches` | the datapoints whose target is not the target of their row (they are written), sorted |
| `classFailures` | file → message, for a class whose split or datapoint step failed as a whole, by an exception or by a stack overflow (a `StackOverflowError` of the symbol solver; no other error is caught): the reason of its selected rows without a datapoint (the path of the repository on the machine is removed from the message) |

With a selection, the existing key `oracleDatapoints` counts the datapoints written.

With or without a selection (fix wave 2 after the final review 2, item 4), the statistics also get
`classesNotNormalized`: the test classes dropped at normalization, by an exception or by a stack overflow (a
`StackOverflowError` of the symbol solver), in the order met, each as `{"file": <the file of the class>, "message": <the
exception or error and its message, the path of the repository on the machine removed>}`; `[]` when none. Before, such a class left only a line in the log: no row in the census, not in
`classesNotListed`, no other entry. The list of the test classes the tokens stage could not process comes with the new
layout of the datasets (part 2: `index.json` of the tokens dataset, `"failed": "<reason>"`); until then such a class
leaves the line in the log of the tokens stage, and it is a class of the oracles dataset that the tokens dataset does
not have.

The classes the stage generates from a test class `<Test>` are `<Test>_NormalizedTest`, `<Test>_SplitTest` and
`<Test>_SplitTestPrefix`, in files of those names next to the test class (`NamingConvention`; before 2026-12-15 the label
was `STAR`: `<Test>STARNormalizedTest`, `<Test>STARSplitTest`, `<Test>STARSplitTestPrefix`). With or without a selection
(Task 16), the statistics also get `generatedNamesAlreadyPresent`: the Java files of the repository whose name ends with
`_NormalizedTest.java`, `_SplitTest.java` or `_SplitTestPrefix.java`, listed before the stage deletes the generated files
of an earlier run and writes its own, as files, sorted; `[]` when none, and one warning in the log when not. On a fresh
copy of a clone the list is empty; a file in it is a class of the project that the module takes for a generated one: it
is deleted with the generated files of an earlier run, as before, and the stage goes on. A second run on the same copy
lists the files of the first. A walk of the repository that fails stops the stage (logged, `UncheckedIOException`)
instead of giving a partial list.

The checks of a generation with the selection: `tools/gen/selection_ab.sh` and `tools/gen/selection_check.py`. The
generation to compare with is given with `--reference` (a full generation of the same code); it has no default since
2026-12-16, when the folder of the first pass it pointed to was removed. Without it the checks that compare with a
reference print `SKIP` (no reference) and the others, the census lines among them (`excluded`, `origins`), run alone; a
`--reference` that is not a folder stops the tool (exit 2).

## Open points

1. `condition` has no effect. Options: remove it from the config and the record, or implement it.
2. Missing keys are silently `null` (except `try-catch-finally` and `assertion-lambda-blocks`, validated by a compact
   constructor since Steps 9 and 19).
   Validating the other keys the same way (or giving them explicit defaults) would make the choice visible; until then,
   it is safer to write every key explicitly in the config file.
3. ~~`assertThrows` is the only camelCase key.~~ The key was removed in Step 10.
4. Known bugs in combinations not used by the committed config (from the code review, not yet fixed):
   - `split = assertion`, `target = statement`, `assertion = mask`: the target stays in the prefix and the mask is
     added as well;
   - a target that is the body of a lambda or of an `if`/`for` without braces is not removed from the prefix and not
     masked.
