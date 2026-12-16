# Selection of the oracles before the split (second run, part 1)

**Status:** approved by the author on 2026-12-11. Nothing is built yet; the plan is
`docs/superpowers/plans/2026-12-11-selection-before-split.md`.

## Why

The first pass of the large run (2026-12-04 to 2026-12-10, `docs/issta2027-dataset-numbers.md` section 8) generated
a datapoint for every assertion of every project and was meant to be filtered afterwards. Three facts from it:

- The tokens stage is 97% of the time (212 of 217 hours over the 391 finished repositories); the oracles stage 2.6%.
- The oracles repeat. Of 270,529 oracles, the 10 most common kinds are half of them, and a few tests whose helper is
  inlined many times hold thousands (688 tests, 0.75%, hold 9.5% of the oracles).
- Two classes could not be processed at all (firebase-admin-java `SyncPointTest`, druid `FunctionTest`): the split
  makes one copy of the test per assertion, and a helper with dozens of assertions inlined in a hundred tests gives
  millions of lines.

The author's goal (2026-12-10 and 2026-12-11): "prioritize the diversity of the oracles for a better fine-tuning
quality"; "avoid that the model sees too many oracles of a specific type, because this could lead to an overfitting
on a certain kind of oracle"; select **before** spending time to generate, "with some seed for replicability".

## Goals, non-goals, anti-goals

Goals:

1. Every assertion that the module can turn into an oracle is **listed once** (the census) with its group, before any
   copy of a test is made.
2. Inside each project the assertions of a group get a **rank**, from a seed, the same on every machine and in every
   run. In a fine-tuning project only the ranks 1 to 10 are split and generated. In an experiment or validation
   project every oracle of its new tests is generated (earlier decisions, below), with its rank recorded.
3. No rule on the size of a class or of a test is needed: `SyncPointTest` and `FunctionTest` are processed.
4. A selected oracle gives **the datapoint a full run gives** (same test prefix, same target, same token steps).
5. Everything needed to obtain the same dataset again, or to see what was left out, is saved (below: "Where
   everything is saved").

Non-goals (other parts of the second run, each with its own design or plan):

- the new output format (one context file per project, one file per test class): part 2;
- the fix of the JavaParser function behind the identity-hash effect and the two-hash check: part 3;
- the runner (no time limits, the new outputs, the constant hash, power and network checks): part 4;
- which ranks a fine-tuning reads. "Ranks 1–3" is the training set with at most 3 oracles per group per project,
  "ranks 1–5" the one with at most 5 (it contains the first); the ranks 6–10 are generated and not used at first
  (they replace a rank without a datapoint and allow a later training with more data). The author's preference on
  2026-12-11: not rank 1 alone, 3 or 5, the ranks 6–10 as a reserve. The final choice is made when the training is
  designed, together with the number of token steps a run reads (the estimate of the data plan, about 500,000
  steps or 33,000 oracles, is less than the ranks 1–3 and must be redone); my view: 1–3 and 1–5 are too close to
  compare (the 10 most common groups are 19.7% and 21.9% of them), a second run is better spent on 1–10;
- which oracles the experiments evaluate and how the results are averaged. All the oracles of the new tests are
  generated; evaluating all of them is the author's intent (2026-12-11), limited only by the cost per oracle (about
  15 model calls per model and configuration, and the test runs of RQ2). To report next to the pooled result: the
  average per project and the results per group (in the first pass the 10 largest projects hold 69% of the
  experiment oracles and ten groups about half);
- a mode that reads a published census and generates from it. The same commit, jar and configuration give the same
  census, so it is not needed now.

Anti-goals (a failure even if everything runs):

- a selection that depends on the machine, on the order in which classes are processed, on the identity hash, or on
  which other projects are generated;
- an assertion missing from the census without a record;
- a selected oracle that produces no datapoint and is not reported;
- for an experiment or validation project, an oracle generated or ranked from a test that is not one of its new
  tests, or an oracle of a new test left out.

## Constraints

- The rules of section 0 of `docs/mac-generation.md`: never lose a target silently; deterministic order; the same
  inputs give the same bytes.
- Correctness before speed: the check is the corpus of 30 finished projects (`tmp/gen/ab/corpus.csv`), both stages,
  compared with the first pass; no test or comparison is weakened to save time.
- The scope of the module does not change: a test class is processed only if its source class exists at the mirrored
  path; the configuration is the one of the first pass (`split: assertion`, `integrate-auxiliary-methods: true`,
  `keep-statements-after-last-assertion: false`).
- With the selection switched off the module behaves exactly as today (the 536 tests and the A/B tools keep working).

## Approaches considered

- **A. Select after the oracles stage.** The oracles stage splits every assertion; the ranking is done on the oracles
  dataset; the tokens stage runs on the ranks 1–10. The smallest change (the tokens stage on a subset gives the same
  datapoints: checked on 2026-12-10 on ffmpeg-cli-wrapper and RefactorFirst). But the two classes above fail inside
  the split, before any selection, so a second rule (a size limit that excludes them) would be needed and explained
  in the paper; and every assertion is split although about a third is used.
- **B. Select after the helpers are inlined, before the split.** Chosen by the author on 2026-12-11. One rule; nothing
  is excluded for its size; the selection is fixed and recorded before any costly step. Larger change in the oracles
  stage (my estimate: 3–4 days against 1–2).
- **C. No selection before the generation.** Dropped: 5–6 times the work and the storage for data that will not be
  read by a fine-tuning, and the two classes still need a rule.

## The process, step by step

For one project. Steps 1 and 6–7 exist today; steps 2–5 are new.

```
1 normalise  →  2 census  →  3 group  →  4 rank  →  5 split the ranks 1–10 only  →  6 oracle datapoints  →  7 tokens
```

### 1. Normalise (unchanged)

Each test class with a source class is normalised: the helpers a test calls are inlined in it, `try/catch` become
`assertThrows`, and so on. The normalised classes are saved in `test-normalize/<id>/normalized/…` as today. After
this step every assertion of a test is in the test itself, which is why the selection cannot be made earlier.

### 2. The census: one row per assertion

For every normalised class, in the sorted order of their paths, and for every test case of the class in source order,
the module asks the splitter for the **split points** of the test: the assertions, in source order, numbered from 0.
This is the same function the split uses (`TestCaseSplitter.collectSplitPoints`), so the census cannot disagree with
the split: the row with index N is the oracle that a full run names `<test>_split_N`. No copy of the test is made.

The census lists exactly the assertions for which a full run would try to build a datapoint: the test cases the
module skips today (`@Ignore`, `@Disabled`, a test discarded by the normaliser) are not listed, and are counted in
the statistics as today.

One row of the census:

| Field | Content | Example |
|---|---|---|
| `class` | qualified name of the original test class | `org.apache.curator.utils.TestZKPaths` |
| `file` | path of the original test class in the repository | `/curator-client/src/test/java/…/TestZKPaths.java` |
| `test` | name of the test case | `testMakePath` |
| `index` | number of the assertion in the test (the N of `_split_N`) | `0` |
| `target` | the assertion, printed as the datapoint prints its target | `assertEquals(ZKPaths.makePath(null, "/"), "/");` |
| `group` | step 3 | `assertEquals(<obj>.<call>, <string>)` |
| `variant` | step 4 | `assertEquals(<name>.makePath(null, <string>), <string>)` |
| `eligible` | may it be selected (step 4) | `true` |
| `key` | the seeded key of the row (step 4) | `3f9a…` |
| `rank` | position in its group (empty if not eligible) | `2` |
| `selected` | `rank` ≤ the limit | `true` |

### 3. The group of an assertion

The group is read from the syntax tree of the assertion, not from its text, with three rules:

1. the assertion method is kept (`assertEquals`, `assertTrue`, `fail`, …), without a qualifier (`Assert.`);
2. each argument is replaced by its **kind**, the type of its node in the tree (table below);
3. what is inside an argument (its own arguments, its names) is not looked at.

| The argument is | Kind |
|---|---|
| a string literal or a text block | `<string>` |
| a number literal (also with a sign) | `<number>` |
| a character literal | `<char>` |
| `true` or `false` | `<boolean>` |
| `null` | `null` |
| a name or a field (`x`, `this.x`, `Constants.MAX`) | `<name>` |
| a method call without a receiver (`is(…)`, `helper(…)`) | `<call>` |
| a method call on something (`a.size()`, `Arrays.asList(…)`); a chain keeps its length up to three calls, then `…` | `<obj>.<call>`, `<obj>.<call>.<call>`, … |
| `new T(…)` | `<new>` |
| a new array or an array initialiser | `<newArray>` |
| a lambda | `<lambda>` |
| a method reference (`A::b`) | `<methodRef>` |
| a class literal (`A.class`) | `<classLiteral>` |
| a comparison (`==`, `!=`, `<`, `>`, `<=`, `>=`) | `<comparison>` |
| `instanceof` | `<instanceof>` |
| `&&` or `||` | `<logical>` |
| `+` with a string literal among its operands | `<concatenation>` |
| any other arithmetic, bitwise or shift operator | `<arithmetic>` |
| `!x` | `<not>` |
| `c ? a : b` | `<conditional>` |
| an array element (`a[i]`) | `<arrayElement>` |
| anything else | `<other>` |

A cast and a pair of parentheses are looked through: `(String) x` has the kind of `x`. A Java `assert c : m;`
statement has the group `assert <kind of c>` (with `: <kind of m>` when it has a message).

Examples: `assertTrue(startLatch.await(3, TimeUnit.SECONDS))` → `assertTrue(<obj>.<call>)`;
`assertEquals(3, list.size())` → `assertEquals(<number>, <obj>.<call>)`;
`assertThrows(IOException.class, () -> reader.read())` → `assertThrows(<classLiteral>, <lambda>)`.

The rules have a version name (`kinds-v1`) written in the configuration, in the statistics of each project and in
the manifest, so that a later change of the rules is visible.

Measured with a draft of these rules that reads the text (the real rules read the tree, so the exact numbers will
differ a little): 1,444 groups over the 270,529 oracles of the first pass; a project has 20 groups at the median and
258 at most; the 10 most common groups cover 52% of the oracles.

### 4. The rank inside a group

**Eligible rows.** In a fine-tuning project every row is eligible. In an experiment or validation project only the
rows of its **new test methods** are (the tests added after the cutoff: class and test of `walk/targets.csv`, given
to the module as a file); the other rows stay in the census, without a rank.

**The key.** Each eligible row gets a key: the SHA-256 of the seed, the project id, the file and the class of the row, the test (its name
and its position in the class, which tells two tests with one name apart) and the index. A hash is used, not a random number generator, so that the key of a row depends only on that row: not on the
order in which the classes are read, not on the other rows, not on the machine.

**The variant.** The assertion with its literals replaced by their kind and its names hidden, but with the names of
the called methods and constructors kept: `assertEquals(3, list.size())` → `assertEquals(<number>, <name>.size())`.
Two assertions of one group with different variants call different methods.

**The order.** Inside one project and one group:

1. sort the eligible rows by key (a random order fixed by the seed);
2. give each row its *round*: how many rows before it, in that order, have the same variant;
3. the final order is by round, then by key; the rank is the position, from 1.

So the first of each variant come first, in random order; then the second of each variant; and so on. Example, a
group with five assertions whose keys give the order b, d, a, e, c:

| Row | Assertion | Variant | Round | Rank |
|---|---|---|---|---|
| b | `assertEquals(0, list.size())` | `…<name>.size()` | 0 | 1 |
| d | `assertEquals(5, user.getAge())` | `…<name>.getAge()` | 0 | 2 |
| e | `assertEquals(1, order.count())` | `…<name>.count()` | 0 | 3 |
| a | `assertEquals(3, list.size())` | `…<name>.size()` | 1 | 4 |
| c | `assertEquals(2, map.size())` | `…<name>.size()` | 2 | 5 |

**Selected, fine-tuning project** = rank ≤ 10 (`max-rank`). A group with 10 assertions or fewer is selected whole.
The ranks are nested: the ranks 1–3 are a subset of the ranks 1–5, which are a subset of the ranks 1–10, so a
fine-tuning on fewer ranks needs no new generation.

**Selected, experiment or validation project** = every eligible row, whatever its rank. Two earlier decisions of the
author say so: every new test method is kept with its measures, "so that the experiments can be repeated with more
or less restrictive filters" (2026-11-30), and the oracles of a project are capped "at evaluation time", nothing
removed (2026-12-03/04). The rank is written all the same, so the evaluation can take the first K of each group
among the rows that pass its filter, in the seeded order. Measured on the first pass: 51,021 oracles in the 17,798
new tests of 101 experiment projects and 21,476 in the 9,310 new tests of 18 validation projects; the largest new
test has 129 assertions, so nothing here comes near the two classes that could not be split.

The census file is written here, before the split, so it exists even if a later step fails.

### 5. Split only the selected assertions

The splitter makes a copy of the test only for the selected indices; each copy keeps the name a full run gives it
(`testMakePath_split_2` stays `_split_2` even if `_split_0` and `_split_1` are not selected). A class without a
selected row is not split. druid's `FunctionTest` (fine-tuning; about 4,500 assertions in 14 groups, several of them
with fewer than 10) gives at most 72 copies instead of about 4,500, fewer if other classes of the project share its
groups. `SyncPointTest` of
firebase-admin-java (about 7,200 assertions in 6 groups) is in an experiment project and is not a new test: it is
listed in the census and not split at all.

### 6–7. Oracle datapoints and tokens (unchanged)

The split classes are processed as today, so the oracles dataset and the tokens dataset hold the selected oracles
only. One field changes its content: `testClass.testCases` lists the split test cases of the class, so it now lists
the selected ones. No prompt reads it (it contains the targets: `docs/contextual-information.md`), and in the 15,906
token steps of apache/curator no candidate and no context names a split test case.

A selected oracle can still produce no datapoint (an error of the symbol resolution: under 1% of the targets in the
first pass). Each such row is reported by name with its reason in the statistics of the project. A fine-tuning on
"the ranks 1–3" therefore means the first 3 ranks of each group **that have a datapoint**; the reserve covers the
gaps.

## Where everything is saved

Per project `<id>`, under the output folder of the run, compressed by the runner like the other outputs:

| What | Where | Why |
|---|---|---|
| the normalised test classes | `test-normalize/<id>/normalized/…` (as today) | the source every census row can be checked against |
| the census with the ranks | `oracles-census/<id>/census-<id>.jsonl` (one JSON object per line) | what exists, what was selected, what was left out, per group |
| counts of the stage | `statistics-oracles-dataset-training/<id>/statistics-<id>.json`: assertions listed, eligible, groups, selected, selected without a datapoint (each named, with its reason) | the report of the anti-goals |
| the selected oracles | `raw-oracles-dataset-training/<id>/…` (as today) | input of the tokens stage |

Per run, in the manifest the runner already writes: the commit of the code, the sha256 of the jar, the sha256 of the
configuration file (which holds the seed, `max-rank` and the name of the rules), the sha256 of the split CSV (the
commit of every project) and of the targets file of the experiment and validation projects.

Replicability then has two sides:

- **the same again**: the commit of a project, the jar and the configuration give the same census, the same ranks
  and the same datapoints, byte for byte (checked by the verification below);
- **what was done**: the census files of all the projects are published with the dataset (my estimate from the first
  pass: about 400 MB as text, a few tens of MB compressed). They say, for every assertion of every project, its group
  and whether it is in the dataset, so the distribution of the groups before and after the selection can be
  recomputed by anyone.

## Configuration

New keys of `oracles-dataset_config.json` (absent = no selection, the behaviour of today):

```json
"selection": { "seed": 20261211, "max-rank": 10, "rules": "kinds-v1" }
```

The new test methods of an experiment or validation project are passed as a file (class, test), written from
`walk/targets.csv` by a small script. A project with such a file selects every eligible row; a project without one
selects the ranks up to `max-rank`. One configuration file serves the whole run.

The walk numbers the assertions of the **original** test body (no helper inlined, nothing inside a lambda), the
census those of the normalised test, so the two numbers of an oracle can differ: in the first pass 261 new tests of
the experiment projects have more oracles than the walk counted (1,222 more, the assertions of inlined helpers) and
79 have fewer. The module therefore takes the test, not the oracle number. Matching each generated oracle to its row
of `targets.csv` (for `duplicate` and `seen`), and deciding whether the assertions of inlined helpers are evaluated,
belong to the design of the experiments; `target-coverage.py` assumed "oracle number = index + 1" and is to be
corrected there.

## Verification

1. **Unit tests**: the groups and the variants (one case per row of the table, and the three statement forms); the
   rank (same seed, same ranks; the order of the input rows does not change them; the rounds; a group smaller than
   the limit); the selective split (names keep their index, nothing else is produced); the census equals the split
   points of a full split.
2. **Nothing changes with the selection off**: the corpus gives the bytes of HEAD for both datasets.
3. **The census is complete**: on the corpus, the rows of the census are exactly the split test cases of the first
   pass (class, test, index), and the `target` of a row is the `target` of its datapoint.
4. **A selected oracle is the oracle of a full run**: on the corpus, with the selection on, every selected oracle
   that has a datapoint in the first pass has the same oracle datapoint and the same tokens datapoint, compared
   datapoint by datapoint (`tmp/gen/ab/compare-datapoints.py`); the class records are compared without `testCases`.
   The comparison runs under the constant identity hash, as every comparison of two jars since 2026-12-10.
5. **The same again**: two runs give the same census and the same datasets; the default and the constant identity
   hash give the same census (the census uses no symbol resolution).
6. **The two classes**: druid ends, with the selection of a fine-tuning project. firebase-admin-java ends as an
   experiment project (`SyncPointTest` not split), and once more as a check with every row eligible and `max-rank`
   10, so that the selective split is also exercised on `SyncPointTest`. Their counts go in the numbers document.
7. **Experiment and validation projects**: on those of the corpus, every datapoint of the first pass that belongs
   to a new test is generated and is the same, and no datapoint of another test is.

## Left to the builder

The classes and methods that hold the census, the groups and the ranks; how the splitter exposes its split points to
both uses; the writer of the census file and the exact shape of the report of the selected rows without a datapoint;
how the targets file reaches the module (the optional seventh argument of `oracles` is already the repository track of
the inference mode and must keep working); the names of the scripts. If two test cases of a class have the same name,
keep what a full run does today and say so in the plan.

## The parts of the second run

| Part | Content | State |
|---|---|---|
| 1 | selection before the split | this document |
| 2 | output format: one context file per project, one file per test class with identifiers | structure agreed 2026-12-11 (apache/curator 2,698 MB → 80 MB, smallrye-config 8,079 MB → 235 MB); own design next |
| 3 | JavaParser: corrected `FunctionalInterfaceLogic.getFunctionalMethod`, report upstream, the stargate cases traced, a two-hash check | steps proposed 2026-12-11 |
| 4 | runner: no time limits (also the 600 s one of the module), the new outputs, the constant hash, power and network checks | to plan |
| 5 | the run of the 1,558 repositories, its checks and the numbers document | after 1–4 |

## Amendments during the execution (2026-12-11)

Made by me after the whole-branch review of the code, for the author to check. Each one keeps a promise of this
document that the first implementation did not fully keep.

1. **A test case the split leaves whole.** The split does not split an `@Override` test case that returns a value
   or has parameters; a full run builds ONE datapoint for it, for its last assertion, named after the test case
   without `_split_N` (37 datapoints in 4 of the 351 projects of the first pass). The census lists that one
   assertion as a row with the index −1, so that "exactly the assertions for which a full run would try to build a
   datapoint" holds; it is ranked and selected like any other row.
2. **Nothing outside the selection is written.** With a selection, a datapoint that is not of a selected row is not
   written, and is named in the statistics (`datapointsNotSelected`).
3. **The target is checked on every project.** When a selected datapoint is built, its target is compared with the
   target of its row; a difference is named in the statistics (`targetMismatches`). The corpus is 29 projects of
   1,558: this gives the evidence on all of them.
4. **Names by file.** A class name can exist in two files of a project (22 of 351 projects in the first pass), so a
   row is identified by its file, its test (name and position) and its index: the key also hashes the file, and
   `selectedWithoutDatapoint` names `<file>#<test>_split_<index>` with counts, not a set of class names.
5. **Reasons.** A class that fails as a whole in the split or in the datapoint step is named in the statistics with
   the message of its failure (`classFailures`), so that a selected oracle without a datapoint has its reason in
   the outputs, as "Where everything is saved" says.
6. **Configuration.** The seed is required. A selection is refused with `keep-statements-after-last-assertion:
   true`, with a `split` or a `target` other than `assertion`, and with a repository track (the inference mode); a
   new-tests file is refused without a selection, and when given twice.
7. **The variant** also hides the names of lambda parameters and of variables declared inside a lambda, the sign of
   a number literal and the qualifier of the assertion (`Assert.`), as "its names hidden" says.
8. **More statistics**: the number of new tests given, and the names of the test cases not listed.
9. **The corpus of the checks** gets four more projects that contain the shapes the 29 do not: a test case left
   whole (3265795, and one of 70079288 / 95043105) and two test cases with one name (3621, 69931485).

Known limit, not changed: a new test is given to the module as class and method; if a class name exists in two
files, the tests of both are eligible (measured on the 126 experiment and validation projects of the first pass: no
old copy becomes eligible this way).

## Amendments after the corpus check (2026-12-13)

The corpus check of 2026-12-11 left three results open (`docs/issta2027-dataset-numbers.md`, section 8). The author
decided on 2026-12-13 to follow my three recommendations. They change this document as follows.

10. **The target of a row names the split class.** An assertion can name its own test class
    (`RedBlackTreeTest.<Integer>empty()`). The split renames the class, so the datapoint says
    `RedBlackTreeTestSTARSplitTest`; the census printed the name before the split (`…STARNormalizedTest`). The
    census now prints the target with the renaming of the split, so that "the `target` of a row is the `target` of
    its datapoint" holds (1 of 8,874 rows on the corpus). Group, variant, key and rank do not change.
11. **A stack overflow in one class does not stop a stage.** JavaParser can recurse without end on some types
    (apache/druid: `ResolvedReferenceType.compareConsideringTypeParameters`). Wherever the oracles stage or the
    tokens stage already drops one test case, one class or one oracle after an exception and goes on, it now does
    the same after a `java.lang.StackOverflowError`, and records it the same way (`classFailures`, the errors
    statistics, `testCasesNotListed`, `classesNotListed`). No other `Error` is caught: an `OutOfMemoryError` still
    stops the stage. This is what goal 3 needs for druid; the fix of JavaParser itself stays in part 3.
12. **The class names offered at a token step.** Goal 4 says a selected oracle has the token steps of a full run.
    On the corpus 7 of 2,820 selected oracles did not: the class names offered at a step came out of a hash map in
    an order that depends on which generated classes (`…STARSplitTest`, `…STARSplitTestPrefix`,
    `…STARNormalizedTest`) were in the package, and after the name of a package the generated classes themselves
    were offered. Two rules now hold in the tokens stage, with or without a selection:
    - the class names offered at a step are in alphabetical order (`String.compareTo`), in the dataset and at
      inference;
    - a class generated by the pipeline is never offered after the name of a package, as it is never offered
      elsewhere since Step 26.

    So the constraint "with the selection switched off the module behaves exactly as today" now reads: the oracles
    dataset has the same bytes; a tokens datapoint differs from the one of the first pass only in the order of the
    class names of a step and in the generated class names it no longer offers. Verification 2 and 4 compare the
    tokens datasets accordingly: without the selection against the first pass with this rule
    (`tools/gen/candidates_check.py`), with the selection against a full run of the same jar, byte for byte.

Known limit on 2026-12-13 (settled on 2026-12-14, items 13–16 below): an oracle that names its own test class has, at that token, a target that is not among
the candidates (the generated classes are never offered, Step 26). On the corpus: 1 oracle. In my message of
2026-12-11 I wrote that the class "must stay a candidate for its own oracles": that was wrong, it is not one today.

## Amendments of 2026-12-14: the test's own class

The author asked on 2026-12-14 to treat the oracle that names its own test class as a bug to manage properly. What
the checks of that day showed (first pass, 270,529 oracles, 23,088 split classes; ledger of the plan):

- 252 oracles name a generated class: 175 in code (fine-tuning 135, experiment 29, validation 11; 20 projects, 110
  of them in yegor256/takes), 77 only inside a string literal;
- such a datapoint is kept, and at the token of the class name its target is not among the candidates;
- the class cannot simply be added to the candidates: after the name of a class the tokens stage describes that
  class in the context of the next steps, with the body of every method, and the generated class holds every split
  test with its assertion;
- the **original** test class is a candidate today for its own split tests (it is a class of the package): chosen at
  inference, it would be described with the bodies of the original tests;
- the split renames the class with a regular expression on the printed text: also inside string literals (75
  literals in 28 classes: names of resource files, expected values) and comments, and not when the name is a type
  argument (2 classes);
- one datapoint names its test class in two ways: `…STARSplitTest` in the prefix, the target and the class record,
  `…STARSplitTestPrefix` in the bodies of the helper methods written into the context of the token steps.

The author decided on 2026-12-14: these oracles are ignored for the training and for the experiments, and reported
(the original name must not be offered either: it would show the model the original tests). Items 13–15 follow
from it; item 16 is the author's decision of the same day on the label.

13. **An oracle that names its own test class is not generated.** A row of the census is *excluded* when its target,
    outside string literals, character literals, text blocks and comments, contains an identifier equal to a form of
    the name of its test class: the original name, or that name followed by one of the suffixes of the generated
    classes. An excluded row stays in the census with `"excluded": "names-own-test-class"`, is not eligible, has no
    key and no rank, and is never selected, in a fine-tuning project and in an experiment or validation project
    alike; every other row has `"excluded": null`. The statistics count the rows the exclusion removed from the
    eligible ones (`assertionsExcluded`, by reason). The check is by name: an identifier that only has the name of
    the test class (another class of that name, a variable) is excluded too.
14. **The split renames names, not text.** The renaming of the test class (`TestUtils.renameTestClass`, used for the
    normalized class, the split class, the prefix class and the target of a census row) applies to the code of the
    text only, not to its string literals, character literals, text blocks and comments, and to whole identifiers:
    an identifier equal to the name, not preceded by a dot. So a type argument (`Consumer<CalcTest>`) is renamed,
    `"CalcTest.json"` is not, and a name after a dot stays as today.
15. **A split test never meets its own test class in the tokens stage.** For the datapoints of a test class, in the
    dataset and at inference: no form of that class is offered as a class name (at the start of an expression and
    after the name of its package); wherever the members of a form of that class are listed or the class is
    described, its test methods are left out; and no text of a datapoint names the prefix class: a record taken
    from the prefix class file names the class as the split class does (the only place left is `prefixFilePath`).
    *Which methods are its test methods (made precise on 2026-12-15, after the first corpus check of the round):*
    a method with a test annotation; a test case that overrides one of the superclass without its own annotation,
    with the copies and the stub the split makes of it; and, for one datapoint, the method that datapoint is made
    from. A method annotated with `@Override` only that returns a value or takes parameters is not a test method:
    the split leaves it whole, the tests of the class call it (`removeCommon(command)` inside an assertion), and
    it stays offered and described to them. When such a method ends with an assertion, the oracles stage also
    makes one datapoint from it (27 of 74,816 census rows on the corpus): that datapoint, and only that one, never
    meets the method. Known limits of these datapoints, older than this round and left as they are: the parameters
    of the method are not offered, so the datapoint is not complete when its target uses one; with two such
    overloads of one name, the second datapoint is given the first as its prefix.
16. **The label of the generated classes.** The author does not like `STAR` (it stood for a test written by the
    group) and agreed on 2026-12-14 to replace it: the generated classes are named `<Name>_NormalizedTest`,
    `<Name>_SplitTest` and `<Name>_SplitTestPrefix`. The split class still ends with `Test` (Maven runs it), the
    prefix class does not. Before the oracles stage generates anything for a project it lists the Java files of
    the repository that already have such a name (statistics `generatedNamesAlreadyPresent`: their paths from the
    root of the repository, written as the other keys of the file write a path, sorted; and a warning): on a
    fresh copy of a clone the list is empty; a file in it is a class of the project that the module would take for
    a generated one, and that it removes from the copy before the analysis, as it removes what an earlier run left
    (the runner must report a project whose list is not empty). In the file listings of the large run (472
    projects, 710,395 Java files) no file has such a name; 23 end with `SplitTest.java` or `NormalizedTest.java`
    without the underscore, which is why the underscore is part of the suffix. What the rename changes was checked
    by replacing the names in the output of the jar before and comparing with the new output (38 projects without
    and with the selection, firebase-admin-java, druid, the regression corpus). The census, the oracles datasets,
    the statistics and the generated files change in their names and in nothing else; so does the content of the
    tokens datasets. Two things move with the names and are not content. (a) Three lists of the contextual
    information of a token step (`invokedMethods`, `fields`, `enumConstants`) come in the order of a hash of names
    that hold the name of the generated class: with a shorter name their records can come in another order (the
    same records; the candidates of a step never move; no other list moves). (b) A generated file of a source
    with Windows line endings is sometimes written with Unix line endings: JavaParser detects the line ending of a
    text while it reads it in blocks, and a line break cut by the end of a block is counted wrongly; which file is
    hit depends on the length of the text, so on the length of the name (two files of one project changed in this
    check). This was already so before the rename (part 3 of the new run is the place to fix it). No byte of a
    dataset changed with the line endings of a generated file: the bodies of the methods have Unix line endings in
    every dataset.

The constraint "with the selection switched off the module behaves exactly as today" now reads, against the jar of
2026-12-13 (`sel2.jar`): the oracles dataset has the same bytes except in a class whose text has the name of the
class in a string literal, a comment or a position the old renaming missed; a tokens datapoint differs only by the
name of its own original test class, which is no longer among the class names, and by the name of the prefix
class, replaced with the name of the split class. Both are checked by rule, not assumed.

## Amendments of 2026-12-15: after the review of the follow-up rounds

17. **The test prefix of a datapoint is found by name and signature.** The tokens stage took the first method of
    the prefix class with the name of the datapoint. When the class has another method of that name (a helper
    overload next to a method left whole; two test cases of one name), the datapoint was built on the wrong method,
    and for a method left whole the right one, target included, could be described to its own datapoint. Now the
    method is the one with the signature of the datapoint; when several have the name and none matches, the oracle
    is recorded with an error and gets no token steps.
18. **The stub of an overriding test case is a test method by what it is**, not only through its copies: in a split
    or prefix class, a method annotated with `@Override` whose body is the one statement the split writes. Before, a
    stub whose test case had no selected split point (or no split point at all) and no `test` in its name was
    described to the other datapoints, so a selected datapoint could differ from the one of a full run.
19. **The two filters that keep the own test class away fail closed**: the removal of the own class from the class
    names happens also when the collection before it fails, and a method of the own class whose check fails is left
    out.
20. **A class the oracles stage drops at normalization is in its statistics** (`classesNotNormalized`: file and
    message, in the order met; an empty list when none), not only in the log. The same list for a class dropped by
    the tokens stage is NOT written in this part: every key of today's statistics files of the tokens stage is a
    test class file, and the four tools that read them (the regression corpus tool among them) take every entry as
    one. It comes with the new layout (part 2), whose `index.json` of the tokens dataset lists a class the stage
    could not process with `"failed": "<reason>"`. Until then such a class is the log line of the stage, and it is
    a class of the oracles dataset that the tokens dataset does not have (none in the 38 projects of the corpus).
21. **The position of the target is found by name and signature**, as the test prefix (item 17): the tokens stage
    looked for the split test case by name and, with two methods of that name in the split class, fell back to the
    local variables of the top level of the test prefix (the message "Target position not found" in the
    statistics). Now the method with the signature of the test prefix of the datapoint is taken; none or several
    with it: the fallback and its message, as before.

**A limit of goal 4, known and kept (2026-12-15).** When a method of the test class cannot be resolved, the stage
lists the methods of the class one by one, and that path also lists the method of an ancestor that the test class
overrides (without a body). If the unresolved method is a test case that a selection leaves out, the selected run
resolves the class as a whole and does not list it: the selected datapoint then has one method record less than
the datapoint of a full run. No target is involved. On the corpus the one-by-one path is taken by 69 datapoints in
4 classes of 2 projects. Left for a later cleanup (one rule for both paths).

**For the runner (part 4), from the same review:** fix the thread stack size (`-Xss`) of the run and count the
stack overflows per project; cap the trace a caught stack overflow writes to the log; scan the final datasets with
`CandidateLists.java` for "no own test method record, no prefix class name, no form of the own class among the
candidates" (it needs no second dataset).

**Open at that point, for the author (they change which datapoints exist):** whether the rows of test cases left
whole are excluded in the census; what to do with the assertions that the normalization inlines from a helper method
that stays described. Both decided on 2026-12-15: next section.

## Amendments of 2026-12-15 (afternoon): a risk of leak skips the oracle

The author's rule, given on 2026-12-15 after the report of part 1: "whenever there is a risk of leakage of
information I would suggest to skip the test and annotate this in the statistics [...] and to annotate why the test
has been skipped (to avoid loss of information). The same for the oracles that require its own class within the
oracle". The oracles that name their own test class already follow it (item 13). Three more cases do now. Nothing
is removed from the census: an oracle that is skipped keeps its row, with the reason.

22. **A test case the split leaves whole is not generated.** Its row (index -1) is excluded with
    `"excluded": "test-case-left-whole"`. Such a method (annotated with `@Override` only, with parameters or a
    returned value, ending with an assertion) is a hook that the tests of a base class call, not a test: its
    datapoint could not offer the parameters of the method. 27 of 74,816 census rows on the corpus (26 in one
    validation project, where they were not eligible; 1 selected in a fine-tuning project). The method itself stays
    offered and described to the tests of its class, as a helper (item 15).
23. **The origin of an oracle; an oracle copied from a helper method is not generated.** The normalization replaces
    a call to an auxiliary method of the test class with a copy of its body, so the assertions of the helper become
    oracles of the test. The helper stays in the class, and a datapoint describes it (the auxiliary methods of the
    class record, the methods of the context): its body shows the oracle, as it is written or as it was before the
    normalization rewrote it. So:
    - *The origin is recorded.* When the normalization copies the body of an auxiliary method into a test case,
      every statement of the copy of the body is marked with the signature of that method (for a helper called by a
      helper, the innermost one, whose body holds the statement). A statement that belongs to an ARGUMENT of the
      call is not a copy: when the test passes a lambda to a helper, or an assertion (`check(assertThrows(…))`),
      that text is the test's own and has no origin. The mark is kept in memory only: the normalized class is
      written exactly as before; and nothing of this runs without a selection.
    - *The census has it.* A row has the field `"inlinedFrom"`: the signature of the helper method its assertion was
      copied from (for example `"check(Invocation)"`), or `null` for an assertion written in the test case.
    - *The oracle was first skipped* (`"excluded": "inlined-from-helper-method"`, built and measured on
      2026-12-15). Replaced the same evening by item 25: the oracle is kept and the helper's body is hidden.
    - *An origin that cannot be established is said.* The origins of a class are computed on the normalized class
      in memory, with the functions the census uses, and the census reads the normalized file: when the two do not
      agree on a test case (its name, the number of its rows), the rows of that test case get
      `"inlinedFrom": "<unknown>"`. Since item 25 such a row is not excluded (the leak no longer depends on the
      origin); the check tool reports it. None on the corpus.
    On the corpus (the module, checked row by row against an instrumented copy of it): 22,811 of 74,816 rows are
    copies of a statement of a helper method (30.5%; 18 of 40 projects; 385 helpers). Of the 6,530 oracles selected
    before the change, 784 are; with items 22 to 24 the fine-tuning projects go from 5,232 selected oracles to
    4,655 (many groups have no other oracle to take the place; 56 of 1,221 groups disappear) and the experiment and
    validation projects from 1,298 to 1,248 (all 50 in firebase-admin-java). A comparison of texts cannot find these
    oracles: of a first count of 21,597 copies, only 3,434 had the text of a statement of the helper, even with
    every variable name ignored, because the normalization rewrites the copy (`Assert.assertEquals(…)` in the
    helper, `assertEquals(…)` in the test).
24. **An oracle whose text is in a method of its test class that the datasets show** (first excluded with
    `shown-by-method-of-test-class`; replaced the same evening by item 25, which hides those bodies). Some oracles
    are written in the test case and are also, with the same text, in another method of the class: a test whose
    `@Test` is commented out or that is disabled without a test annotation (the module takes it for a helper or a
    set-up method and describes it), a helper with the same check, a hook left whole. A row is excluded with
    `"excluded": "shown-by-method-of-test-class"` when the text of its assertion is contained in the text of the
    body of such a method: a method declared in the normalized test class, or in a type nested in it, that is not
    one of its test methods for the tokens stage (item 15: `TestClassScope.isTestMethodOfTestClass` without a
    datapoint). The two texts are printed the same way, without comments and without white space, and the assertion
    without its final semicolon (so `assertEquals(a, b)` is found in `Assert.assertEquals(a, b);`). On the full runs
    of the 38 projects, 357 of 10,210 datapoints show the text of their target in a method body: 282 come from a
    helper (item 23), 61 are of this kind, and 14 have it in a method of another class (JUnit's own
    `assertEquals(int, int)`, a utility class, a base class: texts like `assertEquals(expected, actual)`). These 14
    are not skipped: only the tokens stage knows the bodies a datapoint shows, and the texts are generic. The scan
    of the final datasets (part 4) lists them.

One reason per row. When several apply, the first of this order is written: `test-case-left-whole`,
`names-own-test-class` (with items 23 and 24 as first built the order went on with `inlined-from-helper-method`,
`origin-unknown`, `shown-by-method-of-test-class`; item 25 removed these three). The field `inlinedFrom` is filled
whatever the reason. An excluded row is not eligible, has no key and no rank, and is never selected, in a fine-tuning project
and in an experiment or validation project alike; the statistics count the excluded rows by reason
(`assertionsExcluded`, as before).

With the selection switched off nothing changes: the marks are not printed, every output of a full run is the same
byte for byte.

The other way to remove this leak, not taken: keep the oracle and hide, for its datapoint only, the helper it comes
from. It would keep these oracles (12,826 of the 57,609 eligible rows of the corpus), but the class record is shared
by the datapoints of a class, so the code that builds the prompt would have to hide the helper too. The author's rule
is to skip; the origin recorded in the census is what the other way would need, should it be wanted later.

## Amendment of 2026-12-15 (evening): the bodies are hidden, the oracles are kept (item 25)

After the numbers of items 23 and 24 the author asked whether, instead of skipping these oracles, the datasets could
simply not show the helper methods that hold assertions (as the other tests of the class are already not shown).
The proposal below was discussed (is the normalization right; the experiments on the bodies of the context; a
generated Javadoc) and approved by the author on 2026-12-15: "I agree with your recommendation, proceed with B and
keep track of everything for the paper". It is item 25. It replaces the exclusions of items 23 and 24; the origin
of item 23 stays recorded in the census.

**What the skip rule costs (measured on the corpus with the module of item 23, origins as the module records
them).** 22,811 of 74,816 oracles (30.5%) are copies of a statement of a helper method; 291 more have their text in
a method of their class that is shown. With them excluded: eligible rows 57,609 → 44,428; selected oracles 6,530 →
5,903. The fine-tuning projects lose 11% of their selected oracles (5,232 → 4,655: many groups have no other oracle
to take the place), 56 of 1,221 groups disappear, and the experiment and validation projects lose 50 of 1,298 (all
in firebase-admin-java, 174 → 124). 1,055 of 18,553 test cases have all their oracles from helpers and would give
no datapoint.

**How much these oracles weigh.** They are repetitive: 801 distinct variants for 22,811 oracles (28 per variant),
against 15,424 variants for the 52,005 oracles written in the tests (3.4 per variant). Five helpers hold 53% of
them (one helper of druid: 3,933 copies). The ranking already limits them: 784 of the 6,530 oracles selected before
this round (12%) come from a helper.

**What a datapoint shows of its own test class today** (read in the code on 2026-12-15):

| Place | Today |
|---|---|
| Class record, `testCases` | every split test case of the class, **with its body and its target** |
| Class record, `auxiliaryMethods`, `setupTearDownMethods` | every helper and set-up method with its body; a test whose `@Test` is commented out is a helper here |
| `invokedMethods` of the test prefix | the full record, with body, of every method of the class the prefix calls: a helper, and also another test |
| Context of a token step (`invokedMethods`, the methods of a class record) | the test methods are left out (item 15); helpers, set-up methods and hooks are written with their bodies; constructors are not filtered; the methods of a type nested in the test class are not filtered at all, its test methods included |

**The rule.** For the datapoints of a test class, in the dataset and at inference, in every place of the
table: the record of a method (or constructor) declared in a form of that class, or in a type nested in it, is
written **without its body and without its Javadoc** when the method

- (a) is one of its test methods (item 15; in the context they stay left out altogether, as today), or
- (b) holds an assertion: a call whose name is the name of a JUnit assertion, or an `assert` statement, anywhere
  inside it (the definition the module uses to find the oracles).

The record itself stays where it is written today (name, signature, parameters, return type, modifiers,
annotations), and the method stays offered as a candidate where it is today: an oracle can call it. A record without
body is written as the records of library methods already are (`"body": null`, `"javadoc": ""`). Helpers and
set-up methods without assertion are written in full, as today.

**What it changes.** 694 of the 7,088 methods of the test classes of the corpus that are not annotated tests hold
an assertion (in 398 of 2,808 classes; 26% of the text of these bodies). Every helper an oracle is copied from holds
one (385 of 385 on the corpus).
The census keeps `inlinedFrom` as information and no longer excludes for it; the reasons left are
`test-case-left-whole` and `names-own-test-class`. The oracles of items 23 and 24 are selectable again.

**What the model loses.** The body of one helper in ten. When the call was copied into the test, the prefix holds
those statements already. When the helper is only called inside an expression, or could not be copied, the model no
longer reads what it checks.

**Not a leak, but to know.** An oracle copied from a helper is often one of many copies (one test of druid calls a
helper more than 400 times), and the earlier copies are in its prefix. The limit of 10 per group bounds this for
the training; for the evaluation `inlinedFrom` lets the results be reported with and without these oracles.

**The details fixed with the decision** (my calls, for the author to check):

- *Which class.* The test class of the datapoint in all its forms (original, normalized, split, prefix) and the types
  nested in it. A type nested in the test class is part of the test class for item 15 too: its methods with a test
  annotation (`@Test` in a `@Nested` class) are left out of the candidates and of the context (before, a nested type
  was not recognised and was written whole). Its other methods stay candidates and stay described, without body when
  they hold an assertion: the other rules of item 15 (an overriding test case without annotation, the copies and the
  stub of the split) describe the methods of the class itself, which the oracles stage splits; the methods of a
  nested type are never test cases. The ancestors
  of the test class and the other test classes of the project are not concerned: no oracle is a copy of their
  methods, and a method of them that a prefix calls is context like any other.
- *Where.* The class record (`testCases`: every record without body and Javadoc; `auxiliaryMethods` and
  `setupTearDownMethods`: those that hold an assertion), the `invokedMethods` of the test prefix, and the context of
  the token steps (methods and constructors). In the dataset of a full run and of a selected run alike, and at
  inference: this is a rule of the datapoints, not of the selection.
- *The census.* `inlinedFrom` stays; the reasons are `test-case-left-whole` and `names-own-test-class`. The
  statistics of the oracles stage count the rows with an origin (`assertionsFromHelperMethods`) and those of an
  unknown origin (`assertionsOfUnknownOrigin`).
- *The origin in the datapoint.* Not in this part: the datapoint gets the field with the new layout (part 2), which
  rewrites every datapoint anyway. Until then the origin of a datapoint is its census row (same file, test name and
  index).
- *A record that has no body text* (a default constructor, an implicit accessor of a record, `values()` of a nested
  enum) is written as before: hiding concerns a body that exists.
- *The fields of the class record* are written as before, with their initializers: on the corpus none of the 7,924
  fields of the test classes holds an assertion in its initializer.
- *No generated Javadoc* for a method whose body is hidden: a summary of a helper that asserts is the oracle in
  words, and it would add to the dataset a text that depends on a model.
- *Not skipped, as before:* a datapoint whose target text is only in a method of another class (14 of 10,210 on the
  full runs of the 38 projects: JUnit's own code, a utility class, a base class).

**For the paper** (the author asked to keep track of everything): the numbers of this round, the choice between
skipping and hiding with its reasons, and the limits are in `docs/issta2027-dataset-numbers.md`, section "Leaks
through the test class".

**How it is checked.** (1) Old and new datasets compared record by record: every difference is the body or
the Javadoc of a method of the own test class that is a test method or holds an assertion. (2) A scan of the new
datasets: no such record has a body; no datapoint has the text of its target in a method of its own test class.
(3) For every project, every helper named by `inlinedFrom` is one whose body is hidden. (4) The selection is the
one of before items 23 and 24, but for the test cases left whole. (5) A type nested in a test class: the candidates
and the records that go away are its test methods.

## Amendments of 2026-12-16: three rules the author decided (items 26-28)

The author's answers of 2026-12-16 to the open points of the report on item 25: the oracles that are not JUnit
assertions are excluded; the lists written in a hash order are sorted by name; a set-up or tear-down method is
never a test case.

26. **An oracle that does not start with a JUnit assertion is not generated.** The tokens stage builds the token
    steps of a target only when its first token is the name of a JUnit assertion the module knows
    (`JUnitAssertionType`: `assertEquals`, …, `assertThat`, `fail`); for any other target it writes an error and no
    datapoint. Until now the census did not know: such a row could be selected, and its place in the selection was
    lost. Measured on the 40 projects of the corpus (the census of the pass of 2026-12-15): 544 of 74,816 rows
    (0.73%), 107 of them eligible, 45 selected (the 45 selected oracles "not a JUnit assertion call" of the 84
    without tokens datapoint); 8 projects; 450 are copies from a helper (firebase: `TestEvent.assertEquals(…)`, 436
    rows; druid: `DruidExceptionMatcher.assertThat(…)`, 72). The others: a call on `this` or on a variable
    (`this.assertThat(…)`, `softly.assertThat(…)`, `snapshot.assertAll(…)`), a Java `assert` statement (6), a
    declaration (`final IllegalStateException e = assertThrows(…)`, 1), a call of a project class.
    - A row of the census is excluded with the reason `not-a-junit-assertion` when the first token of its target is
      not the name of a `JUnitAssertionType`. The first token is taken as the tokens stage takes it
      (`Antlr4Utils.tokenizeSnippet`), by ONE function that the census and the tokens stage both call. The check of
      the tokens stage stays (a full run without a selection still meets such targets); with a selection it must
      never fire.
    - The reasons and their order (the first that applies is written): `test-case-left-whole`,
      `names-own-test-class`, `not-a-junit-assertion`. The statistics count the new reason with the others
      (`assertionsExcluded`).
    - **A JUnit assertion written with its package is a JUnit assertion.** 7 of the 544 rows are
      `org.junit.Assert.assertEquals(…)` or `org.junit.jupiter.api.Assertions.assertEquals(…)` in the source: the
      function that removes the class of an assertion (`TestUtils.withoutAssertionClasses`, a text replacement)
      removes `Assert.` and leaves `org.junit.assertEquals(…)`, which is no Java. It now removes the whole
      qualifier for these two classes (`org.junit.Assert.`, `org.junit.jupiter.api.Assertions.`), in the target
      and in the method bodies it is applied to. Nothing else of that function changes. Such a row is then an
      ordinary JUnit row; whether it gets its tokens datapoint is seen in the check on the corpus, and reported.
    - Cost, measured: 107 eligible rows leave the selection; the 45 selected ones are replaced by other rows of
      their groups (a group that held only such rows disappears: counted in the check).
27. **The lists of the context of a token step are written in the order of their names.**
    `TokensUtils.generateTokenStepContextualInfo` fills `invokedMethods`, `invokedConstructors`, `fields` and
    `enumConstants` (and `currentClasses`, `returnClasses`) by walking hash maps: the order of the records is the
    order of the hashes of the keys in the table, which moved for 62% of the datapoints when the generated classes
    got a shorter name (the check of the rename, 2026-12-15), though no content changed. The order is now defined
    on what a record says, so that it can be checked on the dataset itself:
    - `invokedMethods`, `invokedConstructors`: by `identifier` (the name), then by `signature`;
    - `fields`: by `identifier`, then by `fullSignature`;
    - `returnClasses`, `currentClasses`: by `identifier` (the simple name), then by `packageIdentifier`;
    - `enumConstants`: by the constant.
    The comparison is `String.compareTo` (the same on every machine and locale; a missing value counts as the
    empty text). Records that these values do not tell apart keep the order of a walk of the maps in the order of
    their keys (the keys are qualified names: the class, a dot, the name), so the order never depends on a hash.
    The dataset and the inference use the same function. The candidates of a step are not touched (their order
    has been fixed since Steps 21, 24, 51 and item 12). `currentClasses` is always empty in the datasets (the
    stage asks for the light form), before and after. Check: every list of every datapoint of the corpus holds the
    records of before (the same records, the same number of times) and is in this order; nothing else differs.
    (Corrected on 2026-12-16, before the review of the task: the first text said "in the order of the keys of the
    map" and also "sorted by the name of the record"; the keys are qualified names, so the two were not the same
    order, and the order of the keys cannot be read back from a record.)
28. **A set-up or tear-down method is never a test case.** `TestUtils.isTestCase` takes a method annotated with
    `@Override`, without a test annotation, for an overriding test case when its name holds `test` or it has an
    assertion; `distributeMethods` asks this before it looks at the set-up and tear-down annotations. So druid's
    `RunAllFullyWidgetTest.tearDown()` (`@AfterEach @Override`, with assertions) is split as a test case (2
    selected datapoints on the corpus). Now a method with one of the eight life-cycle annotations of JUnit
    (`@Before`, `@After`, `@BeforeClass`, `@AfterClass` of JUnit 4; `@BeforeEach`, `@AfterEach`, `@BeforeAll`,
    `@AfterAll` of JUnit 5: a new `JUnitAnnotationType.isLifecycleAnnotation`) and no test annotation is a set-up
    or tear-down method, whatever its other annotations, its name and its body: `isTestCase` answers no, and
    `distributeMethods` puts it in the set-up and tear-down methods. (Corrected on 2026-12-16, before the review of
    the task: the existing `isSetUpTearDownAnnotation` is true for EVERY JUnit annotation that is not a test
    annotation, `@Tag`, `@DisplayName`, `@Disabled`, `@Timeout` among them; with it an overriding test case
    `@Override @Tag("slow") void testX()` would have stopped being a test case. That function and its one use,
    for the methods without `@Override`, are left as they are.) A method with a test annotation stays a test case (as today, even
    with a second annotation). Its record stays in `setupTearDownMethods`, without body when it holds an assertion
    (item 25); it is no test method of its class for the tokens stage (`TestClassScope` asks `isTestCase`).
    What follows from the rule, and is accepted:
    - An overriding set-up or tear-down method that was NOT taken for a test case (no `test` in its name, no
      assertion: a plain `@BeforeEach @Override setUp()`) was an auxiliary method, because the `@Override` branch
      came first. It is a set-up or tear-down method now: its record moves from `auxiliaryMethods` to
      `setupTearDownMethods`, and a test (or a helper of a test) that calls it directly keeps the call: only
      auxiliary methods are copied into the tests. Such a method holds no assertion of its own, so no oracle row
      of its own is lost (with `split: assertion`, the only split a selection accepts); but the copying is
      recursive: when it CALLS a helper that holds assertions, a test that called it directly used to get the
      helper's assertions as oracles, and no longer does (the call stays). The check on the corpus lists such rows
      apart (rows gone from a test case that is not a set-up or tear-down method).
    - A method that WAS taken for a test case is no longer normalized or split: its place in the generated files
      moves, and the filter of the new tests no longer marks it.
    - The test cases after it in its class get a smaller ordinal. The key of a census row hashes the ordinal
      (`OracleRanking`), so the rows of those test cases get another key, and their rank and their selection can
      change, in whatever group they are, also when the method itself had no row.

**Verification of items 26-28** (on the 40 projects, against the pass of 2026-12-15, constant identity hash).
(1) The census: the same rows but those of the methods of item 28, which are gone; the same `target` but for the
rows of the seven qualified JUnit calls; `excluded` is the new reason exactly for the rows whose first token is no
JUnit assertion name and that have no earlier reason; every key, rank and selection that changes belongs to a
group that held such a row, a row of the seven, a row of item 28, or a row of a class where the ordinal of a test
case moved (item 28: such classes are found by comparing the ordinals, listed, and each must hold a method that
was a test case and is a set-up or tear-down method now). (2) With the selection, no selected oracle is
refused by the tokens stage for this reason (the message "Assertion do not start with JUnit api": 0 for selected
rows). (3) Full runs: every datapoint equals the one of before but for the order of the lists of item 27 (the
same records in each list), and each such list is in the order of item 27; the classes touched by items 26 and 28
are listed and read. (4) The permanent checks of the datasets (the own test class, the
hidden bodies) at 0, as before. (5) A selected run equals the full run of the same code on the selected oracles.

## Decisions and who made them

- The author (2026-12-11): the groups (assertion method and kinds of arguments), a random choice with a seed, at
  least one per group; generate the ranks 1–10; approach B; for the experiment projects all the oracles are
  considered, the ranking selects only for the training. This document approved.
- My calls, for the author to check: a chain of calls keeps its length up to three; `<instanceof>` is its own kind;
  the variant and the rounds ("different called methods first"); the key is a hash of the row, not a generator; the
  value of the seed (20261211); the census is JSON lines; the selection is switched on in the configuration file and
  off by default; no mode that reads a published census; eligibility by test, not by oracle number.
- The author (2026-12-13), on the three open results of the corpus check: "I follow your recommendations": fix the
  tokens stage (item 12), the target of the census (item 10), the stack overflow (item 11).
- My calls on 2026-12-13, for the author to check: the fixed order of the class names is the alphabetical one (the
  alternative, keeping the hash order and never putting a generated class in the map, changes fewer datapoints of
  the first pass but rests on every path that fills the map; the alphabetical order holds by construction, also
  between the dataset and the inference); only the class names are sorted (the other candidates have had a fixed
  order since Steps 21, 24 and 51); only `StackOverflowError` is caught; the own split class of an oracle stays
  not offered.
- The author (2026-12-14): the class names in alphabetical order are fine (the list can be shuffled when the prompt
  is built); the oracles that name their own test class are ignored for the training and the experiments, and
  reported; the original name must not be offered.
- The author (2026-12-14): the label `STAR` is replaced; "I agree with _SplitTest".
- My calls on 2026-12-14, for the author to check: the exclusion happens in the census (the row stays, with its
  reason); it is decided by name, not by resolving the name; the original test class is no longer a candidate for
  its own split tests; the split no longer renames inside string literals and comments, and renames whole
  identifiers; the context names the class as the split class does.
- The author (2026-12-15): whenever there is a risk of leak, the test is skipped and the reason is recorded; the
  same for the oracles that name their own test class.
- My calls on 2026-12-15, for the author to check: the rule applies to every oracle copied from a helper method
  (29% of the oracles of the corpus), not only to those whose text is found in the helper; the origin is recorded by
  the normalization, not guessed from the texts; one reason per row, in a fixed order; a disagreement between the
  normalization and the census excludes the rows of the test case.
  Also skipped: an oracle whose exact text is in a method of its test class that the datasets show (item 24). Not
  skipped: an oracle whose text is only in a method of another class (14 of 10,210 datapoints; generic texts).
- The author (2026-12-15, evening), after the numbers: the oracles copied from helper methods are kept and the bodies
  that show them are hidden (option B of three); "keep track of everything for the paper".
- My calls on 2026-12-15 (evening), for the author to check: the rule covers the test class and the types nested in
  it, not its ancestors nor the other test classes; the body and the Javadoc are hidden, the name and the signature
  stay offered; no generated Javadoc; the origin goes into the datapoint with the layout of part 2; a row of unknown
  origin is reported, not excluded.
- From the author's earlier decisions (2026-11-30, 2026-12-03/04), as I read them, for the author to check: no limit
  for the experiment and validation projects at generation time; every oracle of their new tests is generated and
  the choice is made at evaluation time. (On 2026-12-11 I had first proposed the ranks 1–10 among their targets; the
  review of this document showed that it would contradict those decisions.)

- The author (2026-12-16), on the open points of the report on item 25: the oracles that are not JUnit assertions
  are excluded ("Yes"); the three lists in hash order are sorted by name ("ok, I agree"); a set-up or tear-down
  method is never a test case ("I agree"); a fixed line ending for the generated files and no carriage return in
  the Javadoc texts, in part 3 ("Ok, I trust you"); everything of the earlier runs is removed and the final run
  starts from a sterile environment.
- My calls on 2026-12-16, for the author to check: "not a JUnit assertion" is decided by the first token of the
  target, as the tokens stage decides it (so `this.assertThat(…)`, a Java `assert` statement and a declaration
  with `assertThrows` are excluded too); a JUnit assertion written with its package is kept, by repairing the
  removal of its qualifier (7 rows on the corpus); every list of the context that is filled from a hash map is
  sorted, not only the three that were seen to move (`invokedConstructors`, `currentClasses`, `returnClasses` are
  filled the same way); the order is by the name the record shows, then its signature, with `String.compareTo`
  (not by the key of the map, a qualified name that the record does not hold: an order one can check on the data,
  and the order of a completion list); one of the eight life-cycle annotations wins
  over `@Override`, a test annotation wins over both (not "any JUnit annotation that is no test annotation", which
  is what the existing function of the module answers: corrected before the review of the task); the ordinals of
  the test cases after a method that is no longer a test case move, and with them the keys of their rows (the
  alternative, a key without the ordinal, would change every key of every project).
