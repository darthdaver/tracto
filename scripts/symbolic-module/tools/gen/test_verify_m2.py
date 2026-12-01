#!/usr/bin/env python3
"""Tests of verify_m2.py (offline): ../../.venv/bin/python -m unittest tools/gen/test_verify_m2.py"""
import hashlib
import os
import sys
import tempfile
import unittest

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

    def run_check(self, fetch, **kwargs):
        return vm.check(self.m2, self.before, self.results, fetch, clock=self.clock, sleep=self.clock.sleep, **kwargs)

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
        before = {'g/a/1/changed.jar': (2, sha(b'c1')), 'g/a/1/same.jar': (1, sha(b's')),
                  'g/a/1/trial.jar': (1, sha(b't')), 'g/a/1/other.jar': (1, sha(b'x'))}
        self.assertEqual(['g/a/1/changed.jar', 'g/a/1/new.jar', 'g/a/1/trial.jar'], vm.candidates(m2, before))

    def test_same_and_different(self):
        write(self.m2 + '/a/b/1/b-1.jar', b'jar')
        write(self.m2 + '/a/b/1/b-1.pom', b'pom')
        remote(self.m2, 'a/b/1', 'b-1.jar>central', 'b-1.pom>central')
        self.snapshot_empty()
        fetch = Fake({'a/b/1/b-1.jar.sha1': (200, sha(b'jar').upper().encode()),
                      'a/b/1/b-1.pom.sha1': (200, sha(b'other').encode())})
        counts = self.run_check(fetch)
        self.assertEqual({'same': 1, 'different': 1}, counts)
        self.assertEqual([['a/b/1/b-1.jar', sha(b'jar'), sha(b'jar'), 'same'],
                          ['a/b/1/b-1.pom', sha(b'pom'), sha(b'other'), 'different']], self.rows())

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
        copy = 'https\\://maven-central-eu.storage-download.googleapis.com/maven2/.error='
        write(f'{self.m2}/{base}/y-1.jar.lastUpdated', ('#NOTE\n@default-central-https\\://x/.lastUpdated=1\n'
                                                       + copy + '\n').encode())
        write(f'{self.m2}/{base}/y-2.jar.lastUpdated', ('#NOTE\n' + copy + '\n').encode())
        write(f'{self.m2}/{base}/y-3.jar.lastUpdated', ('#NOTE\n' + copy + 'Could not transfer\n').encode())
        write(f'{self.m2}/{base}/y-4.jar.lastUpdated', ('#NOTE\n' + copy + '\n').encode())
        write(f'{self.m2}/{base}/y-5.jar.lastUpdated', b'#NOTE\nhttps\\://repo.maven.apache.org/maven2/.error=429\n')
        os.makedirs(self.m2, exist_ok=True)
        write(self.before, b'path\tsize\tsha1\n' + f'{base}/y-4.jar.lastUpdated\t1\t{sha(b"")}\n'.encode())
        self.assertEqual([f'{base}/y-1.jar', f'{base}/y-2.jar'], vm.missing(self.m2, vm.read_inventory(self.before)))
        fetch = Fake({f'{base}/y-1.jar': (200, b'central')})
        counts = self.run_check(fetch)
        self.assertEqual({'missing on the copy, on Central': 1, 'missing on both': 1}, counts)
        self.assertEqual([[f'{base}/y-1.jar', '-', sha(b'central'), 'missing on the copy, on Central'],
                          [f'{base}/y-2.jar', '-', '-', 'missing on both']], self.rows())


if __name__ == '__main__':
    unittest.main()
