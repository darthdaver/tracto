#!/usr/bin/env python3
"""Tests of walk_git.py (offline, fixture repositories fetched through file://):
../../.venv/bin/python -m unittest tools/gen/test_walk_git.py"""
import collections
import contextlib
import io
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
K = '@Test void k() { assertFalse(empty()); }'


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
    """FooTest{a} before T; k at T exactly; e authored before T and committed after it; f, h, s copying parts of a; a
    broken file."""
    f = Fixture(os.path.join(root, 'copies'))
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A)})
    f.commit('at', '2026-03-02T00:00:00Z', {'src/test/java/p/AtTest.java': java('AtTest', K)})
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


def merged(root):
    """A branch committed before T (BarTest{c}) merged on 04-01 above 16 commits after T on the main line (the first
    adds b): git cuts the history at the merge, the commits below it are found one generation per deepening."""
    f = Fixture(os.path.join(root, 'merged'))
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A), 'README.md': 'x\n'})
    git(f.path, 'checkout', '-q', '-b', 'side')
    f.commit('side', '2026-02-20T00:00:00Z', {BAR: java('BarTest', C)})
    git(f.path, 'checkout', '-q', '-')
    f.commit('b', '2026-03-03T00:00:00Z', {FOO: java('FooTest', A, B)})
    for i in range(15):
        f.commit('main%d' % i, '2026-03-%02dT00:00:00Z' % (4 + i), {'README.md': '%d\n' % i})
    env = dict(GIT_ENV, GIT_AUTHOR_DATE='2026-04-01T00:00:00Z', GIT_COMMITTER_DATE='2026-04-01T00:00:00Z')
    git(f.path, '-c', 'user.name=t', '-c', 'user.email=t@t', 'merge', '-q', '--no-ff', '-m', 'merge', 'side', env=env)
    f.commit('tip', '2026-04-02T00:00:00Z', {'README.md': 'tip\n'})
    return f


# r: over several lines
R = ('@Test\n    void r() {\n        int x = make();\n        int y = next(x);\n        assertNotNull(y);\n'
     '        assertEquals(1, x + y);\n    }')


def reformatted(root):
    """FooTest{a, r} before T; on 03-05 reindented (4 -> 2 spaces) and respaced (`x+y`); on 03-10 r renamed r2 and
    one literal edited."""
    f = Fixture(os.path.join(root, 'reformatted'))
    before = java('FooTest', A, R)
    f.commit('base', '2026-02-01T00:00:00Z', {FOO: before})
    after = before.replace('    ', '  ').replace('x + y', 'x+y')
    f.commit('format', '2026-03-05T00:00:00Z', {FOO: after})
    edited = after.replace('void r()', 'void r2()').replace('(1, x+y)', '(2, x+y)')
    f.commit('edit', '2026-03-10T00:00:00Z', {FOO: edited})
    return f


ARCHETYPE = 'archetype/src/main/resources/archetype-resources/src/test/java/'


def resources(root):
    """Java files that are not tests of the repository: inputs of a parser under src/test/resources (one broken on
    purpose) and the templates of a Maven archetype (archetype-resources, not Java until filled in); a test file."""
    f = Fixture(os.path.join(root, 'resources'))
    f.commit('base', '2026-02-01T00:00:00Z', {
        FOO: java('FooTest', K), 'src/test/resources/inputs/Broken.java': 'class Broken { void m( { }\n',
        ARCHETYPE + 'AppTest.java': 'package ${package};\n\nimport org.junit.jupiter.api.Test;\n\nclass AppTest {\n'
                                    '    @Test void app() { assertTrue(${value}); }\n}\n'})
    f.commit('new', '2026-04-01T00:00:00Z', {
        FOO: java('FooTest', K, A), 'core/src/test/resources/inputs/InputTest.java': java('InputTest', C),
        ARCHETYPE + 'NewTest.java': java('NewTest', D)})
    return f


def early(root):
    """The pinned commit is before T (FooTest{a, b} on 02-01); the repository goes on after T."""
    f = Fixture(os.path.join(root, 'early'))
    f.commit('first', '2026-01-15T00:00:00Z', {FOO: java('FooTest', A)})
    f.commit('pinned', '2026-02-01T00:00:00Z', {FOO: java('FooTest', A, B)})
    f.commit('later', '2026-03-05T00:00:00Z', {FOO: java('FooTest', A, B, C)})
    return f


def after(root, name, first_author_date=None):
    """A history that starts after T: FooTest{a} and BarTest{c}, then b."""
    f = Fixture(os.path.join(root, name))
    f.commit('first', '2026-03-20T00:00:00Z', {FOO: java('FooTest', A), BAR: java('BarTest', C)},
             author_date=first_author_date)
    f.commit('second', '2026-03-21T00:00:00Z', {FOO: java('FooTest', A, B)})
    return f


def fetch(*args, pauses=None, **kwargs):
    """wg.fetch without the pauses between its attempts (appended to `pauses` when given); run_process reaps its
    processes with os.wait4, which subprocess then reports as still running."""
    pauses = [] if pauses is None else pauses
    with warnings.catch_warnings(), mock.patch.object(wg, '_pause', side_effect=pauses.append):
        warnings.filterwarnings('ignore', r'subprocess \d+ is still running', ResourceWarning)
        return wg.fetch(*args, **kwargs)


def failing_once(test, kind, then=None):
    """generate.run_process where the first command with an argument starting with `test` fails (kind 'exit') or times
    out (kind 'timeout') without running; `then(command)` called at that moment."""
    original, failed = wg.generate.run_process, []

    def run(command, log_path, *args, **kwargs):
        if not failed and any(a.startswith(test) for a in command):
            failed.append(command)
            if then:
                then(command)
            with open(log_path, 'a') as f:
                f.write('$ %s\nfatal: unable to access the remote: Connection reset by peer\n' % ' '.join(command))
            return {'exit': -9 if kind == 'timeout' else 128, 'timeout': kind == 'timeout', 'wall_s': 1.0,
                    'cpu_s': 0.0, 'max_rss_mb': 0}
        return original(command, log_path, *args, **kwargs)

    return mock.patch.object(wg.generate, 'run_process', side_effect=run)


def short(targets):
    return {(t.cls.split('.')[-1], t.name) for t in targets}


class MineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = tempfile.mkdtemp()
        cls.fixtures, cls.clones, cls.mined, cls.logs = {}, {}, {}, {}
        for fixture, head in ((history(cls.root), 'move'), (copies(cls.root), 'copies'), (clock(cls.root), 'merge'),
                              (moved(cls.root), 'moved'), (merged(cls.root), 'tip'), (early(cls.root), 'pinned'),
                              (reformatted(cls.root), 'edit'), (resources(cls.root), 'new'),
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

    def measures(self, name):
        """name -> (old_lines, oracles, duplicate_oracles, seen_oracles) of the methods returned for a fixture."""
        return {t.name: (t.old_lines, t.oracles, t.duplicate_oracles, t.seen_oracles) for t in self.mined[name].targets}

    def test_only_methods_new_by_name_and_body(self):
        # a renamed (a2, w2), changed on its line (g) or moved (d) test is not returned
        self.assertEqual({('FooTest', 'b'), ('BarTest', 'c')}, short(self.mined['history'].targets))

    def test_target_fields(self):
        c, b = self.mined['history'].targets  # sorted by file
        self.assertEqual((FOO, 'p.FooTest', 'b', 'jupiter', 8, 8, 1, 0, (), ()), (
            b.file, b.cls, b.name, b.junit, b.start_line, b.end_line, b.oracles, b.old_lines, b.duplicate_oracles,
            b.seen_oracles))
        self.assertEqual((BAR, 'p.BarTest', 'c', 'jupiter', 6, 6, 1, 0), (
            c.file, c.cls, c.name, c.junit, c.start_line, c.end_line, c.oracles, c.old_lines))

    def test_base_is_the_last_commit_before_the_cutoff(self):
        fixture = self.fixtures['history']
        self.assertEqual(fixture.commits['base'], self.mined['history'].base)
        self.assertEqual(fixture.commits['base'], wg.base_commit(self.clones['history'], fixture.commits['move']))
        self.assertEqual(fixture.commits['move'], git(self.clones['history'], 'rev-parse', 'HEAD'))

    def test_history_after_the_cutoff_only_has_no_base(self):
        mined = self.mined['after']
        self.assertIsNone(mined.base)
        self.assertEqual({'a': (0, 1, (), ()), 'b': (0, 1, (), ()), 'c': (0, 1, (), ())}, self.measures('after'))

    def test_no_blame_when_the_whole_history_is_after_the_cutoff(self):
        # every commit authored and committed after T: no line can be older, blame is not needed (it is the slow part)
        clone, commit = self.clones['after'], self.fixtures['after'].commits['second']
        with mock.patch.object(wg, '_line_dates', side_effect=AssertionError('blame called')):
            mined = wg.mine(clone, commit)
        self.assertEqual(self.measures('after'), {t.name: (t.old_lines, t.oracles, t.duplicate_oracles,
                                                           t.seen_oracles) for t in mined.targets})

    def test_blame_when_a_commit_is_dated_before_the_cutoff(self):
        clone, commit = self.clones['imported'], self.fixtures['imported'].commits['second']
        with mock.patch.object(wg, '_line_dates', wraps=wg._line_dates) as blame:
            wg.mine(clone, commit)
        self.assertTrue(blame.called)

    def test_history_after_the_cutoff_keeps_the_author_dates(self):
        # the first commit authored before T (an imported project): its lines are old
        self.assertIsNone(self.mined['imported'].base)
        self.assertEqual({'a': (1, 1, (), ()), 'b': (0, 1, (), ()), 'c': (1, 1, (), ())}, self.measures('imported'))

    def test_a_commit_at_the_cutoff_counts_as_after_it(self):
        self.assertEqual((0, 1, (), ()), self.measures('copies')['k'])
        self.assertEqual(self.fixtures['copies'].commits['base'], self.mined['copies'].base)

    def test_a_branch_from_before_the_cutoff_merged_after_many_commits(self):
        mined = self.mined['merged']
        self.assertEqual(self.fixtures['merged'].commits['base'], mined.base)
        # c committed before T on the branch: its line is old
        self.assertEqual({'b': (0, 1, (), ()), 'c': (1, 1, (), ())}, self.measures('merged'))
        with open(self.logs['merged']) as f:
            self.assertNotIn('--unshallow', f.read())

    def test_a_commit_before_the_cutoff_is_its_own_base(self):
        mined = self.mined['early']
        self.assertEqual(self.fixtures['early'].commits['pinned'], mined.base)
        self.assertEqual(([], 1), (mined.targets, mined.test_files))

    def test_a_line_authored_before_the_cutoff_is_counted(self):
        # e: a rebased pull request, authored before T and committed after it
        self.assertEqual((1, 1, (), ()), self.measures('copies')['e'])

    def test_a_line_committed_before_the_cutoff_is_counted(self):
        mined = self.mined['clock']
        self.assertEqual(self.fixtures['clock'].commits['base'], mined.base)
        self.assertEqual({'b': (0, 1, (), ()), 'c': (1, 1, (), ())}, self.measures('clock'))

    def test_a_test_moved_to_another_file_and_edited_keeps_its_old_lines(self):
        # its unchanged lines come from the commit before T (git blame -M -C -C), the edited one does not
        (moved,) = self.mined['moved'].targets
        self.assertEqual(('m', 2, (1,), (1,)), (moved.name, moved.oracles, moved.duplicate_oracles, moved.seen_oracles))
        self.assertTrue(0 < moved.old_lines < moved.end_line - moved.start_line + 1, moved.old_lines)

    def test_a_test_reformatted_after_the_cutoff_keeps_its_old_lines(self):
        # reindented and respaced after T, then renamed and edited: its unchanged lines come from the commit before T
        # (git blame -w), not from the reformatting
        (r2,) = self.mined['reformatted'].targets
        self.assertEqual(('r2', 2), (r2.name, r2.oracles))
        self.assertTrue(0 < r2.old_lines < r2.end_line - r2.start_line + 1, r2.old_lines)

    def test_copied_prefix_and_oracle_is_a_duplicate(self):
        measures = self.measures('copies')
        # f: the first oracle of a (prefix and assertion), then a new one; h: only the copied oracle
        self.assertEqual((0, 2, (1,), (1,)), measures['f'])
        self.assertEqual((0, 1, (1,), (1,)), measures['h'])
        # s: the assertion of a after another prefix: not a copy, seen
        self.assertEqual((0, 2, (), (2,)), measures['s'])

    def test_a_file_with_a_syntax_error_counts_and_its_methods_are_used(self):
        self.assertEqual((1, 0, []), (self.mined['copies'].parse_errors, self.mined['copies'].base_parse_errors,
                                      self.mined['copies'].base_parse_error_files))
        self.assertEqual({'e', 'f', 'h', 's', 'k', 't'}, set(self.targets('copies')))
        self.assertEqual(0, self.mined['history'].parse_errors)

    def mine_failing(self, marker, error):
        """mine on the history fixture with test_methods raising `error` for the sources holding `marker`."""
        original = wg.walk_java.test_methods

        def failing(source):
            if marker in source:
                raise error
            return original(source)

        with mock.patch.object(wg.walk_java, 'test_methods', side_effect=failing):
            return wg.mine(self.clones['history'], self.fixtures['history'].commits['move'])

    def test_a_file_that_cannot_be_read_counts_as_a_parse_error(self):
        mined = self.mine_failing(b'class BarTest', RuntimeError('internal failure'))
        self.assertEqual({('FooTest', 'b')}, short(mined.targets))
        self.assertEqual((1, 0), (mined.parse_errors, mined.base_parse_errors))

    def test_a_base_file_that_cannot_be_read_is_reported_apart(self):
        # FooTest at the base only (a is renamed a2 later): its methods are unknown at the base, so a2, g, w2 and d
        # look new; the file is reported for the caller to refuse its methods
        mined = self.mine_failing(b'void a()', RuntimeError('internal failure'))
        self.assertEqual((0, 1, [FOO]), (mined.parse_errors, mined.base_parse_errors, mined.base_parse_error_files))
        self.assertEqual({'a2', 'b', 'c', 'd', 'g', 'w2'}, {t.name for t in mined.targets})

    def test_memory_and_recursion_errors_are_not_counted(self):
        for error in (RecursionError(), MemoryError()):
            with self.assertRaises(type(error)):
                self.mine_failing(b'class BarTest', error)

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

    def test_resources_and_archetype_templates_are_not_test_files(self):
        mined = self.mined['resources']
        self.assertEqual({('FooTest', 'a')}, short(mined.targets))
        self.assertEqual((1, 0, 0, []), (mined.test_files, mined.parse_errors, mined.base_parse_errors,
                                         mined.base_parse_error_files))

    def test_generated_star_files_ignored(self):
        self.assertNotIn('z', self.targets('history'))

    def test_a_slow_mining_is_logged_with_its_date(self):
        output = io.StringIO()
        with mock.patch.object(wg, 'SLOW_SECONDS', -1), contextlib.redirect_stdout(output):
            wg.mine(self.clones['history'], self.fixtures['history'].commits['move'])
        self.assertRegex(output.getvalue(), r'^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d walk_git: .* mined in ')

    def test_targets_sorted_and_mining_repeatable(self):
        fixture = self.fixtures['history']
        again = wg.mine(self.clones['history'], fixture.commits['move'])
        self.assertEqual(self.mined['history'], again)
        keys = [(t.file, t.start_line) for t in self.mined['copies'].targets]
        self.assertEqual(sorted(keys), keys)

    def test_deepened_only_as_needed(self):
        def deepened(name):
            with open(self.logs[name]) as f:
                return f.read().count('--deepen=')

        # the parents of the first commits after T: one round; 16 commits after T hidden below a merge: 1 + 2 + 4 + 8
        # + 16 generations; a history that starts after T or a commit before T: none (a complete history would be
        # cut after its last commit)
        self.assertEqual((1, 5, 0, 0, 0), (deepened('history'), deepened('merged'), deepened('after'),
                                           deepened('imported'), deepened('early')))

    def test_fetch_without_maintenance(self):
        # git's background `maintenance run --auto --detach` (a repack) rewrote the shallow file while the next
        # --deepen fetch ran: every git command of the fetch carries -c maintenance.auto=false right after `git`
        fixture, commit = self.fixtures['history'], self.fixtures['history'].commits['move']
        dest, log, commands = os.path.join(self.root, 'quiet'), os.path.join(self.root, 'quiet.log'), []
        original = wg.generate.run_process

        def record(command, *args, **kwargs):
            commands.append(command)
            return original(command, *args, **kwargs)

        with mock.patch.object(wg.generate, 'run_process', side_effect=record):
            self.assertTrue(fetch('x/y', commit, dest, log, url=fixture.url))
        self.assertTrue(any('--deepen=1' in c for c in commands))
        for command in commands:
            self.assertEqual(['git', '-c', 'maintenance.auto=false'], command[:3], command)

    def test_unknown_commit_is_not_fetched(self):
        # both fetches fail: a network failure or a commit the server does not have; three attempts, a new folder each
        dest, log, pauses = os.path.join(self.root, 'unknown'), os.path.join(self.root, 'unknown.log'), []
        self.assertFalse(fetch('x/y', '0' * 40, dest, log, url=self.fixtures['history'].url, pauses=pauses))
        self.assertEqual([30, 120], pauses)
        with open(log) as f:
            lines = f.read().splitlines()
        self.assertEqual(3, lines.count('$ git -c maintenance.auto=false init -q'))
        self.assertEqual(3, sum('the --shallow-since fetch and the --depth=1 fetch of %s failed' % ('0' * 40) in line
                                for line in lines))
        self.assertEqual('not fetched: a git command on the network failed in each of the 3 attempts', lines[-1])

    def test_a_network_failure_is_retried_in_a_new_folder(self):
        fixture, commit = self.fixtures['history'], self.fixtures['history'].commits['move']
        dest, log, pauses = os.path.join(self.root, 'retried'), os.path.join(self.root, 'retried.log'), []
        marker = os.path.join(dest, 'left-by-the-first-attempt')

        def leave_a_file(command):
            open(marker, 'w').close()

        with failing_once('--deepen=', 'timeout', leave_a_file):
            self.assertTrue(fetch('x/y', commit, dest, log, url=fixture.url, pauses=pauses))
        self.assertEqual([30], pauses)
        self.assertFalse(os.path.exists(marker))
        with open(log) as f:
            text = f.read()
        self.assertEqual(2, text.splitlines().count('$ git -c maintenance.auto=false init -q'))
        self.assertIn('attempt 1 failed: git fetch --no-tags --deepen=1 origin %s timed out' % commit, text)
        self.assertIn('Connection reset by peer', text)  # the output of every attempt kept
        self.assertEqual(self.mined['history'], wg.mine(dest, commit))

    def test_a_failed_shallow_fetch_of_a_commit_after_the_cutoff_is_retried(self):
        # the --depth=1 fallback fetches the commit: dated after T, the first fetch did not fail for a commit before T
        fixture, commit = self.fixtures['history'], self.fixtures['history'].commits['move']
        dest, log, pauses = os.path.join(self.root, 'shallow'), os.path.join(self.root, 'shallow.log'), []
        with failing_once('--shallow-since=', 'exit'):
            self.assertTrue(fetch('x/y', commit, dest, log, url=fixture.url, pauses=pauses))
        self.assertEqual([30], pauses)
        with open(log) as f:
            text = f.read()
        self.assertIn('attempt 1 failed: the --shallow-since fetch failed although %s alone is dated '
                      '2026-04-01T00:00:00+00:00, after the cutoff' % commit, text)
        self.assertEqual(self.mined['history'], wg.mine(dest, commit))

    def test_the_whole_history_when_deepening_is_not_enough(self):
        # the merged fixture needs five rounds; one allowed: the whole history is fetched
        fixture = self.fixtures['merged']
        dest = os.path.join(self.root, 'unshallow')
        log = os.path.join(self.root, 'unshallow.log')
        with mock.patch.object(wg, 'DEEPEN_LIMIT', 1):
            self.assertTrue(fetch('x/y', fixture.commits['tip'], dest, log, url=fixture.url))
        with open(log) as f:
            self.assertIn('--unshallow', f.read())
        self.assertEqual(self.mined['merged'], wg.mine(dest, fixture.commits['tip']))

    def test_a_history_cut_after_the_cutoff_is_not_used(self):
        # a shallow commit dated after T: git blame would give it the lines written before it. No deepening and an
        # --unshallow that does nothing: refused
        fixture = self.fixtures['clock']
        original = wg.generate.run_process

        def no_unshallow(command, *args, **kwargs):
            return {'exit': 0, 'timeout': False} if '--unshallow' in command else original(command, *args, **kwargs)

        dest = os.path.join(self.root, 'still-cut')
        log = os.path.join(self.root, 'still-cut.log')
        pauses = []
        with mock.patch.object(wg, 'DEEPEN_LIMIT', 0), \
                mock.patch.object(wg.generate, 'run_process', side_effect=no_unshallow):
            self.assertFalse(fetch('x/y', fixture.commits['merge'], dest, log, url=fixture.url, pauses=pauses))
        self.assertEqual([], pauses)  # not a network failure: not tried again
        with open(log) as f:
            self.assertIn('history cut after the cutoff at ', f.read().splitlines()[-1])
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
