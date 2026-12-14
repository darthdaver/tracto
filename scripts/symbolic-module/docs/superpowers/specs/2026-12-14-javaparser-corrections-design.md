# Two corrections of JavaParser (part 3 of the second run)

**Status:** approved by the author on 2026-12-14 ("I approve both designs"). Direction chosen by the author the same
day ("I trust your choice"): a corrected copy of the JavaParser class in the module, and a report upstream.

## Why

The module resolves types and methods with the symbol solver of JavaParser 3.28.2, the newest release. Two of its
defects reach the dataset:

1. **A comparison that never ends.** `ResolvedReferenceType.compareConsideringVariableTypeParameters` (line 551)
   compares a type with the bound of a type variable and ignores the type argument it was given. For a method such
   as `<T extends Collection<X>> m(Collection<T>)`, or for a variable `T extends Comparable<T>` passed where
   `Comparable<String>` is expected, it calls itself with the same arguments until the stack is full. Known
   upstream since 2021 (issue 3433, open, no fix on `master`). In the dataset: three test cases of apache/druid lose
   their datapoint (`ProcessingBuffersSet.fromCollection`); in the first pass two projects stopped with a
   `StackOverflowError` of the same kind (membrane/api-gateway, vespa-engine/vespa), not yet traced to this line.
   It does not depend on the identity hash. Full investigation, with a four-line reproduction:
   `.superpowers/sdd/2026-12-11-selection-before-split/part3-recursion/REPORT.md`.
2. **An answer that depends on the identity hash.** `FunctionalInterfaceLogic.getFunctionalMethod` puts the abstract
   methods of an interface in a hash set of `MethodUsage`, which has no `hashCode` of its own, takes the first and
   compares it with the others; in one order `isReturnTypeSubstituable` reaches a case that is not implemented and
   throws. For `java.util.List`, asked 2,000 times: 2 exceptions with the default hash, 0 with the constant one; 19
   of 272 public interfaces of `java.base` are affected. In the dataset: an oracle of one project (eec) is
   generated or lost depending on the run. Three datapoints of stargate/data-api also differ between the two
   hashes and are not traced yet.

## Goals

- The comparison ends, and every method call that JavaParser resolves today is resolved to the same method.
- The functional method of an interface does not depend on the order of a hash set.
- With both corrections, a run with the default identity hash and a run with the constant one give the same
  datasets on the corpus; the three stargate datapoints are explained (and corrected if the cause is one of these
  two, or described if it is another).
- The corrections are visible and removable: marked in the code, tested, tied to the JavaParser version.

## Not goals

- Upgrading JavaParser (there is no newer release), or correcting its other "cannot be resolved" cases.
- Removing the protections: the run keeps the constant identity hash, and the module keeps the catch of a
  `StackOverflowError` (part 1, item 11).

**What would make it a failure:** a correction that changes an answer that was right. So each correction is
checked by resolving every method call of a set of files before and after it: only the calls that failed for the
defect may change.

## Approaches

1. **A corrected copy of the one class, in the module** (chosen). The source of the class as released in 3.28.2,
   under `src/main/java/com/github/javaparser/…`, with the smallest change that corrects the defect. For the
   comparison: the change tried in the investigation (a comparison of the same type with the same bound that is
   already in progress on the thread is false; about 25 lines). On 32,476 calls of 308 druid test files only the
   3 overflowing calls changed, and the samples resolve as `javac` does. The other change tried there (comparing
   erasures) chose a wrong overload and is rejected.
2. **Upgrading JavaParser.** Nothing to upgrade to; a later upgrade is its own A/B.
3. **Guards in the module.** The module cannot stop the recursion from outside. It can only catch the error, which
   it already does, and the oracle is still lost.

## The design

- Two files copied from the 3.28.2 sources, licence header kept, each change marked with a comment that names the
  upstream issue: `com.github.javaparser.resolution.types.ResolvedReferenceType` and
  `com.github.javaparser.resolution.logic.FunctionalInterfaceLogic`. For the second: the abstract methods are
  compared in a fixed order, and the case that throws today is answered instead of thrown; the exact change is the
  builder's, under the rule above (on the 272 interfaces of `java.base`, the answers of today's constant-hash run,
  with both hashes).
- The jar must contain the module's copies, not JavaParser's: the build is checked (the digest of the two class
  files in the jar differs from the one of JavaParser's jar), and the tests run against the copies.
- A test fails when the JavaParser version of the module is no longer 3.28.2, so that a later upgrade cannot keep
  an old copy by accident.
- Tests in the module: the two shapes of the recursion and the control (`EnumSet.noneOf`), with the method `javac`
  chooses; the functional method of `java.util.List` and of the affected interfaces, asked many times.
- Checks on real projects, under the rules of part 1 (two jars compared under the constant hash):
  - the corpus of 33 projects: only the test cases that logged a stack overflow change; druid's three test cases
    get their datapoints;
  - membrane/api-gateway and vespa-engine/vespa (the two that stopped in the first pass): whether they end, and
    whether their overflow was this defect;
  - the two-hash check: the corpus once with the default hash and once with the constant one, same datasets; eec
    and stargate included; kept as a tool for the final run (a sample of projects run twice).
- Upstream: a comment on issue 3433 with the reproduction and the reading of line 551, and a new issue for
  `getFunctionalMethod`. I prepare both texts; they are posted from the author's account only with the author's
  OK at that moment.

## Left to the builder

The exact change of `FunctionalInterfaceLogic`; where the version test reads the version from; the name of the
two-hash tool and the size of its sample.

## Decisions and who made them

- The author (2026-12-14): the corrected copy and the upstream report ("I trust your choice").
- My calls, for the author to check: the protections stay (constant hash, the catch); the corrections are checked
  by "only the failing calls change"; the two first-pass projects are run again as part of this work.
