# Step 55 – The class names of a step in alphabetical order, no generated class after the name of a package

**Date:** 2026-12-13
**Branch:** `22-test-processing-refactoring` (on top of the selection of the oracles, Tasks 1–10 of
`.superpowers/sdd/2026-12-11-selection-before-split`)
**Files changed:**
- `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java`: `classNameCandidates` (new), used by
  `generateTokenSteps` and `generateInference` where the class names are added to the candidates; the branch of the
  name of a package (Step 44) leaves out the generated classes
- tests: `ClassCandidatesOrderTokensTest` (new, end-to-end), `TokensFixture` (`generateSelectedOracles`, `repoRoot`,
  `outputPath`)
- tools: `tools/gen/candidates_check.py`, `tools/gen/CandidateLists.java` and `tools/gen/test_candidates_check.py`
  (new): the comparison of two tokens datasets under the rule of this step

## Problem

Found by the corpus check of the selection (2026-12-11, 33 projects, jar of commit `35470776`): of the 2,820 selected
oracles that have a tokens datapoint, 7 differ from the full run of the same jar, all in `nextPossibleProjectTokens`.
The token steps of an oracle depended on which other test classes of the run had been split, which with a selection
are fewer:

- 6 (spring-addons 1, vavr 4, endive 1): the same class names in another order. The class names of a step are the
  keys of `classPathIdentifiers`, a `HashMap`, in the order of its `keySet()`; the names of one bucket come out in the
  order in which they were put and removed. The generated classes of the package of the test class (`XSTARSplitTest`,
  `XSTARSplitTestPrefix`, `XSTARNormalizedTest`, three per test class that was split) are put in the map with the
  classes of the package and removed at the end (`updateHashMapOfRootClassIdentifiers`, Step 26), so the order of the
  others depended on which of them existed.
- 1 (jctools): after `org.jctools.queues.` the full run also offered `MpscCompoundQueueTestSTARSplitTest` and
  `MpscCompoundQueueTestSTARSplitTestPrefix`. The classes of a package named in the oracle (`PackageIndex.publicClassesOf`,
  Step 44: the public top-level classes over all the source roots, the test folders included) were not cleaned of the
  generated classes, as the class names of the root are since Step 26 (`isGeneratedClassName`); the generated classes
  keep the modifiers of their test class, so those of a public test class are public.

Steps 24 and 51 met the same map and fixed the order in which the names are put in it; this step ends the dependence on
that order.

**Effect on the model:** none to expect from the order (the decision of 2026-11-05, `docs/resume.md` section 2, stays:
the order is deterministic in the dataset, a seeded shuffle if wanted goes in the prompt builder). After the name of a
package, the generated classes are no longer offered; no target names one there: the split renames the own test class
only where no letter, digit or dot comes before its name (`TestUtils.renameTestClass`), so a qualified
`p.XTest.helper()` keeps `XTest`, which is not a generated class.

## Fix

Two rules, in the dataset (`generateTokenSteps`) and at inference (`generateInference`):

1. At a token step, the class names offered (the block that the keys of `classPathIdentifiers` add at the head of
   `nextPossibleProjectTokens`) are in ascending order of `String.compareTo` (`classNameCandidates`, one helper for both
   places). Nothing else in the list moves: the packages (still sorted, still added only when not already a class name),
   the methods, the constructors, the fields, the parameters, the lambda names and the enum constants stay where and as
   they were.
2. After the name of a package, a class for which `isGeneratedClassName` is true is not offered (filtered in
   `TokensUtils` where the classes of the package are read, not in `PackageIndex`).

Not changed: the own split class of an oracle stays not offered (Step 26; an oracle that names it, as
`XTestSTARSplitTest.helper()`, has a target that is not among the candidates at that token: a known limit, left); the
contextual information.

## Tests

`ClassCandidatesOrderTokensTest` (end-to-end, `TokensFixture`): a package `com.acme` with `Names`, `Apple`, `ZOO`,
`Zebra`, an interface `Mango`, and two public test classes, `NamesTest` (an `assertThrows` and a fully qualified
`com.acme.Names.first()`) and `ZooTest`:

- `theClassNamesOfAStepAreInAlphabeticalOrder`: after `assertThrows(` the candidates up to the first one that is not a
  class name are in ascending `String.compareTo` order; they hold `ArithmeticException`, `Integer`, `String`, `List` (an
  import) and, in this order, `Apple, Mango, Names, NamesTest, ZOO, Zebra, ZooTest` (`ZOO` before `Zebra`: not a
  case-insensitive order), and no generated class; the packages follow (`com` before `java`);
- `theSameAtInference`: `generateInference` of the same oracle, a local server playing the model (it answers the tokens
  of the target one by one); before each call the module writes the token step it sends (`token-step.json`), which the
  server reads: the candidates after `assertThrows(` satisfy the same assertions and equal those of the dataset;
- `noGeneratedClassAfterAPackageName`: after `assertEquals("a",com.acme.` no candidate ends with `STARSplitTest`,
  `STARSplitTestPrefix` or `STARNormalizedTest` (the test folder holds those of `NamesTest` and `ZooTest`); `Names`,
  `Apple`, `NamesTest`, `ZooTest` are offered;
- `theTokenStepsOfAnOracleDoNotDependOnTheOtherSplitClasses`: two public test classes `ATest` and `BTest` of one
  package; run 1 without a selection, run 2 (a fresh copy) with the committed selection and a new-tests file that names
  only the tests of `ATest` (so `BTest` is not split); every tokens datapoint of `ATest` in run 2 equals, as a JSON tree,
  the one of the same name in run 1.

Against the code before the step all four fail: the class names in the order of the `HashMap` (`Enum, ClassValue,
String, Math, …`), the same at inference, the six generated classes of `NamesTest` and `ZooTest` after `com.acme.`, and
in run 1 `BTestSTARSplitTestPrefix` and `BTestSTARSplitTest` after `assertEquals(1,com.acme.` (the first difference,
printed by the test). With the fix all pass. Each part checked by a mutation: the order removed at inference only
(`theSameAtInference` fails), in the dataset only (the first two fail), the filter of the package removed (the last two
fail). The fourth test fails on the package branch, not on the order: in its small fixture the root map gives the same
order in both runs.

`tools/gen/test_candidates_check.py` (42 tests): the order of `String.compareTo` (a supplementary character before
U+FF5E, unlike the code points), the rule on parsed lines (sorted class names, generated names removed, a name removed
that is not generated, a name added, a generated name kept, a candidate after the class names moved), the other fields
of a datapoint and of a step, two datapoints with one name compared in their order, a datapoint or a test class of one
folder only, test classes in another order, the datapoints of a class in another order, another class record, nothing
compared; and the whole tool with `CandidateLists.java` on
dataset folders written by the test (identical, changed as allowed, another field of a step, a candidate removed, a
candidate after the class names moved, a datapoint of one folder only, a `.json.zst` against a `.json`, an empty or
missing folder, a file of one folder only, two folders of files `[]`, the datapoints of a class in another order, a
`.zst` whose decompression fails after its whole output, a file both plain and compressed in one folder).

## The comparison tool

`tools/gen/candidates_check.py <old folder> <new folder> [--jar <jar with Jackson>]` compares two tokens datasets of one
project without loading them: each file goes as a stream through `CandidateLists.java` (single-file Java, run as
`selection_check.py` runs `DatapointHashes.java`, whose reading functions it imports), which prints one JSON line per
datapoint (the file of the test class, the test prefix identifier, the md5 of the datapoint with the
`nextPossibleProjectTokens` of every step replaced by an empty array, the md5 of each other field of the datapoint and
of each step, so that a difference is named by its step and field, and the `nextPossibleProjectTokens` of every step)
and one line per test class record. The two streams are read side by side, one test class at a time; the datapoints of
a test class that both folders have must come in the same order (another order is another difference of the class).
Every field must be
equal except `nextPossibleProjectTokens`, which may differ only as this step allows: with `old'` the old list without
the generated names, `new` has none, `len(old') == len(new)` and, with `s` the longest common suffix of `old'` and
`new` and `k = len(new) - s`, `new[:k]` is `old'[:k]` sorted in the order of `String.compareTo`. Output: one line of
counts (compared, identical, changed as allowed with the steps changed and the generated names removed, other
differences, only in the old folder, only in the new folder), the problems of structure, the first 10 other differences
(datapoint, step, field). Exit status 0 only without another difference, a datapoint of one folder only or a problem of
structure; 2 on a usage error, an unreadable, missing or empty folder, a file both plain and compressed in one folder, a
failed decompression (the status of `zstd` is checked), or when nothing was compared (never a pass on nothing).

A limit of the rule: the data do not tell where the class block ends, so the rule accepts any prefix of the list sorted
(the longest common suffix grows shorter when names after the class block move): a list sorted beyond the class block,
up to the whole list, passes the check. That only the class block moves is checked by the tests of this step, not by
the tool.

Sanity run on real data: `tmp/gen/ab/cand5h2/897128/output/raw-tokens-dataset-training/897128` (345 MB) against itself:
193 datapoints compared, 193 identical, exit 0, 2.8 s.

## Verification

675 Java tests pass (`mvn test`); the Python tests of the selection tools, one file at a time: `test_candidates_check.py`
42, `test_selection_check.py` 52, `test_new_tests.py` 4.

A/B on the corpus: `docs/issta2027-dataset-numbers.md`, section 8. The expected results of the regression corpus
(`tools/ab/corpus.py`) hold the old order: every step that offers class names changes order there.
