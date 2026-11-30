#!/usr/bin/env python3
"""Tests of walk_build.py (offline, Maven mocked, surefire reports written as fixtures):
../../.venv/bin/python -m unittest tools/gen/test_walk_build.py"""
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import walk_build as wb  # noqa: E402
import walk_git as wg  # noqa: E402


def pom(properties='', plugin=''):
    return ('<project xmlns="http://maven.apache.org/POM/4.0.0"><properties>' + properties + '</properties>'
            '<build><plugins>' + plugin + '</plugins></build></project>')


def report(cls, cases):
    """cases: (name, status) with status '' (passed), 'failure', 'error' or 'skipped'; classname may be (cls, name)."""
    body = ''
    for name, status in cases:
        classname = cls
        if isinstance(name, tuple):
            classname, name = name
        inner = '<%s/>' % status if status else ''
        body += '<testcase name="%s" classname="%s">%s</testcase>' % (name, classname, inner)
    return '<?xml version="1.0"?><testsuite name="%s">%s</testsuite>' % (cls, body)


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w') as f:
        f.write(text)


def target(cls, name):
    return wg.Target(file='', cls=cls, name=name, junit='junit4', start_line=1, end_line=2, oracles=1, old_lines=0,
                     duplicate_oracles=[], seen_oracles=[], similarity=0.0, most_similar='')


def run_ok(exit_code=0, timeout=False):
    return {'exit': exit_code, 'timeout': timeout, 'wall_s': 1.0, 'cpu_s': 1.0, 'max_rss_mb': 1}


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.repo = self.dir.name

    def test_declared_version(self):
        d = wb.declared_java_version
        self.assertEqual(17, d(pom('<maven.compiler.release>17</maven.compiler.release>')))
        self.assertEqual(8, d(pom('<maven.compiler.source>1.8</maven.compiler.source>')))
        self.assertEqual(21, d(pom('<java.version>21</java.version>'
                                   '<maven.compiler.release>${java.version}</maven.compiler.release>')))
        plugin = ('<plugin><artifactId>maven-compiler-plugin</artifactId>'
                  '<configuration><release>25</release></configuration></plugin>')
        self.assertEqual(25, d(pom(plugin=plugin)))
        self.assertEqual(11, d(pom('<maven.compiler.release>11</maven.compiler.release>'
                                   '<maven.compiler.source>8</maven.compiler.source>', plugin)))
        self.assertIsNone(d(pom()))
        self.assertIsNone(d('<project/>'))

    def test_jdk_order(self):
        self.assertEqual([17, 21, 25, 26, 27, 11, 8], wb.jdk_order(17))
        self.assertEqual([21, 17, 11, 8, 25, 26, 27], wb.jdk_order(None))
        self.assertEqual([25, 26, 27, 21, 17, 11, 8], wb.jdk_order(24))

    def test_reports_of_every_module(self):
        write(self.repo + '/core/target/surefire-reports/TEST-c.ATest.xml', report('c.ATest', [('a', '')]))
        write(self.repo + '/api/target/surefire-reports/TEST-c.BTest.xml', report('c.BTest', [('b', 'error')]))
        write(self.repo + '/api/target/other/TEST-c.CTest.xml', report('c.CTest', [('c', '')]))
        self.assertEqual({('c.ATest', 'a'): True, ('c.BTest', 'b'): False}, wb.surefire_results(self.repo))

    def test_parameterized_runs_match_their_method(self):
        write(self.repo + '/target/surefire-reports/TEST-c.FooTest.xml', report('c.FooTest', [
            ('m(String)[1]', ''), ('m(String)[2]', 'failure'), ('n()[1]', ''), (('p', '[1] a, b'), '')]))
        self.assertEqual({('c.FooTest', 'm'): False, ('c.FooTest', 'n'): True}, wb.surefire_results(self.repo))

    def test_skipped_is_not_passed(self):
        write(self.repo + '/target/surefire-reports/TEST-c.FooTest.xml', report('c.FooTest', [('a', 'skipped')]))
        self.assertEqual({('c.FooTest', 'a'): False}, wb.surefire_results(self.repo))

    def test_next_jdk_after_a_failed_or_timed_out_build(self):
        write(self.repo + '/pom.xml', pom('<maven.compiler.release>17</maven.compiler.release>'))
        runs = []
        reports = self.repo + '/target/surefire-reports/TEST-c.FooTest.xml'
        write(reports, report('c.FooTest', [('a', '')]))  # stale

        def fake(command, log_path, cwd, timeout, job=None, env=None):
            runs.append((command, env))
            if 'install' in command:
                return run_ok(1, True) if len(runs) == 1 else run_ok()
            self.assertFalse(os.path.exists(reports))  # stale report deleted before the tests
            write(reports, report('c.FooTest', [('a', 'failure'), ('b', '')]))
            return run_ok(1)

        with mock.patch.object(wb, 'run_process', fake):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'a'), target('c.FooTest', 'b'),
                                                target('c.FooTest', 'z')], self.dir.name + '/log')
        self.assertEqual(21, out['jdk'])
        self.assertEqual(3, len(runs))
        self.assertEqual([17, 21], [a['jdk'] for a in out['attempts']])
        self.assertTrue(out['attempts'][0]['build']['timeout'])
        self.assertEqual({('c.FooTest', 'a'): False, ('c.FooTest', 'b'): True, ('c.FooTest', 'z'): False},
                         out['results'])

    def test_no_jdk_builds(self):
        with mock.patch.object(wb, 'run_process', lambda *a, **k: run_ok(1)):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'a')], self.dir.name + '/log')
        self.assertIsNone(out['jdk'])
        self.assertEqual(7, len(out['attempts']))
        self.assertEqual({}, out['results'])
        self.assertEqual([], out['bad_reports'])

    def test_bracket_run_goes_to_the_only_missing_target(self):
        reports = self.repo + '/target/surefire-reports/TEST-c.FooTest.xml'

        def fake(command, *a, **k):
            if 'test' in command:
                write(reports, report('c.FooTest', [('n()', ''), ('[1] x, y', ''), ('[2] z', 'failure')]))
            return run_ok()

        with mock.patch.object(wb, 'run_process', fake):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'n'), target('c.FooTest', 'p')],
                                    self.dir.name + '/log')
        self.assertEqual({('c.FooTest', 'n'): True, ('c.FooTest', 'p'): False}, out['results'])

    def test_truncated_report_is_listed(self):
        folder = self.repo + '/core/target/surefire-reports/'

        def fake(command, *a, **k):
            if 'test' in command:
                write(folder + 'TEST-c.FooTest.xml', report('c.FooTest', [('a', '')]))
                write(folder + 'TEST-c.BarTest.xml', report('c.BarTest', [('b', '')])[:-40])
            return run_ok()

        with mock.patch.object(wb, 'run_process', fake):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'a'), target('c.BarTest', 'b')],
                                    self.dir.name + '/log')
        self.assertEqual({('c.FooTest', 'a'): True, ('c.BarTest', 'b'): False}, out['results'])
        self.assertEqual(['core/target/surefire-reports/TEST-c.BarTest.xml'], out['bad_reports'])

    def test_commands(self):
        calls = []

        def fake(command, log_path, cwd, timeout, job=None, env=None):
            calls.append((command, cwd, timeout, env))
            return run_ok()

        targets = [target('c.FooTest', 'b'), target('c.BarTest$Inner', 'd'), target('c.FooTest', 'a')]
        with mock.patch.object(wb, 'run_process', fake):
            out = wb.build_and_test(self.repo, targets, self.dir.name + '/log', timeout=99)
        self.assertEqual(21, out['jdk'])
        flags = wb.RQ2_FLAGS
        self.assertEqual(['mvn', '-B', '-ntp', 'clean', 'install', '-DskipTests'] + flags, calls[0][0])
        self.assertEqual(['mvn', '-B', '-ntp', 'test', '-Dtest=c.BarTest$Inner#d,c.FooTest#a+b',
                          '-Dsurefire.failIfNoSpecifiedTests=false', '-DfailIfNoTests=false'] + flags, calls[1][0])
        for _, cwd, timeout, env in calls:
            self.assertEqual((self.repo, 99), (cwd, timeout))
            home = os.path.expanduser(wb.JDK_HOMES[21])
            self.assertEqual(home, env['JAVA_HOME'])
            self.assertTrue(env['PATH'].startswith(home + '/bin' + os.pathsep))

    def test_check_jdks(self):
        def java(version):
            return lambda command, **k: subprocess.CompletedProcess(command, 0, '', 'openjdk version "%s" 2026\n' % version)

        versions = {8: '1.8.0_482', 11: '11.0.30', 17: '17.0.21.1', 21: '21.0.6', 25: '25.0.5.1', 26: '26.0.2.0',
                    27: '27.0.1.1'}

        def fake(command, **k):
            home = command[0][:-len('/bin/java')]
            major = next(m for m, h in wb.JDK_HOMES.items() if os.path.expanduser(h) == home)
            return java(versions[major])(command, **k)

        with mock.patch.object(wb.os.path, 'isdir', return_value=True), mock.patch.object(wb.subprocess, 'run', fake):
            wb.check_jdks()
            versions[17] = '21.0.6'
            with self.assertRaises(RuntimeError):
                wb.check_jdks()
        with mock.patch.object(wb.os.path, 'isdir', return_value=False):
            with self.assertRaises(RuntimeError):
                wb.check_jdks()


if __name__ == '__main__':
    unittest.main()
