#!/usr/bin/env python3
"""Tests of walk.py (offline: clone, mining and build mocked, evaluations given as data):
../../.venv/bin/python -m unittest tools/gen/test_walk.py"""
import contextlib
import csv
import dataclasses
import importlib.metadata
import io
import json
import os
import platform
import random
import re
import shutil
import sys
import tempfile
import threading
import time
import types
import unittest
from datetime import datetime
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import walk  # noqa: E402
import walk_build  # noqa: E402
import walk_git  # noqa: E402

BEFORE = '2020-01-01T00:00:00'
AFTER = '2026-03-02T00:00:00'  # the cutoff itself: created after it


def target(cls='a.ATest', name='a', junit='jupiter', oracles=1, old_lines=0, duplicate=(), seen=(), start=10,
           file=None, similarity=0.25, most_similar=''):
    return walk_git.Target(file=file or 'src/test/java/%s.java' % cls.split('$')[0].replace('.', '/'), cls=cls,
                           name=name, junit=junit, start_line=start, end_line=start + 3, oracles=oracles,
                           old_lines=old_lines, duplicate_oracles=tuple(duplicate), seen_oracles=tuple(seen),
                           similarity=similarity, most_similar=most_similar)


def mined(targets, base='b' * 40, base_parse_errors=0):
    return walk_git.Mined(base=base, targets=list(targets), test_files=7, parse_errors=1,
                          base_parse_errors=base_parse_errors,
                          base_parse_error_files=['src/test/java/X%d.java' % i for i in range(base_parse_errors)])


def measures(exit=0, wall=40.0):
    return {'exit': exit, 'timeout': False, 'wall_s': wall, 'cpu_s': 1.0, 'max_rss_mb': 100}


def built(results, jdk=17, network=False):
    """A build that fails with JDK 21 (`network`: on the network) and succeeds with `jdk` (None: no JDK builds it)."""
    attempts = [{'jdk': 21, 'build': measures(1, 3.0), 'network': network}]
    if jdk is not None:
        attempts.append({'jdk': jdk, 'build': measures(), 'network': False})
    return {'jdk': jdk, 'attempts': attempts, 'test': measures(0, 12.5) if jdk else None,
            'results': results if jdk else {}, 'bad_reports': ['m/target/surefire-reports/TEST-x.xml'] if jdk else [],
            'reported': len(results) if jdk else None}


MAVEN = {'mvn': '/opt/maven/bin/mvn',
         'versions': {major: 'Apache Maven 3.9.4 (dfbb324ad4a7c8fb0bf182e6d91b0ae20e3d2dd9)'
                      for major in walk_build.JDK_VERSIONS}}


def write_inputs(folder, repos):
    """The Maven list and the information file of `repos`: (id, name, javaCodeLines, createdAt), commit 'c<id>'."""
    maven, info = os.path.join(folder, 'maven.csv'), os.path.join(folder, 'info.csv')
    with open(maven, 'w', newline='') as f:
        writer = csv.writer(f, lineterminator='\n')
        writer.writerow(['id', 'name', 'commit', 'codeLines'])
        writer.writerows([id, name, 'c' + id, lines + 5] for id, name, lines, _ in repos)
    with open(info, 'w', newline='') as f:
        writer = csv.writer(f, lineterminator='\n')
        writer.writerow(['id', 'name', 'lastCommitSHA', 'javaCodeLines', 'createdAt', 'license'])
        writer.writerows([id, name, 'c' + id, lines, created, 'MIT License'] for id, name, lines, created in repos)
    return maven, info


def evaluation(repo, status='eligible', junit='jupiter', oracles=12, reason='', targets=(), multi=False):
    return {'id': repo['id'], 'name': repo['name'], 'commit': repo['commit'], 'status': status, 'reason': reason,
            'junit': junit if status == 'eligible' else None, 'oracles': oracles, 'targets': list(targets),
            'multiModule': multi}


def write_evaluations(folder, records):
    with open(os.path.join(folder, 'evaluations.jsonl'), 'w') as f:
        f.writelines(json.dumps(r, sort_keys=True) + '\n' for r in records)


def read_rows(path):
    with open(path, newline='') as f:
        return list(csv.DictReader(f))


def read_bytes(path):
    with open(path, 'rb') as f:
        return f.read()


def quiet():
    return contextlib.redirect_stdout(io.StringIO())


class FakeProjects:
    """fetch, mine and build_and_test of fake projects: commit -> (junit, oracles); any other commit cannot be
    fetched. Every target passes; `delays` (commit -> seconds) slow the mining down; `failures` (commit -> 'clone',
    'mine', 'build', 'network' or 'nopass') make an evaluation fail; the projects of `multi` have modules. The output
    of the walk in `output`."""

    def __init__(self, projects, delays=None, failures=None, multi=()):
        self.projects, self.delays, self.failures, self.multi = projects, delays or {}, failures or {}, set(multi)
        self.fetched, self.lock = [], threading.Lock()
        self.output = io.StringIO()

    def fetch(self, name, commit, path, log_path, url=None):
        os.makedirs(path)  # raises when the folder exists, as walk_git.fetch does
        with open(os.path.join(path, 'pom.xml'), 'w') as f:
            f.write('<project><modules><module>core</module></modules></project>' if commit in self.multi
                    else '<project/>')
        with self.lock:
            self.fetched.append(commit)
        return commit in self.projects and self.failures.get(commit) != 'clone'

    def mine(self, path, commit):
        time.sleep(self.delays.get(commit, 0))
        if self.failures.get(commit) == 'mine':
            raise RuntimeError('git failed')
        junit, oracles = self.projects[commit]
        return mined([target(cls='a.T' + commit, junit=junit, oracles=oracles)])

    def build(self, repo, targets, log_path, timeout=1800):
        failure = self.failures.get(targets[0].cls[len('a.T'):])
        if failure == 'build':
            raise RuntimeError('boom')
        if failure == 'network':
            return built({}, jdk=None, network=True)
        return built({(t.cls, t.name): failure != 'nopass' for t in targets})

    @contextlib.contextmanager
    def patched(self):
        """The checks of the JDKs and of Maven as one mock (their order in its mock_calls)."""
        checks = mock.Mock()
        checks.check_maven.return_value = MAVEN
        with mock.patch.object(walk_git, 'fetch', side_effect=self.fetch), \
                mock.patch.object(walk_git, 'mine', side_effect=self.mine), \
                mock.patch.object(walk_build, 'build_and_test', side_effect=self.build), \
                mock.patch.object(walk_build, 'check_jdks', checks.check_jdks), \
                mock.patch.object(walk_build, 'check_maven', checks.check_maven), \
                contextlib.redirect_stdout(self.output):
            yield checks


class WalkTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.work = os.path.join(self.dir, 'work')
        self.logs = os.path.join(self.dir, 'logs')

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    # ------------------------------------------------------------------------------------------------- candidates

    def test_groups(self):
        self.assertEqual('small', walk.size_group(13206))
        self.assertEqual('medium', walk.size_group(13207))
        self.assertEqual('medium', walk.size_group(50646))
        self.assertEqual('large', walk.size_group(50647))
        self.assertEqual('small', walk.size_group(0))

    def test_candidates(self):
        small = [(str(id), 'solo%d/r' % id, 1000 + id, BEFORE) for id in (905, 12, 300, 7, 41, 1000, 88, 2, 650, 19)]
        repos = small + [
            ('500', 'Alpha/one', 100, BEFORE), ('501', 'alpha/two', 100, BEFORE),  # one owner (case ignored): out
            ('600', 'mid/r', 20000, BEFORE), ('700', 'big/r', 60000, BEFORE),
            ('800', 'fresh/new', 100, AFTER), ('80', 'early/new', 100, '2026-03-02T00:00:01'),  # after T
            ('810', 'fresh/old', 100, BEFORE),  # its owner has a repository created after T too: out
            ('820', 'edge/r', 100, '2026-03-01T23:59:59'),  # before T
        ]
        maven, info = write_inputs(self.dir, repos)
        groups, after = walk.candidates(maven, info)
        self.assertEqual(['small', 'medium', 'large'], list(groups))
        expected = sorted([id for id, _, _, _ in small] + ['820'], key=int)
        random.Random(walk.SEED).shuffle(expected)
        self.assertEqual(expected, [r['id'] for r in groups['small']])
        self.assertEqual(['600'], [r['id'] for r in groups['medium']])
        self.assertEqual(['700'], [r['id'] for r in groups['large']])
        self.assertEqual(['80', '800'], [r['id'] for r in after])
        self.assertEqual({'id': '700', 'name': 'big/r', 'commit': 'c700', 'javaCodeLines': 60000,
                          'createdAt': BEFORE, 'group': 'large', 'afterCutoff': False, 'singleOwner': True},
                         groups['large'][0])
        self.assertTrue(after[1]['afterCutoff'])
        self.assertFalse(after[1]['singleOwner'])
        # same inputs, same order
        self.assertEqual((groups, after), walk.candidates(maven, info))

    def test_a_repository_without_information_stops(self):
        maven, info = write_inputs(self.dir, [('1', 'a/b', 10, BEFORE)])
        with open(maven, 'a') as f:
            f.write('2,c/d,c2,10\n')
        with self.assertRaisesRegex(ValueError, 'id 2'):
            walk.candidates(maven, info)

    # ------------------------------------------------------------------------------------------------- assignment

    @staticmethod
    def evaluations(entries):
        """id -> (status, junit)."""
        return {id: {'id': id, 'status': status, 'junit': junit, 'reason': '' if status == 'eligible' else 'clone'}
                for id, (status, junit) in entries.items()}

    def test_assignment_fills_experiment_then_validation(self):
        ids = [str(i) for i in range(1, 28)]
        entries = {id: ('eligible', 'jupiter') for id in ids}
        entries['3'] = ('refused', None)
        assigned = walk.assign({'small': ids, 'medium': [], 'large': []}, self.evaluations(entries))
        eligible = [id for id in ids if id != '3']
        self.assertEqual([('experiment', 'small/jupiter')] * 20 + [('validation', 'small/jupiter')] * 5
                         + [('eligible, cell full', 'small/jupiter')], [assigned[id] for id in eligible])
        self.assertNotIn('3', assigned)
        # the cells of one group are apart
        entries = {'a': ('eligible', 'junit4'), 'b': ('eligible', 'jupiter'), 'c': ('eligible', 'junit4')}
        self.assertEqual({'a': ('experiment', 'large/junit4'), 'b': ('experiment', 'large/jupiter'),
                          'c': ('experiment', 'large/junit4')},
                         walk.assign({'small': [], 'medium': [], 'large': ['a', 'b', 'c']},
                                     self.evaluations(entries)))

    def test_assignment_ignores_completion_order(self):
        rng = random.Random(1)
        order = {group: ['%s%d' % (group, i) for i in range(40)] for group in walk.GROUPS}
        entries = {}
        for group in walk.GROUPS:
            for id in order[group]:
                entries[id] = rng.choice([('eligible', 'jupiter'), ('eligible', 'junit4'), ('refused', None)])
        evaluations = self.evaluations(entries)
        items = list(evaluations.items())
        rng.shuffle(items)
        first = walk.assign(order, evaluations)
        self.assertEqual(first, walk.assign(order, dict(items)))
        self.assertEqual(first, walk.assign(order, dict(reversed(items))))
        self.assertEqual(list(first.items()), list(walk.assign(order, dict(items)).items()))

    def test_a_missing_evaluation_stops_its_group_only(self):
        order = {'small': ['s1', 's2', 's3'], 'medium': ['m1', 'm2'], 'large': ['l1']}
        entries = {'s1': ('eligible', 'jupiter'), 's3': ('eligible', 'jupiter'), 'm1': ('refused', None),
                   'm2': ('eligible', 'junit4'), 'l1': ('eligible', 'junit4')}
        self.assertEqual({'s1': ('experiment', 'small/jupiter'), 'm2': ('experiment', 'medium/junit4'),
                          'l1': ('experiment', 'large/junit4')},
                         walk.assign(order, self.evaluations(entries)))

    # ------------------------------------------------------------------------------------------------- evaluation

    def evaluate(self, targets, results=None, jdk=17, fetched=True, created=BEFORE, base='b' * 40,
                 base_parse_errors=0, mine_error=None, build_error=None, network=False, pom='<project/>', stored=None):
        """walk.evaluate with the clone, the mining and the build mocked; results: target -> passed (default all)."""
        repo = {'id': '42', 'name': 'owner/repo', 'commit': 'c' * 40, 'createdAt': created}
        results = {(t.cls, t.name): True for t in targets} if results is None else \
            {(t.cls, t.name): passed for t, passed in results.items()}
        paths = []

        def fetch(name, commit, path, log_path, url=None):
            self.assertEqual(('owner/repo', 'c' * 40), (name, commit))
            self.assertEqual(os.path.join(self.logs, '42'), os.path.dirname(log_path))
            os.makedirs(path)  # raises when the folder exists, as walk_git.fetch does
            with open(os.path.join(path, 'pom.xml'), 'w') as f:
                f.write(pom)
            paths.append(path)
            return fetched

        def mine(path, commit):
            self.assertEqual((paths[-1], 'c' * 40), (path, commit))
            if mine_error:
                raise mine_error
            return mined(targets, base, base_parse_errors)

        def build(path, given, log_path, timeout=1800):
            self.assertEqual(paths[-1], path)
            self.assertEqual(list(targets), list(given))
            if build_error:
                raise build_error
            return built(results, jdk, network)

        with mock.patch.object(walk_git, 'fetch', side_effect=fetch), \
                mock.patch.object(walk_git, 'mine', side_effect=mine) as mine_mock, \
                mock.patch.object(walk_build, 'build_and_test', side_effect=build) as build_mock:
            record = walk.evaluate(repo, self.work, self.logs, stored)
        self.assertEqual([], os.listdir(self.work), 'the clone is deleted')
        self.assertTrue(os.path.isdir(os.path.join(self.logs, '42')))
        json.dumps(record)
        return record, mine_mock, build_mock

    def test_eligibility_reasons(self):
        a = target('a.ATest', 'a', oracles=4)
        b = target('a.BTest', 'b', oracles=5)
        old = target('a.ATest', 'old', oracles=6, old_lines=2, start=30)  # a line written before T
        copy = target('a.ATest', 'copy', oracles=3, duplicate=(1, 2, 3), start=40)  # every oracle a copy
        # 9 oracles under the default filter: refused without a build
        record, _, build = self.evaluate([a, b, old, copy])
        self.assertEqual(('refused', 'fewer than 10 oracles in new tests (9)'), (record['status'], record['reason']))
        build.assert_not_called()
        self.assertEqual(9, record['new_oracles'])
        self.assertIsNone(record['oracles'])
        self.assertEqual([('a', None), ('b', None), ('old', None), ('copy', None)],
                         [(t['name'], t['passed']) for t in record['targets']])

        # 12 oracles, 3 of them in a failing method
        c = target('a.CTest', 'c', oracles=3)
        record, _, build = self.evaluate([a, b, c, old, copy], {a: True, b: True, c: False, old: True, copy: True})
        self.assertEqual(('refused', 'fewer than 10 oracles in new tests that pass (9)'),
                         (record['status'], record['reason']))
        build.assert_called_once()
        self.assertEqual((12, 9, 17), (record['new_oracles'], record['oracles'], record['jdk']))

        # eligible: the JUnit version of most passing target classes (2 Jupiter classes against 1 JUnit 4 class
        # with more oracles); a failing class and a class of unknown version (TestNG, ...) are not counted, nor its
        # oracles
        d = target('a.DTest', 'd', 'junit4', oracles=8)
        e = target('a.ETest', 'e', 'junit4', oracles=5)
        e2 = target('a.E2Test', 'e2', 'junit4', oracles=4)
        unknown = target('a.UTest', 'u', 'unknown', oracles=1)
        part = target('a.BTest', 'part', oracles=3, duplicate=(2,), seen=(1, 3), start=60)  # 2 oracles count
        record, _, _ = self.evaluate([a, b, d, e, e2, unknown, part, old, copy],
                                     {a: True, b: True, d: True, e: False, e2: False, unknown: True, part: True,
                                      old: True, copy: True})
        self.assertEqual(('eligible', '', 'jupiter'), (record['status'], record['reason'], record['junit']))
        self.assertEqual((4 + 5 + 8 + 2, 4 + 5 + 8 + 5 + 4 + 2), (record['oracles'], record['new_oracles']))
        # the old method, the copies and the class of unknown version count nowhere, but are kept with their measures
        rows = {t['name']: t for t in record['targets']}
        self.assertEqual(9, len(rows))
        self.assertEqual(('unknown', 1, True), (rows['u']['junit'], rows['u']['oracles'], rows['u']['passed']))
        self.assertEqual((6, 2, True), (rows['old']['oracles'], rows['old']['old_lines'], rows['old']['passed']))
        self.assertEqual([1, 2, 3], list(rows['copy']['duplicate_oracles']))
        self.assertEqual(([2], [1, 3]), (list(rows['part']['duplicate_oracles']), list(rows['part']['seen_oracles'])))
        self.assertFalse(rows['e']['passed'])

        # the clone fails
        record, mine_mock, _ = self.evaluate([a, b, c], fetched=False)
        self.assertEqual(('refused', 'clone'), (record['status'], record['reason']))
        mine_mock.assert_not_called()
        self.assertEqual([], record['targets'])

        # a history that starts after T in a repository created before it (rewritten or squashed)
        record, _, build = self.evaluate([a, b, c], base=None)
        self.assertEqual(('refused', 'history starts after the cutoff although created before it'),
                         (record['status'], record['reason']))
        build.assert_not_called()
        self.assertEqual(3, len(record['targets']))
        # created after T: its whole history is new
        record, _, _ = self.evaluate([a, b, c], base=None, created=AFTER)
        self.assertEqual(('eligible', 'jupiter', 12), (record['status'], record['junit'], record['oracles']))

    def test_other_refusals(self):
        a, b = target('a.ATest', 'a', oracles=4), target('a.BTest', 'b', oracles=5)
        c = target('a.CTest', 'c', oracles=3)
        record, _, build = self.evaluate([a, b, c], mine_error=ValueError('history of x cut after the cutoff at 1f'))
        self.assertEqual(('refused', 'mining error: ValueError: history of x cut after the cutoff at 1f'),
                         (record['status'], record['reason']))
        build.assert_not_called()
        record, _, _ = self.evaluate([a, b, c], mine_error=ValueError('first line\n  second line'))
        self.assertEqual('mining error: ValueError: first line second line', record['reason'])  # one line

        record, _, build = self.evaluate([a, b, c], base_parse_errors=2)
        self.assertEqual(('refused', 'unreadable test file at the cutoff (2)'), (record['status'], record['reason']))
        self.assertEqual((2, ['src/test/java/X0.java', 'src/test/java/X1.java']),
                         (record['base_parse_errors'], record['base_parse_error_files']))
        build.assert_not_called()

        record, _, _ = self.evaluate([a, b, c], jdk=None)
        self.assertEqual(('refused', 'does not build with any JDK'), (record['status'], record['reason']))
        self.assertEqual([{'jdk': 21, 'exit': 1, 'timeout': False, 'wall_s': 3.0, 'network': False}],
                         record['attempts'])
        self.assertEqual([None, None, None], [t['passed'] for t in record['targets']])
        self.assertIsNone(record['reported'])
        # a build failed on the network: a reason of its own (retried with run --retry)
        record, _, _ = self.evaluate([a, b, c], jdk=None, network=True)
        self.assertEqual(('refused', 'does not build with any JDK (network)'), (record['status'], record['reason']))
        self.assertEqual([True], [attempt['network'] for attempt in record['attempts']])
        self.assertEqual('does not build with any JDK (network)', walk.reason_kind(record['reason']))
        # a network failure with one JDK and a build with another: eligible
        record, _, _ = self.evaluate([a, b, c], network=True)
        self.assertEqual(('eligible', [True, False]), (record['status'], [x['network'] for x in record['attempts']]))

        # the oracles of classes of unknown version (TestNG, ...) do not count: no build
        u1, u2 = target('a.U1Test', 'u', 'unknown', oracles=6), target('a.U2Test', 'u', 'unknown', oracles=6)
        record, _, build = self.evaluate([u1, u2, c], {u1: True, u2: True, c: False})
        self.assertEqual(('refused', 'fewer than 10 oracles in new tests (3)', 3),
                         (record['status'], record['reason'], record['new_oracles']))
        build.assert_not_called()
        self.assertEqual(['u', 'u', 'c'], [t['name'] for t in record['targets']])

        # an unexpected failure is recorded, the clone deleted
        record, _, _ = self.evaluate([a, b, c], build_error=RuntimeError('boom'))
        self.assertEqual(('refused', 'error: RuntimeError: boom'), (record['status'], record['reason']))

    def test_junit_ties(self):
        # one class each: the version with more oracles
        record, _, _ = self.evaluate([target('a.ATest', 'a', oracles=4), target('a.DTest', 'd', 'junit4', oracles=8)])
        self.assertEqual(('eligible', 'junit4'), (record['status'], record['junit']))
        # the same classes and oracles: Jupiter
        record, _, _ = self.evaluate([target('a.ATest', 'a', oracles=5), target('a.DTest', 'd', 'junit4', oracles=5)])
        self.assertEqual(('eligible', 'jupiter'), (record['status'], record['junit']))
        # a class with no oracle under the default filter is not counted
        record, _, _ = self.evaluate([target('a.ATest', 'a', oracles=10), target('a.DTest', 'd', 'junit4', oracles=2),
                                      target('a.D2Test', 'd', 'junit4', oracles=2, duplicate=(1, 2)),
                                      target('a.D3Test', 'd', 'junit4', oracles=2, old_lines=1)])
        self.assertEqual(('eligible', 'jupiter'), (record['status'], record['junit']))

    def test_evaluation_record(self):
        a = target('a.ATest', 'a', oracles=6, seen=(2,), similarity=0.5, most_similar='a.ATest#z')
        b = target('a.BTest', 'b', oracles=6)
        record, _, _ = self.evaluate([a, b], {a: True, b: True})
        self.assertEqual({'id': '42', 'name': 'owner/repo', 'commit': 'c' * 40, 'status': 'eligible', 'reason': '',
                          'jdk': 17, 'junit': 'jupiter', 'oracles': 12, 'new_oracles': 12, 'base': 'b' * 40,
                          'test_files': 7, 'parse_errors': 1, 'base_parse_errors': 0, 'base_parse_error_files': [],
                          'attempts': [{'jdk': 21, 'exit': 1, 'timeout': False, 'wall_s': 3.0, 'network': False},
                                       {'jdk': 17, 'exit': 0, 'timeout': False, 'wall_s': 40.0, 'network': False}],
                          'bad_reports': ['m/target/surefire-reports/TEST-x.xml'], 'test': measures(0, 12.5),
                          'reported': 2, 'multiModule': False},
                         {k: v for k, v in record.items() if k not in ('targets', 'seconds')})
        self.assertIsInstance(record['seconds'], float)
        self.assertEqual({'file': 'src/test/java/a/ATest.java', 'cls': 'a.ATest', 'name': 'a', 'junit': 'jupiter',
                          'start_line': 10, 'end_line': 13, 'oracles': 6, 'old_lines': 0, 'duplicate_oracles': [],
                          'seen_oracles': [2], 'similarity': 0.5, 'most_similar': 'a.ATest#z', 'passed': True},
                         json.loads(json.dumps(record['targets'][0])))
        # a root pom with modules; refused projects keep it too
        record, _, _ = self.evaluate([a], pom='<project><modules><module>core</module></modules></project>')
        self.assertEqual(('refused', True), (record['status'], record['multiModule']))
        record, _, _ = self.evaluate([a], fetched=False)
        self.assertIsNone(record['multiModule'])

    # ------------------------------------------------------------------------------------------------------ the run

    def walk_inputs(self, small=6, medium=3, large=2, after=2):
        repos = [(str(100 + i), 's%d/r' % i, 1000, BEFORE) for i in range(small)]
        repos += [(str(200 + i), 'm%d/r' % i, 20000, BEFORE) for i in range(medium)]
        repos += [(str(300 + i), 'l%d/r' % i, 60000, BEFORE) for i in range(large)]
        repos += [(str(900 + i), 'n%d/r' % i, 1000, AFTER) for i in range(after)]
        return write_inputs(self.dir, repos)

    def run_walk(self, directory, maven, info, fake, **options):
        with fake.patched() as checks:
            walk.run(directory, maven, info, **options)
        # the JDKs, then Maven with each of them, once
        self.assertEqual([mock.call.check_jdks(), mock.call.check_maven()], checks.mock_calls)
        return walk.read_evaluations(os.path.join(directory, 'evaluations.jsonl'))

    def test_the_walk_refuses_to_start_without_the_settings_file(self):
        maven, info = self.walk_inputs()
        missing = os.path.join(self.dir, 'none.xml')
        with FakeProjects([]).patched() as checks, mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': missing}):
            with self.assertRaises(SystemExit) as caught:
                walk.run(os.path.join(self.dir, 'w'), maven, info, jobs=1)
        self.assertIn(missing, str(caught.exception))
        self.assertEqual([], checks.mock_calls)

    def test_resume(self):
        maven, info = self.walk_inputs()
        groups, after = walk.candidates(maven, info)
        everyone = after + [r for g in walk.GROUPS for r in groups[g]]
        projects = {r['commit']: (('jupiter', 'junit4')[i % 2], 10 + i) for i, r in enumerate(everyone) if i % 5}
        full = os.path.join(self.dir, 'full')
        complete = self.run_walk(full, maven, info, FakeProjects(projects), jobs=1)
        self.assertEqual(len(everyone), len(complete))

        resumed = os.path.join(self.dir, 'resumed')
        os.makedirs(resumed)
        with open(os.path.join(full, 'evaluations.jsonl')) as f:
            lines = f.readlines()
        with open(os.path.join(resumed, 'evaluations.jsonl'), 'w') as f:
            f.writelines(lines[:2])
            f.write(lines[2][:40])  # cut by an interruption
        first_two = [json.loads(line)['id'] for line in lines[:2]]
        third = json.loads(lines[2])['id']
        # the clone folder of the interrupted evaluation is still there
        os.makedirs(os.path.join(resumed, 'work', third + '-x', 'repo'))
        self.assertEqual(set(first_two), set(walk.read_evaluations(os.path.join(resumed, 'evaluations.jsonl'))))

        fake = FakeProjects(projects)
        evaluations = self.run_walk(resumed, maven, info, fake, jobs=1)
        fetched = {r['id'] for r in everyone if r['commit'] in fake.fetched}
        self.assertEqual(set(complete) - set(first_two), fetched)
        self.assertIn(third, fetched)
        with open(os.path.join(resumed, 'evaluations.jsonl')) as f:
            now = f.readlines()
        self.assertEqual(lines[:2], now[:2])
        self.assertEqual(len(everyone), len(now))
        self.assertEqual(set(complete), set(evaluations))
        self.assertEqual([], os.listdir(os.path.join(resumed, 'work')))
        order = {g: [r['id'] for r in groups[g]] for g in walk.GROUPS}
        self.assertEqual(walk.assign(order, complete), walk.assign(order, evaluations))
        for folder in (full, resumed):
            with quiet():
                walk.split(folder, maven, info, os.path.join(folder, 'split.csv'), os.path.join(folder, 'targets.csv'))
        for name in ('split.csv', 'targets.csv'):
            self.assertEqual(read_bytes(os.path.join(full, name)), read_bytes(os.path.join(resumed, name)))

    def test_retry(self):
        maven, info = self.walk_inputs()
        groups, after = walk.candidates(maven, info)
        order = {g: [r['id'] for r in groups[g]] for g in walk.GROUPS}
        everyone = after + [r for g in walk.GROUPS for r in groups[g]]
        projects = {r['commit']: (('jupiter', 'junit4')[i % 2], 10 + i) for i, r in enumerate(everyone) if i % 5}
        clean = os.path.join(self.dir, 'clean')
        complete = self.run_walk(clean, maven, info, FakeProjects(projects), jobs=1)

        # transient failures: a clone, a mining, a build that raises, a build failed on the network
        flaky = [everyone[i] for i in (1, 3, 6, 8)]
        failures = dict(zip([r['commit'] for r in flaky], ['clone', 'mine', 'build', 'network']))
        directory = os.path.join(self.dir, 'retried')
        path = os.path.join(directory, 'evaluations.jsonl')
        first = self.run_walk(directory, maven, info, FakeProjects(projects, failures=failures), jobs=2)
        self.assertEqual(['clone', 'mining error: RuntimeError: git failed', 'error: RuntimeError: boom',
                          'does not build with any JDK (network)'], [first[r['id']]['reason'] for r in flaky])
        self.assertNotEqual(walk.assign(order, complete), walk.assign(order, first))
        before = read_bytes(path)

        prefixes = ['clone', 'error:', 'mining error:', 'does not build with any JDK (network)']
        fake = FakeProjects(projects)
        evaluations = self.run_walk(directory, maven, info, fake, jobs=2, retry=prefixes)
        # evaluated again: the evaluations of these reasons (the projects that cannot be cloned too), only them
        again = {id for id, e in first.items() if e['reason'].startswith(tuple(prefixes))}
        self.assertEqual({r['id'] for r in flaky} | {r['id'] for r in everyone if r['commit'] not in projects}, again)
        self.assertEqual(sorted(again), sorted(r['id'] for r in everyone if r['commit'] in fake.fetched))
        self.assertEqual(walk.assign(order, complete), walk.assign(order, evaluations))
        self.assertEqual(set(complete), set(evaluations))
        # the other lines unchanged and first, the new evaluations after them; the file before kept next to it
        kept = [line for line in before.splitlines(keepends=True) if json.loads(line)['id'] not in again]
        now = read_bytes(path).splitlines(keepends=True)
        self.assertEqual(kept, now[:len(kept)])
        self.assertEqual(sorted(again), sorted(json.loads(line)['id'] for line in now[len(kept):]))
        (backup,) = [n for n in os.listdir(directory) if n.startswith('evaluations.jsonl.')]
        self.assertRegex(backup, r'^evaluations\.jsonl\.\d{8}T\d{6}(-\d+)?\.bak$')
        self.assertEqual(before, read_bytes(os.path.join(directory, backup)))
        with open(os.path.join(directory, 'runs.json')) as f:
            runs = json.load(f)
        self.assertEqual((prefixes, sorted(again, key=int), backup),
                         (runs[-1]['retry'], runs[-1]['retried'], runs[-1]['backup']))
        self.assertEqual(([], [], None), (runs[0]['retry'], runs[0]['retried'], runs[0]['backup']))
        for folder in (clean, directory):
            with quiet():
                walk.split(folder, maven, info, os.path.join(folder, 's.csv'), os.path.join(folder, 't.csv'))
        for name in ('s.csv', 't.csv'):
            self.assertEqual(read_bytes(os.path.join(clean, name)), read_bytes(os.path.join(directory, name)))

        # nothing to retry: no backup, the file as it was
        after_retry = read_bytes(path)
        self.run_walk(directory, maven, info, FakeProjects(projects), jobs=1, retry=['does not build'])
        self.assertEqual(after_retry, read_bytes(path))
        self.assertEqual([backup], [n for n in os.listdir(directory) if n.startswith('evaluations.jsonl.')])

    def test_retry_option(self):
        with mock.patch.object(walk, 'run') as run:
            walk.main(['run', '--dir', self.dir, '--retry', 'clone,error:, mining error:,,does not build with any JDK '
                       '(network)'])
            walk.main(['run', '--dir', self.dir])
        self.assertEqual(['clone', 'error:', 'mining error:', 'does not build with any JDK (network)'],
                         run.call_args_list[0].kwargs['retry'])
        self.assertEqual([], run.call_args_list[1].kwargs['retry'])

    def test_stored_mining_round_trip(self):
        a = target('a.ATest', 'a', oracles=4, duplicate=(1, 2), seen=(3,), most_similar='a.B#b', similarity=0.5)
        b = target('a.BTest', 'b', oracles=5, old_lines=2)
        again = mined([a, b], base_parse_errors=2)
        record, _, _ = self.evaluate([a, b], base_parse_errors=2)
        self.assertEqual(again, walk.stored_mining(record))
        # from the file, as the walk reads it
        self.assertEqual(again, walk.stored_mining(json.loads(json.dumps(record))))
        rebuilt = [dict(dataclasses.asdict(t), passed=None) for t in walk.stored_mining(record).targets]
        self.assertEqual(json.dumps(record['targets']), json.dumps(rebuilt))
        record, mine_mock, build = self.evaluate([a, b], stored=again)
        mine_mock.assert_not_called()
        self.assertEqual(again.base, record['base'])

    def test_stored_mining_without_evaluated_annotations(self):
        # walk_git with `from __future__ import annotations`: the types of the fields are strings ('tuple'), the tuple
        # fields read from the file are still tuples
        with open(walk_git.__file__) as f:
            source = 'from __future__ import annotations\n' + f.read()
        postponed = types.ModuleType('walk_git_postponed')
        with mock.patch.dict(sys.modules, {'walk_git_postponed': postponed}):
            exec(compile(source, walk_git.__file__, 'exec'), postponed.__dict__)
        self.assertEqual('tuple', {f.name: f.type for f in dataclasses.fields(postponed.Target)}['seen_oracles'])
        a = target('a.ATest', 'a', oracles=4, duplicate=(1, 2), seen=(3,), most_similar='a.B#b', similarity=0.5)
        record, _, _ = self.evaluate([a], base_parse_errors=2)
        with mock.patch.object(walk, 'walk_git', postponed):
            stored = walk.stored_mining(json.loads(json.dumps(record)))
        self.assertEqual([postponed.Target(**dataclasses.asdict(a))], stored.targets)
        self.assertEqual(((1, 2), (3,)), (stored.targets[0].duplicate_oracles, stored.targets[0].seen_oracles))
        self.assertEqual(['src/test/java/X0.java', 'src/test/java/X1.java'], stored.base_parse_error_files)

    def test_retest(self):
        maven, info = self.walk_inputs()
        groups, after = walk.candidates(maven, info)
        order = {g: [r['id'] for r in groups[g]] for g in walk.GROUPS}
        everyone = after + [r for g in walk.GROUPS for r in groups[g]]
        projects = {r['commit']: (('jupiter', 'junit4')[i % 2], 10 + i) for i, r in enumerate(everyone) if i % 5}
        clean = os.path.join(self.dir, 'clean')
        complete = self.run_walk(clean, maven, info, FakeProjects(projects), jobs=1)

        broken = [everyone[i] for i in (8, 3)]  # not in order of number
        failures = {r['commit']: 'nopass' for r in broken}
        directory = os.path.join(self.dir, 'retested')
        path = os.path.join(directory, 'evaluations.jsonl')
        first = self.run_walk(directory, maven, info, FakeProjects(projects, failures=failures), jobs=2)
        self.assertTrue(all(first[r['id']]['reason'].startswith('fewer than 10 oracles in new tests that pass')
                            for r in broken))
        self.assertNotEqual(walk.assign(order, complete), walk.assign(order, first))
        before = read_bytes(path)

        class Unmined(FakeProjects):
            def mine(self, path, commit):
                raise AssertionError('mined again: ' + commit)

        ids = [r['id'] for r in broken]
        fake = Unmined(projects)
        evaluations = self.run_walk(directory, maven, info, fake, jobs=1, retest=ids)
        self.assertEqual(sorted(r['commit'] for r in broken), sorted(fake.fetched))
        again = set(ids)
        kept = [line for line in before.splitlines(keepends=True) if json.loads(line)['id'] not in again]
        now = read_bytes(path).splitlines(keepends=True)
        self.assertEqual(kept, now[:len(kept)])
        self.assertEqual(sorted(again), sorted(json.loads(line)['id'] for line in now[len(kept):]))
        (backup,) = [n for n in os.listdir(directory) if n.startswith('evaluations.jsonl.')]
        self.assertEqual(before, read_bytes(os.path.join(directory, backup)))
        with open(os.path.join(directory, 'runs.json')) as f:
            runs = json.load(f)
        expected = sorted(ids, key=int)
        self.assertEqual(([], expected, expected, backup), (runs[-1]['retry'], runs[-1]['retest'],
                                                            runs[-1]['retried'], runs[-1]['backup']))
        self.assertEqual([], runs[0]['retest'])
        for id in ids:
            for field in ('seconds',):
                evaluations[id].pop(field), complete[id].pop(field)
            self.assertEqual(complete[id], evaluations[id])
        self.assertEqual(walk.assign(order, complete), walk.assign(order, evaluations))
        self.assertIn(f'walk: --retest: 2 evaluations evaluated again with their stored mining ({" ".join(expected)})',
                      fake.output.getvalue())
        for folder in (clean, directory):
            with quiet():
                walk.split(folder, maven, info, os.path.join(folder, 's.csv'), os.path.join(folder, 't.csv'))
        for name in ('s.csv', 't.csv'):
            self.assertEqual(read_bytes(os.path.join(clean, name)), read_bytes(os.path.join(directory, name)))

    def test_retest_in_a_full_group_and_with_a_limit(self):
        maven, info = self.walk_inputs(small=56, medium=0, large=0, after=0)
        groups, _ = walk.candidates(maven, info)
        small = groups['small']
        order = {g: [r['id'] for r in groups[g]] for g in walk.GROUPS}
        projects = {r['commit']: (('jupiter', 'junit4')[i % 2], 12) for i, r in enumerate(small)}
        directory = os.path.join(self.dir, 'walk')
        path = os.path.join(directory, 'evaluations.jsonl')
        # the 6th does not pass: 52 evaluated (both cells full at the 52nd); then it passes with its stored mining
        broken = small[5]
        first = self.run_walk(directory, maven, info,
                              FakeProjects(projects, failures={broken['commit']: 'nopass'}), jobs=1)
        self.assertEqual(52, len(first))
        fixed = self.run_walk(directory, maven, info, FakeProjects(projects), jobs=1, retest=[broken['id']])
        self.assertIn(walk.full_groups(order, fixed), [{'small'}])
        self.assertEqual(walk.CELL_FULL, walk.assign(order, fixed)[small[51]['id']][0])
        # a retested record whose group stays full without it is evaluated again, not dropped
        for rank in (51, 50):
            expected = walk.assign(order, fixed)
            fake = FakeProjects(projects)
            again = self.run_walk(directory, maven, info, fake, jobs=1, retest=[small[rank]['id']])
            self.assertEqual([small[rank]['commit']], fake.fetched)
            self.assertEqual(expected, walk.assign(order, again))
            with open(path) as f:
                lines = [json.loads(line)['id'] for line in f]
            self.assertEqual(1, lines.count(small[rank]['id']))
            self.assertEqual(small[rank]['id'], lines[-1])
            self.assertEqual(len(first), len(lines))

        # --limit: no other candidate starts
        other = os.path.join(self.dir, 'limited')
        partial = self.run_walk(other, maven, info, FakeProjects(projects), jobs=1, limit=6)
        ids = list(partial)[2:4]
        fake = FakeProjects(projects)
        evaluations = self.run_walk(other, maven, info, fake, jobs=1, limit=2, retest=ids)
        self.assertEqual(sorted(small[order['small'].index(id)]['commit'] for id in ids), sorted(fake.fetched))
        self.assertEqual(set(partial), set(evaluations))

    def test_retest_refuses_unmined(self):
        maven, info = self.walk_inputs()
        groups, after = walk.candidates(maven, info)
        everyone = after + [r for g in walk.GROUPS for r in groups[g]]
        projects = {r['commit']: ('junit4', 12) for r in everyone[1:]}  # the first cannot be cloned
        directory = os.path.join(self.dir, 'walk')
        path = os.path.join(directory, 'evaluations.jsonl')
        first = self.run_walk(directory, maven, info, FakeProjects(projects), jobs=1)
        self.assertEqual('clone', first[everyone[0]['id']]['reason'])
        before = read_bytes(path)
        for ids in ([everyone[0]['id']], [everyone[1]['id'], '99999', everyone[0]['id']]):
            fake = FakeProjects(projects)
            with self.assertRaisesRegex(ValueError, re.escape(' '.join(
                    sorted(set(ids) - {everyone[1]['id']}, key=int)))):
                self.run_walk(directory, maven, info, fake, jobs=1, retest=ids, retry=['clone'])
            self.assertEqual(before, read_bytes(path))
            self.assertEqual([], fake.fetched)
            self.assertEqual([], [n for n in os.listdir(directory) if n.startswith('evaluations.jsonl.')])

    def test_retest_option(self):
        with mock.patch.object(walk, 'run') as run:
            walk.main(['run', '--dir', self.dir, '--retest', '3267717,,4130444 '])
            walk.main(['run', '--dir', self.dir])
        self.assertEqual(['3267717', '4130444'], run.call_args_list[0].kwargs['retest'])
        self.assertEqual([], run.call_args_list[1].kwargs['retest'])

    def test_evaluations_file(self):
        path = os.path.join(self.dir, 'evaluations.jsonl')
        self.assertEqual({}, walk.read_evaluations(path))
        with open(path, 'w') as f:
            f.write('{"id": "1", "status": "refused"}\n{"id": "2", "status": "refused"}\n{"id": "3", "sta')
        self.assertEqual(['1', '2'], list(walk.read_evaluations(path)))
        with open(path, 'w') as f:
            f.write('{"id": "1", "status": "refused"}\n{"id": "1", "status": "eligible"}\n')
        with self.assertRaisesRegex(ValueError, 'evaluated twice'):
            walk.read_evaluations(path)
        with open(path, 'w') as f:
            f.write('{"id": "1", "sta\n{"id": "2", "status": "refused"}\n')
        with self.assertRaisesRegex(ValueError, ':1:'):
            walk.read_evaluations(path)

    def test_run_evaluates_after_cutoff_first_and_stops_full_groups(self):
        maven, info = self.walk_inputs(small=55, medium=2, large=0, after=2)
        groups, after = walk.candidates(maven, info)
        # small: Jupiter and JUnit 4 in turn, both cells full after 50; medium: cannot be cloned
        projects = {r['commit']: (('jupiter', 'junit4')[i % 2], 10) for i, r in enumerate(groups['small'])}
        projects.update({r['commit']: ('junit4', 30) for r in after})
        multi = [after[0]['commit']] + [groups['small'][i]['commit'] for i in (0, 1, 2, 40, 41, 49, 50)]
        fake = FakeProjects(projects, multi=multi)
        directory = os.path.join(self.dir, 'walk')
        evaluations = self.run_walk(directory, maven, info, fake, jobs=1)
        with open(os.path.join(directory, 'evaluations.jsonl')) as f:
            ids = [json.loads(line)['id'] for line in f]
        self.assertEqual([r['id'] for r in after], ids[:2])
        self.assertEqual([r['id'] for r in groups['small'][:50]], [i for i in ids if i.startswith('1')])
        self.assertEqual(2 + 50 + 2, len(evaluations))
        self.assertNotIn(groups['small'][50]['commit'], fake.fetched)
        self.assertEqual(['clone', 'clone'], [evaluations[r['id']]['reason'] for r in groups['medium']])
        for r in groups['small'] + groups['medium'] + after:
            self.assertTrue(os.path.isdir(os.path.join(directory, 'logs', r['id'])) == (r['id'] in evaluations))
        with open(os.path.join(directory, 'summary.json')) as f:
            summary = json.load(f)
        self.assertEqual({'experiment': 20, 'validation': 5, 'eligible, cell full': 0},
                         {k: summary['groups']['small']['cells']['junit4'][k]
                          for k in ('experiment', 'validation', 'eligible, cell full')})
        self.assertTrue(summary['git'][0].startswith('git version'))
        self.assertEqual(1, len(summary['runs']))
        self.assertIsNotNone(summary['end'])
        # multi-module projects: the 6 of the small group (Jupiter 0, 2 then 40; JUnit 4 1 then 41, 49), the 50th not
        # examined; one created after T
        self.assertEqual(True, evaluations[groups['small'][40]['id']]['multiModule'])
        self.assertEqual(False, evaluations[groups['small'][3]['id']]['multiModule'])
        cells = summary['groups']['small']['cells']
        self.assertEqual(({'experiment': 2, 'validation': 1}, {'experiment': 1, 'validation': 2}),
                         (cells['jupiter']['multiModule'], cells['junit4']['multiModule']))
        self.assertEqual(1, summary['afterCutoff']['multiModule'])
        self.assertEqual({'experiment': 4, 'validation': 3}, summary['split']['multiModule'])
        # every line of the log starts with its date and time
        lines = fake.output.getvalue().splitlines()
        self.assertEqual(len(evaluations) + 2, len(lines))
        for line in lines:
            self.assertRegex(line, r'^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d ')

    def test_limit_and_until(self):
        maven, info = self.walk_inputs()
        directory = os.path.join(self.dir, 'walk')
        fake = FakeProjects({})
        self.assertEqual({}, self.run_walk(directory, maven, info, fake, jobs=2, until=datetime(2000, 1, 1)))
        self.assertEqual([], fake.fetched)
        self.assertEqual(2, len(self.run_walk(directory, maven, info, fake, jobs=3, limit=2)))
        self.assertEqual(4, len(self.run_walk(directory, maven, info, fake, jobs=1, limit=2)))
        with open(os.path.join(directory, 'runs.json')) as f:
            runs = json.load(f)
        self.assertEqual([None, 2, 2], [r['limit'] for r in runs])
        self.assertEqual([0, 2, 2], [r['evaluated'] for r in runs])
        # the versions of the tools of each run
        line = 'Apache Maven 3.9.4 (dfbb324ad4a7c8fb0bf182e6d91b0ae20e3d2dd9)'
        self.assertEqual({'mvn': '/opt/maven/bin/mvn', 'maven': {str(major): line for major in walk_build.JDK_VERSIONS},
                          'python': platform.python_version(),
                          'tree_sitter': importlib.metadata.version('tree-sitter'),
                          'tree_sitter_java': importlib.metadata.version('tree-sitter-java')},
                         {k: runs[-1][k] for k in ('mvn', 'maven', 'python', 'tree_sitter', 'tree_sitter_java')})
        self.assertTrue(runs[-1]['git'].startswith('git version'))
        # the Maven settings of the builds (the copy of Maven Central) and their sha256
        self.assertEqual(walk_build.settings_record(), runs[-1]['mavenSettings'])
        self.assertEqual(walk_build.MAVEN_SETTINGS, runs[-1]['mavenSettings']['path'])
        for run in runs:
            self.assertRegex(run['start'], r'^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d$')
        with open(os.path.join(directory, 'summary.json')) as f:
            self.assertEqual([line], json.load(f)['maven'])

    def test_parallel_runs_give_the_same_files(self):
        maven, info = self.walk_inputs(small=8, medium=6, large=5, after=3)
        groups, after = walk.candidates(maven, info)
        everyone = after + [r for g in walk.GROUPS for r in groups[g]]
        rng = random.Random(3)
        projects = {r['commit']: (rng.choice(['jupiter', 'junit4']), rng.randint(9, 30)) for r in everyone
                    if rng.random() < 0.8}
        delays = {r['commit']: rng.random() / 50 for r in everyone}
        outputs = []
        for jobs in (1, 3):
            directory = os.path.join(self.dir, 'j%d' % jobs)
            self.run_walk(directory, maven, info, FakeProjects(projects, delays), jobs=jobs)
            with quiet():
                walk.split(directory, maven, info, os.path.join(directory, 's.csv'), os.path.join(directory, 't.csv'))
            outputs.append([read_bytes(os.path.join(directory, name)) for name in ('s.csv', 't.csv')])
        self.assertEqual(outputs[0], outputs[1])

    def test_a_walk_does_not_run_twice_in_one_folder(self):
        maven, info = self.walk_inputs()
        directory = os.path.join(self.dir, 'walk')
        os.makedirs(directory)
        import fcntl
        with open(os.path.join(directory, '.lock'), 'w') as held:
            fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with FakeProjects({}).patched(), self.assertRaisesRegex(RuntimeError, 'another walk'):
                walk.run(directory, maven, info, jobs=1)

    # ------------------------------------------------------------------------------------------------------ split

    def test_split(self):
        repos = [(str(1000 + i), 'solo%d/r%d' % (i, i), 1000, BEFORE) for i in range(28)]  # small candidates
        repos += [('5', 'p/one', 20000, BEFORE), ('6', 'q/two', 20000, BEFORE)]  # medium candidates
        repos += [('40', 'solo/lib', 60000, BEFORE)]  # large candidate
        repos += [('300', 'big/lib', 100, BEFORE), ('301', 'big/other', 100, BEFORE)]  # owner with two
        repos += [('800', 'fresh/app', 100, AFTER), ('801', 'fresh/old', 100, BEFORE),
                  ('900', 'matevip/mateclaw', 20000, AFTER), ('950', 'mateaix/MateClaw', 20000, AFTER),
                  ('960', 'twin/tool', 100, AFTER), ('970', 'other/Tool', 100, AFTER),
                  ('980', 'late/broken', 100, AFTER), ('990', 'late2/unseen', 100, AFTER)]
        maven, info = write_inputs(self.dir, repos)
        groups, after = walk.candidates(maven, info)
        by_id = {r['id']: r for r in after + [r for g in walk.GROUPS for r in groups[g]]}
        small = groups['small']
        lib_targets = [
            dict(json.loads(json.dumps(target('b.ZTest', 'z', oracles=2, old_lines=4, start=5,
                                                file='src/test/java/b/ZTest.java').__dict__)), passed=False),
            dict(json.loads(json.dumps(target('a.ATest', 'a', oracles=3, duplicate=(2,), seen=(1, 3), start=20,
                                                similarity=0.123456, most_similar='a.ATest#old').__dict__)),
                 passed=True),
        ]
        fresh_targets = [dict(json.loads(json.dumps(target('c.CTest', 'c', 'junit4', oracles=1).__dict__)),
                              passed=True),
                         # a TestNG class: its oracles do not count, its rows are kept
                         dict(json.loads(json.dumps(target('c.NgTest', 'n', 'unknown', oracles=1).__dict__)),
                              passed=True)]
        records = []
        for i, r in enumerate(small[:27]):
            if i == 3:
                records.append(evaluation(r, 'refused', reason='fewer than 10 oracles in new tests (4)'))
            else:
                records.append(evaluation(r, oracles=10 + i, targets=fresh_targets if i == 26 else (),
                                          multi=i in (0, 21, 26)))
        medium = groups['medium']  # the first one not evaluated: the second not reached
        records.append(evaluation(medium[1], junit='junit4'))
        records.append(evaluation(by_id['40'], junit='junit4', oracles=14, targets=lib_targets, multi=True))
        records.append(evaluation(by_id['800'], junit='junit4', oracles=15, targets=fresh_targets, multi=True))
        records.append(evaluation(by_id['900'], oracles=12, targets=fresh_targets, multi=True))
        records.append(evaluation(by_id['950'], oracles=20))
        records.append(evaluation(by_id['960'], oracles=11))
        records.append(evaluation(by_id['970'], oracles=11))
        records.append(evaluation(by_id['980'], 'refused', reason='does not build with any JDK'))
        write_evaluations(self.dir, records)
        out, targets_out = os.path.join(self.dir, 'split.csv'), os.path.join(self.dir, 'targets.csv')
        with quiet():
            walk.split(self.dir, maven, info, out, targets_out)
        rows = read_rows(out)
        self.assertEqual(['id', 'name', 'commit', 'javaCodeLines', 'sizeGroup', 'createdAfterCutoff', 'set', 'junit',
                          'reason', 'walkOrder'], list(rows[0]))
        self.assertEqual(sorted((r[0] for r in repos), key=int), [r['id'] for r in rows])  # each one, by number
        row = {r['id']: r for r in rows}

        def outcome(id):
            return row[id]['set'], row[id]['junit'], row[id]['reason']

        walked = [row[r['id']] for r in small]
        self.assertEqual([str(i) for i in range(1, 29)], [r['walkOrder'] for r in walked])
        self.assertEqual(20, sum(r['set'] == 'experiment' for r in walked))
        self.assertEqual(5, sum(r['set'] == 'validation' for r in walked))
        self.assertEqual(('experiment', 'jupiter', ''), outcome(small[0]['id']))
        self.assertEqual(('fine-tuning', '', 'fewer than 10 oracles in new tests (4)'), outcome(small[3]['id']))
        self.assertEqual(('validation', 'jupiter', ''), outcome(small[21]['id']))
        self.assertEqual(('fine-tuning', 'jupiter', 'eligible, cell full'), outcome(small[26]['id']))
        self.assertEqual(('fine-tuning', '', 'not examined'), outcome(small[27]['id']))
        self.assertEqual(('fine-tuning', '', 'not examined'), outcome(medium[0]['id']))
        self.assertEqual(('fine-tuning', 'junit4', 'eligible, not reached'), outcome(medium[1]['id']))
        self.assertEqual(('experiment', 'junit4', ''), outcome('40'))
        self.assertEqual({'id': '40', 'name': 'solo/lib', 'commit': 'c40', 'javaCodeLines': '60000',
                          'sizeGroup': 'large', 'createdAfterCutoff': 'false', 'set': 'experiment', 'junit': 'junit4',
                          'reason': '', 'walkOrder': '1'}, row['40'])
        self.assertEqual(('excluded', '', 'same repository name as solo/lib'), outcome('300'))
        self.assertEqual(('fine-tuning', '', 'owner with several Maven repositories'), outcome('301'))
        # created after T: eligible -> experiment (outside the 20 of the cell); others excluded
        self.assertEqual(('experiment', 'junit4', ''), outcome('800'))
        self.assertEqual(('true', 'small', ''), (row['800']['createdAfterCutoff'], row['800']['sizeGroup'],
                                                 row['800']['walkOrder']))
        self.assertEqual(('excluded', '', 'same owner as fresh/app'), outcome('801'))
        self.assertEqual(('excluded', 'jupiter', 'duplicate of mateaix/MateClaw'), outcome('900'))
        self.assertEqual(('experiment', 'jupiter', ''), outcome('950'))
        self.assertEqual(('experiment', 'jupiter', ''), outcome('960'))
        self.assertEqual(('excluded', 'jupiter', 'duplicate of twin/tool'), outcome('970'))
        self.assertEqual(('excluded', '', 'does not build with any JDK'), outcome('980'))
        self.assertEqual(('excluded', '', 'not examined'), outcome('990'))

        # one row per oracle of the experiment and validation projects
        oracles = read_rows(targets_out)
        self.assertEqual(['id', 'name', 'file', 'class', 'method', 'oracle', 'startLine', 'endLine', 'junit', 'passed',
                          'oldLines', 'duplicate', 'seen', 'similarity', 'mostSimilar'], list(oracles[0]))
        self.assertEqual([('40', 'src/test/java/a/ATest.java', '1'), ('40', 'src/test/java/a/ATest.java', '2'),
                          ('40', 'src/test/java/a/ATest.java', '3'), ('40', 'src/test/java/b/ZTest.java', '1'),
                          ('40', 'src/test/java/b/ZTest.java', '2'), ('800', 'src/test/java/c/CTest.java', '1'),
                          ('800', 'src/test/java/c/NgTest.java', '1')],
                         [(r['id'], r['file'], r['oracle']) for r in oracles])
        self.assertEqual('unknown', oracles[-1]['junit'])
        self.assertEqual({'id': '40', 'name': 'solo/lib', 'file': 'src/test/java/a/ATest.java', 'class': 'a.ATest',
                          'method': 'a', 'oracle': '2', 'startLine': '20', 'endLine': '23', 'junit': 'jupiter',
                          'passed': 'true', 'oldLines': '0', 'duplicate': 'true', 'seen': 'false',
                          'similarity': '0.1235', 'mostSimilar': 'a.ATest#old'}, oracles[1])
        self.assertEqual(('true', 'false', 'true'), (oracles[0]['seen'], oracles[0]['duplicate'], oracles[2]['seen']))
        self.assertEqual(('false', '4', '0.2500'), (oracles[3]['passed'], oracles[3]['oldLines'],
                                                     oracles[3]['similarity']))

        # same inputs, same bytes (the evaluations in another order)
        first = read_bytes(out), read_bytes(targets_out)
        write_evaluations(self.dir, list(reversed(records)))
        with quiet():
            walk.main(['split', '--dir', self.dir, '--maven', maven, '--info', info, '--out', out,
                       '--targets', targets_out])
        self.assertEqual(first, (read_bytes(out), read_bytes(targets_out)))

        with open(os.path.join(self.dir, 'summary.json')) as f:
            summary = json.load(f)
        self.assertEqual(walk.SEED, summary['seed'])
        self.assertEqual({'candidates': 28, 'examined': 27, 'eligible': 26,
                          'refused': {'fewer than 10 oracles in new tests': 1}},
                         {k: summary['groups']['small'][k] for k in ('candidates', 'examined', 'eligible', 'refused')})
        self.assertEqual({'experiment': 20, 'validation': 5, 'eligible, cell full': 1,
                          'oracles': {'experiment': sum(10 + i for i in range(21) if i != 3),
                                      'validation': sum(range(31, 36))},
                          'multiModule': {'experiment': 1, 'validation': 1}},  # small[26]: cell full
                         summary['groups']['small']['cells']['jupiter'])
        self.assertEqual({'experiment': 1, 'validation': 0},
                         summary['groups']['large']['cells']['junit4']['multiModule'])
        # 800 and 40 and small[0] (experiment), small[21] (validation); 900 excluded
        self.assertEqual({'experiment': 3, 'validation': 1}, summary['split']['multiModule'])
        self.assertEqual({'repositories': 7, 'examined': 6, 'experiment': 3, 'oracles': 15 + 20 + 11, 'multiModule': 1,
                          'cells': {'medium/jupiter': 1, 'small/junit4': 1, 'small/jupiter': 1},
                          'excluded': {'does not build with any JDK': 1, 'duplicate': 2, 'not examined': 1}},
                         {k: v for k, v in summary['afterCutoff'].items() if k != 'results'})
        self.assertEqual({'id': '900', 'name': 'matevip/mateclaw', 'sizeGroup': 'medium', 'status': 'eligible',
                          'junit': 'jupiter', 'oracles': 12, 'set': 'excluded',
                          'reason': 'duplicate of mateaix/MateClaw'},
                         [r for r in summary['afterCutoff']['results'] if r['id'] == '900'][0])

    def test_evaluations_of_other_commits_stop_the_split(self):
        maven, info = write_inputs(self.dir, [('1', 'a/b', 10, BEFORE)])
        write_evaluations(self.dir, [{'id': '1', 'name': 'a/b', 'commit': 'other', 'status': 'refused',
                                      'reason': 'clone', 'junit': None, 'oracles': None, 'targets': []}])
        with self.assertRaisesRegex(ValueError, 'commit'):
            walk.split(self.dir, maven, info, os.path.join(self.dir, 's.csv'), os.path.join(self.dir, 't.csv'))


if __name__ == '__main__':
    unittest.main()
