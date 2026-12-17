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

## Amendments of 2026-12-16: two additions the author approved, and one defect to look at

The author, 2026-12-16, on the two additions proposed with the report of part 1 ("Ok, I trust you"):

A1. **No carriage return in a generated file.** The module prints a test class, renames it, parses the text again
    and writes it. JavaParser sets the line ending of a compilation unit by counting CR, LF and CRLF while it reads
    the text in blocks (`LineEndingProcessingProvider`); a CRLF whose CR is the last character of a block is not
    counted as CRLF, the unit is then taken as mixed, and the file is written with another line ending than its
    source. Which file is hit depends on where the blocks fall, so on the length of the text: when the generated
    classes got a shorter name, two generated files of one project (3269075, sources with CRLF) changed their line
    endings and nothing else. Every file the module generates (the normalized class, the split class, the prefix
    class) is now written with LF line endings, whatever its source has: a CRLF or a lone CR of the printed text
    becomes LF when the file is written. The original files of the repository are not touched.
A2. **No carriage return in a text of a dataset.** The bodies of the method records are printed by the module and
    have LF; the raw text of a Javadoc comment of a CRLF source carries its CR into the datasets (405 texts in the
    oracles dataset of 3269075; 50,848 escaped CR in its tokens dataset). Every text the module writes into a
    datapoint or a class record (Javadoc, bodies, signatures, declarators, annotations, targets) holds no CR:
    CRLF and a lone CR become LF where the text is taken. The builder finds every source of such a text (the
    Javadoc is the known one; a block comment inside a printed body is to be checked).
    Check for A1 and A2 on the corpus, against the outputs of the jar before: no generated file and no dataset of
    the new jar holds a CR; every file and every dataset equals the one of before once the CRs of the one of before
    are removed (a CRLF as LF); the projects where something differs are listed (expected: those with CRLF
    sources). A permanent check for the final run: a dataset with a CR is reported.
A3. **A class without a package (to reproduce first).** Noticed during the review of the round of 2026-12-16
    (`task-27-report.md`, section 6), not reproduced in the module: building the record of a top-level class in
    the default package may throw (`substring(0, -1)` on its qualified name); in the class lists of a token step
    the datapoint would be lost, in the fields list the field silently dropped. A test first, through the
    smallest fixture that reaches the record of such a class (a test class without `package`, and a field whose
    type is a class without package). If it fails: the record is built with an empty package, and the test
    passes. If it cannot be reproduced: the test stays as a guard and the report says why the path is not reached.

The checks of the design above are run on the corpus as it is on 2026-12-16: 38 projects, firebase and druid, with
the jar of the round of 2026-12-16 (`tmp/gen/ab/sel6.jar`, design items 26-28 of part 1) as the jar before. The two
projects of the first pass (membrane/api-gateway, vespa-engine/vespa) are cloned again at their commits of the
target list: everything of the first run was removed on 2026-12-16 (the author: a sterile environment).

## Amendments of 2026-12-17: after the final review of the part (A4-A7)

The final review of Tasks 1-5 found no wrong datapoint and four points to act on before the final generation.

A4. **The program checks at its start that it runs on the corrected classes.** The check of the jar
    (`tools/gen/jar_copies_check.py`) needs the build folder and is a step somebody has to remember; on
    2026-12-17 the assembled jar held JavaParser's original classes while every test was green. So
    `SymbolicModule.main` stops, before anything else and with a message that says what is wrong, unless: the
    loaded `ResolvedReferenceType` and `FunctionalInterfaceLogic` are the module's copies (each declares the
    private member of its `// TRACTO:` block); JavaParser is 3.28.2 (read at run time); and the line separator of
    the platform is `\n` (the printed texts of the datasets take it: A2 holds on macOS and Linux). For every
    command of the program.
A5. **The list of the comparisons in progress cannot keep a stale entry.** The correction of Task 1 removes its
    entry in a `finally` block that calls methods; when the stack overflows again inside that block the entry can
    stay (seen on a synthetic class of the same shape: 1 of 2,000 overflows; never on the copy in 1,349), and a
    later comparison of the same type with an equal bound would then answer "no" wrongly. The entry is a link in
    a chain, and the `finally` only assigns the previous link: nothing in it can fail.
A6. **The check under two identity hashes uses a hash that changes.** The default identity hash of the JVM is
    the same at every start (a fixed seed): one run under it is one other order, and repeating it shows nothing
    new. `two_hash_check.sh` takes the option of its second side as a parameter; the default is
    `-XX:hashCode=0`, which gives other hashes at each start, so that the check can be repeated with new orders.
    It also no longer accepts an empty tokens dataset on both sides unless the oracles dataset is empty too.
A7. **The licence of the copies.** JavaParser is offered under the LGPL (3 or later) or the Apache License 2.0;
    the headers of its files refer to licence files that this repository did not hold. The four licence files of
    JavaParser at the tag of 3.28.2 are added next to the copies, with a note, and the line under the header of
    each copy gets the date of the change. Whether the repository is public and under which licence it is
    offered are the author's questions.

Also from that review, without a design item: `jar_copies_check.py` fails on a compiled class under the copies'
folder that has no source (a stale class would be packaged and shadow the original); recorded for the tools of
part 4: `cr_check.py` must require files under each expected folder when the runner calls it; the parser can be
told not to detect the line ending of a source at all, which would make A1 hold without the conversion at the
write (to try on the corpus then).

## Left to the builder

The exact change of `FunctionalInterfaceLogic`; where the version test reads the version from; the name of the
two-hash tool and the size of its sample.

## Decisions and who made them

- The author (2026-12-14): the corrected copy and the upstream report ("I trust your choice").
- The author (2026-12-16): the two additions (A1, A2: "Ok, I trust you"); the plans may be executed ("proceed with
  all the changes").
- My calls on 2026-12-16, for the author to check: LF as the one line ending; A2 as "no CR in any text of a
  dataset", not only in the Javadoc; A3 added (a test first).
- My calls, for the author to check: the protections stay (constant hash, the catch); the corrections are checked
  by "only the failing calls change"; the two first-pass projects are run again as part of this work.

## Outcome (2026-12-17)

What the checks on real projects showed, against the goals above. Numbers and evidence:
`docs/issta2027-dataset-numbers.md`, section "Part 3"; the notes for the reader of the code:
`docs/fixes/javaparser-corrections.md`.

- **The comparison that never ends (item 1).** Corrected for apache/druid: its three lost oracles have their
  datapoints (2,900 of 2,900 selected). **The stack overflows of membrane/api-gateway and vespa-engine/vespa are not
  this defect.** They were "not yet traced to this line" when this design was written; traced now, they are two
  other cycles of JavaParser (static imports that go round, upstream issue 5106; a `var` loop variable named like a
  field), and a third was found in a source file of druid. The same six test cases of the two projects are lost
  before and after. These three cycles are described with minimal samples and left: 3 of about 9,900 selected oracles
  on the 42 projects; a guard for each was tried outside the pipeline and would need two more copied classes.
- **The answer that depends on the identity hash (item 2).** Corrected. Under two identity hashes 37 of 38
  projects give the same files; 4 of the 129 datapoints of the 38th differ by a THIRD defect of JavaParser
  (overloads with the same printed signature taken for duplicates: AssertJ's `assertThat`), described and left.
  The runs keep the constant identity hash, under which every run gives the same files.
- **Nothing else changes.** The census of the 40 projects is identical; every datapoint of the 38 full runs and of
  the 40 selected runs is identical or equal once the carriage returns are removed; the only new datapoints are
  druid's three.
- **JavaParser 3.29.0** came out on 2026-12-15, the day after this design ("the newest release" above was true on
  the 14th). Not adopted: the samples of item 1 still overflow on it, and it changes by design how names are
  resolved; an upgrade is its own change.
- My calls of 2026-12-17, for the author to check: the three other cycles and the overload defect are left as known
  limits with their measured cost; the module stays on 3.28.2 for the final run.
