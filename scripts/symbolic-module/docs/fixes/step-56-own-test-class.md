# Step 56 – A split test never meets its own test class in the tokens stage

**Date:** 2026-12-14
**Branch:** `22-test-processing-refactoring` (Task 15 of `.superpowers/sdd/2026-12-11-selection-before-split`, spec item
15 of `docs/superpowers/specs/2026-12-11-selection-before-split-design.md`, "Amendments of 2026-12-14")
**Files changed:**
- `src/main/java/star/tracto/preprocessing/utils/TokensUtils.java`: the forms of the test class of the datapoints
  (`setOwnTestClass`, at the start of `generateTokenSteps` and `generateInference`); no form offered as a class name
  (the root, the classes of a package, the member types of a class); the record of a form written into the contextual
  information without its test methods (`contextClassRecord`); a field or local variable of the prefix class named as
  in the split class
- `src/main/java/star/tracto/preprocessing/utils/TestUtils.java`: `processTestClassForContextualInfo` (the record of a
  class without its test methods, kept on its node under its own key); `prefixClassRenaming` (the records built from
  the file of a prefix class name the split class); `isTestCase` (fix round 1: the condition of a test case taken out
  of `distributeMethods`, which uses it and behaves as before)
- `src/main/java/star/tracto/preprocessing/utils/TestClassScope.java` (fix round 1): `isTestMethodOfTestClass`, the test
  methods of a form of the own test class; `methodsOneByOne` uses it for the methods of the test class
- `src/main/java/star/tracto/preprocessing/utils/TestCaseSplitter.java` (fix round 1): `isSplitName`, `isSplitNameOf`
  (the split delimiter stays written once)
- tests: `OwnTestClassTokensTest` (new, end-to-end, in `star.tracto.preprocessing` next to `TokensFixture`, which is
  package-private there); `ClassCandidatesOrderTokensTest` and `ClassNamesTokensTest` (expectations corrected, below)
- tools: `tools/gen/candidates_check.py`, `tools/gen/CandidateLists.java`, `tools/gen/test_candidates_check.py`

## Problem

Found by the checks of 2026-12-14 (spec, "Amendments of 2026-12-14"):

- The **original** test class was a class candidate for its own split tests: it is a class of the package (vavr:
  `RedBlackTreeTest` among the 248 class names of a step of `RedBlackTreeTestSTARSplitTest`). Chosen at inference, it
  would be described with the bodies of the original tests, which hold the targets.
- The test methods were never *offered* (every list of the members of a class drops the methods annotated as tests,
  `TestClassScope.isTestMethod`, Step 46), but they were **described**: the record of a class written into the
  contextual information (`TestUtils.processTypeDeclarationForContextualInfo`) holds every method with its body. A
  value of a form of the test class writes that record: a local variable of the prefix class (`CalcTest other = new
  CalcTest();` is `CalcTestSTARSplitTestPrefix other` in the prefix), a field, the result of a helper method that
  returns the class, a local variable of the original class (a qualified `com.acme.CalcTest` is not renamed by the
  split). In the fixture of `theTestMethodsOfTheOwnClassAreNeverOfferedNorDescribed`, before this step: the record of
  `CalcTestSTARSplitTestPrefix` with `testOther_split_0`, `testTwo_split_0`, `testTwo_split_1` and `testCopy_split_0`
  (the body of `testTwo_split_1` holds the target of `testTwo_split_0`) at every step after `(` and `,` of
  `testOther_split_0` (the type of `other`), after `other` and after `copy` (the return class); and the record of the
  original `CalcTest` with the original tests (`testTwo`, `testOriginal`, their assertions included) at every step after
  `(` and `,` of `testOriginal_split_0` (the type of `original`) and after `original`.
- One datapoint named its test class in two ways: `…STARSplitTest` in the prefix, the target and the class record,
  `…STARSplitTestPrefix` in the records built from the prefix class file, which is the class the tokens stage parses
  (the bodies of the helper methods, the declaration of a local variable, a constructor). First pass, takes:
  `…STARSplitTestPrefix.CONTENT_LENGTH` 948 times in the contextual information of one project.

## Fix

The forms of the test class of a datapoint are `OwnTestClass.forms` of the identifier of its test class record: the
original name and that name followed by the suffix of each generated class (`NamingConvention`). The same rules in the
dataset and at inference (`setOwnTestClass` is called by both entry points of the stage, which are its only ones):

1. **No form is offered as a class name.** The class names of a step are the keys of the class identifiers of the
   step; the only places that put names there are the root (`updateHashMapOfRootClassIdentifiers`, which already
   removed the generated classes), the classes of a package after its name (Step 44) and the member types of a class
   after its name; every other place copies one of these maps or a subset of it. A form is left out at those three
   places, by name (as the census decides, Step 13 of the plan): a class of another package with the same simple name
   is not offered either. Since the map never holds a form, a form is also never matched as a class name, so its
   static members, its constructors and its record are never reached that way (at inference, a form the model
   generates is an unknown name). Another test class of the package is offered as before.
2. **The test methods of a form are never offered nor described.** A test method of a form of the own test class
   (`TestClassScope.isTestMethodOfTestClass`, fix round 1) is a method declared in it for which any of these holds:
   (a) it has a test annotation (`TestClassScope.isTestMethod`, Step 46); (b) the oracles stage counts it as a test
   case (`TestUtils.isTestCase`, the condition `distributeMethods` uses: a test annotation and a body, or `@Override`, a
   body and a name that holds `test` or an assertion: a test case that overrides one of the superclass without its own
   test annotation, which the split keeps as its only mark); (c) in the split or the prefix class, a split name
   (`<case>_split_<n>`: the prefix copy of an overriding test case can hold no assertion yet and have no `test` in its
   name); (d) in the split or the prefix class, the stub the split leaves with the name of an overriding test case
   (`@Override`, body `System.out.println("Method Overriding!")`): a method annotated with `@Override` whose name has
   split test cases in the class (with a selection, a test case without a selected split point keeps its stub but has
   no copies: that stub is still listed and described when its name holds no `test`; its body is the `println`, and
   that test case has no datapoint). For any other class the test methods stay those of (a), as before.
   - **Lists of members.** Every list of methods of the stage takes the filter `Test` (`TokensUtils.hasAnnotation`),
     which for a method declared in a form of the own test class is (a) to (d): the methods callable without a
     receiver (the root: `updateHashMapOfTestClassMethodIdentifiers`, also through `TestClassScope.methodsOneByOne`
     when the test class cannot be resolved as a whole), after `this.`, after a class name, after a value
     (`collectMembersOfTypes`, `processReturnClass`), after `X::`. The method records (`invokedMethods`) are built only
     from the method references, which are filled only from these lists (at the root and after `(` and `,`, from the
     root methods), so no test method record of a form reaches the contextual information.
   - **Class records.** Every class record of the contextual information is built at one of three places of
     `generateTokenStepContextualInfo` (the current classes, written only when the contextual information is not light,
     which the stage never asks for; the return classes; the class of a field or variable); all three go through
     `contextClassRecord`, which gives the record of a form (by qualified name: package of the test class and a form)
     without its test methods. That record is kept on the declaration under its own key (`CONTEXT_TEST_CLASS_RECORD`):
     the original test class is described with all its methods to the split tests of another test class, from the
     other key, as before.

   Before fix round 1 the definition was (a) only: the copies and the stubs of an overriding test case were written
   into the contextual information with their bodies (a later prefix holds the earlier targets), in every datapoint
   of the class, at the steps after `(` and `,`, and kept in the class record (found by the review of the step).
3. **No string names the prefix class, but `prefixFilePath`.** A record built from a node of the file of a prefix
   class (`prefixClassRenaming`: the file name of the compilation unit ends with the suffix of the prefix class) names
   it as the split class: every identifier of the code of each string of the record equal to the name of the prefix
   class becomes the name of the split class (the literals and the comments are left, as the split leaves them). The
   class records, the method and constructor records (also those built without a declaration, from their declaring
   type: the default constructor of the prefix class, written after `other.`), and the declaration of a field or local
   variable. The renaming depends on the node only, so a record kept on its node is right for every datapoint. The
   prefix and split classes are printed from one text, renamed in the same places (`TestUtils.renameTestClass`), so
   the renamed text is the text of the split class. The file paths are not changed.

Not changed: an oracle whose target names its own test class is excluded by the census (Task 13); without a selection
such a target can still reach the stage, and the step of the name then has its target missing from the candidates (as
for the generated names since Step 26). The stage adds no exclusion.

## Tests

`OwnTestClassTokensTest` (end-to-end, `TokensFixture`):

- `noFormOfTheOwnTestClassIsOfferedAsAClassName`: `CalcTest` and `OtherTest`, public, in `com.acme`, with their source
  classes (`Calc` has two member types, `Part` and one named `CalcTest`): no step of an oracle of `CalcTest` offers a
  form of `CalcTest`; `OtherTest` is offered at each step that offers class names; the oracle of `OtherTest` is
  offered `CalcTest` and not `OtherTest`; after `assertEquals(1,com.acme.` the candidates hold `Calc` and `OtherTest`
  and no form; after `assertEquals(1,com.acme.Calc.` they hold `Part` and not `CalcTest`;
- `noFormOfTheOwnTestClassIsOfferedAsAClassNameAtInference`: the inference of `testQualified_split_0` (a local server
  plays the model, as in `ClassCandidatesOrderTokensTest`): the same at every step it sends;
- `theTestMethodsOfTheOwnClassAreNeverOfferedNorDescribed`: a test with `CalcTest other = new CalcTest();` and
  `assertEquals(1, other.helper());`, one with two assertions, one with `copy().helper()` (`copy()` returns the class)
  and one with a local variable of the qualified original class: no candidate and no method record of the contextual
  information is a `…_split_<n>` or a test method, and no body holds the target of a datapoint of the class; the class
  is still described (records named `CalcTest` and `CalcTestSTARSplitTest` with `helper` and `copy`); no string but
  `prefixFilePath` holds `STARSplitTestPrefix`;
- `noTextOfADatapointNamesThePrefixClass`: a helper `limit()` and the constructor of a member type `Box` use
  `CalcTest.LIMIT`: the serialized class entry holds `STARSplitTestPrefix` only in `prefixFilePath`, and the bodies of
  `limit` and of the constructor of `Box` in the contextual information hold `CalcTestSTARSplitTest.LIMIT`;
- `noTextOfADatapointNamesThePrefixClassAtInference`: every token step the inference sends holds `STARSplitTestPrefix`
  only in `prefixFilePath`, and one holds `CalcTestSTARSplitTest.LIMIT`;
- `theSplitsOfAnOverriddenTestCaseAreNeverOfferedNorDescribed` (fix round 1): an abstract `BaseTest` with
  `@Test testAdd()` and `@Test shouldSub()`; `CalcTest extends BaseTest` overrides both with `@Override` only, each
  with two assertions, and has an ordinary test case with two assertions, a helper method and a test case with a value
  of the class and one of the original class: the overridden test cases have datapoints (`testAdd_split_0/1`,
  `shouldSub_split_0/1`); no candidate and no method record is a split test case or has the name of a test case, no
  body holds a target of the class, the helper is offered, the class is described from both files. Before the fix the
  stubs `testAdd`, `shouldSub` and the copies `testAdd_split_0/1`, `shouldSub_split_0/1` were described (with their
  bodies) at 25 steps each; none was offered (they are `void`: a call that must give a value offers no `void`
  method);
- `theSplitsOfAnOverriddenTestCaseAreNeverOfferedNorDescribedWhenTheMethodsAreCollectedOneByOne` (fix round 1): the same
  with a helper whose signature cannot be resolved (`TestClassScope.methodsOneByOne`).

Against the code before the step all five fail (`CalcTest offered after assertEquals(`; `testOther_split_0 described
after "assertEquals("`; the name of the prefix class outside `prefixFilePath`). Each part checked by a mutation (one
change at a time): the filter of the root, of a package, of the member types; the record with the test methods; the
renaming of the class record, of a method record, of a field, of a declared constructor, of the default constructor;
the own test class not set at inference: each makes at least one test fail. The renaming of a method record built
without a declaration has no test: the methods the solver adds to a member enum (`values()`) are not offered today,
so their records are never written. Fix round 1, the same way: (b), (c), (d), the filter of the lists, the filter of
the class record, the filter of `methodsOneByOne`: each removed alone makes a test of round 1 fail.

`ClassCandidatesOrderTokensTest` (Step 55) reads the oracles of `NamesTest`, whose own test class it expected among the
candidates: `PACKAGE_CLASSES` no longer holds `NamesTest` and the class names of a step must not hold it
(`theClassNamesOfAStepAreInAlphabeticalOrder`, `theSameAtInference`); after `com.acme.` the candidates hold `Apple` and
`ZooTest` and not `NamesTest` (`noGeneratedClassAfterAPackageName`). `ClassNamesTokensTest` (Step 26) reads an oracle
of `ClockTest`: `ClockTest` moves from the names that must be offered to those that must not
(`onlyTheClassesVisibleByTheirSimpleNameAreOffered`).

## The comparison tool

`tools/gen/candidates_check.py` accepts, besides the changes of Step 55, the two changes of this step, and counts them
in a second line (`own test class (Step 56): N names removed from the candidates, the prefix class renamed in M old
datapoints`):

- the own test class of a datapoint (the identifier of its test class record without a generated suffix, printed by
  `CandidateLists.java` as `ownClass`) removed from a candidate list (with `old'` the old list without the generated
  names and without that name, the rule of Step 55); a new list that holds a form of the own test class is another
  difference, also when it equals the old one;
- the name of the prefix class of the own test class, a whole identifier, replaced by the name of its split class in
  the strings of the old datapoint before its md5s are computed (`CandidateLists.java --rename-prefix-class`, used for
  the old folder only; the values of the fields `prefixFilePath` are left; `renamed` counts the strings changed). A
  new string that still names the prefix class where the old one does is another difference.

`test_candidates_check.py`: 62 tests (42 before). Changed: the two tests that compare a whole `Comparison`
(`test_identical`, `test_changed_as_allowed`: the tuple has two more fields, `own_removed` and `renamed`, 0 and
`False` there); the generated names of the shared old steps of the whole-tool tests are those of another test class
of the package (`ZooTestSTARSplitTest`, `ZooTestSTARNormalizedTest`, they were `ATest…`, a form of the own test class
of the datapoints, which a new list may no longer hold: three tests compare a folder with itself or with a part of it,
their expected counts are the same); the whole-tool class record has a `prefixFilePath`. Fix round 1: the option
`--list-other` prints one line for every datapoint (and test class) with another difference,
`other datapoint: <class file>#<test> (<n> differences, the first: step <s> field <f>)` (by default only the first 10
differences are printed); 64 tests.

Sanity runs on real data: a tokens dataset of the jar of 2026-12-13 (`tmp/gen/ab/sel2-off/963617`) against itself:
34 compared, 34 other differences (every datapoint offers its own test class), the prefix class renamed in 17 old
datapoints (17 by an independent count in Python), 2.2 s; one project, 963617, run with the jar of the commit before
this step and the jar of this step, both under `-XX:hashCode=2` on fresh copies: the oracles dataset byte-identical; the
tokens dataset `compared 34, identical 0, changed as allowed 34 (246 steps changed, 0 generated names removed), other
differences 0`, `246 names removed from the candidates, the prefix class renamed in 17 old datapoints`, exit 0; no string
of the new dataset holds `STARSplitTestPrefix` outside `prefixFilePath`.

## What the comparison with the jar before will show

`candidates_check.py` accepts only the two changes above. Rule 2 changes other datapoints too, which it reports as
other differences (field `contextualInfos`, and `nextPossibleProjectTokens` where a `void` method was offered); they
are expected, and `--list-other` lists them by class file and test:

- a datapoint that holds a value of a form of its own test class (a local variable, a field, a parameter of the class,
  the result of a method that returns it, a variable of the qualified original class): the record of the class loses
  its test methods;
- a datapoint of a test class with a test case that overrides one of the superclass with `@Override` only: the copies
  and the stub of that test case leave the method records of every step after `(` and `,`, the class records, and the
  candidates where a `void` call is allowed.

And, without a selection only, a datapoint whose target names its own original test class (after a dot,
`com.acme.CalcTest.LIMIT`): the class is not matched, so the steps after it differ (with a selection the census
excludes such a target).

## Verification

The Java suite and the Python tests of the tools, one file at a time: the numbers are in the report of Task 15
(`.superpowers/sdd/2026-12-11-selection-before-split/task-15-report.md`). The corpus check of the round is Task 17.
