#!/usr/bin/env python3
"""Tests of walk_git.py (offline, fixture repositories fetched through file://):
../../.venv/bin/python -m unittest tools/gen/test_walk_git.py"""
import collections
import os
import random
import shutil
import subprocess
import sys
import tempfile
import unittest
import warnings
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import walk_git as wg  # noqa: E402

# The user's git configuration (signing, hooks, ...) left out of the fixtures.
GIT_ENV = dict(os.environ, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM='1')

A = '@Test void a() { int x = make(); int y = next(x); assertEquals(1, x + y); }'
A2 = A.replace('void a()', 'void a2()')
B = A.replace('void a()', 'void b()').replace('assertEquals(1', 'assertEquals(2')
C = '@Test void c() { assertThrows(IllegalStateException.class, Service::stop); }'
D = '@Test void d() { String text = render("<p>"); assertNotNull(text); assertFalse(text.isEmpty()); }'
G = '@Test void g() { int[] values = {3, 4, 5}; assertEquals(12, values[0] + values[1] + values[2]); }'
G2 = G.replace('{3, 4, 5}', '{3, 4, 6}').replace('(12,', '(13,')
# w: over several lines, renamed w2 (its other lines keep their dates)
W = ('@Test\n    void w() {\n        List<String> names = List.of("x", "y");\n'
     '        assertEquals(2, names.size());\n    }')
W2 = W.replace('void w()', 'void w2()')
E = '@Test void e() { assertEquals(4, 2 + 2); }'
# f: the prefix and the first assertion of a (local names aside), then a new assertion
F = '@Test void f() { int p = make(); int q = next(p); assertEquals(1, p + q); assertTrue(p > 0); }'
# h: the prefix and the only assertion of a, then a statement
H = '@Test void h() { int p = make(); int q = next(p); assertEquals(1, p + q); log(q); }'
# s: the assertion of a after another prefix
S = '@Test void s() { int x = make(); assertTrue(x > 0); int y = next(x); assertEquals(1, x + y); }'
T = '@Test void t() { assertTrue(ready()); }'


def java(cls, *methods, extra=''):
    return ('package p;\n\nimport org.junit.jupiter.api.Test;\n\nclass %s {\n%s%s}\n'
            % (cls, ''.join('    %s\n' % m for m in methods), extra))


def git(cwd, *args, env=None, input=None):
    return subprocess.run(['git', *args], cwd=cwd, env=env or GIT_ENV, check=True, capture_output=True,
                          input=input).stdout.decode().strip()


class Fixture:
    """A repository whose commits have the given dates (ISO, UTC)."""

    def __init__(self, path):
        self.path = path
        self.commits = {}
        os.makedirs(path)
        git(path, 'init', '-q')
        git(path, 'config', 'uploadpack.allowReachableSHA1InWant', 'true')

    def commit(self, label, date, files, author_date=None):
        for rel, text in files.items():
            full = os.path.join(self.path, rel)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, 'w') as f:
                f.write(text)
        git(self.path, 'add', '-A')
        env = dict(GIT_ENV, GIT_AUTHOR_DATE=author_date or date, GIT_COMMITTER_DATE=date)
        git(self.path, '-c', 'user.name=t', '-c', 'user.email=t@t', 'commit', '-q', '-m', label, env=env)
        self.commits[label] = git(self.path, 'rev-parse', 'HEAD')
        return self.commits[label]

    @property
    def url(self):
        return 'file://' + self.path


FOO = 'src/test/java/p/FooTest.java'
BAR = 'src/test/java/p/BarTest.java'
BAZ = 'src/test/java/p/BazTest.java'


def history(root):
    """FooTest{a, d, g, w} before T; then b and c added, a renamed a2 and w w2, g changed on its only line, d moved."""
    f = Fixture(os.path.join(root, 'history'))
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A, D, G, W), 'README.md': 'x\n'})
    # 30 s after T: the first commit after T, not the base
    f.commit('readme', '2026-03-02T00:00:30Z', {'README.md': 'y\n'})
    f.commit('new', '2026-03-05T00:00:00Z', {
        FOO: java('FooTest', A, D, G, B, W), BAR: java('BarTest', C),
        'src/main/java/p/Checks.java': java('Checks', '@Test void m() { assertTrue(ok()); }'),
        'src/test/java/p/FooSTARSplitTest.java': java('FooSTARSplitTest', '@Test void z() { assertTrue(ok()); }')})
    f.commit('rename', '2026-03-10T00:00:00Z', {FOO: java('FooTest', A2, D, G2, B, W2)})
    f.commit('move', '2026-04-01T00:00:00Z', {FOO: java('FooTest', A2, G2, B, W2), BAZ: java('BazTest', D)})
    return f


def copies(root):
    """FooTest{a} before T; e authored before T and committed after it; f, h, s copying parts of a; a broken file."""
    f = Fixture(os.path.join(root, 'copies'))
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A)})
    f.commit('rebased', '2026-03-06T00:00:00Z', {FOO: java('FooTest', A, E)}, author_date='2026-02-20T00:00:00Z')
    f.commit('copies', '2026-03-07T00:00:00Z', {
        FOO: java('FooTest', A, E, F, H, S),
        'src/test/java/p/BrokenTest.java': java('BrokenTest', T, extra='    void broken( { }\n')})
    return f


def clock(root):
    """A branch merged after T whose commit is authored after T but committed before it (a wrong clock)."""
    f = Fixture(os.path.join(root, 'clock'))
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A)})
    git(f.path, 'checkout', '-q', '-b', 'side')
    f.commit('side', '2026-02-28T00:00:00Z', {BAR: java('BarTest', C)}, author_date='2026-03-07T00:00:00Z')
    git(f.path, 'checkout', '-q', '-')
    f.commit('main', '2026-03-05T00:00:00Z', {FOO: java('FooTest', A, B)})
    env = dict(GIT_ENV, GIT_AUTHOR_DATE='2026-03-08T00:00:00Z', GIT_COMMITTER_DATE='2026-03-08T00:00:00Z')
    git(f.path, '-c', 'user.name=t', '-c', 'user.email=t@t', 'merge', '-q', '--no-ff', '-m', 'merge', 'side', env=env)
    f.commits['merge'] = git(f.path, 'rev-parse', 'HEAD')
    return f


# m: several statements, moved to a new file after T with one assertion literal edited
M = ('@Test\n    void m() {\n        List<String> names = List.of("alpha", "beta", "gamma");\n'
     '        String joined = String.join(",", names);\n        assertEquals("alpha,beta,gamma", joined);\n'
     '        assertNotEquals(4, names.size());\n    }')


def moved(root):
    """FooTest{a, m} before T; m moved to MovedTest after T, one assertion literal edited."""
    f = Fixture(os.path.join(root, 'moved'))
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A, M)})
    f.commit('moved', '2026-03-08T00:00:00Z', {
        FOO: java('FooTest', A), 'src/test/java/p/MovedTest.java': java('MovedTest', M.replace('(4,', '(5,'))})
    return f


def after(root, name, first_author_date=None):
    """A history that starts after T: FooTest{a} and BarTest{c}, then b."""
    f = Fixture(os.path.join(root, name))
    f.commit('first', '2026-03-20T00:00:00Z', {FOO: java('FooTest', A), BAR: java('BarTest', C)},
             author_date=first_author_date)
    f.commit('second', '2026-03-21T00:00:00Z', {FOO: java('FooTest', A, B)})
    return f


def fetch(*args, **kwargs):
    """wg.fetch; run_process reaps its processes with os.wait4, which subprocess then reports as still running."""
    with warnings.catch_warnings():
        warnings.filterwarnings('ignore', r'subprocess \d+ is still running', ResourceWarning)
        return wg.fetch(*args, **kwargs)


def short(targets):
    return {(t.cls.split('.')[-1], t.name) for t in targets}


class MineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = tempfile.mkdtemp()
        cls.log = os.path.join(cls.root, 'fetch.log')
        cls.fixtures, cls.clones, cls.mined, cls.logs = {}, {}, {}, {}
        for fixture, head in ((history(cls.root), 'move'), (copies(cls.root), 'copies'), (clock(cls.root), 'merge'),
                              (moved(cls.root), 'moved'),
                              (after(cls.root, 'after'), 'second'),
                              (after(cls.root, 'imported', first_author_date='2026-02-15T00:00:00Z'), 'second')):
            name = os.path.basename(fixture.path)
            clone = os.path.join(cls.root, 'clones', name)
            commit = fixture.commits[head]
            cls.logs[name] = os.path.join(cls.root, name + '.log')
            assert fetch('x/' + name, commit, clone, cls.logs[name], url=fixture.url), name
            cls.fixtures[name], cls.clones[name] = fixture, clone
            cls.mined[name] = wg.mine(clone, commit)

    @classmethod
    def tearDownClass(cls):
        shutil.rmtree(cls.root)

    def targets(self, name):
        return {t.name: t for t in self.mined[name].targets}

    def test_only_methods_new_by_name_and_body(self):
        mined = self.mined['history']
        self.assertEqual({('FooTest', 'b'), ('BarTest', 'c')}, short(mined.targets))
        self.assertEqual(0, mined.old_lines)

    def test_target_fields(self):
        c, b = self.mined['history'].targets  # sorted by file
        self.assertEqual((FOO, 'p.FooTest', 'b', 1, 'jupiter', 8, 8, 0, 0), (
            b.file, b.cls, b.name, b.oracles, b.junit, b.start_line, b.end_line, b.duplicates, b.oracles_seen))
        self.assertEqual((BAR, 'p.BarTest', 'c', 1, 'jupiter', 6, 6), (
            c.file, c.cls, c.name, c.oracles, c.junit, c.start_line, c.end_line))

    def test_base_is_the_last_commit_before_the_cutoff(self):
        fixture = self.fixtures['history']
        self.assertEqual(fixture.commits['base'], self.mined['history'].base)
        self.assertEqual(fixture.commits['base'], wg.base_commit(self.clones['history'], fixture.commits['move']))
        self.assertEqual(fixture.commits['move'], git(self.clones['history'], 'rev-parse', 'HEAD'))

    def test_history_after_the_cutoff_only_has_no_base(self):
        mined = self.mined['after']
        self.assertIsNone(mined.base)
        self.assertEqual({('FooTest', 'a'), ('FooTest', 'b'), ('BarTest', 'c')}, short(mined.targets))
        self.assertEqual(0, mined.old_lines)
        self.assertTrue(all(t.duplicates == 0 and t.oracles_seen == 0 for t in mined.targets))

    def test_history_after_the_cutoff_keeps_the_author_dates(self):
        # the first commit authored before T (an imported project): its methods are not targets
        mined = self.mined['imported']
        self.assertIsNone(mined.base)
        self.assertEqual({('FooTest', 'b')}, short(mined.targets))
        self.assertEqual(2, mined.old_lines)

    def test_a_line_authored_before_the_cutoff_drops_the_method(self):
        mined = self.mined['copies']
        self.assertNotIn('e', self.targets('copies'))
        self.assertEqual(1, mined.old_lines)

    def test_a_line_committed_before_the_cutoff_drops_the_method(self):
        mined = self.mined['clock']
        self.assertEqual(self.fixtures['clock'].commits['base'], mined.base)
        self.assertEqual({('FooTest', 'b')}, short(mined.targets))
        self.assertEqual(1, mined.old_lines)

    def test_a_test_moved_to_another_file_and_edited_is_not_a_target(self):
        # its unchanged lines come from the commit before T (git blame -M -C -C)
        mined = self.mined['moved']
        self.assertEqual([], mined.targets)
        self.assertEqual(1, mined.old_lines)

    def test_copied_prefix_and_oracle_is_a_duplicate(self):
        targets = self.targets('copies')
        self.assertEqual((1, 1, 0), (targets['f'].oracles, targets['f'].duplicates, targets['f'].oracles_seen))
        self.assertNotIn('h', targets)
        # the assertion of a after another prefix: counted, and recorded as seen
        self.assertEqual((2, 0, 1), (targets['s'].oracles, targets['s'].duplicates, targets['s'].oracles_seen))

    def test_a_file_with_a_syntax_error_counts_and_its_methods_are_used(self):
        self.assertEqual(1, self.mined['copies'].parse_errors)
        self.assertIn('t', self.targets('copies'))
        self.assertEqual(0, self.mined['history'].parse_errors)

    def test_a_file_that_cannot_be_read_counts_as_a_parse_error(self):
        original = wg.walk_java.test_methods

        def failing(source):
            if b'class BarTest' in source:
                raise RuntimeError('internal failure')
            return original(source)

        fixture = self.fixtures['history']
        with mock.patch.object(wg.walk_java, 'test_methods', side_effect=failing):
            mined = wg.mine(self.clones['history'], fixture.commits['move'])
        self.assertEqual({('FooTest', 'b')}, short(mined.targets))
        self.assertEqual(1, mined.parse_errors)

    def test_similarity_to_the_tests_before_the_cutoff(self):
        targets = self.targets('history')
        self.assertGreater(targets['b'].similarity, 0.9)
        self.assertEqual('p.FooTest#a', targets['b'].most_similar)
        self.assertLess(targets['c'].similarity, 0.3)
        for t in self.mined['after'].targets:
            self.assertEqual((0.0, ''), (t.similarity, t.most_similar))

    def test_test_files_only_under_src_test(self):
        self.assertNotIn('m', self.targets('history'))
        self.assertEqual(3, self.mined['history'].test_files)

    def test_generated_star_files_ignored(self):
        self.assertNotIn('z', self.targets('history'))

    def test_targets_sorted_and_mining_repeatable(self):
        fixture = self.fixtures['history']
        again = wg.mine(self.clones['history'], fixture.commits['move'])
        self.assertEqual(self.mined['history'], again)
        keys = [(t.file, t.start_line) for t in self.mined['copies'].targets]
        self.assertEqual(sorted(keys), keys)

    def test_deepened_only_as_needed(self):
        def deepened(name):
            with open(self.logs[name]) as f:
                return f.read().count('--deepen=1')

        # the parents of the first commits after T; a branch merged after T cut where it meets the base: two
        # generations; a history that starts after T: none (it would be cut after its last commit)
        self.assertEqual((1, 2, 0, 0),
                         (deepened('history'), deepened('clock'), deepened('after'), deepened('imported')))

    def test_unknown_commit_is_not_fetched(self):
        dest = os.path.join(self.root, 'unknown')
        self.assertFalse(fetch('x/y', '0' * 40, dest, self.log, url=self.fixtures['history'].url))

    def test_a_history_cut_after_the_cutoff_is_not_used(self):
        # a shallow commit dated after T: git blame would give it the lines written before it. The branch merged in
        # the clock fixture is cut where it meets the base: two generations more are needed.
        fixture = self.fixtures['clock']
        dest = os.path.join(self.root, 'one-deepen')
        with mock.patch.object(wg, 'DEEPEN_LIMIT', 1):
            self.assertFalse(fetch('x/y', fixture.commits['merge'], dest, self.log, url=fixture.url))
        with open(self.log) as f:
            self.assertIn('history cut after the cutoff at ' + fixture.commits['main'], f.read())
        commit = self.fixtures['history'].commits['move']
        clone = os.path.join(self.root, 'cut')
        git(self.root, 'init', '-q', clone)
        git(clone, 'fetch', '-q', '--no-tags', '--shallow-since=2026-03-06T00:00:00Z', self.fixtures['history'].url,
            commit)
        with self.assertRaises(ValueError):
            wg.base_commit(clone, commit)
        with self.assertRaises(ValueError):
            wg.mine(clone, commit)


class NearestTest(unittest.TestCase):
    def brute_force(self, base, tokens):
        best, label = 0.0, ''
        for i, (name, other) in enumerate(base):
            a, b = collections.Counter(tokens), collections.Counter(other)
            common = sum((a & b).values())
            value = common / (len(tokens) + len(other) - common)
            if i == 0 or value > best:
                best, label = value, name
        return best, label

    def test_pruned_search_finds_the_largest_similarity_and_the_first_tie(self):
        rng = random.Random(7)
        base = [('m%d' % i, tuple(rng.choice('abcde') for _ in range(rng.randint(1, 30)))) for i in range(300)]
        nearest = wg._Nearest(base)
        for _ in range(200):
            tokens = tuple(rng.choice('abcdef') for _ in range(rng.randint(1, 40)))
            self.assertEqual(self.brute_force(base, tokens), nearest.best(tokens))

    def test_no_base_methods(self):
        self.assertEqual((0.0, ''), wg._Nearest([]).best(('a',)))


if __name__ == '__main__':
    unittest.main()
