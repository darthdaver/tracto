#!/usr/bin/env python3
"""The checks of a generation made with the selection, alone and against a reference (a full generation).

Usage: selection_check.py <id> <label> [--reference <output folder>] [--new-tests <file>] [--jar <jar with Jackson>]
                          [--seed <seed>] [--max-rank <rank>]

`<label>` is a generation made by `selection_ab.sh` (`tmp/gen/ab/<label>/<id>/output`). `--reference` is the output
folder of the generation to compare with, relative to the module or absolute (datasets in `.json` or `.json.zst`), a
full generation of the same code; it has no default. Without it every check that compares with a reference (the lines
`census complete`, `targets`, `selected <kind>`, `class records <kind>`) prints `SKIP` with the text `no reference` and
does not fail, and the others run as with a reference: the line `identifiers <kind>` judges the datapoints here only,
the line `new tests <kind>` fails on a datapoint of another test and is `SKIP` otherwise (the projects without a full
run, firebase and druid, are checked this way). A `--reference` that is not a folder is an error: a message, exit 2,
nothing checked. `--jar` is a jar with Jackson for `DatapointHashes.java`, relative to the module or absolute; by
default the jar Maven builds for the module, `target/tracto-jar-with-dependencies.jar`; a jar that does not exist is an
error too (a message, exit 2, nothing checked). Prints one line per check, `PASS`, `FAIL`, `EMPTY` (nothing was
judged: no selected row, no row with a datapoint, no equal datapoint, no datapoint of a new test) or `SKIP`, with its
numbers, and exits 1 if one is not PASS or SKIP.

Checks (spec "Verification" 3, 4 and 7, and the amendments of the design):
  ranks                    the key, the rank and `selected` of every row are the ones recomputed from the census rows
                           alone, with `--seed` (default 20261211) and `--max-rank` (default 10; with `--new-tests`
                           every eligible row is selected);
  census complete          the rows of the census with an index from 0 are the split test cases of the reference (needs
                           its `test-split` folder; skipped, said on its line, when the reference has none); the rows
                           of a test case left whole (index -1) are left out, their number is on the line;
  targets                  the target of a census row is the target of its datapoint in the reference;
  selected <kind>          every selected row that has a datapoint in the reference has the same datapoint here, for
                           the oracles and the tokens dataset (md5 per datapoint, `DatapointHashes.java`);
  class records <kind>     the test class and focal class of every class here are those of the reference, without
                           `testCases` (md5 per class record);
  selected without datapoint  the list `selectedWithoutDatapoint` of the statistics of this generation is the list of
                           the selected rows minus the datapoints here, by file (`<file>#<identifier>`, as many times
                           as missing), computed here;
  excluded                 the field `excluded` of every row is the reason decided here from the row alone (design items
                           22, 25 and 26): `test-case-left-whole` for a row of a test case the split leaves whole (index
                           -1), else `names-own-test-class` when the target names the test class of the row in code
                           (from `class` and `target`), else `not-a-junit-assertion` when the first token of the target
                           (a leading Java identifier, else the first character that is not white space) is not the
                           name of a `JUnitAssertionType` (`JUNIT_ASSERTIONS`), else null; any other value fails (also
                           the reasons of the first build of Task 20, and a census of the module before item 26, whose
                           rows that start with `assert` or `this.` have no reason). An excluded row is not eligible,
                           has no key and no rank and is not selected. The line counts the excluded rows by reason, and
                           the rows by origin (`inlinedFrom`: the signature of the helper method the assertion was
                           copied from, null, or `<unknown>`); a row of unknown origin fails the line. Every row must
                           have the field `inlinedFrom`: a census without it (the module before Task 20) is refused
                           with one line, and nothing is checked;
  origins                  every helper method a selected row is copied from (`inlinedFrom` is its signature) is a
                           record of `auxiliaryMethods` or `setupTearDownMethods` of the class record of its class here
                           (its name and the types of its parameters give the signature: arrays from `arrayLevel`, a
                           parameter of variable arity from the `...` of the `signature` of the record, compared without
                           type arguments), and that record has no body (design item 25); the rows of a class without a
                           class record here are not judged (said on the line); SKIP without a selected row from a helper;
  identifiers <kind>       every datapoint identifier, here and in the reference, is a split test case or the name of
                           a census row of a test case left whole of its file; EMPTY when no datapoint was judged (here
                           and in the reference; here only without a reference);
  only selected            no datapoint here belongs to a row that is not selected;
  new tests                (with --new-tests) no datapoint of another test, and every reference datapoint of a new
                           test is generated, except one for each row that is excluded (their number is on the line;
                           the datapoints are counted per case, so that with test cases of one name an excluded row
                           accounts for one datapoint only).

A datapoint is identified as the datasets identify it: the file of its test class and its test prefix identifier
(`<test>_split_<index>`, or `<test>` for a test case that the split leaves whole: its census row has the index -1).
Test cases with one name (several census rows for one class, test and index) are compared as multisets, in any order:
no occurrence arithmetic between the census and the reference, except in the line `new tests`, where the excluded rows
of a case are subtracted from the reference datapoints of the case.

The tokens dataset is never loaded: it goes through `DatapointHashes.java` as a stream. Standard library only.
"""
import argparse
import collections
import glob
import hashlib
import json
import os
import re
import subprocess
import sys

MODULE = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))
JAVA = '/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn/bin/java'
# The jar Maven builds for the module (it holds Jackson), relative to the module: the class path of the Java helpers
DEFAULT_JAR = 'target/tracto-jar-with-dependencies.jar'
DEFAULT_SEED = 20261211
DEFAULT_MAX_RANK = 10
WHOLE = -1
SPLIT_SUFFIX = '_SplitTest'
GENERATED_SUFFIXES = ('_NormalizedTest', SPLIT_SUFFIX, '_SplitTestPrefix')
OWN_TEST_CLASS = 'names-own-test-class'
LEFT_WHOLE = 'test-case-left-whole'
NOT_JUNIT = 'not-a-junit-assertion'
# The reasons of the census (design items 22, 25 and 26), in the order in which the module chooses one
REASONS = (LEFT_WHOLE, OWN_TEST_CLASS, NOT_JUNIT)
# The names of the JUnit assertions the module knows, in the order of the constants of `JUnitAssertionType` (a test
# compares them with the enum)
JUNIT_ASSERTIONS = ('assertAll', 'assertArrayEquals', 'assertDoesNotThrow', 'assertEquals', 'assertFalse',
                    'assertInstanceOf', 'assertIterableEquals', 'assertLinesMatch', 'assertNotEquals', 'assertNotNull',
                    'assertNotSame', 'assertNull', 'assertSame', 'assertThat', 'assertThrows', 'assertThrowsExactly',
                    'assertTimeout', 'assertTimeoutPreemptively', 'assertTrue', 'fail')
# Before the first token of a target, what the module's lexer (`JavaLexer.g4`) hides, its white space (space, tab, line
# feed, carriage return, form feed) and a block or line comment, or drops, a character it has no rule for (an ASCII
# control character other than its white space, `#`, `\`, a backtick)
BEFORE_TOKEN = re.compile(r'[ \t\n\r\f]+|/\*.*?\*/|//[^\r\n]*|[\x00-\x08\x0b\x0e-\x1f\x7f#\\`]', re.DOTALL)
# An identifier of the lexer: its letters are a-z, A-Z, `$`, `_` and every character above U+007F
IDENTIFIER_TOKEN = re.compile(r'[A-Za-z_$\u0080-\U0010ffff][A-Za-z0-9_$\u0080-\U0010ffff]*')
# The text of a line whose check compares with a reference, when none is given
NO_REFERENCE = 'no reference'
# The origin of a row whose test case the module could not match between its origins and the census (item 23)
UNKNOWN_ORIGIN = '<unknown>'
# What is not code in Java text: a text block, a string literal, a character literal, a line comment, a block comment
# (an unfinished one takes the rest of the text)
NON_CODE = re.compile(r'"""(?:\\.|(?!""").)*(?:"""|\Z)|"(?:\\.|[^"\\])*(?:"|\Z)|\'(?:\\.|[^\'\\])*(?:\'|\Z)'
                      r'|//[^\r\n]*|/\*.*?(?:\*/|\Z)', re.DOTALL)
IDENTIFIER = re.compile(r'[\w$]+')
KINDS = ('oracles', 'tokens')
PACKAGE = re.compile(r'^\s*package\s+([\w.]+)\s*;', re.MULTILINE)
SPLIT_CASE = re.compile(r'\bvoid\s+(\w+)_split_(\d+)\s*\(')
SPLIT_IDENTIFIER = re.compile(r'^(.*)_split_(\d+)$')


# ---------------------------------------------------------------------------------------------------- pure functions

def file_key(path):
    """The path of a test class file without the leading slash, a split file (`X_SplitTest.java`) as its original."""
    path = path.lstrip('/')
    if path.endswith(SPLIT_SUFFIX + '.java'):
        path = path[:-len(SPLIT_SUFFIX + '.java')] + '.java'
    return path


def reference_split_cases(folder):
    """A Counter: (qualified class, test, index) -> how many `<test>_split_<N>` methods the `*_SplitTest.java` files
    under `folder` declare for it (the `..._SplitTestPrefix.java` files are not split classes). Test cases with one
    name give a count above 1."""
    cases = collections.Counter()
    for root, _, names in os.walk(folder):
        for name in names:
            if not name.endswith(SPLIT_SUFFIX + '.java'):
                continue
            with open(os.path.join(root, name), encoding='utf-8', errors='replace') as f:
                text = f.read()
            package = PACKAGE.search(text)
            simple = name[:-len(SPLIT_SUFFIX + '.java')]
            clazz = f'{package.group(1)}.{simple}' if package else simple
            for test, index in SPLIT_CASE.findall(text):
                cases[(clazz, test, int(index))] += 1
    return cases


def _case(row):
    return row['class'], row['test'], row['index']


def identifier(row):
    """The identifier of the datapoint of a census row: `<test>_split_<index>`, or `<test>` for index -1 (a test case
    that the split leaves whole)."""
    return row['test'] if row['index'] == WHOLE else f"{row['test']}_split_{row['index']}"


def whole_tests(census_rows):
    """File key -> the names of the tests of the census rows with index -1 (test cases left whole) of that file."""
    whole = {}
    for r in census_rows:
        if r['index'] == WHOLE:
            whole.setdefault(file_key(r['file']), set()).add(r['test'])
    return whole


def parse_identifier(identifier_, whole):
    """(test, index) of a datapoint identifier: (test, -1) if it is in `whole` (the tests left whole of its file),
    (test, N) for `<test>_split_<N>`, None otherwise."""
    if identifier_ in whole:
        return identifier_, WHOLE
    match = SPLIT_IDENTIFIER.match(identifier_)
    return (match.group(1), int(match.group(2))) if match else None


def whole_rows(census_rows):
    """The number of census rows of a test case left whole (index -1)."""
    return sum(1 for r in census_rows if r['index'] == WHOLE)


def _diff(more, less):
    """The cases of `more` as many times as their count exceeds the one in `less`, sorted."""
    return sorted((c for c, n in more.items() for _ in range(n - less.get(c, 0))))


def census_complete(census_rows, reference_cases):
    """(missing, extra), sorted lists of cases. The census counts its rows with an index from 0 per case (a row of a
    test case left whole has no split method), `reference_cases` (a mapping case -> number of declarations) its
    methods: a case is listed as many times as the two counts differ, on the side of the larger one (`missing`: the
    reference has more, `extra`: the census has more)."""
    census = collections.Counter(_case(r) for r in census_rows if r['index'] != WHOLE)
    reference = collections.Counter(dict(reference_cases))
    return _diff(reference, census), _diff(census, reference)


def _by_case(census_rows):
    """The census rows grouped by (class, test, index), in census order."""
    groups = {}
    for r in census_rows:
        groups.setdefault(_case(r), []).append(r)
    return groups


def targets_agree(census_rows, reference_datapoints):
    """The census rows whose target is not the target of their datapoint. `reference_datapoints` maps (class, test,
    index) to the targets of the datapoints of that case. A case with one census row is compared one to one; a case
    with several rows (tests with one name) as a multiset: every target of the reference must be matched by a row with
    that target, in any order (a target that no row matches is reported on a row of the case that no target matched,
    or on the first one). A row without a datapoint is not judged here."""
    wrong = []
    for case, rows in _by_case(census_rows).items():
        targets = reference_datapoints.get(case)
        if not targets:
            continue
        if len(rows) == 1:
            if rows[0]['target'] not in targets:
                wrong.append(rows[0])
            continue
        free = list(rows)
        for target in targets:
            match = next((r for r in free if r['target'] == target), None)
            if match is not None:
                free.remove(match)
            else:
                wrong.append(free[0] if free else rows[0])
    return wrong


def _groups(hashes):
    """(file key, test prefix identifier) -> the md5s of the datapoints, in occurrence order."""
    groups = {}
    for (file, identifier, occurrence), md5 in sorted(hashes.items()):
        groups.setdefault((file, identifier), []).append(md5)
    return groups


def selected_agree(census_rows, hashes, reference_hashes):
    """(same, different, absent_in_reference, absent_here), lists of the selected census rows. `hashes` and
    `reference_hashes` map (file key, test prefix identifier, occurrence) to the md5 of the datapoint. A case (file,
    test, index) with one census row is compared one to one. A case with several census rows (tests with one name) is
    compared as a multiset, whatever the order. For every case, over all the datapoints of this generation: each md5 that
    the reference does not have (as many times) is `different`, and so is each datapoint beyond the number of selected
    rows of the case (a datapoint of a row that was not selected, or a duplicate); none is counted twice. A selected row with no datapoint on either side is in none of the lists."""
    here_groups, reference_groups = _groups(hashes), _groups(reference_hashes)
    same, different, absent_in_reference, absent_here = [], [], [], []
    cases = {}
    for r in census_rows:
        cases.setdefault((file_key(r['file']), r['test'], r['index']), []).append(r)
    for (file, test, index), rows in cases.items():
        selected = [r for r in sorted(rows, key=lambda x: x['testOrdinal']) if r['selected']]
        stem = (file, identifier(rows[0]))
        here, reference = here_groups.get(stem, []), list(reference_groups.get(stem, []))
        if not here:
            if reference:
                absent_here.extend(selected)
            continue
        # every datapoint of this generation for the case: it must be in the reference (as many times) and have a
        # selected row (the datapoints beyond the number of selected rows are surplus); each counts once
        for n, md5 in enumerate(here):
            row = selected[n] if n < len(selected) else (selected[-1] if selected else rows[0])
            if not reference_groups.get(stem):
                (absent_in_reference if n < len(selected) else different).append(row)
            elif md5 in reference and n < len(selected):
                reference.remove(md5)
                same.append(row)
            else:
                if md5 in reference:
                    reference.remove(md5)
                different.append(row)
        if len(here) < len(selected) and reference:
            absent_here.extend(selected[len(here):])
    return same, different, absent_in_reference, absent_here


def rank_key(seed, project, row):
    """The key of a row as the module computes it (`OracleRanking.key`): the lowercase hexadecimal SHA-256 of the UTF-8
    bytes of the seed, the project id, the file, the class, the test ordinal, the test and the index, separated by line
    feeds."""
    text = f"{seed}\n{project}\n{row['file']}\n{row['class']}\n{row['testOrdinal']}\n{row['test']}\n{row['index']}"
    return hashlib.sha256(text.encode('utf-8')).hexdigest()


def recompute_ranks(census_rows, seed, project, max_rank):
    """(key, rank, selected) of every row, in the order of the rows, as the module computes them
    (`OracleRanking.rank`): inside a group the eligible rows are ordered by key (then file, test ordinal, index), each
    gets its round (how many rows before it have its variant), the rank is the position by round then key, from 1;
    selected = rank <= `max_rank` (every eligible row when `max_rank` is None). A row that is not eligible has
    (None, None, False)."""
    keys = [rank_key(seed, project, r) if r['eligible'] else None for r in census_rows]
    positions_by_group = {}
    for p, r in enumerate(census_rows):
        if r['eligible']:
            positions_by_group.setdefault(r['group'], []).append(p)
    ranks = [None] * len(census_rows)
    for positions in positions_by_group.values():
        positions.sort(key=lambda p: (keys[p], census_rows[p]['file'], census_rows[p]['testOrdinal'],
                                      census_rows[p]['index']))
        seen, rounds = collections.Counter(), {}
        for p in positions:
            rounds[p] = seen[census_rows[p]['variant']]
            seen[census_rows[p]['variant']] += 1
        for n, p in enumerate(sorted(positions, key=lambda q: rounds[q])):
            ranks[p] = n + 1
    return [(keys[p], ranks[p], bool(r['eligible']) and (max_rank is None or ranks[p] <= max_rank))
            for p, r in enumerate(census_rows)]


def ranks_differ(census_rows, seed, project, max_rank):
    """The rows whose key, rank or `selected` is not the recomputed one."""
    return [r for r, (key, rank, selected) in zip(census_rows, recompute_ranks(census_rows, seed, project, max_rank))
            if (r['key'], r['rank'], r['selected']) != (key, rank, selected)]


def ranks_verdict(eligible, different):
    """`FAIL` for a row that differs, `EMPTY` when no row is eligible (no rank was judged)."""
    return 'FAIL' if different else 'EMPTY' if eligible == 0 else 'PASS'


def names_own_test_class(clazz, target):
    """Whether the code of `target` (not a literal, not a comment) holds an identifier equal to the simple name of
    `clazz` (the original class) or to that name followed by a suffix of a generated class. Whole identifiers only."""
    simple = clazz.rpartition('.')[2]
    forms = {simple} | {simple + suffix for suffix in GENERATED_SUFFIXES}
    return any(name in forms for name in IDENTIFIER.findall(NON_CODE.sub(' ', target)))


def first_token(target):
    """The first token of a target as the module's lexer takes it (`JavaLexer.g4` through `Antlr4Utils.tokenizeSnippet`,
    which `TestUtils.startsWithJUnitAssertion` asks). What the lexer hides before it is passed over: its white space,
    which is space, tab, line feed, carriage return and form feed only, and a block or line comment. So is what it
    drops: a character it has no rule for, which is an ASCII control character other than its white space, `#`, `\\`
    or a backtick. Then the token is an identifier, whose letters are a-z, A-Z, `$`, `_` and every character above
    U+007F (U+00A0 included), else the first character. None when nothing is left.

    Where the tool and the lexer differ:
    (1) the lexer's token can be longer than the tool's: a literal (`"s"`, `1.5f`), an operator (`->`, `...`), the
    keyword `non-sealed` (`non` here); neither token is then the name of a JUnit assertion, so the reason is the same;
    (2) a target that starts, after what is passed over, with an unfinished string or character literal: the lexer
    drops it and the character after it, if any, and goes on (`"x`, a line feed, `assertTrue(y);` starts with
    `assertTrue` for it), while the tool takes `"` or `'`. This is the one case where the reason can differ; a target
    printed by JavaParser never starts so;
    (3) a lone high surrogate (U+D800 to U+DBFF), which no text read from a source file holds, is a letter here and
    has no rule for the lexer."""
    position = 0
    while position < len(target):
        hidden = BEFORE_TOKEN.match(target, position)
        if not hidden:
            break
        position = hidden.end()
    if position == len(target):
        return None
    identifier_ = IDENTIFIER_TOKEN.match(target, position)
    return identifier_.group() if identifier_ else target[position]


def expected_excluded(row):
    """The reason a row must have, from the row alone (design items 22, 25 and 26), the first that applies:
    `test-case-left-whole` for a test case the split leaves whole (index -1), `names-own-test-class` when the target
    names the class, `not-a-junit-assertion` when the first token of the target is not the name of a JUnit assertion
    (`JUNIT_ASSERTIONS`), else None."""
    if row['index'] == WHOLE:
        return LEFT_WHOLE
    if names_own_test_class(row['class'], row['target']):
        return OWN_TEST_CLASS
    return NOT_JUNIT if first_token(row['target']) not in JUNIT_ASSERTIONS else None


def excluded_differ(census_rows):
    """The rows whose `excluded` is not the reason of `expected_excluded` (a missing field is read as None)."""
    return [r for r in census_rows if r.get('excluded') != expected_excluded(r)]


def excluded_inconsistent(census_rows):
    """The excluded rows that are eligible, have a key or a rank, or are selected."""
    return [r for r in census_rows if r.get('excluded') is not None
            and (r['eligible'] or r['key'] is not None or r['rank'] is not None or r['selected'])]


def without_origin(census_rows):
    """The rows without the field `inlinedFrom` (a census of the module before Task 20)."""
    return [r for r in census_rows if 'inlinedFrom' not in r]


def from_helper_method(census_rows):
    """The rows whose assertion was copied from a helper method: `inlinedFrom` is its signature."""
    return [r for r in census_rows if isinstance(r.get('inlinedFrom'), str) and r['inlinedFrom'] != UNKNOWN_ORIGIN]


def of_unknown_origin(census_rows):
    """The rows whose origin the module could not establish (`inlinedFrom` is `<unknown>`)."""
    return [r for r in census_rows if r.get('inlinedFrom') == UNKNOWN_ORIGIN]


def excluded_verdict(rows, different, inconsistent, unknown=0):
    """`FAIL` for a row with another value, an excluded row that is eligible, ranked or selected, or a row of unknown
    origin; `EMPTY` with no row."""
    return 'FAIL' if different or inconsistent or unknown else 'EMPTY' if rows == 0 else 'PASS'


def excluded_line(census_rows):
    """(status, text) of the line `excluded`: the excluded rows by reason (the reasons of the module, then any other
    value found), the rows with another value, the excluded rows eligible, ranked or selected, and the rows by origin."""
    different, inconsistent = excluded_differ(census_rows), excluded_inconsistent(census_rows)
    unknown = of_unknown_origin(census_rows)
    reasons = collections.Counter(r.get('excluded') for r in census_rows if r.get('excluded') is not None)
    shown = list(REASONS) + sorted((reason for reason in reasons if reason not in REASONS), key=str)
    return (excluded_verdict(len(census_rows), len(different), len(inconsistent), len(unknown)),
            f'{len(census_rows)} rows, {sum(reasons.values())} excluded ('
            + ', '.join(f'{reason}: {reasons[reason]}' for reason in shown)
            + f'), {len(different)} with another value, {len(inconsistent)} excluded rows eligible, ranked or selected; '
              f'{len(from_helper_method(census_rows))} rows from a helper method, {len(unknown)} of unknown origin'
            + _sample([_case_of(r) for r in different + inconsistent + unknown]))


TYPE_ARGUMENTS = re.compile(r'<[^<>]*>')
# The end of the parameters of a declaration whose last parameter has a variable arity: `... name`
VARIABLE_ARITY = re.compile(r'\.\.\.\s*[\w$]+\s*$')


def _without_type_arguments(text):
    """The text without its type arguments (`<...>`, nested ones included)."""
    previous = None
    while previous != text:
        previous, text = text, TYPE_ARGUMENTS.sub('', text)
    return text


def comparable_signature(signature, own=None):
    """A signature `name(Type1, Type2)` as two are compared: without type arguments and white space, and with every
    generated form of the own test class `own` (its simple name followed by a generated suffix) reduced to the name.
    JavaParser's `getSignature().asString()` (the census) drops the type arguments of a parameter type but not those of
    an array of a generic type or of the scope of a type (`List<String>[]`, `Outer<String>.Inner`): compared without
    any, two signatures differ only where the erasures differ, and Java allows no two methods of a class with one
    erasure."""
    text = re.sub(r'\s+', '', _without_type_arguments(signature))
    if own:
        text = re.sub(r'(?<![\w$])' + re.escape(own) + '(?:' + '|'.join(map(re.escape, GENERATED_SUFFIXES)) + r')(?![\w$])',
                      own, text)
    return text


def _variable_arity(record):
    """Whether the last parameter of a method record has a variable arity: the record writes it in its `signature`
    only (`Type... name`; the parameter has the type and the `arrayLevel` of one element)."""
    signature = _without_type_arguments(record.get('signature') or '')
    start = signature.find(record['identifier'] + '(')
    end = signature.rfind(')')
    return start >= 0 and end > start and bool(VARIABLE_ARITY.search(signature[start + len(record['identifier']) + 1:end]))


def record_signature(record):
    """The signature `name(Type1, Type2)` of a method record of a class record, as JavaParser writes the one of its
    declaration: the type of each parameter as written (`identifier`), followed by `[]` for each level of its
    `arrayLevel`, and by one more for a parameter of variable arity (the last one)."""
    types = [p['type']['identifier'] + '[]' * (p['type'].get('arrayLevel') or 0) for p in record.get('parameters') or []]
    if types and _variable_arity(record):
        types[-1] += '[]'
    return f"{record['identifier']}({', '.join(types)})"


def _has_body(record):
    return isinstance(record.get('body'), str) and record['body'] != ''


def class_record_helpers(test_class):
    """{comparable signature: whether the record has a body} of the records of `auxiliaryMethods` and
    `setupTearDownMethods` of a testClass record."""
    own = test_class.get('identifier') or ''
    own = own[:-len(SPLIT_SUFFIX)] if own.endswith(SPLIT_SUFFIX) else own
    return {comparable_signature(record_signature(r), own): _has_body(r)
            for kind in ('auxiliaryMethods', 'setupTearDownMethods') for r in test_class.get(kind) or []
            if isinstance(r, dict) and r.get('identifier')}


def origins_line(census_rows, helpers):
    """(status, text) of the line `origins`: every helper a selected row is copied from (`inlinedFrom` is a signature)
    is a record of `auxiliaryMethods` or `setupTearDownMethods` of the class record of its class, without body (design
    item 25). `helpers` maps a file key to the `class_record_helpers` of the class record of that file here; the rows
    of a class without a class record here are not judged (said on the line). The helpers are counted per (file, name
    of the census); `SKIP` without a selected row from a helper method, `EMPTY` when none of them could be judged."""
    rows = [r for r in census_rows if r['selected'] and isinstance(r.get('inlinedFrom'), str)
            and r['inlinedFrom'] != UNKNOWN_ORIGIN]
    if not rows:
        return 'SKIP', 'no selected row from a helper method'
    judged = [r for r in rows if file_key(r['file']) in helpers]
    found = {}
    for r in judged:
        file = file_key(r['file'])
        signature = comparable_signature(r['inlinedFrom'], r['class'].rpartition('.')[2])
        found.setdefault(f"{file}#{r['inlinedFrom']}", helpers[file].get(signature))
    not_found = [name for name, body in found.items() if body is None]
    with_body = [name for name, body in found.items() if body]
    text = (f'{len(judged)} selected rows from a helper method, {len(found)} helpers, {len(not_found)} not found, '
            f'{len(with_body)} with a body'
            + (f'; {len(rows) - len(judged)} rows not judged: their class has no class record here' if len(judged) < len(rows) else '')
            + _sample(not_found) + _sample(with_body))
    return ('FAIL' if not_found or with_body else 'EMPTY' if not judged else 'PASS'), text


def selected_without_datapoint(census_rows, datapoint_keys):
    """The names `<file key>#<identifier>` of the selected rows minus the datapoints, per (file, identifier), as many
    times as the selected rows exceed the datapoints; sorted. `datapoint_keys` maps (file key, identifier) to the
    number of datapoints."""
    selected = collections.Counter((file_key(r['file']), identifier(r)) for r in census_rows if r['selected'])
    return sorted(f'{f}#{i}' for (f, i), n in selected.items() for _ in range(n - datapoint_keys.get((f, i), 0)))


def statistics_names(names):
    """The names `<file>#<identifier>` of the statistics with their file as a file key, sorted."""
    return sorted(f'{file_key(f)}#{i}' for f, _, i in (name.rpartition('#') for name in names))


def without_datapoint_verdict(statistics, computed):
    return 'PASS' if statistics == computed else 'FAIL'


def identifiers_verdict(unknown, judged):
    """`FAIL` for an identifier that is neither a split test case nor a test case left whole of the census, `EMPTY`
    when no datapoint was judged."""
    return 'FAIL' if unknown else 'EMPTY' if judged == 0 else 'PASS'


def only_new_tests(datapoints, new_tests):
    """The (class, test, index) datapoints that belong to a test that is not in `new_tests` (`class#method`)."""
    return [d for d in datapoints if f'{d[0]}#{d[1]}' not in new_tests]


def _new_tests_lacking(reference_datapoints, datapoints, new_tests, excluded):
    """{case: (missing, left out)}, the cases in sorted order, for each case (class, test, index) of a new test with
    fewer datapoints in `datapoints` than in the reference: of the datapoints it lacks, as many as its rows in
    `excluded` (the excluded rows, which are never generated) are left out, the others are missing. With test cases of
    one name (one case, several rows), one excluded row accounts for one datapoint only. The datapoints are counted per
    case: each argument but `new_tests` is a list of cases with one entry per datapoint (per row for `excluded`), a set
    or a Counter."""
    reference, here, never = (collections.Counter(cases) for cases in (reference_datapoints, datapoints, excluded))
    lacking = {}
    for case in sorted(reference):
        number = reference[case] - here[case]
        if f'{case[0]}#{case[1]}' in new_tests and number > 0:
            left_out = min(never[case], number)
            lacking[case] = (number - left_out, left_out)
    return lacking


def new_tests_missing(reference_datapoints, datapoints, new_tests, excluded=()):
    """The reference datapoints of a new test that are not in `datapoints`, by case in sorted order, as many times as
    missing, except one for each row of the case in `excluded` (see `_new_tests_lacking`)."""
    return [case for case, (missing, _) in _new_tests_lacking(reference_datapoints, datapoints, new_tests, excluded).items()
            for _ in range(missing)]


def new_tests_left_out(reference_datapoints, datapoints, new_tests, excluded):
    """The number of reference datapoints of a new test that are not in `datapoints` and are left out of the check
    because a row of their case is in `excluded`, one per row (see `_new_tests_lacking`)."""
    return sum(left_out for _, left_out in _new_tests_lacking(reference_datapoints, datapoints, new_tests, excluded).values())


def unselected_generated(census_rows, datapoints):
    """The datapoints that are not the case of a selected census row."""
    selected = {_case(r) for r in census_rows if r['selected']}
    return [d for d in datapoints if d not in selected]


def census_verdict(rows, selected):
    """`EMPTY` when the census has no row or no selected row (nothing can be checked), else `PASS`."""
    return 'EMPTY' if rows == 0 or selected == 0 else 'PASS'


def complete_verdict(missing, extra):
    return 'FAIL' if missing or extra else 'PASS'


def targets_verdict(judged, wrong):
    """`FAIL` for a target that differs, `EMPTY` when no row had a datapoint to be judged against."""
    return 'FAIL' if wrong else 'EMPTY' if judged == 0 else 'PASS'


def selected_verdict(selected, same, different, absent_here):
    """`FAIL` for a different datapoint or one that only the reference has; `EMPTY` when no selected row has the same
    datapoint (also when nothing is selected). The rows only here or in neither are reported, they do not fail."""
    if different or absent_here:
        return 'FAIL'
    return 'EMPTY' if selected == 0 or same == 0 else 'PASS'


def class_records_verdict(classes, different, unknown):
    return 'FAIL' if different or unknown else 'EMPTY' if classes == 0 else 'PASS'


def only_selected_verdict(datapoints, unselected):
    return 'FAIL' if unselected else 'EMPTY' if datapoints == 0 else 'PASS'


def new_tests_line(reference_counts, here_counts, new_tests, excluded):
    """(status, text) of the line `new tests` of a kind. `reference_counts` and `here_counts` are Counters (class, test,
    index) -> number of datapoints, `excluded` a Counter of the excluded rows by case. Every number of the line counts
    datapoints (here, of another test, the reference datapoints of a new test, the missing ones and those left out);
    the samples show cases."""
    other = only_new_tests(sorted(here_counts), new_tests)
    missing = new_tests_missing(reference_counts, here_counts, new_tests, excluded)
    left_out = new_tests_left_out(reference_counts, here_counts, new_tests, excluded)
    reference_new = sum(n for d, n in reference_counts.items() if f'{d[0]}#{d[1]}' in new_tests)
    here = sum(here_counts.values())
    other_datapoints = sum(here_counts[d] for d in other)
    return (new_tests_verdict(other_datapoints, len(missing), reference_new, here),
            f'{here} datapoints here: {other_datapoints} of another test, {len(missing)} of the {reference_new} reference '
            f'datapoints of a new test not generated, {left_out} left out because their row is excluded'
            + _sample(other) + _sample(missing))


def new_tests_verdict(other, missing, reference_new, here):
    """`FAIL` for a datapoint of another test or a reference datapoint of a new test not generated; `EMPTY` when the
    reference has no datapoint of a new test or this generation has no datapoint."""
    if other or missing:
        return 'FAIL'
    return 'EMPTY' if reference_new == 0 or here == 0 else 'PASS'


def parse_hash_lines(lines):
    """(datapoints, classes) of the lines of `DatapointHashes.java`: (file key, test prefix, occurrence) -> md5, and
    file key -> (md5 of the test class without `testCases`, md5 of the focal class)."""
    datapoints, classes = {}, {}
    for line in lines:
        if not line:
            continue
        if line.startswith('#class\t'):
            _, file, test_class, focal_class = line.split('\t')
            classes[file_key(file)] = (test_class, focal_class)
        else:
            file, identifier, occurrence, md5, _steps, _target = line.split('\t', 5)
            datapoints[(file_key(file), identifier, int(occurrence))] = md5
    return datapoints, classes


def hash_case_counts(datapoints, census_rows):
    """(counts, unknown): a Counter (class, test, index) -> number of datapoint keys of the case, the class from the
    census row of the file (a file without a census row keeps its file key as class, so that it never matches a new
    test; the sorted keys of the Counter are the unique cases); and the sorted `<file key>#<identifier>` of the
    identifiers that are neither a split case nor a test left whole of the census of their file."""
    classes = {file_key(r['file']): r['class'] for r in census_rows}
    whole = whole_tests(census_rows)
    counts, unknown = collections.Counter(), set()
    for file, identifier_, _ in datapoints:
        parsed = parse_identifier(identifier_, whole.get(file, set()))
        if parsed is None:
            unknown.add(f'{file}#{identifier_}')
            continue
        counts[(classes.get(file, file),) + parsed] += 1
    return counts, sorted(unknown)


def target_counts(targets):
    """A Counter (class, test, index) -> number of datapoints of the case, from the `targets` of `oracle_datapoints`
    (one target per datapoint)."""
    return collections.Counter({case: len(found) for case, found in targets.items()})


# ------------------------------------------------------------------------------------------------------ the files

def read_census(path):
    with open(path, encoding='utf-8') as f:
        return [json.loads(line) for line in f if line.strip()]


def dataset_files(output, kind, project):
    """The dataset files (`.json` or `.json.zst`) of a kind in an output folder, sorted."""
    folder = os.path.join(output, f'raw-{kind}-dataset-training', project)
    return sorted(glob.glob(os.path.join(folder, '*.json')) + glob.glob(os.path.join(folder, '*.json.zst')))


def _open_stream(path):
    """(process or None, stream) of the decompressed content of a dataset file."""
    if path.endswith('.zst'):
        process = subprocess.Popen(['zstd', '-dc', path], stdout=subprocess.PIPE)
        return process, process.stdout
    return None, open(path, 'rb')


OracleDatapoints = collections.namedtuple('OracleDatapoints', 'cases targets keys unknown helpers')


def oracle_datapoints(files, census_rows):
    """The datapoints of oracles dataset files (small enough to load): `cases`, the sorted (class, test, index) of
    every datapoint; `targets`, the mapping (class, test, index) -> targets; `keys`, a Counter (file key, identifier)
    -> number of datapoints; `unknown`, the sorted `<file key>#<identifier>` of the identifiers that are neither a
    split case nor a test left whole of the census of their file (`census_rows`); `helpers`, the file key -> the
    `class_record_helpers` of the class record of that file."""
    targets, keys, unknown, helpers = {}, collections.Counter(), set(), {}
    whole = whole_tests(census_rows)
    for path in files:
        process, stream = _open_stream(path)
        with stream:
            entries = json.load(stream)
        if process:
            process.wait()
        for entry in entries:
            test_class = entry['testClass']
            name = test_class['identifier']
            if name.endswith(SPLIT_SUFFIX):
                name = name[:-len(SPLIT_SUFFIX)]
            package = test_class.get('packageIdentifier')
            clazz = f'{package}.{name}' if package else name
            file = file_key(test_class.get('filePath') or '')
            helpers.setdefault(file, {}).update(class_record_helpers(test_class))
            for datapoint in entry['datapoints']:
                identifier_ = datapoint['testPrefix']['identifier']
                keys[(file, identifier_)] += 1
                parsed = parse_identifier(identifier_, whole.get(file, set()))
                if parsed is None:
                    unknown.add(f'{file}#{identifier_}')
                    continue
                targets.setdefault((clazz,) + parsed, []).append(datapoint['target'])
    return OracleDatapoints(sorted(targets), targets, keys, sorted(unknown), helpers)


def dataset_hashes(files, jar):
    """(datapoints, classes) of dataset files, through `DatapointHashes.java` on a pipe (the file is never loaded)."""
    datapoints, classes = {}, {}
    source = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'DatapointHashes.java')
    for path in files:
        process, stream = _open_stream(path)
        with stream:
            reader = subprocess.Popen([JAVA, '-Xmx2g', '-cp', jar, source], stdin=stream, stdout=subprocess.PIPE)
            lines = (line.decode('utf-8', 'replace').rstrip('\n') for line in reader.stdout)
            d, c = parse_hash_lines(lines)
            if reader.wait() != 0:
                raise RuntimeError(f'DatapointHashes failed on {path}')
        if process:
            process.wait()
        datapoints.update(d)
        classes.update(c)
    return datapoints, classes


# ------------------------------------------------------------------------------------------------------ the checks

def _sample(items, n=2):
    return ' e.g. ' + '; '.join(str(i) for i in items[:n]) if items else ''


def _case_of(row):
    return f"{row['class']}#{row['test']}[{row['index']}]"


def missing_jar(jar):
    """The message for a jar (its path as resolved) that is not a file, else None. The Java helpers of the tools
    (`DatapointHashes.java`, `CandidateLists.java` of `candidates_check.py`) run with it on their class path: the tools
    ask this before any work."""
    if os.path.isfile(jar):
        return None
    return (f'the jar {jar} does not exist: pass --jar <a jar with Jackson> or build the module (Maven writes '
            f'{DEFAULT_JAR})')


def new_tests_line_without_reference(here_counts, new_tests):
    """(status, text) of the line `new tests` of a kind without a reference: the reference datapoints of a new test
    cannot be counted, so the line is `SKIP` (no reference), but a datapoint of another test, which the generation
    alone shows, fails it. `here_counts` is a Counter (class, test, index) -> number of datapoints."""
    other = only_new_tests(sorted(here_counts), new_tests)
    other_datapoints = sum(here_counts[d] for d in other)
    return (('FAIL' if other else 'SKIP'),
            f'{NO_REFERENCE}; {sum(here_counts.values())} datapoints here: {other_datapoints} of another test'
            + _sample(other))


def run(project, label, reference, new_tests_path, jar, seed=DEFAULT_SEED, max_rank=DEFAULT_MAX_RANK, out=print):
    """Runs the checks, prints one line each and returns the number of checks that did not pass (`FAIL` or `EMPTY`).
    With `new_tests_path` every eligible row is selected (`max_rank` is not used). Without `reference` (None) every
    check that compares with a reference prints `SKIP` (no reference) and the others run as with one."""
    here_output = os.path.join(MODULE, 'tmp', 'gen', 'ab', label, project, 'output')
    if reference is not None:
        reference = os.path.join(MODULE, reference)
    jar = os.path.join(MODULE, jar)
    failures = [0]

    def line(status, name, text):
        if status not in ('PASS', 'SKIP'):
            failures[0] += 1
        out(f'{status} {project} {label} {name}: {text}')

    census_path = os.path.join(here_output, 'oracles-census', project, f'census-{project}.jsonl')
    if not os.path.isfile(census_path):
        line('FAIL', 'census', f'no census file {census_path}')
        return failures[0]
    rows = read_census(census_path)
    missing = without_origin(rows)
    if missing:
        line('FAIL', 'census', f'{len(missing)} of {len(rows)} rows without the field inlinedFrom (a census of the module '
                               f'before Task 20): refused, nothing checked' + _sample([_case_of(r) for r in missing]))
        return failures[0]
    selected = [r for r in rows if r['selected']]
    line(census_verdict(len(rows), len(selected)), 'census', f'{len(rows)} rows, {len(selected)} selected')

    limit = None if new_tests_path else max_rank
    eligible = sum(1 for r in rows if r['eligible'])
    differ = ranks_differ(rows, seed, project, limit)
    line(ranks_verdict(eligible, len(differ)), 'ranks',
         f'{eligible} eligible rows (seed {seed}, max rank {"none" if limit is None else limit}), {len(differ)} with '
         f'another key, rank or selected' + _sample([_case_of(r) for r in differ]))

    # The excluded rows by case, for the line `new tests`: a case of test cases of one name can have several rows (M8)
    excluded_cases = collections.Counter(_case(r) for r in rows if r.get('excluded') is not None)
    status, text = excluded_line(rows)
    line(status, 'excluded', text)

    if reference is None:
        line('SKIP', 'census complete', NO_REFERENCE)
    else:
        split = os.path.join(reference, 'test-split', project, 'regular')
        if os.path.isdir(split):
            missing, extra = census_complete(rows, reference_split_cases(split))
            line(complete_verdict(missing, extra), 'census complete',
                 f'{len(missing)} missing, {len(extra)} extra, {whole_rows(rows)} rows of a test case left whole not '
                 f'compared' + _sample(missing) + _sample(extra))
        else:
            line('SKIP', 'census complete', f'the reference has no test-split folder ({split})')

    here_files = {k: dataset_files(here_output, k, project) for k in KINDS}
    if reference is None:
        line('SKIP', 'targets', NO_REFERENCE)
    else:
        reference_files = {k: dataset_files(reference, k, project) for k in KINDS}
        reference_oracles = oracle_datapoints(reference_files['oracles'], rows)
        reference_cases, reference_targets = reference_oracles.cases, reference_oracles.targets
        if reference_files['oracles']:
            wrong = targets_agree(rows, reference_targets)
            judged = sum(1 for r in rows if _case(r) in reference_targets)
            line(targets_verdict(judged, len(wrong)), 'targets',
                 f'{judged} rows with a datapoint in the reference, {len(wrong)} with another target'
                 + _sample([_case_of(r) for r in wrong]))
        else:
            line('FAIL', 'targets', 'the reference has no oracles dataset file')

    here_oracles = oracle_datapoints(here_files['oracles'], rows)
    here_cases = here_oracles.cases
    statistics_path = os.path.join(here_output, 'statistics-oracles-dataset-training', project, f'statistics-{project}.json')
    computed = selected_without_datapoint(rows, here_oracles.keys)
    if os.path.isfile(statistics_path):
        with open(statistics_path, encoding='utf-8') as f:
            listed = json.load(f).get('selectedWithoutDatapoint')
        if listed is None:
            line('FAIL', 'selected without datapoint', f'no selectedWithoutDatapoint in {statistics_path}')
        else:
            listed = statistics_names(listed)
            line(without_datapoint_verdict(listed, computed), 'selected without datapoint',
                 f'{len(listed)} in the statistics, {len(computed)} selected rows minus the datapoints here'
                 + _sample(sorted((collections.Counter(listed) - collections.Counter(computed)).elements()))
                 + _sample(sorted((collections.Counter(computed) - collections.Counter(listed)).elements())))
    else:
        line('FAIL', 'selected without datapoint', f'no statistics file {statistics_path}')
    status, text = origins_line(rows, here_oracles.helpers)
    line(status, 'origins', text)
    new_tests = None
    if new_tests_path:
        with open(new_tests_path, encoding='utf-8') as f:
            new_tests = {l.strip() for l in f if l.strip()}
    # The side of the reference is None without a reference
    per_kind_unknown = {'oracles': (None if reference is None else reference_oracles.unknown, here_oracles.unknown)}
    # The number of datapoints the line `identifiers` judges, in the reference and here
    per_kind_judged = {'oracles': (None if reference is None else sum(reference_oracles.keys.values()),
                                   sum(here_oracles.keys.values()))}
    per_kind_cases = {'oracles': (None if reference is None else reference_cases, here_cases)}
    # The number of datapoints of each case, for the line "new tests" (test cases of one name: several per case)
    per_kind_counts = {'oracles': (None if reference is None else target_counts(reference_targets),
                                   target_counts(here_oracles.targets))}
    for kind in KINDS:
        if reference is None:
            # what compares with the reference is skipped; the datapoints here are still counted, for the lines
            # `identifiers` and `only selected` (and `new tests`), as with a reference
            line('SKIP', f'selected {kind}', NO_REFERENCE)
            line('SKIP', f'class records {kind}', NO_REFERENCE)
            here_hashes = dataset_hashes(here_files[kind], jar)[0]
            here_counts, here_unknown = hash_case_counts(here_hashes, rows)
            per_kind_cases[kind] = (None, sorted(here_counts))
            per_kind_counts[kind] = (None, here_counts)
            per_kind_unknown[kind] = (None, here_unknown)
            per_kind_judged[kind] = (None, len(here_hashes))
            continue
        if not reference_files[kind] or not here_files[kind]:
            line('FAIL', f'selected {kind}', f'{len(reference_files[kind])} reference files, '
                 f'{len(here_files[kind])} files here: nothing to compare')
            continue
        reference_hashes, reference_classes = dataset_hashes(reference_files[kind], jar)
        here_hashes, here_classes = dataset_hashes(here_files[kind], jar)
        same, different, absent_in_reference, absent_here = selected_agree(rows, here_hashes, reference_hashes)
        neither = len(selected) - len(same) - len(different) - len(absent_in_reference) - len(absent_here)
        line(selected_verdict(len(selected), len(same), len(different), len(absent_here)), f'selected {kind}',
             f'{len(selected)} selected: {len(same)} same, {len(different)} different, {len(absent_here)} '
             f'only in the reference, {len(absent_in_reference)} only here, {neither} in neither'
             + _sample([_case_of(r) for r in different + absent_here]))
        bad = sorted(f for f, rec in here_classes.items() if f in reference_classes and reference_classes[f] != rec)
        unknown = sorted(f for f in here_classes if f not in reference_classes)
        line(class_records_verdict(len(here_classes), len(bad), len(unknown)), f'class records {kind}',
             f'{len(here_classes)} classes here: {len(here_classes) - len(bad) - len(unknown)} same, {len(bad)} '
             f'different, {len(unknown)} not in the reference' + _sample(bad + unknown))
        reference_counts, reference_unknown = hash_case_counts(reference_hashes, rows)
        here_counts, here_unknown = hash_case_counts(here_hashes, rows)
        per_kind_cases[kind] = (sorted(reference_counts), sorted(here_counts))
        per_kind_counts[kind] = (reference_counts, here_counts)
        per_kind_unknown[kind] = (reference_unknown, here_unknown)
        per_kind_judged[kind] = (len(reference_hashes), len(here_hashes))

    neither = 'neither a split test case nor a test case left whole of the census'
    for kind, (reference_unknown, here_unknown) in per_kind_unknown.items():
        reference_judged, here_judged = per_kind_judged[kind]
        if reference_unknown is None:
            line(identifiers_verdict(here_unknown, here_judged), f'identifiers {kind}',
                 f'{here_judged} datapoints here: {len(here_unknown)} identifiers {neither}; {NO_REFERENCE}'
                 + _sample(here_unknown))
            continue
        line(identifiers_verdict(reference_unknown + here_unknown, reference_judged + here_judged),
             f'identifiers {kind}',
             f'{here_judged} datapoints here and {reference_judged} in the reference: {len(here_unknown)} identifiers '
             f'here and {len(reference_unknown)} in the reference {neither}'
             + _sample(here_unknown) + _sample(reference_unknown))
    for kind, (_, here_kind) in per_kind_cases.items():
        unselected = unselected_generated(rows, here_kind)
        line(only_selected_verdict(len(here_kind), len(unselected)), f'only selected {kind}',
             f'{len(here_kind)} datapoints, {len(unselected)} of a row that is not selected' + _sample(unselected))
        if new_tests is not None:
            reference_counts, here_counts = per_kind_counts[kind]
            if reference_counts is None:
                status, text = new_tests_line_without_reference(here_counts, new_tests)
            else:
                status, text = new_tests_line(reference_counts, here_counts, new_tests, excluded_cases)
            line(status, f'new tests {kind}', text)
    return failures[0]


def main(argv):
    parser = argparse.ArgumentParser(description='Checks a generation with the selection, alone and against a reference '
                                                 'generation.')
    parser.add_argument('id')
    parser.add_argument('label')
    parser.add_argument('--reference', help='the output folder of the generation to compare with (no default: without '
                                            'it the checks that compare with a reference print SKIP)')
    parser.add_argument('--new-tests')
    parser.add_argument('--jar', default=DEFAULT_JAR, help=f'a jar with Jackson, for DatapointHashes.java (default: '
                                                         f'{DEFAULT_JAR}, the jar Maven builds for the module)')
    parser.add_argument('--seed', type=int, default=DEFAULT_SEED, help='the seed of the selection')
    parser.add_argument('--max-rank', type=int, default=DEFAULT_MAX_RANK,
                        help='the max rank of the selection (not used with --new-tests)')
    args = parser.parse_args(argv[1:])
    if args.reference is not None and not os.path.isdir(os.path.join(MODULE, args.reference)):
        print(f'selection_check.py: the reference {os.path.join(MODULE, args.reference)} is not a folder (without '
              f'--reference the checks that compare with a reference are skipped)', file=sys.stderr)
        return 2
    problem = missing_jar(os.path.join(MODULE, args.jar))
    if problem:
        print(f'selection_check.py: {problem}', file=sys.stderr)
        return 2
    return 1 if run(args.id, args.label, args.reference, args.new_tests, args.jar, args.seed, args.max_rank) else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
