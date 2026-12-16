# Two corrections of JavaParser — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** the module carries corrected copies of two JavaParser 3.28.2 classes, so that a comparison of generic types
always ends and the functional method of an interface does not depend on the identity hash.

**Architecture:** the source of each class as released in 3.28.2 is placed under `src/main/java` with the same
package and name; the module's compiled class takes the place of JavaParser's in the tests and in the assembled
jar. Each change is the smallest one that corrects the defect, marked in the code. Tools check the jar and the two
identity hashes. The checks on real projects are run by the controller.

**Tech Stack:** Java 21, Maven (assembly `jar-with-dependencies`), JavaParser 3.28.2 (javaparser-core,
javaparser-symbol-solver-core), JUnit 5, Python 3 and zsh for the tools.

**Spec:** `docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md`. Evidence:
`<repo>/.superpowers/sdd/2026-12-11-selection-before-split/part3-recursion/` (report, reproduction, the change that
was tried: `patchA/`) and `part3-hash/` (the reproduction and the sweep of 2026-12-11).

## Global Constraints

- JDK 21: `export JAVA_HOME=/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn;
  export PATH=$JAVA_HOME/bin:$PATH` before Maven or Java. One Maven run at a time, in the foreground.
- A copied file is the 3.28.2 source, unchanged except for the correction: licence header kept; a line under the
  header says "Copy of JavaParser 3.28.2, changed by the Tracto project: see the lines marked TRACTO"; every changed
  or added line is inside a block that starts with `// TRACTO:` and names the upstream issue.
- A correction may change only what failed for the defect: a comparison that ended gives the same answer; an
  interface whose functional method was found without an exception gives the same answer.
- Nothing may depend on the order of a `HashMap`/`HashSet`, on the machine, or on the identity hash.
- Two jars are compared only under `-XX:+UnlockExperimentalVMOptions -XX:hashCode=2`.
- No test or comparison is weakened to save time. The whole suite never has fewer tests after a task.
- Commits: `[SYMBOLIC MODULE] <what>`, ending with the co-author line of the session that makes them; `git add` by
  file name; no push.
- The catch of `StackOverflowError` in the module and the constant identity hash of the run stay.

## Review Focus

- A project class with the shape `<T extends G<X>> m(G<T>)` called with a subtype of `G<Y>`: the call resolves to
  `m`, as `javac` does (Task 1).
- A type variable `T extends Comparable<T>` passed where `Comparable<String>` and `Object` overloads exist: the
  `Object` overload, as `javac` does (Task 1).
- An interface that inherits the same abstract method from two interfaces (`List`: `add` from `List` and
  `Collection`): no exception whatever the order (Task 2).
- An interface with one abstract method inherited twice with the same signature is functional (Task 2).
- The assembled jar holds the module's copies, every class file of them, and not a mix (Task 3).

---

### Task 1: The comparison of a type with the bound of a type variable ends

**Files:**
- Create: `src/main/java/com/github/javaparser/resolution/types/ResolvedReferenceType.java`
- Test: `src/test/java/star/tracto/javaparser/RecursiveBoundResolutionTest.java`,
  `src/test/java/star/tracto/javaparser/JavaParserVersionTest.java` (new package)

**Interfaces:**
- Consumes: the 3.28.2 source of the class (`mvn dependency:sources` or the sources jar of javaparser-core 3.28.2
  in `~/.m2`), and the change tried in the investigation, to apply as it is:
  `.superpowers/sdd/2026-12-11-selection-before-split/part3-recursion/patchA/ResolvedReferenceType.diff` (in
  `compareConsideringVariableTypeParameters`: a thread-local list of the (this, bound) comparisons in progress; the
  same pair again, `this` identical and bound `equals`, answers false).
- Produces: nothing other tasks call.

- [ ] **Step 1: the failing tests.** Each test parses a source given as a text block with
  `new JavaSymbolSolver(new ReflectionTypeSolver())`, resolves its first `MethodCallExpr` and asserts
  `resolve().getQualifiedSignature()`:
  - `aMethodWhoseParameterHoldsItsBoundedTypeVariableIsResolved`: the source of
    `part3-recursion/repro/input/Sample.java` → `Sample.m(java.util.Collection<T>)`.
  - `aSelfBoundedTypeVariableChoosesTheOverloadJavacChooses`: `SampleFBound.java` → `SampleFBound.n(java.lang.Object)`.
  - `theSampleOfTheUpstreamIssueIsResolved`: `SampleIssue3433.java` → `SampleIssue3433.method1(java.util.Collection<T>)`.
  - `theCaseTheMethodWasWrittenForStillResolves`: `SampleEnumSet.java` → `java.util.EnumSet.noneOf(java.lang.Class<E>)`.
  - `JavaParserVersionTest.theCopiesBelongToThisVersion`: `com.github.javaparser.JavaParserBuild.PROJECT_VERSION`
    is `3.28.2`; the failure message says that the copies under `src/main/java/com/github/javaparser` must be made
    again from the new sources.
- [ ] **Step 2:** run them: the first three end with `StackOverflowError`; the other two pass (keep both outputs).
- [ ] **Step 3:** add the copy with the correction.
- [ ] **Step 4:** the focused tests pass; then the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] JavaParser: the comparison of a type with the bound of a type variable ends (corrected copy of ResolvedReferenceType, upstream issue 3433)`.

### Task 2: The functional method of an interface does not depend on a hash order

**Files:**
- Create: `src/main/java/com/github/javaparser/resolution/logic/FunctionalInterfaceLogic.java`
- Test: `src/test/java/star/tracto/javaparser/FunctionalMethodTest.java`

**Why:** `getFunctionalMethod(ResolvedReferenceTypeDeclaration)` collects the abstract methods in a `HashSet` of
`MethodUsage` (identity hash), takes the first and compares it with the others; when the first two are the same
method inherited twice and return a primitive type, `isReturnTypeSubstituable` throws
`UnsupportedOperationException` ("Return-Type-Substituable must be implemented on reference type"). In another
order the first comparison already answers "not functional". `java.util.List`: 2 exceptions in 2,000 questions with
the default hash, 0 with `-XX:hashCode=2`.

**Interfaces:**
- Consumes: the 3.28.2 source (`part3-hash/FunctionalInterfaceLogic-3.28.2.java`), `part3-hash/Sweep.java`.
- The corrected method: the abstract methods are put in a fixed order (by `getQualifiedSignature()` of their
  declaration, then by the qualified name of the declaring type) and compared in that order; two methods with the
  same signature whose return types are equal are substitutable without calling the case that throws. The answer
  for an interface that today never throws is unchanged.

- [ ] **Step 1: the failing tests** (`ReflectionTypeSolver`; `declaration(Class)` =
  `new ReflectionInterfaceDeclaration(type, solver)`):
  - `theAnswerIsTheSameEveryTime`: for `java.util.List`, `java.util.Collection`, `java.util.Deque`,
    `java.util.SortedSet`, `java.util.concurrent.BlockingQueue`: 2,000 questions each: never an exception, always
    "not functional".
  - `theFunctionalInterfacesOfTheJdk`: `Runnable` → `run`, `java.util.Comparator` → `compare`,
    `java.util.function.Function` → `apply`, `java.util.concurrent.Callable` → `call`.
  - `anAbstractMethodInheritedTwiceIsOne`: an interface parsed from source that extends two interfaces declaring
    `int size();` and declares nothing else → `size`; the same with `String name();`.
  - `twoDifferentAbstractMethodsAreNotFunctional`.
  - `everyPublicInterfaceOfJavaBase`: the loop of `Sweep.java`, 20 questions per interface: no exception, one
    answer per interface.
- [ ] **Step 2:** run them with the default identity hash (no JVM option): `theAnswerIsTheSameEveryTime` and
  `everyPublicInterfaceOfJavaBase` fail (some exceptions); keep the output. If they pass on this run, run them five
  times and report the counts: the defect is by chance.
- [ ] **Step 3:** add the copy with the correction.
- [ ] **Step 4:** the focused tests pass five times in a row with the default hash and once with
  `-DargLine="-XX:+UnlockExperimentalVMOptions -XX:hashCode=2"`; then the whole suite.
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] JavaParser: the functional method of an interface no longer depends on the identity hash (corrected copy of FunctionalInterfaceLogic)`.

### Task 3: The jar holds the copies; a run can be checked under both identity hashes

**Files:**
- Create: `tools/gen/jar_copies_check.py`, `tools/gen/test_jar_copies_check.py`, `tools/gen/two_hash_check.sh`
- Modify: `docs/mac-generation.md` (a paragraph: the two checks and when to run them)

**Interfaces:**
- `jar_copies_check.py <jar> [--classes target/classes] [--sources src/main/java/com/github/javaparser]`: for every
  `.java` under the sources folder, every entry `<its path without .java>.class` and `<…>$*.class` of the jar is
  present once and has the bytes of the file of the same path under `--classes`; and every such entry of the
  javaparser jars in `~/.m2` that the module's build does not produce is named (a class file of the original that
  would be loaded next to the copy). Prints one PASS or FAIL line per copied class; exit 0 only when all pass; exit
  2 on a usage error or when it checked nothing.
- `two_hash_check.sh <id> <jar> <label> <config> [new tests file]`: runs `tools/gen/selection_ab.sh` twice on fresh
  copies, labels `<label>-h2` (constant hash) and `<label>-default`, then compares the census and every dataset
  file with `cmp`; prints PASS or FAIL per file; exit 0 only when all are equal and at least one file was compared.

- [ ] **Step 1: the failing tests** (`test_jar_copies_check.py`, on small jars built in a temporary folder with
  `zipfile`): PASS when the entry equals the compiled copy; FAIL when it equals another content; FAIL when the
  entry is twice in the jar; FAIL when an inner class of the original has no counterpart in the build; exit 2 with
  no source file.
- [ ] **Step 2:** run them: they fail.
- [ ] **Step 3:** implement the two tools.
- [ ] **Step 4:** `mvn -q clean package -DskipTests`, then `python3 tools/gen/jar_copies_check.py target/<the jar>`:
  PASS for both classes. If it fails because the assembly keeps JavaParser's class, stop and report: the build
  must then exclude the two classes from the dependency (the controller decides how).
- [ ] **Step 5:** commit `[SYMBOLIC MODULE] Tools: the jar holds the corrected JavaParser classes; one project under the two identity hashes`.

### Task 4: The checks on real projects, and the upstream texts (controller)

- [ ] **Step 1:** jar `tmp/gen/ab/jp1.jar`; the whole suite; `jar_copies_check.py`: PASS.
- [ ] **Step 2 (only what failed changes):** the 33 projects of the corpus, druid and firebase, without and with
  the selection, against the jar before (the last jar of part 1), constant hash. Every datapoint that differs, and
  every row whose state differs, is listed; each must be a test case that logged a `StackOverflowError` or the
  `Return-Type-Substituable` exception with the jar before. druid: the three test cases of
  `ProcessingBuffersSetTest` have their datapoints. The regression corpus of the tokens stage: no oracle worse.
- [ ] **Step 3 (the two projects of the first pass):** membrane/api-gateway and vespa-engine/vespa with the
  selection: whether both stages end; in the logs of the jar before (a run with it, if needed), whether their
  overflow was this cycle.
- [ ] **Step 4 (two hashes):** `two_hash_check.sh` on the 33 projects: PASS. For stargate/data-api (94754612) and
  eec: also without the selection. If the three stargate datapoints still differ, trace them (a separate
  investigation) and report before closing.
  Two more cases to look at first, found on 2026-12-15 (the jar of part 1 after Step 56, with the selection, default
  hash against constant hash; in the two rounds before, the 33 projects were identical): 3261777, class
  `MalformedEncapsulationKeyTest`, a method list holds `anyMatch(IntPredicate)` with one hash and
  `anyMatch(LongPredicate)` with the other; drools 94602013, class `ExprConstraintDescrVisitorTest`, another method
  list differs. The outputs of those runs were removed on 2026-12-16 with every output of the earlier runs (the
  author's decision: a sterile environment before the new run); the two cases are found again by this step's own
  runs under the default hash (the default hash differs from run to run: repeat the two projects a few times if
  the first run shows no difference).
- [ ] **Step 5:** the two texts for upstream (a comment on issue 3433; a new issue for `getFunctionalMethod`), in
  `docs/fixes/` next to a note of this step; given to the author, who decides whether and from which account they
  are posted.
- [ ] **Step 6:** `docs/issta2027-dataset-numbers.md` (section 8) and `docs/resume.md`; commit.

## Notes for the executor

- Tasks 1 and 2 are independent; Task 3 needs both. Implementers: a mid-tier model for 1 and 3; Task 2 needs
  judgment (the exact correction): a stronger one.
- The reproduction files are in the git-ignored SDD workspace: copy what a test needs into the test source as a
  text block; do not reference the workspace from the module.
