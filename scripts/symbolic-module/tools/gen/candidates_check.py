#!/usr/bin/env python3
"""Compares two tokens datasets of one project under the rules of Step 55 (the class names of a step in alphabetical
order, no generated class after the name of a package), Step 56 (a split test never meets its own test class: its
original name is not a candidate, the context names the prefix class as the split class, the test methods of the class
are neither offered nor described), Task 14 (the own test class named in another form) and the ruling on the order of
the members of the test class (not content: the candidates are shuffled when a prompt is built).

Usage: candidates_check.py <old tokens dataset folder> <new tokens dataset folder> [--jar <jar with Jackson>] [--list-other]

`--jar` is a jar with Jackson for `CandidateLists.java`, relative to the module or absolute; by default the jar Maven
builds for the module, `target/tracto-jar-with-dependencies.jar` (`DEFAULT_JAR` of `selection_check.py`). A jar that
does not exist stops the tool before any work: a message, exit 2.

A folder holds the `*.json` or `*.json.zst` files of test class records of one project (for example
`output/raw-tokens-dataset-training/<id>`); a file `x.json.zst` is the file `x.json` of the other folder (one folder
with both forms of a file is an error). The datasets are never loaded: each file goes as a stream through
`CandidateLists.java` (run as `selection_check.py` runs `DatapointHashes.java`), which prints one line per datapoint and
one per test class record. The two streams of a file are read once, side by side, one test class at a time, and each
test class is compared with the test class of the same file of the other folder. The two folders must hold the same
files (a file of one folder only is a problem of structure). A test class that only one folder has is reported (`only
in the old folder: test class <file> (<n> datapoints)`, or the new folder), its datapoints count as datapoints of that
folder only, and the other test classes of the file are compared. The test classes that both folders have must come in
the same relative order: at the first that does not, the rest of that file is not compared (a problem of structure).
Nothing is sorted. What is held in memory is the lines of the test classes read and not yet paired: the streams are
read from the folder that holds fewer of them (from both when they hold as many), and a test class is held from when it
is read until its pair is read or it is known to be in one folder only (when a test class that comes after it in its own
folder finds its pair, or when the other folder ends); so at most the test classes that lie between a test class and its
pair in the two streams, never a whole file. Besides, the counts keep a short entry (its name; for another difference
also the number of differences and the first one) for every datapoint or test class with another difference, every
datapoint or test class record that differs only in the form of the name of its own test class, every datapoint with
the same content in another order (and the file of its test class), every test class of one folder only and every
problem of structure, with or without `--list-other`: these lists grow with the number of such datapoints, classes and
problems (the differences, and the datapoints of one folder only, kept to show are at most 10 each).

A datapoint is (testClass.filePath, testPrefix.identifier); several datapoints with one name are compared in their
order, and the datapoints of a test class that both folders have must come in the same order (another order is a
difference of the class, reported with the other differences and counted apart: `test classes with datapoints in
another order`; its datapoints are counted under their own statuses). The own test class of a datapoint is the identifier of its test class record without the
suffix of a generated class (`ATest` for `ATest_SplitTest`); its forms are that name and that name followed by each
generated suffix. The test methods of the own class of a datapoint (Step 56, rule 2) are the records of
`testClass.testCases` with an annotation named `Override`, `returnType.isVoid` true and no parameter (the stub and the
copies the split leaves of a test case that overrides one of the superclass), the records of `testClass.testCases`
with the `signature` of the test prefix of the datapoint (its own method: a split test, or a method left whole), and the
stubs of `testClass.auxiliaryMethods` (the stub of an overriding test case without copies, whose name has no `test`, is
not a test case for the oracles stage; fix wave 2): the records with an annotation named `Override`,
`returnType.isVoid` true, no parameter and no `body` (since design item 25 the module writes the stub, a test method of
the class, without its body; an overriding method whose body holds an assertion is in `testCases`, or, when it has a
life-cycle annotation, in `setupTearDownMethods` without body (design item 28: the same shape as the stub, in another
list; the stubs are looked for in `auxiliaryMethods` only), and every other method of the class keeps its body there) or the body of the stub of before item 25, their `signature` followed by the
block the split writes; none of these rules reads the body of a record of `testCases`, which the module no longer
writes. A method record of the contextual information is one of them when it has the `identifier` and the `signature`
of one of them (`CandidateLists.java` prints their names, `ownTestMethods`, and counts these records,
`ownTestMethodRecords`). A new testClass record must show no body of a record of `testCases` and no body of a record
of `auxiliaryMethods` or `setupTearDownMethods` whose code holds an assertion (design item 25; `CandidateLists.java`
counts them, `classRecordBodyWithAssertion`, in the code of the body as the module decides it: from its first `{`,
after the signature the body starts with, without comments, string literals, text blocks and character literals, a
body without `{` having none; a name of a JUnit assertion not preceded by an identifier character and followed by `(`,
or the reserved word `assert` not preceded by an identifier character or a dot and not followed by an identifier
character): one that does is a problem of structure, whatever the old record. The mark is judged for the test classes
compared in pairs only, and in the new folder only; a test class of one folder only, or one after a break of the order
of the test classes, is already a difference or a problem of structure, without this mark. The two folders are meant
to be of the same side of design item 25: a folder of the code before item 25 compared with one after it would differ
in every test class whose record shows the body of a stub or of a method with an assertion (the md5 of its `testClass`
record, `auxiliaryMethods` and `setupTearDownMethods` included) and in every datapoint whose context describes such a
method of its own test class. The comparison across that change is made by another, rule-based tool of the controller,
not by this one.
A datapoint of the new folder that shows a body holding an assertion of a method of its own test class that its class
record has without body is a problem of structure (design item 25). A shown body without assertion is not counted by
this mark: if it is a test method, `ownTestMethodRecords` judges it (unchanged); if it is a method the split leaves whole
whose name holds `test` and that holds no assertion (`@Override boolean test(String s)` of a test class that implements
`Predicate<String>`), it is listed in `testCases`, so without body in the class record, and is rightly described with
its body by the token steps, where it is a helper. `CandidateLists.java` counts these records, `ownHiddenBodyShown`: in
`testPrefix.invokedMethods`, and in the contextual information of its steps in `invokedMethods`, `invokedConstructors`
and the `methods` and `constructors` of every class record of a form of the own test class, at any depth; a record of a
list without class, `testPrefix.invokedMethods`, `invokedMethods` or `invokedConstructors`, may be of another class with
the identifier and signature of a method of the test class and is counted too; `ownHiddenBodyShownOverride`, the part
of them whose method is annotated with `Override`, is given on the line of the problem). Like the mark of the class
record it needs no second folder: a folder compared with itself is checked by it. It is judged for the datapoints
compared in pairs, in the new folder only. The field records whose declarator holds an assertion (in the `fields` of
the testClass record, `fieldDeclaratorWithAssertion` of the class line; in the contextual information, those of
`fields` and of the class records of a form of the own test class) are counted, not judged: design item 25 leaves the
fields as they are (a note line).
Every field of the datapoint and of each token step must be equal, except:

- `nextPossibleProjectTokens`, which may differ as Steps 55 and 56 allow: with `old'` the old list without the
  generated names (ending with `_SplitTestPrefix`, `_SplitTest` or `_NormalizedTest`), without the own test
  class and without the names of `ownTestMethods` (of the old datapoint) that the new list does not hold, `new` has no
  generated name and no form of the own test class, `len(old') == len(new)` and, with `s` the length of the longest
  common suffix of `old'` and `new` and `k = len(new) - s`, `new[:k]` is `old'[:k]` in the order of `String.compareTo`
  (UTF-16 code units). A new list that holds a form of the own test class is another difference, also when it equals
  the old one. A name of `ownTestMethods` that the new list holds is not a difference (an overload, or a method of that
  name inherited from another class) but is counted;
- the strings of the old datapoint are compared with the name of the prefix class of the own test class
  (`ATest_SplitTestPrefix`, a whole identifier) replaced by the name of its split class (`ATest_SplitTest`), but
  the values of the fields `prefixFilePath` (`CandidateLists.java --rename-prefix-class`, Step 56). A new string that
  still holds the name of the prefix class where the old one has it is another difference;
- the records of the test methods of the own class are removed from the contextual information of the old datapoint
  (`CandidateLists.java --drop-own-test-methods`, Step 56), in `invokedMethods` of every object of the contextual
  information of every step, and in `methods` of a class record of `currentClasses` and `returnClasses` whose
  `identifier` is a form of the own test class; the signatures are matched after the renaming of the prefix class. A new
  datapoint that holds such a record is another difference (`field ownTestMethodRecords`), whatever the old one.
  Known limits: the match is by name and signature, so a method of another class with the signature of a test method
  of the own class is taken for it (in `invokedMethods`), and a candidate with the name of a test method is taken for
  it; the class records of `fields[].clazz` (the class of a field or variable, where the module also writes the record
  of a form) are not searched, and a test method with a test annotation (a split test of another test case) is not in
  the set: a record of either that leaves the new datapoint is reported as another difference;
- a datapoint (or the record of a test class: `testClass` without its `testCases`, `focalClass`) that is not equal
  under the rules above but is equal by the md5s computed after every form of the own test class (a whole identifier:
  the name followed by a generated suffix) was replaced by the original name in every string, after the other
  replacements (`formsMd5`, `formsFields`, `formsSteps`, `formsTestClass`, `formsFocalClass`), differs only in the form
  of the name of its own test class (Task 14: a string literal keeps the original name, a type argument is renamed): it
  is counted apart (`name form only`), not as another difference (nor as a problem of structure for a test class
  record). The forms are never replaced in the value of a field `filePath` or `prefixFilePath`, wherever it is, nor in
  the top-level `identifier` of the testClass record (every other string, the `identifier` of a type record included,
  is reduced). So that this cannot hide the prefix class, a new datapoint with a string outside the fields
  `prefixFilePath` that holds the name of the prefix class as a whole identifier (`prefixClassNamed`) is another
  difference (`field prefixClassNamed`), whatever the old one; and a new testClass or focalClass record with such a
  string (`testClassPrefixClassNamed`, `focalClassPrefixClassNamed`, the testClass without its `testCases`) is a problem
  of structure, whatever the md5s. The same for the name of the normalized class of the own test class
  (`ATest_NormalizedTest`, fix wave 2), in a string outside the fields `filePath` and `prefixFilePath`
  (`normalizedClassNamed`, `testClassNormalizedClassNamed`, `focalClassNormalizedClassNamed`);
- rule 4, another order: a datapoint from which own test methods were removed (its old datapoint has
  `ownTestMethodRecords` above 0, or a name of `ownTestMethods` left the candidates of one of its steps) that is not
  equal under the rules above, the name form included, is compared once more with its lists in a canonical order: for
  each step, the old candidates after all the removals above and the new candidates hold the same names the same number
  of times (compared sorted), and the new list holds no generated name and no form of the own test class; every other
  field is compared by the md5s of the forms computed with every JSON array inside the objects of the field
  `contextualInfos` of a step, at any depth, sorted by the canonical JSON text of its elements (`orderMd5`,
  `orderFields`, `orderSteps`); the list of those objects keeps its order (the narrower rule: on ffmpeg-cli-wrapper
  every step holds at most one object, and its 14 datapoints of another order need no more), so do the arrays outside
  `contextualInfos`, and the marks
  `ownTestMethodRecords`, `prefixClassNamed` and `normalizedClassNamed` of the new datapoint stay differences. A datapoint equal this way has
  the same content in another order (the names hidden by Step 56 can change the size of a hash map of the stage, and so
  the order in which it lists the members of the class): it is counted apart (`another order`), not as another
  difference. A datapoint from which no own test method was removed never gets this status: for it a list in another
  order stays another difference.

Each datapoint compared is counted once, under the first status that holds in this order: identical, changed as
allowed, name form only, another order, other differences; so the datapoints compared are the sum of the five counts.

Prints one line of counts (datapoints compared, identical, changed as allowed with the number of steps changed and of
generated names removed, name form only, another order, other differences, test classes with datapoints in another
order, only in the old folder, only in the new folder), one line of Step 56 (the names of
the own test class removed from the candidates of the datapoints changed as allowed, and the datapoints compared whose
old strings named the prefix class, whatever their status), one line of the names of test methods still offered (`own
test method names still offered: <n> in <m> datapoints`, one per step and name, whatever the status of the datapoint),
one line of the form of the name (`differ only in the form of the name of their own test class: <n> datapoints, <k>
class records`), one line of rule 4 (`same content in another order: <n> datapoints in <k> classes`), one line of
design item 25 (`bodies of the own test class shown: <n> in <m> datapoints of the new folder`), one note (`note: field
declarators with an assertion (counted, not judged), in the new folder: <a> in the class records, <b> in the
datapoints`), then the problems
of structure, the first 10 other differences (datapoint or test class, step, field), the test classes of one folder
only and the first 10 datapoints of one folder only; with `--list-other`, then one line for every datapoint (and test
class) with another difference, `other datapoint: <class file>#<test> (<n> differences, the first: step <s> field <f>)`,
so that a check over many projects can list them (for example the datapoints whose context Step 56 changed beyond its
allowed changes, docs/fixes/step-56-own-test-class.md), and one line for every datapoint and test class record that
differs only in the form of the name of its own test class, `name form: <class file>#<test>` and `name form: <class
file>`, and one line for every datapoint with the same content in another order, `another order: <class file>#<test>`.
Exit status: 0 when there is no other difference, no test class with its datapoints in another order, no datapoint or
test class in one folder only and no problem of structure; 1 otherwise; 2 on a usage error, an unreadable, missing or empty folder, a failed decompression, an order of
the fields of a record that `CandidateLists.java` cannot read as a stream (the datapoints of a test class record before
its `testClass`, the test prefix of a datapoint after its token steps), or when nothing was compared (no datapoint in
either folder and nothing to report).
"""
import argparse
import collections
import contextlib
import glob
import json
import os
import subprocess
import sys

from selection_check import DEFAULT_JAR, JAVA, MODULE, _open_stream, missing_jar

CANDIDATES = 'nextPossibleProjectTokens'
GENERATED_SUFFIXES = ('_SplitTestPrefix', '_SplitTest', '_NormalizedTest')
SHOWN = 10
SOURCE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'CandidateLists.java')

Comparison = collections.namedtuple('Comparison', 'status steps_changed removed differences own_removed renamed still_offered',
                                    defaults=(0,))


# ---------------------------------------------------------------------------------------------------- pure functions

def is_generated(name):
    """Whether a name is the one of a class generated by the pipeline (split test, prefix, normalized test)."""
    return name.endswith(GENERATED_SUFFIXES)


def own_forms(own):
    """The forms of the own test class `own` (its original name): the name and the name followed by each generated
    suffix; none without a name."""
    return set() if own is None else {own} | {own + suffix for suffix in GENERATED_SUFFIXES}


def java_sorted(names):
    """The names in the order of Java's `String.compareTo`: by UTF-16 code units."""
    return sorted(names, key=lambda name: name.encode('utf-16-be'))


def _kept(old, new, own, test_methods):
    """The old candidates after the removals of Steps 55 and 56: without the generated names, the own test class `own`
    and the names of `test_methods` (the test methods of the own class) that `new` does not hold."""
    gone = set(test_methods).difference(new)
    return [name for name in old if not is_generated(name) and name != own and name not in gone]


def allowed_change(old, new, own=None, test_methods=()):
    """The number of generated names removed if `new` is `old` changed as Steps 55 and 56 allow (the class names sorted,
    the generated names, the own test class `own` and the names of `test_methods` (the test methods of the own class)
    that `new` does not hold removed, nothing else moved), None otherwise."""
    if any(is_generated(name) or name == own for name in new):
        return None
    kept = _kept(old, new, own, test_methods)
    if len(kept) != len(new):
        return None
    suffix = 0
    while suffix < len(new) and kept[-1 - suffix] == new[-1 - suffix]:
        suffix += 1
    k = len(new) - suffix
    return sum(1 for name in old if is_generated(name)) if new[:k] == java_sorted(kept[:k]) else None


def _union(first, second):
    """The keys of `first`, then those of `second` that `first` does not have."""
    return list(first) + [key for key in second if key not in first]


def _md5_differences(old, new, kind=''):
    """The fields whose md5s differ: (the differences of the datapoint, the differences of each step). By the plain md5s
    (`kind` ''), by those computed after the forms of the own test class were replaced by its name (`forms`), or by
    those computed also with the arrays of the contextual information in their canonical order (`order`)."""
    fields, steps = (kind + 'Fields', kind + 'Steps') if kind else ('fields', 'steps')
    datapoint = [('-', field) for field in _union(old[fields], new[fields]) if old[fields].get(field) != new[fields].get(field)]
    if len(old[steps]) != len(new[steps]):
        datapoint.append(('-', f"tokenSteps ({len(old[steps])} steps in the old folder, {len(new[steps])} in the new)"))
    return datapoint, [[(step, field) for field in _union(old_step, new_step) if old_step.get(field) != new_step.get(field)]
                       for step, (old_step, new_step) in enumerate(zip(old[steps], new[steps]))]


def same_names(old, new, own=None, test_methods=()):
    """Whether `new` is `old` changed as rule 4 allows for the candidates of a step: `old` without the generated names,
    the own test class `own` and the names of `test_methods` that `new` does not hold, and `new` hold the same names the
    same number of times, in any order, and `new` holds no generated name and no form of the own test class."""
    if any(is_generated(name) or name in own_forms(own) for name in new):
        return False
    return sorted(_kept(old, new, own, test_methods)) == sorted(new)


def compare_datapoints(old, new):
    """The comparison of two parsed datapoint lines of `CandidateLists.java` (the old one with the prefix class renamed
    and the test methods of the own class dropped): `status`, the number of steps whose candidates changed as allowed,
    the number of generated names removed, the other differences as (step, field), the step `-` for a field of the
    datapoint, the number of names of the own test class removed from the candidates, whether the old strings named the
    prefix class (the line's `renamed`) and the number of names of the test methods of the own class that the new
    candidates still hold (one per step and name). The status is the first that holds of `identical`, `allowed`, `name
    form` (not equal by the plain md5s, equal by those of the forms, with no other difference), `another order` (a
    datapoint from which own test methods were removed: equal by the md5s of the canonical order, with its candidates
    equal as multisets) and `other`; but for `identical` and `allowed` the differences are those of the plain md5s."""
    own = new.get('ownClass', old.get('ownClass'))
    forms = own_forms(own)
    test_methods = set(old.get('ownTestMethods', []))
    marks = [('-', field) for field in ('ownTestMethodRecords', 'prefixClassNamed', 'normalizedClassNamed')
             if new.get(field, 0) > 0]
    # Rule 4 applies only to a datapoint from which own test methods were removed: records, or a name of the candidates
    removed_test_methods = old.get('ownTestMethodRecords', 0) > 0
    candidates, unordered = {}, {}
    steps_changed = removed = own_removed = still_offered = 0
    for step, (_, _, old_candidates, new_candidates) in enumerate(
            zip(old['steps'], new['steps'], old['candidates'], new['candidates'])):
        still_offered += sum(1 for name in new_candidates or [] if name in test_methods)
        if old_candidates is not None and new_candidates is not None:
            removed_test_methods |= any(name in test_methods and name not in new_candidates for name in old_candidates)
        if new_candidates is not None and forms.intersection(new_candidates):
            candidates[step] = unordered[step] = (step, f'{CANDIDATES} (a form of the own test class {own})')
        elif old_candidates != new_candidates:
            n = None if old_candidates is None or new_candidates is None else \
                allowed_change(old_candidates, new_candidates, own, test_methods)
            if n is None:
                candidates[step] = (step, CANDIDATES)
                if old_candidates is None or new_candidates is None or \
                        not same_names(old_candidates, new_candidates, own, test_methods):
                    unordered[step] = (step, CANDIDATES)
            else:
                steps_changed += 1
                removed += n
                own_removed += old_candidates.count(own) if own is not None else 0

    def differences_by(kind):
        datapoint, steps = _md5_differences(old, new, kind)
        by_step = unordered if kind == 'order' else candidates
        result = datapoint + marks
        for step, step_differences in enumerate(steps):
            result += step_differences + ([by_step[step]] if step in by_step else [])
        md5 = kind + 'Md5' if kind else 'md5'
        if not result and old[md5] != new[md5]:
            result.append(('-', 'md5 (the same fields in another order)'))
        return result

    differences = differences_by('')
    renamed = old.get('renamed', 0) > 0
    if not differences:
        status = 'allowed' if steps_changed or renamed or old.get('ownTestMethodRecords', 0) > 0 else 'identical'
    elif not differences_by('forms'):
        status = 'name form'
    elif removed_test_methods and not differences_by('order'):
        status = 'another order'
    else:
        status = 'other'
    return Comparison(status, steps_changed, removed, differences, own_removed, renamed, still_offered)


class Counts:
    """The counts of a comparison, the first problems of structure, other differences and datapoints of one folder."""

    def __init__(self):
        self.compared = self.identical = self.allowed = self.steps_changed = self.removed = self.other = 0
        self.own_removed = self.renamed = self.still_offered = self.still_offered_datapoints = 0
        self.name_form_datapoints = self.name_form_classes = self.another_order = 0
        self.only_old_count = self.only_new_count = 0
        # The bodies of methods of the own test class that the class record has without body, shown by the datapoints of
        # the new folder (each such datapoint is also a problem), and the field declarators with an assertion (a note)
        self.own_hidden_body = self.own_hidden_body_datapoints = 0
        self.field_declarators_classes = self.field_declarators_datapoints = 0
        # The test classes whose common datapoints come in another order (each datapoint is counted under its status)
        self.classes_reordered = 0
        # Every datapoint or test class with another difference: (name, number of differences, the first one)
        self.other_datapoints = []
        # Every datapoint or test class record that differs only in the form of the name of its own test class
        self.name_forms = []
        # Every datapoint with the same content in another order (rule 4), and the files of their test classes
        self.another_orders, self.another_order_classes = [], set()
        # The test classes of one folder only: (class file, number of datapoints)
        self.only_old_classes, self.only_new_classes = [], []
        self.only_old, self.only_new, self.differences, self.problems = [], [], [], []

    def add(self, name, comparison, file=None):
        """Counts a datapoint compared (of the test class `file`), once, under its status; the steps changed, the
        generated names and the names of the own test class removed are those of the datapoints changed as allowed; the
        datapoints whose old strings named the prefix class and the names of test methods still offered are counted
        whatever their status."""
        self.compared += 1
        self.renamed += comparison.renamed
        self.still_offered += comparison.still_offered
        self.still_offered_datapoints += comparison.still_offered > 0
        if comparison.status == 'identical':
            self.identical += 1
        elif comparison.status == 'allowed':
            self.allowed += 1
            self.steps_changed += comparison.steps_changed
            self.removed += comparison.removed
            self.own_removed += comparison.own_removed
        elif comparison.status == 'name form':
            self.name_form_datapoints += 1
            self.name_forms.append(name)
        elif comparison.status == 'another order':
            self.another_order += 1
            self.another_orders.append(name)
            self.another_order_classes.add(name if file is None else file)
        else:
            self.other += 1
            self.other_datapoints.append((name, len(comparison.differences), comparison.differences[0]))
            for step, field in comparison.differences:
                if len(self.differences) < SHOWN:
                    self.differences.append((name, step, field))

    def judge_new_datapoint(self, name, new):
        """Judges the line of a datapoint of the new folder that is compared: one that shows a body holding an assertion
        of a method of its own test class that its class record has without body (`ownHiddenBodyShown`) is a problem; its
        field declarators with an assertion are counted."""
        shown = new.get('ownHiddenBodyShown', 0)
        self.field_declarators_datapoints += new.get('fieldDeclaratorWithAssertion', 0)
        if shown > 0:
            self.own_hidden_body += shown
            self.own_hidden_body_datapoints += 1
            self.problem(f"{name}: shows {shown} bodies with an assertion of methods of its own test class that its class "
                         f"record has without body, in the new folder ({new.get('ownHiddenBodyShownOverride', 0)} of them "
                         f"in a list without class, of a method annotated with Override)")

    def class_difference(self, file, field):
        """Counts a test class whose datapoints come in another order (a difference of the class, not of one of its
        datapoints, which are counted under their own statuses), shown and listed as another difference with the step
        `-`."""
        self.classes_reordered += 1
        self.other_datapoints.append((file, 1, ('-', field)))
        if len(self.differences) < SHOWN:
            self.differences.append((file, '-', field))

    def class_name_form(self, file):
        """Counts a test class record that differs only in the form of the name of its own test class."""
        self.name_form_classes += 1
        self.name_forms.append(file)

    def only_in(self, folder, names):
        """Counts the datapoints of one folder only (`old` or `new`), by name."""
        if folder == 'old':
            self.only_old_count += len(names)
            self.only_old.extend(names[:SHOWN - len(self.only_old)])
        else:
            self.only_new_count += len(names)
            self.only_new.extend(names[:SHOWN - len(self.only_new)])

    def class_only_in(self, folder, file, names):
        """Counts a test class that one folder only has (`old` or `new`), and its datapoints (by name) as datapoints of
        that folder only."""
        (self.only_old_classes if folder == 'old' else self.only_new_classes).append((file, len(names)))
        self.only_in(folder, names)

    def problem(self, text):
        self.problems.append(text)

    def _to_report(self):
        """Whether there is another difference, a test class with its datapoints in another order, a datapoint or test
        class of one folder only or a problem of structure."""
        return bool(self.other or self.classes_reordered or self.only_old_count or self.only_new_count or
                    self.only_old_classes or self.only_new_classes or self.problems)

    def nothing_compared(self):
        """Whether no datapoint was compared and there is no difference to report (nothing was judged)."""
        return self.compared == 0 and not self._to_report()

    def exit_status(self):
        """2 when nothing was compared (no datapoint compared and nothing to report); 0 without another difference, a
        test class with its datapoints in another order, a datapoint or test class of one folder only or a problem of
        structure; 1 otherwise."""
        if self.nothing_compared():
            return 2
        return 1 if self._to_report() else 0

    def report(self, list_other=False):
        """The lines of the report: the counts, then the problems, the other differences, the test classes and the
        datapoints of one folder; with `list_other`, then every datapoint or test class with another difference, every
        datapoint or test class record that differs only in the form of the name of its own test class and every
        datapoint with the same content in another order."""
        lines = [f'compared {self.compared}, identical {self.identical}, changed as allowed {self.allowed} '
                 f'({self.steps_changed} steps changed, {self.removed} generated names removed), name form only '
                 f'{self.name_form_datapoints}, another order {self.another_order}, other differences {self.other}, test '
                 f'classes with datapoints in another order {self.classes_reordered}, only in the old folder '
                 f'{self.only_old_count}, only in the new folder {self.only_new_count}',
                 f'own test class (Step 56): {self.own_removed} names removed from the candidates, the prefix class '
                 f'renamed in {self.renamed} old datapoints',
                 f'own test method names still offered: {self.still_offered} in {self.still_offered_datapoints} datapoints',
                 f'differ only in the form of the name of their own test class: {self.name_form_datapoints} datapoints, '
                 f'{self.name_form_classes} class records',
                 f'same content in another order: {self.another_order} datapoints in {len(self.another_order_classes)} '
                 f'classes',
                 f'bodies of the own test class shown: {self.own_hidden_body} in {self.own_hidden_body_datapoints} '
                 f'datapoints of the new folder',
                 f'note: field declarators with an assertion (counted, not judged), in the new folder: '
                 f'{self.field_declarators_classes} in the class records, {self.field_declarators_datapoints} in the '
                 f'datapoints']
        if self.nothing_compared():
            lines.append('error: nothing was compared (no datapoint in either folder)')
        lines += [f'problem: {text}' for text in self.problems]
        lines += [f'other difference: {name} step {step} field {field}' for name, step, field in self.differences]
        lines += [f'only in the old folder: test class {file} ({n} datapoints)' for file, n in self.only_old_classes]
        lines += [f'only in the new folder: test class {file} ({n} datapoints)' for file, n in self.only_new_classes]
        lines += [f'only in the old folder: {name}' for name in self.only_old]
        lines += [f'only in the new folder: {name}' for name in self.only_new]
        if list_other:
            lines += [f'other datapoint: {name} ({n} differences, the first: step {step} field {field})'
                      for name, n, (step, field) in self.other_datapoints]
            lines += [f'name form: {name}' for name in self.name_forms]
            lines += [f'another order: {name}' for name in self.another_orders]
        return lines


def _name(file, identifier, occurrence):
    return f'{file}#{identifier}' + (f'[{occurrence}]' if occurrence else '')


def _by_identifier(datapoints):
    groups = {}
    for identifier, line in datapoints:
        groups.setdefault(identifier, []).append(line)
    return groups


def _common_sequence(datapoints, other_groups):
    """The (identifier, occurrence) of the datapoints, in their order, that the other folder has too."""
    seen, sequence = collections.Counter(), []
    for identifier, _ in datapoints:
        if seen[identifier] < len(other_groups.get(identifier, [])):
            sequence.append((identifier, seen[identifier]))
        seen[identifier] += 1
    return sequence


def compare_class(file, old_datapoints, new_datapoints, counts):
    """Compares the datapoints of one test class, given as (identifier, line) in their order: the datapoints with one
    name are compared in their order, the ones beyond the number of the other folder are in one folder only. The
    datapoints that both folders have must come in the same order: another order is a difference of the class."""
    old_groups, new_groups = _by_identifier(old_datapoints), _by_identifier(new_datapoints)
    old_sequence, new_sequence = _common_sequence(old_datapoints, new_groups), _common_sequence(new_datapoints, old_groups)
    if old_sequence != new_sequence:
        position = next(n for n, (old, new) in enumerate(zip(old_sequence, new_sequence)) if old != new)
        counts.class_difference(file, f'the order of the datapoints (datapoint {position} of both folders: '
                                      f'{_name(file, *old_sequence[position])} in the old folder, '
                                      f'{_name(file, *new_sequence[position])} in the new folder)')
    for identifier in _union(old_groups, new_groups):
        olds, news = old_groups.get(identifier, []), new_groups.get(identifier, [])
        for occurrence, (old, new) in enumerate(zip(olds, news)):
            name, new = _name(file, identifier, occurrence), json.loads(new)
            counts.add(name, compare_datapoints(json.loads(old), new), file)
            counts.judge_new_datapoint(name, new)
        counts.only_in('old', [_name(file, identifier, n) for n in range(len(news), len(olds))])
        counts.only_in('new', [_name(file, identifier, n) for n in range(len(olds), len(news))])


def test_classes(lines):
    """The test class records of the lines of `CandidateLists.java`, one at a time: (the parsed class line, the
    datapoint lines of the class as (identifier, line))."""
    datapoints = []
    for line in lines:
        if not line.strip():
            continue
        record = json.loads(line)
        if 'class' in record:
            yield record, datapoints
            datapoints = []
        else:
            datapoints.append((record['identifier'], line))
    if datapoints:
        raise ValueError('datapoint lines without the line of their test class')


def compare_pair(name, old, new, counts):
    """Compares a test class that both folders have, given as (the parsed class line, its datapoints): its records
    (`testClass`, `focalClass`: a new record with a string outside `prefixFilePath` that names the prefix class, or
    outside `filePath` and `prefixFilePath` that names the normalized class, a new testClass record that shows a body
    of a test case or a body with an assertion (`classRecordBodyWithAssertion`, design item 25), or a record that
    differs also by the md5s of the forms, is a problem of structure; one that differs only in the form of the name of
    its own test class is counted), then its datapoints. The only place where `classRecordBodyWithAssertion` is judged,
    and only on the new record: a test class of one folder only is not judged on it (it is a difference anyway)."""
    (old_record, old_datapoints), (new_record, new_datapoints) = old, new
    file, name_form, problem = old_record['class'], False, False
    counts.field_declarators_classes += new_record['fieldDeclaratorWithAssertion']
    shown = new_record['classRecordBodyWithAssertion']
    if shown > 0:
        problem = True
        counts.problem(f'{name}: the testClass record of {file} shows {shown} bodies of a test case or with an assertion in '
                       f'the new folder (testCases, auxiliaryMethods, setupTearDownMethods)')
    for record in ('testClass', 'focalClass'):
        named = new_record[record + 'PrefixClassNamed']
        if named > 0:
            problem = True
            counts.problem(f"{name}: the {record} record of {file} names the prefix class in the new folder ({named} "
                           f"strings outside prefixFilePath)")
        named = new_record[record + 'NormalizedClassNamed']
        if named > 0:
            problem = True
            counts.problem(f"{name}: the {record} record of {file} names the normalized class in the new folder ({named} "
                           f"strings outside filePath and prefixFilePath)")
        if old_record[record] != new_record[record]:
            forms = 'forms' + record[0].upper() + record[1:]
            if old_record[forms] == new_record[forms]:
                name_form = True
            else:
                problem = True
                counts.problem(f"{name}: the {record} record of {file} differs")
    if name_form and not problem:
        counts.class_name_form(file)
    compare_class(file, old_datapoints, new_datapoints, counts)


def compare_streams(name, old_lines, new_lines, counts):
    """Compares the test classes of the file `name` of the two folders (the lines of `CandidateLists.java`), each with
    the test class of the same file of the other folder. A test class that the other folder does not have is in one
    folder only, with its datapoints. The test classes that both folders have must come in the same relative order: at
    the first that does not, the rest of the file is not compared (a problem of structure).

    The two streams are read once, one test class at a time, from the folder that holds fewer test classes read and not
    yet paired (from both when they hold as many). A test class is held from when it is read until its pair is read or
    it is known to be in one folder only: when a test class that comes after it in its own folder finds its pair, or when
    the other folder ends. So what is held is at most the test classes that lie between a test class and its pair in the
    two streams."""
    other = {'old': 'new', 'new': 'old'}
    streams = {'old': test_classes(old_lines), 'new': test_classes(new_lines)}
    pending = {'old': [], 'new': []}
    ended = {'old': False, 'new': False}
    # The test classes of one folder only, by folder: class file -> (the names of its datapoints, the class file whose
    # pair showed it, None at the end of the other folder)
    alone = {'old': {}, 'new': {}}

    def leave_alone(folder, entries, paired):
        for record, datapoints in entries:
            alone[folder][record['class']] = ([_name(record['class'], identifier, n) for identifier, lines in
                                               _by_identifier(datapoints).items() for n in range(len(lines))], paired)

    try:
        while not all(ended.values()):
            open_folders = [folder for folder in ('old', 'new') if not ended[folder]]
            fewest = min(len(pending[folder]) for folder in open_folders)
            for folder in [folder for folder in open_folders if len(pending[folder]) == fewest]:
                entry = next(streams[folder], None)
                that = other[folder]
                if entry is None:
                    ended[folder] = True
                    leave_alone(that, pending[that], None)
                    pending[that] = []
                    continue
                file = entry[0]['class']
                files = [record['class'] for record, _ in pending[that]]
                if file in files:
                    position = files.index(file)
                    leave_alone(that, pending[that][:position], file)
                    leave_alone(folder, pending[folder], file)
                    pair = pending[that][position]
                    pending[that], pending[folder] = pending[that][position + 1:], []
                    compare_pair(name, *((entry, pair) if folder == 'old' else (pair, entry)), counts)
                elif file in alone[that]:
                    paired = alone[that].pop(file)[1]
                    counts.problem(f'{name}: test class {file} comes before {paired} in the {that} folder and after it in '
                                   f'the {folder} folder (the rest of the file is not compared)')
                    return
                elif ended[that]:
                    leave_alone(folder, [entry], None)
                else:
                    pending[folder].append(entry)
    finally:
        for folder in ('old', 'new'):
            for file, (names, _) in alone[folder].items():
                counts.class_only_in(folder, file, names)


# ------------------------------------------------------------------------------------------------------ the files

def folder_files(folder):
    """The dataset files of a folder (`*.json`, `*.json.zst`) by name without `.zst`. Raises ValueError for a file that
    the folder has in both forms (`x.json` and `x.json.zst`)."""
    files = {}
    for path in sorted(glob.glob(os.path.join(folder, '*.json')) + glob.glob(os.path.join(folder, '*.json.zst'))):
        name = os.path.basename(path).removesuffix('.zst')
        if name in files:
            raise ValueError(f'{folder} has both {name} and {name}.zst')
        files[name] = path
    return files


@contextlib.contextmanager
def candidate_lines(path, jar, old_folder=False):
    """The lines of `CandidateLists.java` on a dataset file (a pipe: the file is never loaded); for the old folder, with
    the prefix class renamed in the strings of the datapoints and the test methods of the own class dropped from their
    contextual information. Raises RuntimeError if the decompression (`zstd`) or the program fails on a file read to its
    end."""
    process, stream = _open_stream(path)
    option = ['--rename-prefix-class', '--drop-own-test-methods'] if old_folder else []
    with stream:
        reader = subprocess.Popen([JAVA, '-Xmx2g', '-cp', jar, SOURCE] + option, stdin=stream, stdout=subprocess.PIPE)
    complete = [False]

    def lines():
        for line in reader.stdout:
            yield line.decode('utf-8').rstrip('\n')
        complete[0] = True

    try:
        yield lines()
    finally:
        if not complete[0]:
            reader.kill()
            if process:
                process.kill()
        reader.stdout.close()
        status = reader.wait()
        decompression = process.wait() if process else 0
    if complete[0] and decompression != 0:
        raise RuntimeError(f'zstd failed on {path} (status {decompression})')
    if complete[0] and status != 0:
        raise RuntimeError(f'CandidateLists failed on {path}')


def run(old_folder, new_folder, jar, out=print, list_other=False):
    """Compares the two folders, prints the report and returns the exit status."""
    files = {}
    for folder in (old_folder, new_folder):
        if not os.path.isdir(folder):
            out(f'error: no folder {folder}')
            return 2
        try:
            files[folder] = folder_files(folder)
        except ValueError as e:
            out(f'error: {e}')
            return 2
        if not files[folder]:
            out(f'error: no tokens dataset file (*.json, *.json.zst) in {folder}')
            return 2
    old_files, new_files = files[old_folder], files[new_folder]
    counts = Counts()
    try:
        for name in sorted(set(old_files) | set(new_files)):
            if name not in new_files or name not in old_files:
                counts.problem(f"{name}: only in the {'old' if name in old_files else 'new'} folder (not compared)")
                continue
            with candidate_lines(old_files[name], jar, old_folder=True) as old_lines, \
                    candidate_lines(new_files[name], jar) as new_lines:
                compare_streams(name, old_lines, new_lines, counts)
    except (OSError, RuntimeError, ValueError) as e:
        out(f'error: {e}')
        return 2
    for line in counts.report(list_other):
        out(line)
    return counts.exit_status()


def main(argv, out=print):
    parser = argparse.ArgumentParser(description='Compares two tokens datasets of one project under the rules of Steps 55 and 56.')
    parser.add_argument('old', help='the old tokens dataset folder')
    parser.add_argument('new', help='the new tokens dataset folder')
    parser.add_argument('--jar', default=DEFAULT_JAR, help=f'a jar with Jackson, for CandidateLists.java (default: '
                                                         f'{DEFAULT_JAR}, the jar Maven builds for the module)')
    parser.add_argument('--list-other', action='store_true',
                        help='list every datapoint and test class with another difference, one line each')
    args = parser.parse_args(argv[1:])
    jar = os.path.join(MODULE, args.jar)
    problem = missing_jar(jar)
    if problem:
        out(f'error: {problem}')
        return 2
    return run(args.old, args.new, jar, out, args.list_other)


if __name__ == '__main__':
    sys.exit(main(sys.argv))
