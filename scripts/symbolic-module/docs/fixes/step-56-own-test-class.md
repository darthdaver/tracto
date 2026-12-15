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
- fix round 2 (Task 18, 2026-12-15): `TestClassScope.java` (rule (b) narrowed, rule (e) added: `DatapointMethod`,
  `isTestMethodOfTestClass(method, datapointMethod)`, `methodsOneByOne(testClass, datapointMethod)`); `TokensUtils.java`
  (the method of the datapoint, `datapointMethod`, set when a datapoint starts in `generateTokenSteps` and in
  `generateInference`, cleared by `setOwnTestClass`, given to the three places that apply the rule); `TestUtils.java`
  (`processTestClassForContextualInfo` takes the method of the datapoint; a record that leaves it out is not kept on the
  node); tests: `OwnTestClassTokensTest` (5 tests), `TestClassScopeTest` (2 tests; the calls of `methodsOneByOne` take
  the new argument)
- Task 19 (2026-12-15), the comparison tool only: `tools/gen/candidates_check.py`, `tools/gen/CandidateLists.java`,
  `tools/gen/test_candidates_check.py` (see "The comparison tool")
- fix wave 2 (after the final review 2, 2026-12-15), see "Fix wave 2": `TokensUtils.java` (`testPrefixMethod`: the
  test prefix of a datapoint chosen by name and signature, in `generateTokenSteps` and in `generateInference`);
  `TestCaseSplitter.java` (`isOverrideStub`, `overrideStubBody`: the stub of an overriding test case recognised by its
  body), `TestUtils.java` (`splitTest` writes the stub with `overrideStubBody`), `TestClassScope.java` (rule (d)); the
  comparison tool (`CandidateLists.java`, `candidates_check.py`: the stubs of `auxiliaryMethods`); tests:
  `OwnTestClassTokensTest` (7 tests), `TestPrefixMethodTest` (new, 5 tests), `ClassCandidatesOrderTokensTest`,
  `TestClassScopeTest`, `TestUtilsSplitTest` (1 test each), `test_candidates_check.py` (3 tests); items 3 and 7:
  `TokensUtils.java` (the removal of the generated and own class names after the catch, `isDeclaredInOwnTestClass` in
  the catches of the method collectors, the javadoc of `isTestMethodOfOwnTestClass`), `LeakFiltersFailClosedTest` (new,
  3 tests); item 8: `TokensUtils.java` (`targetPosition` by name and signature, `signatureAsTheSplitClassWritesIt`),
  `OwnTestClassTokensTest` (2 tests), `TestPrefixMethodTest` (2 tests)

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

Found by the first pass of Task 17 on `sel3.jar` (2026-12-15), after fix round 1: a method the split leaves whole
(`@Override` only, not `void` or with parameters: `TestCaseSplitter.Treatment.LEFT_WHOLE`) is a **helper** that the tests
of the class call (`removeCommon(List<String>)` of ffmpeg-cli-wrapper `FFmpegHlsOutputBuilderTest`, the `assertThat(…)`
of the vavr test classes, `setCoordinate(int, double)` of geoapi `ToleranceModifiersTest`). Rule (b) of fix round 1
counted it as a test method of the class (the oracles stage counts it as a test case), so `sel3.jar` hid it from every
datapoint of the class: the oracle `assertEquals(removeCommon(command).size(), 0)` of the regression corpus lost the
step `removeCommon` (it was complete), and the descriptions of these helpers left the contextual information of the
other datapoints (vavr, geoapi, dsf). Before Step 56 the opposite defect existed for the methods left whole that have a
datapoint of their own. The oracles stage makes one datapoint from a method left whole, named after it, whose target is
its last assertion, only when the last statement of the method (in pre-order) is an assertion
(`JavaParserUtils.getLastAssertionInMethodDeclaration`, the census the same in `OracleCensus.rowOfWhole`): never from a
method that returns a value, whose last statement is its `return` (`removeCommon`, the vavr `assertThat`), so in practice
from a `void` method with parameters (`setCoordinate`). That datapoint was shown the method with its whole body, target
included (`ToleranceModifiersTestSTARSplitTest#setCoordinate`, measured on `sel2-off`). The condition was found while
writing the tests of fix round 2: the brief of Task 18 expected a datapoint `strip` from the fixture method
`strip(List<String>)`, which ends with `return`.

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
   test annotation, which the split keeps as its only mark) **and the split does not leave it whole**
   (`TestCaseSplitter.treatmentOf(method) != Treatment.LEFT_WHOLE`: a method left whole is a helper of the class, fix
   round 2); (c) in the split or the prefix class, a split name
   (`<case>_split_<n>`: the prefix copy of an overriding test case can hold no assertion yet and have no `test` in its
   name); (d) in the split or the prefix class, the stub the split leaves with the name of an overriding test case
   (`@Override`, body `System.out.println("Method Overriding!")`): a method that is the stub by what it is
   (`TestCaseSplitter.isOverrideStub`: `@Override` and the one statement the split writes as its body, a constant of
   `TestCaseSplitter` that `TestUtils.splitTest` writes with `overrideStubBody`; fix wave 2), or a method annotated with
   `@Override` whose name has split test cases in the class (before fix wave 2, only this: a test case without split
   point, or with a selection a test case without a selected split point, keeps its stub but has no copies, and that
   stub was listed and described when its name holds no `test`; see "Fix wave 2"); (e) it is the method the datapoint
   is made from: it has the name and the parameter
   types of the test prefix of the datapoint (fix round 2, `TestClassScope.DatapointMethod`: the signature as JavaParser
   gives it, without type arguments, every form of the class in it written with the original name, so that the
   declaration in the original class matches the one of the prefix class). (a) to (d) depend on the class only, (e) on
   the datapoint: for a split test (e) adds nothing ((a) or (c) already holds), for the datapoint of a method left whole
   it hides that method from that datapoint only, which is still offered and described to the other datapoints of the
   class. The method of the datapoint is set where the stage starts a datapoint, in the dataset and at inference (after
   `resetDatapointState`, from the method of the prefix class the stage takes as the test prefix, chosen by name and
   signature since fix wave 2: `TokensUtils.testPrefixMethod`, see "Fix wave 2"), and cleared when a test class starts
   (`setOwnTestClass`). For any other class the test methods stay those of (a), as before.
   - **Lists of members.** Every list of methods of the stage read from the members of a class takes the filter
     `Test` (`TokensUtils.hasAnnotation`), which for a method declared in a form of the own test class is (a) to (e):
     the methods callable without a receiver (the root: `updateHashMapOfTestClassMethodIdentifiers`, also through
     `TestClassScope.methodsOneByOne` when the test class cannot be resolved as a whole), after `this.`, after a class
     name, after a value (`collectMembersOfTypes`, `processReturnClass`), after `X::`. The methods imported statically
     by the test class (`updateHashMapsOfStaticImportIdentifiers`, `StaticImports`) are added to the methods callable
     without a receiver without the filter: only static methods are imported that way, and a test method is not static
     in valid JUnit code (fix wave 2, item 7: this sentence said every list of methods). When the check of the filter
     throws for a method, the method is kept, but a method declared in a form of the own test class, by the qualified
     name of its declaring type (fix wave 2, item 3). The method records (`invokedMethods`) are built only from the
     method references, which are filled only from the lists of methods (at the root and after `(` and `,`, from the
     root methods), so no test method record of a form reaches the contextual information.
   - **Class records.** Every class record of the contextual information is built at one of three places of
     `generateTokenStepContextualInfo` (the current classes, written only when the contextual information is not light,
     which the stage never asks for; the return classes; the class of a field or variable); all three go through
     `contextClassRecord`, which gives the record of a form (by qualified name: package of the test class and a form)
     without its test methods. That record is kept on the declaration under its own key (`CONTEXT_TEST_CLASS_RECORD`):
     the original test class is described with all its methods to the split tests of another test class, from the
     other key, as before. With (e) the record of a form depends on the datapoint (fix round 2): the record kept under
     `CONTEXT_TEST_CLASS_RECORD` is the one of the class alone ((a) to (d)), and a datapoint whose method is a method of
     that declaration that (a) to (d) do not hide (the datapoint of a method left whole) gets a record without it, built
     for it and never kept; any other datapoint reads and keeps the record of the class alone, which is the same for it.
     The other records kept on the nodes do not depend on the datapoint: `CONTEXT_CLASS_RECORD` (a class that is not a
     form, with all its methods) and `CALLED_CALLABLE_RECORD` (a method or constructor record: the method alone, whether
     it is written is decided by the lists, which apply (e)).

   Before fix round 1 the definition was (a) only: the copies and the stubs of an overriding test case were written
   into the contextual information with their bodies (a later prefix holds the earlier targets), in every datapoint
   of the class, at the steps after `(` and `,`, and kept in the class record (found by the review of the step).
   Before fix round 2, (b) held for a method left whole and (e) did not exist (see the end of "Problem").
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

Fix round 2 (Task 18), on a fixture of its own: an abstract `BaseTest` declares `List<String> strip(List<String>)` and
`void check(int, double)`; `CalcTest extends BaseTest` overrides both with `@Override` only, each with an assertion
(`strip`: `assertEquals("a", values.get(0));` then `return values.subList(1, values.size());`; `check`:
`assertTrue(value > index);`), and its test `stripsTheHead` calls `check(1, 2.0);` and ends with
`assertEquals(1, strip(values).size());`. The datapoints are `stripsTheHead_split_0` and `check` (none from `strip`, which
ends with its `return`, see "Problem"):

- `aMethodTheSplitLeavesWholeIsOfferedAndDescribedToTheOtherTestsOfItsClass`: in `stripsTheHead_split_0`, `strip` is
  offered after `assertEquals(1,`, every token of the target is offered, `strip` is described with its body
  (`values.subList`) and `check` is described: the helpers of the class are the method records of the steps after `(`
  and `,` (a `void` method is described there, never offered where a value is needed);
- `theDatapointOfAMethodLeftWholeNeverMeetsThatMethod`: the datapoints are those two; in `check` (target
  `assertTrue(value > index);`) no record is `check` with a body, no body holds the target, and `strip` is described with
  its body;
- `theDatapointOfAMethodLeftWholeNeverMeetsThatMethodAtInference`: the same at every token step the inference of `check`
  sends;
- `theDatapointOfAMethodLeftWholeNeverMeetsThatMethodWhenTheMethodsAreCollectedOneByOne`: the same, and `strip` offered and
  described with its body to `stripsTheHead_split_0`, with a helper whose signature cannot be resolved
  (`methodsOneByOne`; there the abstract declarations of `BaseTest` are listed too, as before: declarations without a
  body, of another class);
- `theRecordOfTheClassHidesAMethodLeftWholeFromItsOwnDatapointOnly`: with a field `CalcTest self = this;` (the record of
  the class at every step after `(` and `,` of every datapoint): the record of the class holds `strip` and `check` in
  `stripsTheHead_split_0` and only `strip` in `check`.

`TestClassScopeTest`: `aMethodTheSplitLeavesWholeIsLeftOutOfTheMethodsOfTheClassForItsOwnDatapointOnly` (`methodsOneByOne`
on a prefix class: the methods left whole are listed, the stub and the split copy of an overriding test case are not;
with the method of the datapoint `check`, `check` is not; with a split copy as the method of the datapoint, nothing
changes) and `theMethodOfADatapointIsFoundInEveryFormOfTheTestClass` (a parameter of the class itself, named as the prefix
class in the prefix class, matches the original class; an overload does not).

Against the code of fix round 1 all five end-to-end tests fail (`strip` not offered after `assertEquals(1,`; `strip` not
described with its body to `check`, to the inference of `check` and, when the methods are collected one by one, to
`stripsTheHead_split_0`, where only the abstract declaration of `BaseTest` was listed; the record of the class without
`strip` and `check`). With rule (b) alone the first passes and the other four fail (`check` described with its body to
its own datapoint; the record of the class with `check` in `check`): the defect of before Step 56. Each part checked by a
mutation, one at a time: (e) removed from `isTestMethodOfTestClass`; the record of a datapoint whose method it holds kept
on the node (the record built for `check` served to `stripsTheHead_split_0`); the record filter without (e); the method
of the datapoint not set at inference; not given to `methodsOneByOne` by `TokensUtils`; not given to `addMethods`; the
forms not written with the original name in the signature; (b) as in fix round 1: each makes at least one test fail.
Clearing the method of the datapoint when a test class starts has no test: every datapoint sets it before the stage
reads it.

Not changed: the parameters of the test prefix are not offered, so the datapoint of a method left whole with parameters
is never complete (found by these tests: `value` and `index` missing after `assertTrue(` and `assertTrue(value>` in
`check`, before and after this round); and, read in the code, not tested: the stage took the test prefix of a datapoint
by its name only (`generateTokenSteps`, `generateInference`), so of two overloads left whole the second datapoint was
processed with the first method as its test prefix, and (e) hid that one (fixed by fix wave 2, item 1, wider than
that: see "Fix wave 2").

`ClassCandidatesOrderTokensTest` (Step 55) reads the oracles of `NamesTest`, whose own test class it expected among the
candidates: `PACKAGE_CLASSES` no longer holds `NamesTest` and the class names of a step must not hold it
(`theClassNamesOfAStepAreInAlphabeticalOrder`, `theSameAtInference`); after `com.acme.` the candidates hold `Apple` and
`ZooTest` and not `NamesTest` (`noGeneratedClassAfterAPackageName`). `ClassNamesTokensTest` (Step 26) reads an oracle
of `ClockTest`: `ClockTest` moves from the names that must be offered to those that must not
(`onlyTheClassesVisibleByTheirSimpleNameAreOffered`).

## The comparison tool

(Since Task 16, 2026-12-15, the tool knows the generated classes by their new suffixes, `_SplitTestPrefix`,
`_SplitTest` and `_NormalizedTest`; the history in the rest of this document keeps the names of its time, `STAR…`.)

`tools/gen/candidates_check.py` accepts, besides the changes of Step 55, the changes of this step, and counts the first
two in a second line (`own test class (Step 56): N names removed from the candidates, the prefix class renamed in M old
datapoints`):

- the own test class of a datapoint (the identifier of its test class record without a generated suffix, printed by
  `CandidateLists.java` as `ownClass`) removed from a candidate list (with `old'` the old list without the generated
  names and without that name, the rule of Step 55); a new list that holds a form of the own test class is another
  difference, also when it equals the old one;
- the name of the prefix class of the own test class, a whole identifier, replaced by the name of its split class in
  the strings of the old datapoint before its md5s are computed (`CandidateLists.java --rename-prefix-class`, used for
  the old folder only; the values of the fields `prefixFilePath` are left; `renamed` counts the strings changed). A
  new string that still names the prefix class where the old one does is another difference;
- (Task 19) the test methods of the own class of a datapoint, as rule 2 hides them: the records of
  `testClass.testCases` with an annotation named `Override`, `returnType.isVoid` true and no parameter (the stub and the
  copies of an overriding test case), and those with the `signature` of the test prefix of the datapoint (its own
  method, which for the datapoint of a method left whole is that method). `CandidateLists.java` prints their names
  (`ownTestMethods`) and counts the method records of the contextual information that have the `identifier` and the
  `signature` of one of them (`ownTestMethodRecords`): in `invokedMethods` of every object of the contextual information
  of every step, and in `methods` of a class record of `currentClasses` and `returnClasses` whose `identifier` is a form
  of the own test class; with `--drop-own-test-methods` (the old folder, with `--rename-prefix-class`; the signatures
  matched after the renaming) it removes them before the md5s. In the candidates the old list also loses the names of
  `ownTestMethods` that the new list does not hold; a name the new list holds (an overload, or a method of that name
  inherited from another class) is not a difference but is counted (`own test method names still offered: <n> in <m>
  datapoints`). A new datapoint with `ownTestMethodRecords` above 0 is another difference (`field
  ownTestMethodRecords`). The match is by name and signature, so a method of another class with the signature of a
  test method of the own class is taken for it (and a candidate with the name of a test method). A method left whole
  (`@Override` with a parameter, or not `void`) is a test method of its own datapoint only: its record leaving the
  context of another datapoint stays another difference. (Fix wave 2) The test methods include the stub of an
  overriding test case without copies, as rule (d) now does: the records of `testClass.auxiliaryMethods` (a stub whose
  name has no `test` and that has no copy is not a test case for the oracles stage) and of `testClass.testCases` with an
  annotation named `Override`, `returnType.isVoid` true, no parameter and the `body` of the stub, its `signature`
  followed by the block the split writes (`{\n    System.out.println("Method Overriding!");\n}`, as a record writes a
  body); an `@Override` `void` helper without parameters and with another body is not one.

Two more rules of Task 19. **The form of the name of the own test class** (Task 14 renames a type argument of the
original name into the split name and leaves a string literal): `CandidateLists.java` prints a second set of md5s
(`formsMd5`, `formsFields`, `formsSteps`, and `formsTestClass`, `formsFocalClass` on the line of a class) computed after
every generated form of the own test class (a whole identifier) is replaced by the original name in every string, after
the other replacements. A datapoint or a test class record that is not equal under the rules above but is equal by
these md5s is counted (`differ only in the form of the name of their own test class: <n> datapoints, <k> class
records`; a datapoint as `name form only` in the counts line), listed by `--list-other` (`name form: <class file>#<test>`, `name
form: <class file>`), and keeps the exit status 0. The forms are never replaced in the value of a field `filePath` or
`prefixFilePath`, wherever it is, nor in the top-level `identifier` of the testClass record (fix round 2: Task 14 never
touches a file path or the name of the test class record; the `identifier` of a type record, `Consumer<ATest>`, is
still reduced). So that this cannot hide the prefix class, `CandidateLists.java` counts the strings of a datapoint,
outside the fields `prefixFilePath`, that hold the name of the prefix class as a whole identifier (`prefixClassNamed`):
in a new datapoint a count above 0 is another difference; and it counts the same in the testClass record (without its
`testCases`) and in the focalClass record of the line of a class (`testClassPrefixClassNamed`,
`focalClassPrefixClassNamed`): in the new folder a count above 0 is a problem of structure, whatever the md5s. The same
guard for the name of the normalized class of the own test class (fix wave 2, item 6: the md5s of the forms reduce all
three generated forms, so a new string with `<own>STARNormalizedTest` passed as a name form): `normalizedClassNamed` on
the line of a datapoint (its strings and candidates outside the fields `filePath` and `prefixFilePath`), another
difference above 0 in the new folder (`field normalizedClassNamed`, also under rule 4), and
`testClassNormalizedClassNamed`, `focalClassNormalizedClassNamed` on the line of a class, a problem of structure above 0
in the new folder. **A test class that only one
folder has** no longer stops the comparison of its file: it is reported (`only in the new folder: test class <file> (<n>
datapoints)`), its datapoints count as datapoints of that folder only, the exit status is 1, and every other test class
of the file is compared, each with the test class of the same file of the other folder; the test classes that both
folders have must come in the same relative order (another order is a problem of structure and the rest of the file is
not compared). The streams are still read once; what is held is at most the test classes that lie between a test class
and its pair.

Fix round 1 of Task 19 (ruling: the order in which the stage lists the members of the test class is not content, the
candidates are shuffled when a prompt is built; the module is not changed for it). **Rule 4, another order**: only for a
datapoint from which own test methods were removed (its old datapoint has `ownTestMethodRecords` above 0, or a name of
`ownTestMethods` left the candidates of one of its steps) and that is not equal under the other rules, the name form
included, the datapoint is compared once more with its lists in a canonical order: the candidates of each step as
multisets (the old list after all the removals, the new list without a generated name or a form of the own test class),
and every other field by a third set of md5s of `CandidateLists.java` (`orderMd5`, `orderFields`, `orderSteps`: the md5s
of the forms with every JSON array inside the objects of the field `contextualInfos` of a step, at any depth, sorted by
the canonical JSON text of its elements; the list of those objects keeps its order, and so do the arrays outside
`contextualInfos`; fix round 2 left the list of the objects out, the narrower rule: the ffmpeg datapoints of the corrected
jar give the same 14 `another order` without its sort, every step there holding at most one object). A datapoint equal
this way is counted (`same content in another order: <n> datapoints in <k> classes`), listed by `--list-other`
(`another order: <class file>#<test>`), and keeps the exit status 0; for a datapoint from which no own test method was
removed a list in another order stays another difference. The statuses are disjoint: each datapoint is counted once,
under the first that holds of identical, changed as allowed, name form only, another order, other differences, and the
counts line names the five (`compared N, identical I, changed as allowed A (…), name form only F, another order G, other
differences O, test classes with datapoints in another order C, …`): N = I + A + F + G + O. A test class whose
datapoints come in another order is counted apart (C, fix round 2; before, it was added to O), still reported among the
other differences and with exit status 1. Known limits, stated in the docstring: the class records of `fields[].clazz` are not searched for the test
methods, and a test method with a test annotation is not in the set; a record of either that leaves the new datapoint is
another difference.

`test_candidates_check.py`: 62 tests (42 before). Changed: the two tests that compare a whole `Comparison`
(`test_identical`, `test_changed_as_allowed`: the tuple has two more fields, `own_removed` and `renamed`, 0 and
`False` there); the generated names of the shared old steps of the whole-tool tests are those of another test class
of the package (`ZooTestSTARSplitTest`, `ZooTestSTARNormalizedTest`, they were `ATest…`, a form of the own test class
of the datapoints, which a new list may no longer hold: three tests compare a folder with itself or with a part of it,
their expected counts are the same); the whole-tool class record has a `prefixFilePath`. Fix round 1: the option
`--list-other` prints one line for every datapoint (and test class) with another difference,
`other datapoint: <class file>#<test> (<n> differences, the first: step <s> field <f>)` (by default only the first 10
differences are printed); 64 tests. Task 19: 100 tests; changed: the four tests that compare a whole `Comparison` (one
more field, `still_offered`, 0 there), the parsed lines of the unit tests carry the md5s of the forms (equal to the
plain ones unless a test sets them). Fix round 1: 112 tests; changed: the expected counts lines name the five statuses,
a datapoint of the name form is no longer counted as changed as allowed, the parsed lines carry the md5s of the order.
Fix round 2: 120 tests; changed: the counts lines carry the count of the test classes with datapoints in another order
(that test expects it there, not in `other`), the class lines written by the tests carry the two counts of the prefix
class, the rule-4 mark test covers both marks. Fix wave 2, item 2: 123 tests (the stubs of `auxiliaryMethods`); item 6: 128 tests (the name of the normalized class:
a new string of a datapoint, unit and whole tool; a file path that holds it, not counted; a new testClass record and a
focalClass record that hold it; the rule-4 mark test covers the three marks; the class lines written by the unit tests
carry the two counts of the normalized class).

Sanity runs on real data: a tokens dataset of the jar of 2026-12-13 (`tmp/gen/ab/sel2-off/963617`) against itself:
34 compared, 34 other differences (every datapoint offers its own test class), the prefix class renamed in 17 old
datapoints (17 by an independent count in Python), 2.2 s; one project, 963617, run with the jar of the commit before
this step and the jar of this step, both under `-XX:hashCode=2` on fresh copies: the oracles dataset byte-identical; the
tokens dataset `compared 34, identical 0, changed as allowed 34 (246 steps changed, 0 generated names removed), other
differences 0`, `246 names removed from the candidates, the prefix class renamed in 17 old datapoints`, exit 0; no string
of the new dataset holds `STARSplitTestPrefix` outside `prefixFilePath`.

## What the comparison with the jar before will show

`candidates_check.py` accepts only the changes above. Rule 2 changes other datapoints too, which it reports as other
differences (field `contextualInfos`, and `nextPossibleProjectTokens` where a `void` method was offered); they are
expected, and `--list-other` lists them by class file and test:

- a datapoint that holds a value of a form of its own test class (a local variable, a field, a parameter of the class,
  the result of a method that returns it, a variable of the qualified original class): the record of the class loses
  its test methods. Since Task 19 the stub and the copies of an overriding test case and the method of the datapoint
  leaving a record of `currentClasses` or `returnClasses` are accepted; the other test methods (with a test
  annotation) leaving it, and any test method leaving the record of the class of a field (`fields[].clazz`), are still
  reported;
- a datapoint of a test class with a test case that overrides one of the superclass with `@Override` only: the copies
  and the stub of that test case leave the method records of every step after `(` and `,`, the class records, and the
  candidates where a `void` call is allowed (accepted since Task 19, but in the record of the class of a field);
- (found by Task 19 on ffmpeg-cli-wrapper) the names that rule 2 hides can change the order of the other methods of a
  step: the method names among the candidates (after the class names) and the method records of the contextual
  information. In `FFmpegHlsOutputBuilderTest` the root methods of a step after `assertEquals(` are 26 names before the
  step and 23 after it (the stub, the copy and, in `sel3.jar`, `removeCommon` hidden); the order of the method
  candidates of both jars is the iteration order of a Java `HashMap` of those names, 64 buckets for 26 names and 32 for
  23 (`getClass, removeCommon, hashCode, assertThrows, is, …` against `getClass, is, getBuilder, hashCode, …`). With the
  jar of fix round 2 (`removeCommon` back, 24 names) that map would still have 32 buckets, so by the same simulation
  the order would stay changed (not measured: no dataset of that jar yet). Since fix round 1 of Task 19 such a
  datapoint has the status `another order` (rule 4) when nothing else differs; on the ffmpeg outputs of `sel3.jar`
  its 14 datapoints stay other differences because `removeCommon` is missing (13 of them become `another order` once
  `removeCommon` is taken out of the old dataset; the 14th, `testSetFormat_split_0`, differs in content after
  `removeCommon(` in its target).

Against `sel3.jar` (fix round 1), fix round 2 changes only the datapoints of a test class with a method left whole:
the method is offered again (`nextPossibleProjectTokens`, at the steps where a call of it is allowed) and described
again (method records, class records) to every datapoint of the class but the one made from it; that datapoint is
shown the other methods left whole of the class. Against the jar before Step 56, the
datapoint of a method left whole loses that method (its body held the target).

And, without a selection only, a datapoint whose target names its own original test class (after a dot,
`com.acme.CalcTest.LIMIT`): the class is not matched, so the steps after it differ (with a selection the census
excludes such a target).

## Fix wave 2

After the final review 2 (`.superpowers/sdd/2026-12-11-selection-before-split/final-review-2.md`, fix list
`final-fix-list-2.md`; the report with the evidence: `final-fix-report-2.md`).

**Item 1, the test prefix of a datapoint chosen by name and signature** (review C1). Both entry points took as test
prefix the first method of the prefix class with the name of the datapoint. The split removes the test cases and adds
them back at the end of the class (`TestUtils.splitTest`), so a helper of the same name, or the stub of an overriding
test case, comes before the method of a datapoint left whole: the datapoint was processed in the scope of the helper,
rule (e) hid the helper and not its own method, which was described to it with its target (probe A of the review:
`check(int, double)`, ending with `assertTrue(value > index);`, and a helper `check(String)`). The second of two test
cases of one name was processed with the prefix of the first (probe F). Now one helper, `TokensUtils.testPrefixMethod`,
used by both entry points, takes the method with the name; when several methods have it, the one whose signature,
written as the split class writes it (`JavaParserUtils.getCallableSignature`, then `TestUtils.prefixClassRenaming`), is
the `signature` of the test prefix of the datapoint (the oracles stage builds it with `getCallableSignature` from the
split class, which is printed from the same text as the prefix class). A method alone with its name is taken without
comparing the signatures, so no datapoint whose name is unique changes. When several methods have the name and none has
the signature (an oracles dataset that does not match its prefix class), the oracle gets an error in the statistics
(`Test prefix not found: <n> methods of the prefix class are named <name>, none with the signature <signature>`, under
its test prefix and target, as the other errors of an oracle) and no token steps; at inference its row ends with that
error and the model is not called. On the full corpus run `sel2-off` (38 projects, 10,145 datapoints, checked with a
scratch program before the change) every datapoint whose name is unique in its prefix class has the signature of that
method as written by the split class (10,138), and each of the 7 others (two test classes, jansi `AnsiTest` and weld
`ActivateScopesTest`: test cases of one name with other parameters) has exactly one method of its name with its
signature: these 7 are the datapoints this item changes there. The split class was still read by name to locate the
target (`targetPosition`): item 8 below.

Tests (`OwnTestClassTokensTest`): `theDatapointOfAMethodLeftWholeIsMadeFromThatMethodWhenAHelperHasItsName` and its
`AtInference` (the fixture of probe A, the helper returning a value so that it can be offered after `assertTrue(`: the
datapoint `check` never meets `check(int, double)`, no body holds its target, the helper is offered after `assertTrue(`
and described with its body); `twoTestCasesOfOneNameGetEachItsOwnPrefix` and its `AtInference` (the fixture of probe F:
each datapoint `value_split_0` is offered its own local variable and not the other one, no target token missing);
`aTestPrefixWhoseSignatureNoMethodOfItsNameHasGetsAnErrorAndNoTokenSteps` and `...GetsAnErrorAtInference` (the oracles
dataset of probe F with the signature of the second datapoint changed: one datapoint written, the error under the
target of the other; at inference the row ends with the error, the model is not called). `TestPrefixMethodTest`: a
method alone with its name is taken whatever its signature; of several, the one with the signature, compared as the
split class writes it (a parameter of the class itself); none with it is the error; no method of the name. Before the
change the six end-to-end tests fail (the helper not offered after `assertTrue(`; the second datapoint missing `second`
and `three`, offered `first`; two datapoints written; the model called).

**Item 2, the stub of an overriding test case recognised by its body** (review I1). Rule (d) recognised the stub
through the split copies of its test case only. The split keeps the stub in any selection (`TestUtils.splitTest`) and
makes no copy of a test case without split point (vavr: 13 such stubs, AssertJ chains) or, with a selection, of a test
case none of whose split points is selected: such a stub whose name has no `test` was listed and described to the
datapoints of the class, and with a selection only in the selected run (probe B of the review: `shouldSub` described
to `testMul_split_0` in the selected run, not in the full run). Now the stub is recognised by what it is:
`TestCaseSplitter.isOverrideStub`, a method annotated with `@Override` whose body is the one statement of the split
(compared as a node with the statement parsed from the constant `OVERRIDE_STUB_STATEMENT`), which `TestUtils.splitTest`
writes with `TestCaseSplitter.overrideStubBody` (the printed text of the split classes is the same as before). Rule
(d) is that predicate or the rule of before. The comparison tool knows it too (see "The comparison tool").

Tests: `ClassCandidatesOrderTokensTest.theTokenStepsOfAnOracleDoNotDependOnTheOtherSplitClassesWithAnOverridingTestCaseNotSelected`
(probe B, the second case of the comparison of a selected run with the full run: the selected prefix class keeps the
stub without copies, and `testMul_split_0` is the datapoint of the full run); `OwnTestClassTokensTest.theStubOfAnOverridingTestCaseWithoutSplitPointIsNeverOfferedNorDescribed`
(full run, an `@Override` test case `shouldTwo` with an AssertJ chain: its stub, without copies, is neither offered nor
described to `testThree_split_0`, and the helper of the class is described); `TestClassScopeTest.theStubOfAnOverridingTestCaseIsLeftOutWithoutCopies`
(`methodsOneByOne` on a prefix class: the stub without copies is left out, an `@Override` method with another body and
a method with the statement but without `@Override` are not; the stub in the original class is no test method);
`TestUtilsSplitTest.theStubTheSplitWritesIsTheStubTheTokensStageRecognises` (the stub of both split classes is
recognised and has the text of before, the copy is not a stub); in `test_candidates_check.py`, such a stub of
`auxiliaryMethods` removed from the context and the candidates (changed as allowed), still described in the new folder
(another difference, `ownTestMethodRecords`), and an `@Override` `void` helper with another body removed (another
difference). Before the change the four Java tests fail (the stub in the record list of `testMul_split_0` in the
selected run only; the stub described after `assertEquals(`; `shouldSub` among the methods collected one by one; the
predicate does not exist) and so do the first two Python tests.

**Item 3, the two filters fail closed** (review M1, M2). The removal of the generated classes and of the forms of the
own test class from the class names of the root was the last statement of `updateHashMapOfRootClassIdentifiers`, inside
the `try` of `setUpRootTokenIdentifiers`: a collection that threw before it left them among the candidates. It is now
done after the `catch`, so it always happens (the same operations on the map in the same order otherwise, so the same
class names). And a method whose test-method check throws in a method collector (`collectMethodUsages`,
`collectResolvedMethodDeclaration`) was kept; now it is left out when its declaring type is a form of the own test class
(`isDeclaredInOwnTestClass`, by qualified name, which needs no declaration node), kept as before for any other class.
`LeakFiltersFailClosedTest`: an input makes the collection of the class names throw (the test class imports first a
class of the repository whose file the parser cannot read at all: its parse gives no compilation unit, the
`orElseThrow` of `JavaParserUtils.getCompilationUnit` throws inside the collection of the imported classes, after the
type of the prefix class file was put among the class names): no generated name and no form of the own test class is
offered (before: `CalcTestSTARSplitTestPrefix` offered after `assertEquals(`). No input is known to make the check of a
method of the own test class throw in practice (its declaration has its node; the one case found is the implicit
accessor of a component of a record test class, whose node is the record declaration: it is now left out): a static mock of `TestClassScope.isTestMethodOfTestClass`, as `StackOverflowRecoveryTest` makes errors throw,
makes it throw for the helper of the test class when called from a collector: the helper is not offered (before:
offered after `assertEquals(`); the same with `TestClassScope.isTestMethod` throwing for a method of the focal class: it
is still offered after the name of a value of the class (before and after).

**Item 6, the name of the normalized class in `candidates_check.py`** (review M7): see "The comparison tool" (the guard
of the prefix class extended to `<own>STARNormalizedTest`). Before the change the four tests of a string or a record
that names the normalized class fail (a name form, exit 0, or no problem of structure) and so does the mark test. On the
tokens datasets of the full corpus run `sel2-off` (one file per project), no datapoint and no class record holds the
name of the normalized class of its own test class outside the file paths (see the report of the fix wave).

**Item 8, the position of the target found by name and signature** (from the observation of item 1).
`TokensUtils.targetPosition` took the methods of the split class with the name of the test prefix and gave up unless
there was exactly one: with two split tests of one name the stage fell back to the local variables of the top level of
the test prefix and recorded `TARGET_POSITION_NOT_FOUND`, so a variable declared in a nested block that holds the target
was not offered. Now it takes, of several methods of the name, the one whose signature is the `signature` of the test
prefix record of the datapoint (`targetTestPrefix`, given by both entry points; nothing else in the two loops changes),
with the function `testPrefixMethod` uses (`signatureAsTheSplitClassWritesIt`, extracted from it unchanged: the
renaming of the prefix class does not apply to a node of the file of a split class, so the signature there is the text
as printed); one method of the name is taken as before, without comparing; several and none (or more than one) with the
signature: empty, as before, and the stage falls back with its message (the method never throws). On `sel2-off`
(scratch, the same 38 projects): every datapoint whose name is unique in its split class has its signature there
(10,138), and each of the 7 others has exactly one method of its name with its signature in the split class; no
signature of a method of a split class is changed by the renaming of the prefix class. With the target located, the
declarations in scope at the target are offered (`TargetScope`): the variables of the enclosing blocks, the variable of
an enclosing `for`, and the parameters of the method, which the fallback does not collect.
Not changed, found by the tests of this item: the datapoint of a method left whole never has its target located, with
or without a helper of its name, because the prefix class keeps that method whole, its target included
(`TestUtils.splitTest`), so it is not the split test without its target that `TargetScope.targetPosition` compares (it has as
many statements as the split test, not one fewer); such a datapoint always takes the fallback, which is also why its parameters are not
offered (see "Not changed" in the tests of fix round 2). No test for it here.
Tests: `OwnTestClassTokensTest.theTargetOfOneOfTwoTestCasesOfOneNameIsLocatedInItsOwnSplitTest` and its `AtInference`
(the fixture of probe F, the target of the second test case inside a `for` that declares `inner`: `inner` offered after
`assertEquals(3,`, no `TARGET_POSITION_NOT_FOUND` for either datapoint, no target token missing, the first datapoint
offered its own `first` and neither `second` nor `inner`; a scratch run of the fixture with the jar of before and of
after this item: the first datapoint byte for byte the same, the second offered `inner`, `i` and `factor` after
`assertEquals(` and `assertEquals(3,`); `TestPrefixMethodTest`: of two split tests of the name the target is located in
the one with the signature, and with no method of that signature the result is empty. Before the change the two
end-to-end tests fail (`Unexpected token: inner` after `assertEquals(3,`; `inner` not offered at inference) and the
unit tests do not compile (`targetPosition` took no test prefix record).

**Item 7, a sentence wider than the code** (review M9): the javadoc of `TokensUtils.isTestMethodOfOwnTestClass` and
"Lists of members" above said that every list of methods takes the filter; the methods imported statically do not, and
the two texts say so. No code change.

## Verification

The Java suite and the Python tests of the tools, one file at a time: the numbers are in the report of Task 15
(`.superpowers/sdd/2026-12-11-selection-before-split/task-15-report.md`). The corpus check of the round is Task 17.
