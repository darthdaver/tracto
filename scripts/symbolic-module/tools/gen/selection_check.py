#!/usr/bin/env python3
"""The checks of a generation made with the selection against the first pass (a full generation).

Usage: selection_check.py <id> <label> [--reference <output folder>] [--new-tests <file>] [--jar <jar with Jackson>]

`<label>` is a generation made by `selection_ab.sh` (`tmp/gen/ab/<label>/<id>/output`). `--reference` is the output
folder of the generation to compare with (default: the first pass, `tmp/gen/issta2027/run/output`, datasets in
`.json.zst`; a generation of `selection_ab.sh` with plain `.json` files is also accepted). Prints one line per check,
`PASS`, `FAIL`, `EMPTY` (nothing was judged: no selected row, no row with a datapoint, no equal datapoint, no
datapoint of a new test) or `SKIP`, with its numbers, and exits 1 if one is not PASS or SKIP.

Checks (spec "Verification" 3, 4 and 7):
  census complete          the rows of the census are the split test cases of the reference (needs its `test-split`
                           folder; skipped, said on its line, when the reference has none);
  targets                  the target of a census row is the target of its datapoint in the reference;
  selected <kind>          every selected row that has a datapoint in the reference has the same datapoint here, for
                           the oracles and the tokens dataset (md5 per datapoint, `DatapointHashes.java`);
  class records <kind>     the test class and focal class of every class here are those of the reference, without
                           `testCases` (md5 per class record);
  only selected            no datapoint here belongs to a row that is not selected;
  new tests                (with --new-tests) no datapoint of another test, and every reference datapoint of a new
                           test is generated.

A datapoint is identified as the first pass does: the file of its test class and its test prefix identifier
(`<test>_split_<index>`). Test cases with one name (several census rows for one class, test and index) are compared
as multisets, in any order: no occurrence arithmetic between the census and the reference.

The tokens dataset is never loaded: it goes through `DatapointHashes.java` as a stream. Standard library only.
"""
import argparse
import collections
import glob
import json
import os
import re
import subprocess
import sys

MODULE = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))
JAVA = '/Users/usi/repositories/tracto/scripts/utils/resources/sdkman/candidates/java/21.0.6-amzn/bin/java'
DEFAULT_REFERENCE = 'tmp/gen/issta2027/run/output'
DEFAULT_JAR = 'tmp/gen/ab/cand5.jar'
SPLIT_SUFFIX = 'STARSplitTest'
KINDS = ('oracles', 'tokens')
PACKAGE = re.compile(r'^\s*package\s+([\w.]+)\s*;', re.MULTILINE)
SPLIT_CASE = re.compile(r'\bvoid\s+(\w+)_split_(\d+)\s*\(')


# ---------------------------------------------------------------------------------------------------- pure functions

def file_key(path):
    """The path of a test class file without the leading slash, a split file (`XSTARSplitTest.java`) as its original."""
    path = path.lstrip('/')
    if path.endswith(SPLIT_SUFFIX + '.java'):
        path = path[:-len(SPLIT_SUFFIX + '.java')] + '.java'
    return path


def reference_split_cases(folder):
    """A Counter: (qualified class, test, index) -> how many `<test>_split_<N>` methods the `*STARSplitTest.java` files
    under `folder` declare for it (the `...STARSplitTestPrefix.java` files are not split classes). Test cases with one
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


def _diff(more, less):
    """The cases of `more` as many times as their count exceeds the one in `less`, sorted."""
    return sorted((c for c, n in more.items() for _ in range(n - less.get(c, 0))))


def census_complete(census_rows, reference_cases):
    """(missing, extra), sorted lists of cases. The census counts its rows per case, `reference_cases` (a mapping case
    -> number of declarations) its methods: a case is listed as many times as the two counts differ, on the side of
    the larger one (`missing`: the reference has more, `extra`: the census has more)."""
    census = collections.Counter(_case(r) for r in census_rows)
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
        stem = (file, f'{test}_split_{index}')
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


def only_new_tests(datapoints, new_tests):
    """The (class, test, index) datapoints that belong to a test that is not in `new_tests` (`class#method`)."""
    return [d for d in datapoints if f'{d[0]}#{d[1]}' not in new_tests]


def new_tests_missing(reference_datapoints, datapoints, new_tests):
    """The reference datapoints of a new test that are not in `datapoints`."""
    here = set(datapoints)
    return [d for d in reference_datapoints if f'{d[0]}#{d[1]}' in new_tests and d not in here]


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


def _split_identifier(identifier):
    test, _, index = identifier.rpartition('_split_')
    return test, int(index)


def hash_cases(datapoints, census_rows):
    """The sorted unique (class, test, index) of the datapoint keys; the class comes from the census row of the file
    (a file without a census row keeps its file key as class, so that it never matches a new test)."""
    classes = {file_key(r['file']): r['class'] for r in census_rows}
    cases = set()
    for file, identifier, _ in datapoints:
        test, index = _split_identifier(identifier)
        cases.add((classes.get(file, file), test, index))
    return sorted(cases)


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


def oracle_datapoints(files):
    """(cases, targets): the sorted (class, test, index) of every datapoint of oracles dataset files, and the
    mapping (class, test, index) -> targets. These files are small enough to load."""
    targets = {}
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
            for datapoint in entry['datapoints']:
                test, index = _split_identifier(datapoint['testPrefix']['identifier'])
                targets.setdefault((clazz, test, index), []).append(datapoint['target'])
    return sorted(targets), targets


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


def run(project, label, reference, new_tests_path, jar, out=print):
    """Runs the checks, prints one line each and returns the number of checks that did not pass (`FAIL` or `EMPTY`)."""
    here_output = os.path.join(MODULE, 'tmp', 'gen', 'ab', label, project, 'output')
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
    selected = [r for r in rows if r['selected']]
    line(census_verdict(len(rows), len(selected)), 'census', f'{len(rows)} rows, {len(selected)} selected')

    split = os.path.join(reference, 'test-split', project, 'regular')
    if os.path.isdir(split):
        missing, extra = census_complete(rows, reference_split_cases(split))
        line(complete_verdict(missing, extra), 'census complete',
             f'{len(missing)} missing, {len(extra)} extra' + _sample(missing) + _sample(extra))
    else:
        line('SKIP', 'census complete', f'the reference has no test-split folder ({split})')

    reference_files = {k: dataset_files(reference, k, project) for k in KINDS}
    here_files = {k: dataset_files(here_output, k, project) for k in KINDS}
    reference_cases, reference_targets = oracle_datapoints(reference_files['oracles'])
    if reference_files['oracles']:
        wrong = targets_agree(rows, reference_targets)
        judged = sum(1 for r in rows if _case(r) in reference_targets)
        line(targets_verdict(judged, len(wrong)), 'targets',
             f'{judged} rows with a datapoint in the reference, {len(wrong)} with another target'
             + _sample([_case_of(r) for r in wrong]))
    else:
        line('FAIL', 'targets', 'the reference has no oracles dataset file')

    here_cases = oracle_datapoints(here_files['oracles'])[0]
    new_tests = None
    if new_tests_path:
        with open(new_tests_path, encoding='utf-8') as f:
            new_tests = {l.strip() for l in f if l.strip()}
    per_kind_cases = {'oracles': (reference_cases, here_cases)}
    for kind in KINDS:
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
        per_kind_cases[kind] = (hash_cases(reference_hashes, rows), hash_cases(here_hashes, rows))

    for kind, (reference_kind, here_kind) in per_kind_cases.items():
        unselected = unselected_generated(rows, here_kind)
        line(only_selected_verdict(len(here_kind), len(unselected)), f'only selected {kind}',
             f'{len(here_kind)} datapoints, {len(unselected)} of a row that is not selected' + _sample(unselected))
        if new_tests is not None:
            other = only_new_tests(here_kind, new_tests)
            missing = new_tests_missing(reference_kind, here_kind, new_tests)
            reference_new = sum(1 for d in reference_kind if f'{d[0]}#{d[1]}' in new_tests)
            line(new_tests_verdict(len(other), len(missing), reference_new, len(here_kind)), f'new tests {kind}',
                 f'{len(here_kind)} datapoints here: {len(other)} of another test, {len(missing)} of the '
                 f'{reference_new} reference datapoints of a new test not generated' + _sample(other)
                 + _sample(missing))
    return failures[0]


def main(argv):
    parser = argparse.ArgumentParser(description='Checks a generation with the selection against the first pass.')
    parser.add_argument('id')
    parser.add_argument('label')
    parser.add_argument('--reference', default=DEFAULT_REFERENCE)
    parser.add_argument('--new-tests')
    parser.add_argument('--jar', default=DEFAULT_JAR, help='a jar with Jackson, for DatapointHashes.java')
    args = parser.parse_args(argv[1:])
    return 1 if run(args.id, args.label, args.reference, args.new_tests, args.jar) else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv))
