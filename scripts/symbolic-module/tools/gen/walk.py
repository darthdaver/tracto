#!/usr/bin/env python3
"""The walk: the experiment and validation projects of the ISSTA 2027 datasets, and the split of the Maven
repositories (docs/data-collection-issta2027.md, steps 6-8; docs/issta2027-dataset-numbers.md, section 5).

Tests: ../../.venv/bin/python -m unittest tools/gen/test_walk.py

Candidates: the Maven repositories (resources/issta2027-maven-repositories.csv; javaCodeLines and createdAt from
resources/issta2027-repositories.csv) created before T whose owner (case ignored) has a single repository in the Maven
list, in three size groups by javaCodeLines, each sorted by numeric id then shuffled with SEED. The repositories created
on or after T are evaluated apart, all of them.

Evaluation: the history since T (walk_git.fetch), the new test methods (walk_git.mine), a build and a run of them
(walk_build.build_and_test). Every new method is recorded with its measures. The default filter decides the
eligibility only: an oracle counts when its class is JUnit 4 or Jupiter (TestNG and unknown classes are kept, not
counted), no line of its method was written before T and it is not a copy of an oracle at T; at least 10 such oracles
(no build otherwise), then at least 10 in passing methods. The JUnit version of a project: the one of most of its
passing target classes with such an oracle (ties: more oracles, then Jupiter). Recorded too: whether the root pom has
modules (multiModule; counted among the experiment and validation projects in summary.json).

Assignment: the groups in turn (small, medium, large), each down its order; an eligible candidate goes to its cell
(group, JUnit version): 20 experiment projects, then 5 validation projects, then 'eligible, cell full'. A candidate
not evaluated yet stops its group: the assignment depends on the orders and the evaluations only, not on the order in
which the evaluations finished.

Subcommands:
  run --dir DIR [-j 3] [--until ISO-DATETIME] [--limit N] [--retry REASONS] [--retest IDS] [--maven CSV] [--info CSV]
      Checks the JDKs and Maven with each of them, then evaluates the repositories created after T, then the candidates
      of the groups in turn, -j at a time. Each finished evaluation is one line of DIR/evaluations.jsonl (the logs of a
      repository in DIR/logs/<id>); a group whose two cells are full gets no new candidate. Resumable: the evaluations
      of the file are reused, a line cut by an interruption is evaluated again. --until: no evaluation starts after
      that time (local time without a zone); --limit: at most N new evaluations; --retry: the evaluations whose reason
      starts with one of these comma-separated prefixes (`clone,error:,mining error:,does not build with any JDK
      (network)`: failures that may not happen again) are removed from the file, kept in
      DIR/evaluations.jsonl.<date and time>.bak, and evaluated again. --retest: the evaluations of these
      comma-separated ids (each mined and counted: `new_oracles` set) are removed the same way (one backup with --retry)
      and evaluated again with the mining stored in their records, never mined again: same fetch at the pinned commit,
      same build and test run (for a fix of the build, not of the mining); `seconds` is then the time of the fetch,
      build and test run only. The runs (start, end, versions of git, Maven, Python and tree-sitter, mvn path, the
      Maven settings file and its sha256, options, the evaluations retried, the ids of --retest) are kept in
      DIR/runs.json; DIR/summary.json is written after each evaluation. Every line of the output starts with
      its date and time. Maven runs with -s tools/maven-settings.xml (the copy of Maven Central on Google Cloud
      Storage first, Central for the files it lacks; $TRACTO_MAVEN_SETTINGS replaces it, empty for Central itself).
  split --dir DIR [--out CSV] [--targets CSV] [--maven CSV] [--info CSV]
      The set of every Maven repository (experiment, validation, fine-tuning or excluded, with the reason) and one row
      per oracle of the new test methods of the experiment and validation projects; DIR/summary.json. Same
      evaluations, same bytes.

Split: the walk candidates as assigned ('eligible, cell full', refused or not examined: fine-tuning); the other
repositories created before T: fine-tuning; created after T: experiment when eligible (outside the 20 of its cell),
excluded otherwise, and of two with one repository name the one with more passing oracles (then the lower id); a
fine-tuning repository with the owner or the repository name of an experiment or validation project: excluded.
"""
import argparse
import collections
import csv
import dataclasses
import fcntl
import importlib.metadata
import io
import json
import os
import platform
import random
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from datetime import datetime, timezone

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import walk_build  # noqa: E402
import walk_git  # noqa: E402

SEED = 20261127
BOUNDS = (13207, 50647)
EXPERIMENT_PER_CELL = 20
VALIDATION_PER_CELL = 5
MIN_ORACLES = 10
GROUPS = ('small', 'medium', 'large')
JUNITS = ('junit4', 'jupiter')
EXPERIMENT, VALIDATION, CELL_FULL = 'experiment', 'validation', 'eligible, cell full'
CUTOFF = datetime.fromisoformat(walk_git.CUTOFF.replace('Z', '+00:00'))

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', '..', '..'))
RESOURCES = os.path.join(REPO_ROOT, 'resources')
MAVEN_CSV = os.path.join(RESOURCES, 'issta2027-maven-repositories.csv')
INFO_CSV = os.path.join(RESOURCES, 'issta2027-repositories.csv')
SPLIT_CSV = os.path.join(RESOURCES, 'issta2027-split.csv')
TARGETS_CSV = os.path.join(RESOURCES, 'issta2027-targets.csv')
SPLIT_COLUMNS = ['id', 'name', 'commit', 'javaCodeLines', 'sizeGroup', 'createdAfterCutoff', 'set', 'junit', 'reason',
                 'walkOrder']
TARGET_COLUMNS = ['id', 'name', 'file', 'class', 'method', 'oracle', 'startLine', 'endLine', 'junit', 'passed',
                  'oldLines', 'duplicate', 'seen', 'similarity', 'mostSimilar']


# --------------------------------------------------------------------------------------------------------- candidates

def size_group(java_lines):
    return 'small' if java_lines < BOUNDS[0] else 'medium' if java_lines < BOUNDS[1] else 'large'


def _owner(name):
    return name.split('/', 1)[0].lower()


def _repo_name(name):
    return name.split('/', 1)[1].lower()


def created_after_cutoff(created):
    """A createdAt of SEART (UTC, written without a zone) on or after T."""
    when = datetime.fromisoformat(created)
    return (when if when.tzinfo else when.replace(tzinfo=timezone.utc)) >= CUTOFF


def read_repositories(maven_csv, info_csv):
    """Every Maven repository, sorted by numeric id: id, name, commit, javaCodeLines, createdAt, group, afterCutoff,
    singleOwner (the only repository of its owner in the Maven list)."""
    with open(info_csv, newline='', encoding='utf-8') as f:
        info = {r['id']: r for r in csv.DictReader(f)}
    with open(maven_csv, newline='', encoding='utf-8') as f:
        maven = list(csv.DictReader(f))
    owners = collections.Counter(_owner(r['name']) for r in maven)
    repos, ids = [], set()
    for r in maven:
        if r['id'] not in info:
            raise ValueError(f'id {r["id"]} ({r["name"]}) is not in {info_csv}')
        if r['id'] in ids:
            raise ValueError(f'id {r["id"]} appears twice in {maven_csv}')
        ids.add(r['id'])
        lines, created = int(info[r['id']]['javaCodeLines']), info[r['id']]['createdAt']
        repos.append({'id': r['id'], 'name': r['name'], 'commit': r['commit'], 'javaCodeLines': lines,
                      'createdAt': created, 'group': size_group(lines), 'afterCutoff': created_after_cutoff(created),
                      'singleOwner': owners[_owner(r['name'])] == 1})
    return sorted(repos, key=lambda r: int(r['id']))


def _walk_order(repos):
    groups = {}
    for group in GROUPS:
        members = [r for r in repos if r['group'] == group and r['singleOwner'] and not r['afterCutoff']]
        random.Random(SEED).shuffle(members)
        groups[group] = members
    return groups, [r for r in repos if r['afterCutoff']]


def candidates(maven_csv, info_csv):
    """The walk candidates of each group in walk order, and the repositories created after T (by numeric id)."""
    return _walk_order(read_repositories(maven_csv, info_csv))


def _in_turn(lists):
    """The first item of each list, then the second of each, ..."""
    return [items[i] for i in range(max(map(len, lists), default=0)) for items in lists if i < len(items)]


# --------------------------------------------------------------------------------------------------------- assignment

def assign(order, evaluations):
    """id -> (experiment | validation | 'eligible, cell full', '<group>/<junit>') of the eligible candidates reached
    by the walk: the groups in turn, each down its order until a candidate without evaluation."""
    result, counts, stopped = {}, collections.Counter(), set()
    for group, id in _in_turn([[(group, id) for id in order.get(group, ())] for group in GROUPS]):
        if group in stopped:
            continue
        evaluation = evaluations.get(id)
        if evaluation is None:
            stopped.add(group)
        elif evaluation['status'] == 'eligible':
            cell = f'{group}/{evaluation["junit"]}'
            rank = counts[cell]
            counts[cell] += 1
            result[id] = (EXPERIMENT if rank < EXPERIMENT_PER_CELL else
                          VALIDATION if rank < EXPERIMENT_PER_CELL + VALIDATION_PER_CELL else CELL_FULL, cell)
    return result


def full_groups(order, evaluations):
    """The groups whose two cells hold their experiment and validation projects."""
    counts = collections.Counter(cell for chosen, cell in assign(order, evaluations).values() if chosen != CELL_FULL)
    return {group for group in GROUPS
            if all(counts[f'{group}/{junit}'] >= EXPERIMENT_PER_CELL + VALIDATION_PER_CELL for junit in JUNITS)}


# --------------------------------------------------------------------------------------------------------- evaluation

def counted_oracles(target):
    """The oracles of a target (a dict) under the default filter, passing aside: none in a class that is not JUnit 4 or
    Jupiter (TestNG, unknown) or when a line of the method was written before T, else those that are not copies of an
    oracle at T."""
    if target['junit'] not in JUNITS or target['old_lines']:
        return 0
    copies = set(target['duplicate_oracles'])
    return sum(1 for index in range(1, target['oracles'] + 1) if index not in copies)


def junit_label(targets):
    """The JUnit version of most passing target classes with an oracle under the default filter (classes of unknown
    version not counted; ties: more oracles, then Jupiter); 'unknown' without such a class."""
    classes = {}  # (file, class) -> [version, oracles]
    for t in targets:
        oracles = counted_oracles(t)
        if t['passed'] and oracles and t['junit'] in JUNITS:
            classes.setdefault((t['file'], t['cls']), [t['junit'], 0])[1] += oracles
    count, oracles = collections.Counter(), collections.Counter()
    for junit, n in classes.values():
        count[junit] += 1
        oracles[junit] += n
    if not count:
        return 'unknown'
    return max(JUNITS, key=lambda junit: (count[junit], oracles[junit], junit == 'jupiter'))


def _failure(e):
    """'<type>: <message>' of an exception, on one line."""
    return ' '.join(f'{type(e).__name__}: {e}'.split())


def stored_mining(record):
    """The `walk_git.Mined` an evaluation recorded: what `walk_git.mine` returned for it (a target without its
    `passed`; the tuple fields as tuples), so that it need not be mined again."""
    names = [f.name for f in dataclasses.fields(walk_git.Target)]
    # A list in a target is a tuple field read from the JSON file (Target has no list field); by the value, not by
    # f.type, which is the string 'tuple' when the annotations of walk_git are not evaluated
    targets = [walk_git.Target(**{n: tuple(t[n]) if isinstance(t[n], list) else t[n] for n in names})
               for t in record['targets']]
    return walk_git.Mined(base=record['base'], targets=targets, test_files=record['test_files'],
                          parse_errors=record['parse_errors'], base_parse_errors=record['base_parse_errors'],
                          base_parse_error_files=list(record['base_parse_error_files']))


def evaluate(repo, work, logs, mined=None):
    """The evaluation of a repository (id, name, commit, createdAt): {'id', 'name', 'commit', 'status': 'eligible' |
    'refused', 'reason', 'jdk', 'junit', 'oracles' (default filter, passing methods), 'new_oracles' (default filter),
    'targets' (Target as dict + 'passed': None without a build), 'base', 'test_files', 'parse_errors',
    'base_parse_errors', 'base_parse_error_files', 'attempts' (jdk, exit, timeout, wall_s and network of each build),
    'bad_reports', 'test' (measures of the test run), 'reported' (targets in the reports), 'multiModule' (the root pom
    has modules; None without a clone or a pom that parses), 'seconds'}. Never raises for one repository: an
    unexpected failure is the reason 'error: <type>: <message>'. The clone (a new folder in `work`) is deleted
    afterwards; the logs are in logs/<id>."""
    started = time.time()
    record = {'id': repo['id'], 'name': repo['name'], 'commit': repo['commit'], 'status': 'refused', 'reason': None,
              'jdk': None, 'junit': None, 'oracles': None, 'new_oracles': None, 'targets': [], 'base': None,
              'test_files': None, 'parse_errors': None, 'base_parse_errors': None, 'base_parse_error_files': [],
              'attempts': [], 'bad_reports': [], 'test': None, 'reported': None, 'multiModule': None}
    log_dir = os.path.join(logs, repo['id'])
    os.makedirs(log_dir, exist_ok=True)
    os.makedirs(work, exist_ok=True)
    folder = tempfile.mkdtemp(prefix=repo['id'] + '-', dir=work)
    try:
        reason = _evaluate(repo, os.path.join(folder, 'repo'), log_dir, record, mined)
    except Exception as e:
        reason = f'error: {_failure(e)}'
    finally:
        shutil.rmtree(folder, ignore_errors=True)
    record['status'], record['reason'] = ('eligible', '') if reason is None else ('refused', reason)
    record['seconds'] = round(time.time() - started, 1)
    return record


def _evaluate(repo, path, log_dir, record, mined=None):
    """Fills the record; the reason of a refusal, None for an eligible repository. With `mined` (the stored mining
    of an earlier evaluation), the repository is fetched at the same commit but not mined."""
    git_log = os.path.join(log_dir, 'git.log')
    with open(git_log, 'a') as f:
        f.write(f'# {repo["name"]} at {repo["commit"]}, {datetime.now().isoformat(timespec="seconds")}\n')
    if not walk_git.fetch(repo['name'], repo['commit'], path, git_log):
        return 'clone'
    record['multiModule'] = walk_build.multi_module(path)
    try:
        if mined is None:
            mined = walk_git.mine(path, repo['commit'])
    except Exception as e:  # ValueError: the history cut after T; CalledProcessError: a git failure
        if isinstance(e, subprocess.CalledProcessError):
            with open(git_log, 'ab') as f:
                f.write(f'mining: {e}\n'.encode() + (e.stderr or b''))
        return f'mining error: {_failure(e)}'
    record.update(base=mined.base, test_files=mined.test_files, parse_errors=mined.parse_errors,
                  base_parse_errors=mined.base_parse_errors, base_parse_error_files=list(mined.base_parse_error_files))
    targets = record['targets'] = [dict(dataclasses.asdict(t), passed=None) for t in mined.targets]
    if mined.base is None and not created_after_cutoff(repo['createdAt']):
        return 'history starts after the cutoff although created before it'
    if mined.base_parse_errors:
        # A test at T missed can make a copy of it look new, in any file.
        return f'unreadable test file at the cutoff ({mined.base_parse_errors})'
    record['new_oracles'] = sum(counted_oracles(t) for t in targets)
    if record['new_oracles'] < MIN_ORACLES:
        return f'fewer than {MIN_ORACLES} oracles in new tests ({record["new_oracles"]})'
    built = walk_build.build_and_test(path, mined.targets, os.path.join(log_dir, 'build.log'))
    record.update(jdk=built['jdk'], bad_reports=built['bad_reports'], test=built['test'], reported=built['reported'],
                  attempts=[{'jdk': a['jdk'], 'exit': a['build']['exit'], 'timeout': a['build']['timeout'],
                             'wall_s': a['build']['wall_s'], 'network': a['network']} for a in built['attempts']])
    if built['jdk'] is None:
        # A network failure may not happen again: a reason of its own, for `run --retry`.
        network = any(a['network'] for a in built['attempts'])
        return 'does not build with any JDK' + (' (network)' if network else '')
    for t in targets:
        t['passed'] = built['results'].get((t['cls'], t['name']), False)
    record['oracles'] = sum(counted_oracles(t) for t in targets if t['passed'])
    if record['oracles'] < MIN_ORACLES:
        return f'fewer than {MIN_ORACLES} oracles in new tests that pass ({record["oracles"]})'
    record['junit'] = junit_label(targets)
    if record['junit'] == 'unknown':  # not reached: only the oracles of JUnit 4 and Jupiter classes count
        return 'JUnit version unknown'
    return None


# -------------------------------------------------------------------------------------------------------- evaluations

def read_evaluations(path):
    """id -> evaluation, from the complete lines of `path`; a last line without its end of line (cut by an
    interruption) is left out, so that repository is evaluated again."""
    evaluations = {}
    if not os.path.exists(path):
        return evaluations
    with open(path, 'rb') as f:
        lines = f.read().split(b'\n')[:-1]
    for number, line in enumerate(lines, 1):
        try:
            record = json.loads(line)
        except ValueError as e:
            raise ValueError(f'{path}:{number}: {e}') from None
        if record['id'] in evaluations:
            raise ValueError(f'{path}:{number}: {record["id"]} evaluated twice')
        evaluations[record['id']] = record
    return evaluations


def _drop_cut_line(path):
    """Removes a last line cut by an interruption, so that the next line appended starts on its own."""
    if not os.path.exists(path):
        return
    with open(path, 'rb+') as f:
        data = f.read()
        end = data.rfind(b'\n') + 1
        if end < len(data):
            f.truncate(end)
            log(f'walk: a cut last line of {path} removed ({len(data) - end} bytes): evaluated again')


def _check(evaluations, repos):
    """Every evaluation is of a repository of the list at its pinned commit: otherwise the inputs changed."""
    commits = {r['id']: r['commit'] for r in repos}
    for id, e in evaluations.items():
        if commits.get(id) != e['commit']:
            raise ValueError(f'the evaluation of {id} ({e["name"]}) is at commit {e["commit"]}, the list has '
                             f'{commits.get(id)}')


def _read_json(path, default):
    if not os.path.exists(path):
        return default
    with open(path) as f:
        return json.load(f)


def _write(path, text):
    """Atomically: a file is either the old one or the new one."""
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    temporary = f'{path}.tmp{os.getpid()}'
    with open(temporary, 'w', newline='', encoding='utf-8') as f:
        f.write(text)
    os.replace(temporary, path)


def _write_json(path, value):
    _write(path, json.dumps(value, indent=1, sort_keys=True) + '\n')


def _write_csv(path, columns, rows):
    text = io.StringIO()
    writer = csv.DictWriter(text, columns, lineterminator='\n')
    writer.writeheader()
    writer.writerows(rows)
    _write(path, text.getvalue())


def _now():
    return datetime.now().isoformat(timespec='seconds')


def log(message):
    """A line of the output of the walk: its local date and time (ISO), then the message."""
    print(f'{_now()} {message}', flush=True)


def _retry(path, prefixes, ids=()):
    """Removes from the evaluations file the evaluations whose reason starts with one of `prefixes` or whose id is in
    `ids`, so that they are evaluated again; the file before is kept next to it (<file>.<date and time>.bak). Their
    ids (by number) and the name of the backup; ([], None) and the file untouched when none matches."""
    if not (prefixes or ids) or not os.path.exists(path):
        return [], None
    with open(path, 'rb') as f:
        data = f.read()
    kept, again = [], []
    for line in data.split(b'\n')[:-1]:
        record = json.loads(line)
        if record['id'] in ids or (record.get('reason') or '').startswith(tuple(prefixes)):
            again.append(record['id'])
        else:
            kept.append(line + b'\n')
    if not again:
        return [], None
    stamp = datetime.now().strftime('%Y%m%dT%H%M%S')
    backup, number = f'{path}.{stamp}.bak', 1
    while os.path.exists(backup):
        number += 1
        backup = f'{path}.{stamp}-{number}.bak'
    temporary = f'{path}.tmp{os.getpid()}'
    for target, content, mode in ((backup, data, 'xb'), (temporary, b''.join(kept), 'wb')):  # a backup never replaced
        with open(target, mode) as f:
            f.write(content)
            f.flush()
            os.fsync(f.fileno())
    os.replace(temporary, path)
    again.sort(key=int)
    options = ' '.join(([f'--retry {",".join(prefixes)}'] if prefixes else []) + (['--retest'] if ids else []))
    log(f'walk: {options}: {len(again)} evaluations removed, evaluated again '
        f'({" ".join(again)}); the file before in {backup}')
    return again, os.path.basename(backup)


# ---------------------------------------------------------------------------------------------------------------- run

def run(directory, maven_csv=MAVEN_CSV, info_csv=INFO_CSV, jobs=3, until=None, limit=None, retry=(),
        retest=()):
    """The walk (see the module documentation); one at a time in a folder. `retry`: the reason prefixes of the
    evaluations to do again; `retest`: the ids of the evaluations to do again with their stored mining. The
    evaluations of the folder."""
    os.makedirs(directory, exist_ok=True)
    lock = open(os.path.join(directory, '.lock'), 'w')
    try:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise RuntimeError(f'another walk runs in {directory}') from None
        return _run(directory, maven_csv, info_csv, jobs, until, limit, list(retry), list(retest))
    finally:
        lock.close()


def _stop(started, until, limit):
    if limit is not None and started >= limit:
        return True
    return until is not None and datetime.now(until.tzinfo) > until


def _run(directory, maven_csv, info_csv, jobs, until, limit, retry, retest):
    walk_build.resolve_maven.check_settings()
    walk_build.check_jdks()
    maven = walk_build.check_maven()
    git = subprocess.run(['git', '--version'], capture_output=True, text=True, check=True).stdout.strip()
    versions = {'python': platform.python_version(), 'tree_sitter': importlib.metadata.version('tree-sitter'),
                'tree_sitter_java': importlib.metadata.version('tree-sitter-java')}
    repos = read_repositories(maven_csv, info_csv)
    groups, after = _walk_order(repos)
    order = {group: [r['id'] for r in groups[group]] for group in GROUPS}
    path = os.path.join(directory, 'evaluations.jsonl')
    _drop_cut_line(path)
    evaluations = read_evaluations(path)
    _check(evaluations, repos)
    retest = sorted(set(retest), key=int)
    unmined = [id for id in retest if id not in evaluations or evaluations[id]['new_oracles'] is None]
    if unmined:
        raise ValueError(f'--retest: no mined evaluation (new_oracles) for {" ".join(unmined)}')
    stored = {id: stored_mining(evaluations[id]) for id in retest}
    retried, backup = _retry(path, retry, set(retest))
    if retest:
        log(f'walk: --retest: {len(retest)} evaluations evaluated again with their stored mining '
            f'({" ".join(retest)})')
    for id in retried:
        del evaluations[id]
    work, logs = os.path.join(directory, 'work'), os.path.join(directory, 'logs')
    shutil.rmtree(work, ignore_errors=True)  # the clones of interrupted evaluations
    runs_path = os.path.join(directory, 'runs.json')
    runs = _read_json(runs_path, [])
    this = {'start': _now(), 'end': None, 'git': git, 'mvn': maven['mvn'],
            'maven': {str(major): line for major, line in maven['versions'].items()},
            'mavenSettings': walk_build.settings_record(), **versions, 'jobs': jobs,
            'until': until.isoformat() if until else None, 'limit': limit, 'retry': retry, 'retest': retest,
            'retried': retried,
            'backup': backup, 'evaluated': 0}
    runs.append(this)
    _write_json(runs_path, runs)
    queue = collections.deque(r for r in after + _in_turn([groups[group] for group in GROUPS])
                              if r['id'] not in evaluations)
    log(f'walk: {len(evaluations)} evaluations reused, {len(queue)} repositories left, {jobs} at a time ({git}; '
        f'{maven["mvn"]}, {maven["versions"][walk_build.JDK_VERSIONS[0]]})')
    write_lock = threading.Lock()

    with open(path, 'a') as out, ThreadPoolExecutor(jobs) as pool:
        def job(repo):
            record = evaluate(repo, work, logs, stored.get(repo['id']))
            line = json.dumps(record, sort_keys=True) + '\n'
            with write_lock:
                out.write(line)
                out.flush()
                os.fsync(out.fileno())
            return record

        running = {}
        while True:
            full = full_groups(order, evaluations)
            while queue and len(running) < jobs and not _stop(this['evaluated'], until, limit):
                repo = queue.popleft()
                if repo['id'] in stored or repo['afterCutoff'] or repo['group'] not in full:
                    running[pool.submit(job, repo)] = repo
                    this['evaluated'] += 1
            if not running:
                break
            done, _ = wait(running, return_when=FIRST_COMPLETED)
            for future in done:
                repo = running.pop(future)
                evaluations[repo['id']] = future.result()
                _log_evaluation(repo, evaluations, order)
            _write_json(os.path.join(directory, 'summary.json'), summary(repos, groups, evaluations, runs))
    this['end'] = _now()
    _write_json(runs_path, runs)
    _write_json(os.path.join(directory, 'summary.json'), summary(repos, groups, evaluations, runs))
    log(f'walk: {this["evaluated"]} evaluated, {len(queue)} not started; full groups: '
        f'{", ".join(g for g in GROUPS if g in full_groups(order, evaluations)) or "none"}')
    return evaluations


def _log_evaluation(repo, evaluations, order):
    record = evaluations[repo['id']]
    where = 'after T' if repo['afterCutoff'] else f'{repo["group"]} #{order[repo["group"]].index(repo["id"]) + 1}'
    reason = f' ({record["reason"]})' if record['reason'] else ''
    message = (f'{repo["id"]} {repo["name"]} [{where}]: {record["status"]}{reason}, oracles {record["oracles"]}, '
               f'JDK {record["jdk"]}, {record["seconds"]:.0f} s')
    if not repo['afterCutoff']:
        counts = collections.Counter(assign(order, evaluations).values())
        message += '; ' + ', '.join(f'{repo["group"]}/{junit} {counts[(EXPERIMENT, repo["group"] + "/" + junit)]}+'
                                    f'{counts[(VALIDATION, repo["group"] + "/" + junit)]}' for junit in JUNITS)
    log(message)


# -------------------------------------------------------------------------------------------------------------- split

def split_rows(repos, groups, evaluations):
    """The row of the split of every repository, by numeric id."""
    order = {group: [r['id'] for r in groups[group]] for group in GROUPS}
    position = {id: i for group in GROUPS for i, id in enumerate(order[group], 1)}
    assigned = assign(order, evaluations)
    rows = []
    for repo in repos:
        e = evaluations.get(repo['id'])
        eligible = e is not None and e['status'] == 'eligible'
        if repo['afterCutoff']:
            chosen, reason = (EXPERIMENT, '') if eligible else ('excluded', e['reason'] if e else 'not examined')
        elif repo['id'] in assigned:
            chosen = assigned[repo['id']][0]
            chosen, reason = ('fine-tuning', CELL_FULL) if chosen == CELL_FULL else (chosen, '')
        elif repo['id'] in position:
            chosen = 'fine-tuning'
            reason = 'not examined' if e is None else 'eligible, not reached' if eligible else e['reason']
        else:
            chosen, reason = 'fine-tuning', 'owner with several Maven repositories'
        rows.append({'id': repo['id'], 'name': repo['name'], 'commit': repo['commit'],
                     'javaCodeLines': repo['javaCodeLines'], 'sizeGroup': repo['group'],
                     'createdAfterCutoff': 'true' if repo['afterCutoff'] else 'false', 'set': chosen,
                     'junit': e['junit'] if eligible else '', 'reason': reason,
                     'walkOrder': position.get(repo['id'], '')})
    # Created after T, one repository name: the one with more passing oracles, then the lower id.
    same_name = collections.defaultdict(list)
    for row in rows:
        if row['createdAfterCutoff'] == 'true' and row['set'] == EXPERIMENT:
            same_name[_repo_name(row['name'])].append(row)
    for same in same_name.values():
        kept = min(same, key=lambda row: (-evaluations[row['id']]['oracles'], int(row['id'])))
        for row in same:
            if row is not kept:
                row.update(set='excluded', reason=f'duplicate of {kept["name"]}')
    # No repository of the owner of a chosen project, or with its repository name, in the fine-tuning.
    owners, names = {}, {}
    for row in rows:
        if row['set'] in (EXPERIMENT, VALIDATION):
            owners.setdefault(_owner(row['name']), row['name'])
            names.setdefault(_repo_name(row['name']), row['name'])
    for row in rows:
        if row['set'] == 'fine-tuning':
            if _owner(row['name']) in owners:
                row.update(set='excluded', reason=f'same owner as {owners[_owner(row["name"])]}')
            elif _repo_name(row['name']) in names:
                row.update(set='excluded', reason=f'same repository name as {names[_repo_name(row["name"])]}')
    return rows


def _flag(value):
    return {True: 'true', False: 'false'}[value]


def target_rows(rows, evaluations):
    """One row per oracle of every new test method of the experiment and validation projects, sorted."""
    out = []
    for row in rows:
        if row['set'] not in (EXPERIMENT, VALIDATION):
            continue
        for t in evaluations[row['id']]['targets']:
            copies, seen = set(t['duplicate_oracles']), set(t['seen_oracles'])
            for index in range(1, t['oracles'] + 1):
                out.append({'id': row['id'], 'name': row['name'], 'file': t['file'], 'class': t['cls'],
                            'method': t['name'], 'oracle': index, 'startLine': t['start_line'],
                            'endLine': t['end_line'], 'junit': t['junit'], 'passed': _flag(t['passed']),
                            'oldLines': t['old_lines'], 'duplicate': _flag(index in copies),
                            'seen': _flag(index in seen), 'similarity': f'{t["similarity"]:.4f}',
                            'mostSimilar': t['most_similar']})
    out.sort(key=lambda r: (int(r['id']), r['file'], r['startLine'], r['endLine'], r['class'], r['method'],
                            r['oracle']))
    return out


_KINDS = {'duplicate of ': 'duplicate', 'same owner as ': 'same owner',
          'same repository name as ': 'same repository name'}


def reason_kind(reason):
    """A reason without its count, message or name: 'fewer than 10 oracles in new tests (4)' -> 'fewer than 10
    oracles in new tests', 'mining error: ValueError: ...' -> 'mining error: ValueError', 'duplicate of a/b' ->
    'duplicate'."""
    reason = re.sub(r' \(\d+\)$', '', reason)
    for prefix in ('mining error: ', 'error: '):
        if reason.startswith(prefix):
            return prefix + reason[len(prefix):].split(':', 1)[0]
    for prefix, kind in _KINDS.items():
        if reason.startswith(prefix):
            return kind
    return reason


def _kinds(reasons):
    return dict(sorted(collections.Counter(reason_kind(r) for r in reasons).items()))


def _multi_modules(evaluations, ids):
    """How many of the projects have a root pom with modules."""
    return sum(bool(evaluations[id].get('multiModule')) for id in ids)


def summary(repos, groups, evaluations, runs):
    """The numbers of the walk: per group the candidates examined, refused by reason, and per cell the experiment and
    validation projects and their oracles; the repositories created after T; the split."""
    rows = split_rows(repos, groups, evaluations)
    assigned = assign({group: [r['id'] for r in groups[group]] for group in GROUPS}, evaluations)
    result = {'seed': SEED, 'cutoff': walk_git.CUTOFF, 'bounds': list(BOUNDS),
              'git': sorted({r['git'] for r in runs}),
              'maven': sorted({line for r in runs for line in (r.get('maven') or {}).values()}), 'runs': runs,
              'start': runs[0]['start'] if runs else None, 'end': runs[-1]['end'] if runs else None, 'groups': {}}
    for group in GROUPS:
        examined = [evaluations[r['id']] for r in groups[group] if r['id'] in evaluations]
        cells = {}
        for junit in JUNITS:
            members = collections.defaultdict(list)
            for id, (chosen, cell) in assigned.items():
                if cell == f'{group}/{junit}':
                    members[chosen].append(id)
            cells[junit] = {EXPERIMENT: len(members[EXPERIMENT]), VALIDATION: len(members[VALIDATION]),
                            CELL_FULL: len(members[CELL_FULL]),
                            'oracles': {chosen: sum(evaluations[id]['oracles'] for id in members[chosen])
                                        for chosen in (EXPERIMENT, VALIDATION)},
                            'multiModule': {chosen: _multi_modules(evaluations, members[chosen])
                                            for chosen in (EXPERIMENT, VALIDATION)}}
        result['groups'][group] = {
            'candidates': len(groups[group]), 'examined': len(examined),
            'eligible': sum(e['status'] == 'eligible' for e in examined),
            'refused': _kinds(e['reason'] for e in examined if e['status'] != 'eligible'), 'cells': cells}
    after = [row for row in rows if row['createdAfterCutoff'] == 'true']
    chosen = [row for row in after if row['set'] == EXPERIMENT]
    results = []
    for row in after:
        e = evaluations.get(row['id'], {})
        results.append({'id': row['id'], 'name': row['name'], 'sizeGroup': row['sizeGroup'],
                        'status': e.get('status'), 'junit': e.get('junit'), 'oracles': e.get('oracles'),
                        'set': row['set'], 'reason': row['reason']})
    result['afterCutoff'] = {
        'repositories': len(after), 'examined': sum(row['id'] in evaluations for row in after),
        'experiment': len(chosen), 'oracles': sum(evaluations[row['id']]['oracles'] for row in chosen),
        'multiModule': _multi_modules(evaluations, [row['id'] for row in chosen]),
        'cells': dict(sorted(collections.Counter(f'{row["sizeGroup"]}/{row["junit"]}' for row in chosen).items())),
        'excluded': _kinds(row['reason'] for row in after if row['set'] == 'excluded'), 'results': results}
    result['split'] = {
        'sets': dict(sorted(collections.Counter(row['set'] for row in rows).items())),
        'excluded': _kinds(row['reason'] for row in rows if row['set'] == 'excluded'),
        'multiModule': {chosen: _multi_modules(evaluations, [row['id'] for row in rows if row['set'] == chosen])
                        for chosen in (EXPERIMENT, VALIDATION)}}
    return result


def split(directory, maven_csv=MAVEN_CSV, info_csv=INFO_CSV, out=SPLIT_CSV, targets=TARGETS_CSV):
    """Writes the split, the targets and DIR/summary.json from the evaluations of DIR. The rows of the split."""
    repos = read_repositories(maven_csv, info_csv)
    groups, _ = _walk_order(repos)
    evaluations = read_evaluations(os.path.join(directory, 'evaluations.jsonl'))
    _check(evaluations, repos)
    rows = split_rows(repos, groups, evaluations)
    oracles = target_rows(rows, evaluations)
    _write_csv(out, SPLIT_COLUMNS, rows)
    _write_csv(targets, TARGET_COLUMNS, oracles)
    numbers = summary(repos, groups, evaluations, _read_json(os.path.join(directory, 'runs.json'), []))
    _write_json(os.path.join(directory, 'summary.json'), numbers)
    log(f'split: {numbers["split"]["sets"]}; {len(oracles)} target oracles -> {out}, {targets}')
    return rows


def _ids(text):
    return [id.strip() for id in text.split(',') if id.strip()]


def _prefixes(text):
    return [prefix.strip() for prefix in text.split(',') if prefix.strip()]


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest='command', required=True)
    r = sub.add_parser('run')
    r.add_argument('-j', '--jobs', type=int, default=3)
    r.add_argument('--until', type=datetime.fromisoformat, default=None)
    r.add_argument('--limit', type=int, default=None)
    r.add_argument('--retry', type=_prefixes, default=[], metavar='REASONS',
                   help='comma-separated reason prefixes of the evaluations to do again')
    r.add_argument('--retest', type=_ids, default=[], metavar='IDS',
                   help='comma-separated ids of the evaluations to do again with their stored mining')
    s = sub.add_parser('split')
    s.add_argument('--out', default=SPLIT_CSV)
    s.add_argument('--targets', default=TARGETS_CSV)
    for p in (r, s):
        p.add_argument('--dir', required=True)
        p.add_argument('--maven', default=MAVEN_CSV)
        p.add_argument('--info', default=INFO_CSV)
    args = parser.parse_args(argv)
    if args.command == 'run':
        run(args.dir, args.maven, args.info, args.jobs, args.until, args.limit, retry=args.retry, retest=args.retest)
    else:
        split(args.dir, args.maven, args.info, args.out, args.targets)


if __name__ == '__main__':
    main()
