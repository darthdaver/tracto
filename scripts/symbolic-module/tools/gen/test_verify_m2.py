#!/usr/bin/env python3
"""Tests of verify_m2.py (offline): ../../.venv/bin/python -m unittest tools/gen/test_verify_m2.py"""
import hashlib
import os
import sys
import tempfile
import unittest
import unittest.mock
import urllib.request

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import verify_m2 as vm  # noqa: E402


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'wb') as f:
        f.write(data)


class InventoryTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.m2 = os.path.join(self.dir.name, 'repository')

    def test_every_file_sorted_with_size_and_sha1(self):
        write(self.m2 + '/junit/junit/4.13.2/junit-4.13.2.pom', b'<project/>')
        write(self.m2 + '/junit/junit/4.13.2/junit-4.13.2.pom.sha1', b'abc')
        write(self.m2 + '/a/b/1/b-1.jar', b'')
        os.symlink(self.m2 + '/a/b/1/b-1.jar', self.m2 + '/a/b/1/link.jar')
        rows = list(vm.inventory(self.m2))
        self.assertEqual([('a/b/1/b-1.jar', 0, hashlib.sha1(b'').hexdigest()),
                          ('a/b/1/link.jar', -1, 'symlink'),  # recorded, not followed
                          ('junit/junit/4.13.2/junit-4.13.2.pom', 10, hashlib.sha1(b'<project/>').hexdigest()),
                          ('junit/junit/4.13.2/junit-4.13.2.pom.sha1', 3, hashlib.sha1(b'abc').hexdigest())], rows)

    def test_written_with_a_header_and_read_back(self):
        write(self.m2 + '/a/b/1/b-1.pom', b'x')
        out = os.path.join(self.dir.name, 'before.tsv')
        self.assertEqual(1, vm.write_inventory(self.m2, out))
        with open(out) as f:
            self.assertEqual('path\tsize\tsha1\n', f.readline())
        self.assertEqual({'a/b/1/b-1.pom': (1, hashlib.sha1(b'x').hexdigest())}, vm.read_inventory(out))

    def test_an_existing_inventory_is_never_replaced(self):
        out = os.path.join(self.dir.name, 'before.tsv')
        write(out, b'path\tsize\tsha1\n')
        os.makedirs(self.m2)
        with self.assertRaises(FileExistsError):
            vm.write_inventory(self.m2, out)


def sha(data):
    return hashlib.sha1(data).hexdigest()


def remote(m2, folder, *entries):
    """_remote.repositories of a folder; entries: 'file>id'."""
    lines = ['#NOTE: This is a Maven Resolver internal implementation file.', '#Mon Nov 23 14:33:44 CET 2026']
    lines += [e + '=' for e in entries]
    write(os.path.join(m2, folder, '_remote.repositories'), ('\n'.join(lines) + '\n').encode())


BASE = 'https://repo.maven.apache.org/maven2/'
HEADER_ROW = 'path\tlocalSha1\tcentralSha1\tverdict'


class Fake:
    """fetch(url) from {path-after-BASE: (status, body)}; unknown: 404. Records the urls."""
    def __init__(self, answers):
        self.answers = answers
        self.urls = []

    def __call__(self, url):
        self.urls.append(url)
        assert url.startswith(BASE)
        return self.answers.get(url[len(BASE):], (404, b''))


class Clock:
    def __init__(self):
        self.now = 100.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


class CheckTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.m2 = os.path.join(self.dir.name, 'repository')
        self.before = os.path.join(self.dir.name, 'before.tsv')
        self.results = os.path.join(self.dir.name, 'results.tsv')
        self.clock = Clock()

    def snapshot(self):
        os.makedirs(self.m2, exist_ok=True)
        vm.write_inventory(self.m2, self.before)

    def run_full(self, fetch, **kwargs):
        return vm.check(self.m2, self.before, self.results, fetch, clock=self.clock, sleep=self.clock.sleep, **kwargs)

    def run_check(self, fetch, **kwargs):
        """The counts of the verdicts (and `stopped`) only."""
        full = self.run_full(fetch, **kwargs)
        for key in ('toCheck', 'remaining', 'leftOut'):
            full.pop(key)
        return full

    def rows(self):
        with open(self.results) as f:
            lines = f.read().splitlines()
        self.assertEqual(HEADER_ROW, lines[0])
        return [line.split('\t') for line in lines[1:]]

    def one(self, data=b'jar', answers=None, **kwargs):
        write(self.m2 + '/a/b/1/b-1.jar', data)
        remote(self.m2, 'a/b/1', 'b-1.jar>central')
        fetch = Fake(answers or {})
        self.snapshot_empty()
        return fetch

    def snapshot_empty(self):
        # an inventory that knows nothing of the file: it is new
        write(self.before, b'path\tsize\tsha1\n')

    def test_candidates(self):
        m2 = self.m2
        for name, data in [('new.jar', b'n'), ('changed.jar', b'c2'), ('same.jar', b's'), ('other.jar', b'o'),
                           ('trial.jar', b't'), ('new.jar.sha1', b'x'), ('new.pom.md5', b'x'),
                           ('new.pom.asc', b'x'), ('maven-metadata-central.xml', b'x'),
                           ('new.jar.lastUpdated', b'x'), ('resolver-status.properties', b'x'),
                           ('local.jar', b'l')]:
            write(f'{m2}/g/a/1/{name}', data)
        remote(m2, 'g/a/1', 'new.jar>central', 'changed.jar>central', 'same.jar>central', 'other.jar>other-repo',
               'trial.jar>google-central', 'new.jar.sha1>central', 'new.pom.md5>central', 'new.pom.asc>central',
               'maven-metadata-central.xml>central', 'new.jar.lastUpdated>central', 'local.jar>')
        with open(m2 + '/g/a/1/_remote.repositories', 'rb') as f:
            remote_sha = sha(f.read())
        before = {'g/a/1/changed.jar': (2, sha(b'c1')), 'g/a/1/same.jar': (1, sha(b's')),
                  'g/a/1/trial.jar': (1, sha(b't')), 'g/a/1/other.jar': (1, sha(b'x')),
                  'g/a/1/_remote.repositories': (1, remote_sha)}
        self.assertEqual(['g/a/1/changed.jar', 'g/a/1/new.jar', 'g/a/1/trial.jar'], vm.candidates(m2, before))

    def test_same_and_different(self):
        write(self.m2 + '/a/b/1/b-1.jar', b'jar')
        write(self.m2 + '/a/b/1/b-1.pom', b'pom')
        remote(self.m2, 'a/b/1', 'b-1.jar>central', 'b-1.pom>central')
        self.snapshot_empty()
        fetch = Fake({'a/b/1/b-1.jar.sha1': (200, sha(b'jar').upper().encode()),
                      'a/b/1/b-1.pom.sha1': (200, sha(b'other').encode()), 'a/b/1/b-1.pom': (200, b'other bytes')})
        counts = self.run_check(fetch)
        self.assertEqual({'same': 1, 'different': 1}, counts)
        self.assertEqual([['a/b/1/b-1.jar', sha(b'jar'), sha(b'jar'), 'same'],
                          ['a/b/1/b-1.pom', sha(b'pom'), sha(b'other bytes'), 'different']], self.rows())

    def test_sha1_file_with_file_name(self):
        fetch = self.one(answers={'a/b/1/b-1.jar.sha1': (200, sha(b'jar').encode() + b'  b-1.jar\n')})
        self.assertEqual({'same': 1}, self.run_check(fetch))

    def test_no_checksum_then_file(self):
        fetch = self.one(answers={'a/b/1/b-1.jar': (200, b'jar')})
        self.assertEqual({'same': 1}, self.run_check(fetch))
        self.assertEqual([BASE + 'a/b/1/b-1.jar.sha1', BASE + 'a/b/1/b-1.jar'], fetch.urls)
        os.remove(self.results)
        fetch = Fake({'a/b/1/b-1.jar': (200, b'changed')})
        self.assertEqual({'different': 1}, self.run_check(fetch))
        self.assertEqual(sha(b'changed'), self.rows()[0][2])

    def test_not_on_central(self):
        fetch = self.one()
        self.assertEqual({'not on Central': 1}, self.run_check(fetch))
        self.assertEqual([['a/b/1/b-1.jar', sha(b'jar'), '-', 'not on Central']], self.rows())

    def test_stops_at_429_and_resumes(self):
        for n in 'abc':
            write(f'{self.m2}/g/{n}/1/{n}-1.jar', n.encode())
            remote(self.m2, f'g/{n}/1', f'{n}-1.jar>central')
        self.snapshot_empty()
        answers = {f'g/{n}/1/{n}-1.jar.sha1': (200, sha(n.encode()).encode()) for n in 'abc'}
        answers['g/b/1/b-1.jar.sha1'] = (429, b'')
        counts = self.run_check(Fake(answers))
        self.assertEqual({'same': 1, 'stopped': 429}, counts)
        self.assertEqual(['g/a/1/a-1.jar'], [r[0] for r in self.rows()])
        answers['g/b/1/b-1.jar.sha1'] = (200, sha(b'b').encode())
        fetch = Fake(answers)
        self.assertEqual({'same': 3}, self.run_check(fetch))
        self.assertEqual([BASE + 'g/b/1/b-1.jar.sha1', BASE + 'g/c/1/c-1.jar.sha1'], fetch.urls)
        self.assertEqual(['g/a/1/a-1.jar', 'g/b/1/b-1.jar', 'g/c/1/c-1.jar'], [r[0] for r in self.rows()])

    def test_errors_checked_again(self):
        fetch = self.one(answers={'a/b/1/b-1.jar.sha1': (503, b'')})
        self.assertEqual({'error 503': 1}, self.run_check(fetch))
        fetch = Fake({'a/b/1/b-1.jar.sha1': (200, sha(b'jar').encode())})
        self.assertEqual({'error 503': 1}, self.run_check(fetch))  # not again without the option
        self.assertEqual([], fetch.urls)
        self.assertEqual({'same': 1}, self.run_check(fetch, again_errors=True))
        self.assertEqual(['error 503', 'same'], [r[3] for r in self.rows()])
        self.assertEqual({'same': 1}, self.run_check(fetch, again_errors=True))
        self.assertEqual(1, len(fetch.urls))
        # an exception (status 0) is an error as well
        os.remove(self.results)
        self.assertEqual({'error 0': 1}, self.run_check(Fake({'a/b/1/b-1.jar.sha1': (0, b'')})))

    def test_pace(self):
        for n in range(5):
            write(f'{self.m2}/g/a/{n}/a-{n}.jar', b'x%d' % n)
            remote(self.m2, f'g/a/{n}', f'a-{n}.jar>central')
        self.snapshot_empty()
        times = []

        def fetch(url):
            times.append(self.clock())
            return 404, b''

        start = self.clock()
        self.run_check(fetch, per_second=0.5)
        self.assertEqual(10, len(times))  # the .sha1 and the file of each
        self.assertGreaterEqual(times[-1] - times[0], 9 / 0.5)
        for a, b in zip(times, times[1:]):
            self.assertGreaterEqual(b - a, 2.0 - 1e-9)

    def test_limit(self):
        for n in range(3):
            write(f'{self.m2}/g/a/{n}/a-{n}.jar', b'x%d' % n)
            remote(self.m2, f'g/a/{n}', f'a-{n}.jar>central')
        self.snapshot_empty()
        self.assertEqual({'not on Central': 2}, self.run_check(Fake({}), limit=2))

    def test_missing_on_the_copy(self):
        base = 'org/x/y/1'
        eu = 'https\\://maven-central-eu.storage-download.googleapis.com/maven2/.error='
        us = 'https\\://maven-central.storage-download.googleapis.com/maven2/.error='
        write(f'{self.m2}/{base}/y-1.jar.lastUpdated', ('#NOTE\n@default-central-https\\://x/.lastUpdated=1\n'
                                                       + eu + '\n').encode())
        write(f'{self.m2}/{base}/y-2.jar.lastUpdated', ('#NOTE\n' + eu + '\n').encode())
        write(f'{self.m2}/{base}/y-3.jar.lastUpdated', ('#NOTE\n' + eu + 'Could not transfer\n').encode())
        write(f'{self.m2}/{base}/y-4.jar.lastUpdated', ('#NOTE\n' + eu + '\n').encode())  # in the inventory: still listed
        write(f'{self.m2}/{base}/y-5.jar.lastUpdated', b'#NOTE\nhttps\\://repo.maven.apache.org/maven2/.error=429\n')
        write(f'{self.m2}/{base}/y-6.jar.lastUpdated', ('#NOTE\n' + us + '\n').encode())  # the US bucket: not ours
        write(self.before, b'path\tsize\tsha1\n' + f'{base}/y-4.jar.lastUpdated\t1\t{sha(b"")}\n'.encode())
        self.assertEqual([f'{base}/y-1.jar', f'{base}/y-2.jar', f'{base}/y-4.jar'], vm.missing(self.m2))
        fetch = Fake({f'{base}/y-1.jar': (200, b'central')})
        counts = self.run_check(fetch)
        self.assertEqual({'missing on the copy, on Central': 1, 'missing on both': 2}, counts)
        self.assertEqual([[f'{base}/y-1.jar', '-', sha(b'central'), 'missing on the copy, on Central'],
                          [f'{base}/y-2.jar', '-', '-', 'missing on both'],
                          [f'{base}/y-4.jar', '-', '-', 'missing on both']], self.rows())
        fetch = Fake({})
        self.run_check(fetch)  # settled: not asked again
        self.assertEqual([], fetch.urls)

    def lastupdated(self, path='a/b/1/b-1.jar'):
        write(f'{self.m2}/{path}.lastUpdated',
              b'#NOTE\nhttps\\://maven-central-eu.storage-download.googleapis.com/maven2/.error=\n')

    def test_a_missing_row_does_not_hide_the_file_that_came_later(self):
        self.lastupdated()
        self.snapshot_empty()
        self.assertEqual({'missing on the copy, on Central': 1}, self.run_check(Fake({'a/b/1/b-1.jar': (200, b'c')})))
        write(self.m2 + '/a/b/1/b-1.jar', b'jar')
        remote(self.m2, 'a/b/1', 'b-1.jar>central')
        fetch = Fake({'a/b/1/b-1.jar.sha1': (200, sha(b'zzz').encode()), 'a/b/1/b-1.jar': (200, b'other')})
        self.assertEqual({'different': 1}, self.run_check(fetch))
        self.assertEqual(['missing on the copy, on Central', 'different'], [r[3] for r in self.rows()])

    def test_a_changed_file_is_checked_again(self):
        fetch = self.one(answers={'a/b/1/b-1.jar.sha1': (200, sha(b'jar').encode())})
        self.assertEqual({'same': 1}, self.run_check(fetch))
        n = len(fetch.urls)
        self.run_check(fetch)
        self.assertEqual(n, len(fetch.urls))  # unchanged: settled
        write(self.m2 + '/a/b/1/b-1.jar', b'changed')
        fetch = Fake({'a/b/1/b-1.jar.sha1': (200, sha(b'changed').encode())})
        self.assertEqual({'same': 1}, self.run_check(fetch))
        self.assertEqual(1, len(fetch.urls))
        self.assertEqual([sha(b'jar'), sha(b'changed')], [r[1] for r in self.rows()])

    def test_a_file_known_from_another_repository_is_a_candidate_when_its_folder_record_changed(self):
        write(self.m2 + '/a/b/1/b-1.jar', b'jar')
        remote(self.m2, 'a/b/1', 'b-1.jar>other')
        self.snapshot()
        remote(self.m2, 'a/b/1', 'b-1.jar>other', 'b-1.jar>central')
        self.assertEqual(['a/b/1/b-1.jar'], vm.candidates(self.m2, vm.read_inventory(self.before)))
        # the record absent from the inventory counts as changed
        os.remove(self.m2 + '/a/b/1/_remote.repositories')
        remote(self.m2, 'a/b/1', 'b-1.jar>central')
        write(self.before, b'path\tsize\tsha1\n' + f'a/b/1/b-1.jar\t3\t{sha(b"jar")}\n'.encode())
        self.assertEqual(['a/b/1/b-1.jar'], vm.candidates(self.m2, vm.read_inventory(self.before)))

    def test_checksum_forms(self):
        for body in (b'SHA1(b-1.jar)= ' + sha(b'jar').encode() + b'\n', b'<html>nope</html>', b'',
                     sha(b'wrong').encode()):
            if os.path.exists(self.results):
                os.remove(self.results)
            fetch = self.one(answers={'a/b/1/b-1.jar.sha1': (200, body), 'a/b/1/b-1.jar': (200, b'jar')})
            self.assertEqual({'same': 1}, self.run_check(fetch), body)
            self.assertEqual([BASE + 'a/b/1/b-1.jar.sha1', BASE + 'a/b/1/b-1.jar'], fetch.urls)
        os.remove(self.results)
        fetch = self.one(answers={'a/b/1/b-1.jar.sha1': (200, b'<html>')})
        self.assertEqual({'not on Central': 1}, self.run_check(fetch))

    def test_completeness_is_visible(self):
        for n in range(3):
            write(f'{self.m2}/g/a/{n}/a-{n}.jar', b'x%d' % n)
            remote(self.m2, f'g/a/{n}', f'a-{n}.jar>central')
        write(self.m2 + '/g/a/0/a-0.jar.sha1', b'x')
        write(self.m2 + '/h/b/1/b-1.jar', b'y')
        remote(self.m2, 'h/b/1', 'b-1.jar>repo-of-a-project')
        os.symlink(self.m2 + '/h/b/1/b-1.jar', self.m2 + '/h/b/1/link.jar')
        self.snapshot_empty()
        full = self.run_full(Fake({}), limit=2)
        self.assertEqual(3, full['toCheck'])
        self.assertEqual(1, full['remaining'])
        self.assertEqual({'checksum, metadata or bookkeeping': 5, 'symlink': 1, 'not recorded from central': 1},
                         full['leftOut'])
        self.assertEqual(0, self.run_full(Fake({}))['remaining'])

    def test_per_second_must_be_positive(self):
        self.snapshot()
        with self.assertRaises(ValueError):
            self.run_check(Fake({}), per_second=0)
        with self.assertRaises(SystemExit), unittest.mock.patch('sys.stderr'):
            vm.main(['check', '--before', self.before, '--results', self.results, '--per-second', '0'])

    def test_429_on_the_file_and_on_a_missing_artifact(self):
        fetch = self.one(answers={'a/b/1/b-1.jar': (429, b'')})
        self.assertEqual({'stopped': 429}, self.run_check(fetch))
        self.assertEqual([], self.rows())
        os.remove(self.results)
        os.remove(self.m2 + '/a/b/1/b-1.jar')
        self.lastupdated('g/a/1/a-1.jar')
        self.assertEqual({'stopped': 429}, self.run_check(Fake({'g/a/1/a-1.jar': (429, b'')})))
        self.assertEqual([], self.rows())

    def test_urllib_fetch_names_the_client_only(self):
        seen = []

        def urlopen(request, timeout=None):
            seen.append((request.full_url, dict(request.header_items()), timeout))
            raise OSError('no network')

        with unittest.mock.patch.object(urllib.request, 'urlopen', urlopen):
            self.assertEqual((0, b''), vm.urllib_fetch(BASE + 'x'))
        self.assertEqual([(BASE + 'x', {'User-agent': 'tracto-dataset-generation'}, 60)], seen)

    def test_main_exits_3_on_429(self):
        fetch = self.one(answers={'a/b/1/b-1.jar.sha1': (429, b'')})
        with unittest.mock.patch.object(vm, 'urllib_fetch', fetch), unittest.mock.patch('builtins.print'):
            code = vm.main(['check', '--m2', self.m2, '--before', self.before, '--results', self.results,
                            '--per-second', '1000'])
        self.assertEqual(3, code)

    def test_a_candidate_that_vanished_is_gone(self):
        self.snapshot_empty()
        with unittest.mock.patch.object(vm, 'scan', lambda m2, before: (['a/b/1/b-1.jar'], {})):
            self.assertEqual({'gone': 1}, self.run_check(Fake({})))
            self.assertEqual([['a/b/1/b-1.jar', '-', '-', 'gone']], self.rows())
            self.assertEqual({'gone': 1}, self.run_check(Fake({})))
            self.assertEqual(1, len(self.rows()))

    def test_the_results_file_is_robust(self):
        self.snapshot_empty()
        os.makedirs(self.m2, exist_ok=True)
        write(self.results, b'')  # empty: fresh
        self.run_check(Fake({}))
        self.assertEqual([], self.rows())  # the header is there at once
        write(self.results, (HEADER_ROW + '\na\t1\t2\tsame\nb\t1\t2\tsa').encode())  # a cut write
        self.assertEqual({'same': 1}, self.run_check(Fake({})))
        with open(self.results) as f:
            self.assertEqual(HEADER_ROW + '\na\t1\t2\tsame\n', f.read())
        write(self.results, (HEADER_ROW + '\na\t1\t2\tsame\nb\t1\t2\tmaybe\n').encode())
        with self.assertRaisesRegex(ValueError, 'results.tsv:3'):
            self.run_check(Fake({}))


if __name__ == '__main__':
    unittest.main()
