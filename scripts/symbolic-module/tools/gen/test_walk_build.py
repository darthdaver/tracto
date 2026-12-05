#!/usr/bin/env python3
"""Tests of walk_build.py (offline, Maven mocked, surefire reports written as fixtures):
../../.venv/bin/python -m unittest tools/gen/test_walk_build.py"""
import os
import re
import shutil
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


MVN = '/opt/maven/bin/mvn'  # the Maven pinned by the tests
# `mvn -v` of each JDK
JAVA_VERSIONS = {8: '1.8.0_482', 11: '11.0.30', 17: '17.0.21.1', 21: '21.0.6', 25: '25.0.5.1', 26: '26.0.2.0',
                 27: '27.0.1.1'}


def maven_version(java_version, home):
    return ('Apache Maven 3.9.4 (dfbb324ad4a7c8fb0bf182e6d91b0ae20e3d2dd9)\nMaven home: /opt/maven\n'
            'Java version: %s, vendor: Amazon.com Inc., runtime: %s\nDefault locale: en_US\n' % (java_version, home))


class BuildTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.repo = self.dir.name
        pinned = mock.patch.object(wb, '_MVN', MVN)
        pinned.start()
        self.addCleanup(pinned.stop)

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

    def test_multi_module(self):
        pom_path = self.repo + '/pom.xml'
        self.assertIsNone(wb.multi_module(self.repo))  # no pom
        for text, expected in (('<project><modules><module>core</module></modules></project>', True),
                               ('<project xmlns="http://maven.apache.org/POM/4.0.0"><modules>\n  <module>a</module>'
                                '\n</modules></project>', True),
                               ('<project><modules/></project>', False),
                               ('<project><modules><module> </module></modules></project>', False),
                               ('<project><profiles><profile><modules><module>x</module></modules></profile>'
                                '</profiles></project>', False),  # only the modules built by default
                               (pom(), False),
                               ('<project><modules>', None)):  # does not parse
            write(pom_path, text)
            self.assertEqual(expected, wb.multi_module(self.repo), text)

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
        self.assertEqual(2, out['reported'])  # z has no run

    def test_no_jdk_builds(self):
        with mock.patch.object(wb, 'run_process', lambda *a, **k: run_ok(1)):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'a')], self.dir.name + '/log')
        self.assertIsNone(out['jdk'])
        self.assertEqual(7, len(out['attempts']))
        self.assertEqual({}, out['results'])
        self.assertIsNone(out['reported'])
        self.assertEqual([], out['bad_reports'])

    def test_network_failures_of_a_build(self):
        # the part of the build log written by each attempt (the earlier ones aside)
        outputs = ['[ERROR] Could not transfer artifact a:b:pom:1.0 from/to central (https://repo.maven.apache.org)',
                   '[ERROR] COMPILATION ERROR : cannot find symbol',
                   '[ERROR] Failed to execute goal on project x: Could not resolve dependencies for project a:x:jar:1',
                   'Caused by: java.net.SocketException: Connection reset',
                   'Caused by: org.apache.http.conn.ConnectTimeoutException: Connect to central failed: '
                   'connect timed out',
                   'Caused by: java.net.UnknownHostException: repo.maven.apache.org',
                   '[ERROR] Failed to execute goal maven-enforcer-plugin']
        log = self.dir.name + '/build.log'

        def fake(command, log_path, cwd, timeout, job=None, env=None):
            self.assertEqual(log, log_path)
            with open(log_path, 'a') as f:
                f.write('$ %s\n[INFO] Scanning for projects...\n%s\n' % (' '.join(command), outputs.pop(0)))
            return run_ok(1)

        with mock.patch.object(wb, 'run_process', fake):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'a')], log)
        self.assertEqual([21, 17, 11, 8, 25, 26, 27], [a['jdk'] for a in out['attempts']])
        self.assertEqual([True, False, False, True, True, True, False], [a['network'] for a in out['attempts']])
        # a build that leaves no log is not a network failure
        with mock.patch.object(wb, 'run_process', lambda *a, **k: run_ok(1)):
            out = wb.build_and_test(self.repo, [target('c.FooTest', 'a')], self.dir.name + '/none.log')
        self.assertEqual([False] * 7, [a['network'] for a in out['attempts']])

    def test_network_messages(self):
        # Maven Central's rate limit (429) on a plugin's metadata shows as "Plugin not found": a network failure, to be
        # tried again; a not-found (Central was asked too) is a real absence
        network = ['[WARNING] Could not transfer metadata io.quarkus.platform:quarkus-maven-plugin/maven-metadata.xml '
                   'from/to central (https://repo.maven.apache.org/maven2): status code: 429, reason phrase: Too Many '
                   'Requests (429)\n[ERROR] Unresolveable build extension: Plugin not found in any plugin repository',
                   '[ERROR] Non-resolvable parent POM: status code: 429, reason phrase: Too Many Requests (429)',
                   '[ERROR] ... from/to central (https://repo.maven.apache.org/maven2): status code: 503, reason '
                   'phrase: Service Unavailable (503)',
                   '[ERROR] Could not transfer artifact g:a:pom:1 from/to central (https://repo.maven.apache.org/maven2): '
                   'status code: 429, reason phrase: Too Many Requests (429)',
                   '[ERROR] Could not transfer artifact g:a:pom:1 from/to google-central '
                   '(https://maven-central-eu.storage-download.googleapis.com/maven2/): status code: 429, reason '
                   'phrase: Too Many Requests (429)']
        other = ['[ERROR] Could not find artifact com.example:absent:jar:9.9 in google-central '
                 '(https://maven-central-eu.storage-download.googleapis.com/maven2/)',
                 '[ERROR] a:b:pom:1 was not found in https://maven-central-eu.storage-download.googleapis.com/'
                 'maven2/ during a previous attempt.',
                 '[ERROR] Failed to execute goal on project x: Could not resolve dependencies for project a:x:jar:1: The '
                 'following artifacts could not be resolved: a:b:jar:1 (absent): Could not find artifact a:b:jar:1 in '
                 'jboss (https://repository.jboss.org/maven2)',
                 '[ERROR] COMPILATION ERROR : cannot find symbol',
                 '[ERROR] Could not find artifact a:b:jar:sources:1 in central '
                 '(https://maven-central-eu.storage-download.googleapis.com/maven2/)',
                 '[INFO] Downloaded from central: https://maven-central-eu.storage-download.googleapis.com/maven2/a.pom',
                 "[FATAL] 'modelVersion' of '4.1.0' is newer than the versions supported by this version of Maven"]
        log = self.dir.name + '/build.log'
        for text, expected in [(t, True) for t in network] + [(t, False) for t in other]:
            write(log, 'skipped by start: Too Many Requests\n' + text + '\n')
            self.assertEqual(expected, wb._network_failure(log, len('skipped by start: Too Many Requests\n')), text)

    def test_maven_settings(self):
        # the default: the file of the tools, which asks the copy of Maven Central first (profile repository google-central)
        self.assertTrue(os.path.isabs(wb.MAVEN_SETTINGS))
        with open(wb.MAVEN_SETTINGS) as f:
            text = f.read()
        self.assertNotIn('<mirror>', text)
        self.assertIn('<id>google-central</id>', text)
        self.assertIn('https://maven-central-eu.storage-download.googleapis.com/maven2/', text)
        with mock.patch.dict(os.environ, {}, clear=False):
            os.environ.pop('TRACTO_MAVEN_SETTINGS', None)
            self.assertEqual(['-s', wb.MAVEN_SETTINGS], wb.settings_args())
            record = wb.settings_record()
            self.assertEqual(wb.MAVEN_SETTINGS, record['path'])
            self.assertEqual(wb.sha256_file(wb.MAVEN_SETTINGS), record['sha256'])
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': ''}):  # Maven Central itself
            self.assertEqual([], wb.settings_args())
            self.assertIsNone(wb.settings_record())
        other = self.dir.name + '/s.xml'
        write(other, '<settings/>')
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': other}):
            self.assertEqual(['-s', other], wb.settings_args())
            self.assertEqual(other, wb.settings_record()['path'])

    def test_rq2_flags_skip_signing(self):
        # gpg and sigstore (whose `sign` opens a browser to log in and waits: mercadopago/sdk-java)
        self.assertIn('-Dgpg.skip=true', wb.RQ2_FLAGS)
        self.assertIn('-Dsigstore.skip=true', wb.RQ2_FLAGS)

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
        self.assertEqual(2, out['reported'])  # p by its display-name runs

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
        self.assertEqual(1, out['reported'])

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
        # the file locks of the Maven resolver: the parallel builds write the same ~/.m2 (tools/deps)
        locks = ['-Daether.syncContext.named.factory=file-lock', '-Daether.syncContext.named.nameMapper=file-gav']
        # the settings of the tools (Maven Central through its copy, tools/maven-settings.xml)
        settings = ['-s', wb.MAVEN_SETTINGS]
        # -U: a dependency that a network outage left marked as missing in ~/.m2 is asked again
        self.assertEqual([MVN, '-B', '-ntp', '-U'] + settings + locks + ['clean', 'install', '-DskipTests'] + flags,
                         calls[0][0])
        # a failing test does not stop the later modules, nor does a module whose tests cannot start (-fn: a Quarkus
        # module without Docker); argLine blanked as RQ2 does (rqs mutation Main)
        self.assertEqual([MVN, '-B', '-ntp', '-fn'] + settings + locks + ['test', '-Dtest=c.BarTest$Inner#d,c.FooTest#a+b',
                          '-Dsurefire.failIfNoSpecifiedTests=false', '-DfailIfNoTests=false',
                          '-Dmaven.test.failure.ignore=true', '-DargLine='] + flags, calls[1][0])
        for _, cwd, timeout, env in calls:
            self.assertEqual((self.repo, 99), (cwd, timeout))
            home = os.path.expanduser(wb.JDK_HOMES[21])
            self.assertEqual(home, env['JAVA_HOME'])
            self.assertTrue(env['PATH'].startswith(home + '/bin' + os.pathsep))

    def _long_selector_run(self, fail_on_test=False):
        """build_and_test with SELECTOR_IN_CONFIG patched to 10: (test command, maven.config during the test run)."""
        seen = {}
        config = os.path.join(self.repo, '.mvn', 'maven.config')

        def fake(command, log_path, cwd, timeout, job=None, env=None):
            if 'test' in command:
                seen['command'] = command
                with open(config, 'rb') as f:
                    seen['config'] = f.read()
                if fail_on_test:
                    raise RuntimeError('boom')
            return run_ok()

        targets = [target('c.FooTest', 'b'), target('c.BarTest$Inner', 'd'), target('c.FooTest', 'a')]
        log = self.dir.name + '/log'
        with mock.patch.object(wb, 'SELECTOR_IN_CONFIG', 10), mock.patch.object(wb, 'run_process', fake):
            if fail_on_test:
                with self.assertRaises(RuntimeError):
                    wb.build_and_test(self.repo, targets, log)
            else:
                wb.build_and_test(self.repo, targets, log)
        return seen, log

    def test_long_selector_in_maven_config(self):
        seen, log = self._long_selector_run()
        selector = 'c.BarTest$Inner#d,c.FooTest#a+b'
        self.assertFalse([a for a in seen['command'] if a.startswith('-Dtest=')])
        self.assertEqual(('-Dtest=' + selector + '\n').encode(), seen['config'])
        flags = wb.RQ2_FLAGS
        locks = ['-Daether.syncContext.named.factory=file-lock', '-Daether.syncContext.named.nameMapper=file-gav']
        self.assertEqual([MVN, '-B', '-ntp', '-fn', '-s', wb.MAVEN_SETTINGS] + locks + ['test',
                          '-Dsurefire.failIfNoSpecifiedTests=false', '-DfailIfNoTests=false',
                          '-Dmaven.test.failure.ignore=true', '-DargLine='] + flags, seen['command'])
        self.assertFalse(os.path.exists(os.path.join(self.repo, '.mvn')))
        with open(log) as f:
            self.assertIn('# .mvn/maven.config: -Dtest=' + selector + '\n', f.read())

    def test_long_selector_keeps_existing_config(self):
        config = os.path.join(self.repo, '.mvn', 'maven.config')
        write(config, '-T 1C')
        seen, _ = self._long_selector_run()
        self.assertEqual(b'-T 1C\n-Dtest=c.BarTest$Inner#d,c.FooTest#a+b\n', seen['config'])
        with open(config, 'rb') as f:
            self.assertEqual(b'-T 1C', f.read())
        write(config, '-T 1C')
        seen, _ = self._long_selector_run(fail_on_test=True)
        with open(config, 'rb') as f:
            self.assertEqual(b'-T 1C', f.read())

    def test_short_selector_leaves_no_config(self):
        with mock.patch.object(wb, 'run_process', lambda *a, **k: run_ok()):
            wb.build_and_test(self.repo, [target('c.FooTest', 'a')], self.dir.name + '/log')
        self.assertFalse(os.path.exists(os.path.join(self.repo, '.mvn')))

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

    def test_maven_found_once(self):
        # the mvn of the PATH, symlinks resolved, found once: every build uses the same Maven
        real = os.path.join(self.dir.name, 'maven-3.9.4', 'bin', 'mvn')
        write(real, '#!/bin/sh\n')
        link = os.path.join(self.dir.name, 'bin', 'mvn')
        os.makedirs(os.path.dirname(link))
        os.symlink(real, link)
        with mock.patch.object(wb, '_MVN', None), mock.patch.object(wb.shutil, 'which', return_value=link) as which:
            self.assertEqual(os.path.realpath(real), wb.maven_path())
            self.assertEqual(os.path.realpath(real), wb.maven_path())
        which.assert_called_once_with('mvn')
        with mock.patch.object(wb, '_MVN', None), mock.patch.object(wb.shutil, 'which', return_value=None):
            with self.assertRaisesRegex(RuntimeError, 'mvn is not on the PATH'):
                wb.maven_path()

    def test_check_maven(self):
        calls, versions, status = [], dict(JAVA_VERSIONS), {}

        def fake(command, **k):
            home = k['env']['JAVA_HOME']
            major = next(m for m, h in wb.JDK_HOMES.items() if os.path.expanduser(h) == home)
            calls.append((command, major, k['env']['PATH'].split(os.pathsep)[0]))
            return subprocess.CompletedProcess(command, status.get(major, 0), maven_version(versions[major], home), '')

        line = 'Apache Maven 3.9.4 (dfbb324ad4a7c8fb0bf182e6d91b0ae20e3d2dd9)'
        with mock.patch.object(wb.subprocess, 'run', fake):
            self.assertEqual({'mvn': MVN, 'versions': {major: line for major in wb.JDK_VERSIONS}}, wb.check_maven())
            self.assertEqual([([MVN, '-v'], major, os.path.expanduser(wb.JDK_HOMES[major]) + '/bin')
                              for major in wb.JDK_VERSIONS], calls)
            # Maven does not start with JDK 8 (Maven 4 needs Java 17): the JDK and the output in the error
            status[8] = 1
            with self.assertRaisesRegex(RuntimeError, r'(?s)JDK 8.*exit 1.*Java version: 1\.8\.0_482'):
                wb.check_maven()
            # Maven runs on another Java than JAVA_HOME (a ~/.mavenrc that sets it, ...)
            status[8], versions[11] = 0, '17.0.21.1'
            with self.assertRaisesRegex(RuntimeError, r'(?s)JDK 11.*Java 17'):
                wb.check_maven()

        def hangs(command, **k):
            raise subprocess.TimeoutExpired(command, k['timeout'])

        with mock.patch.object(wb.subprocess, 'run', hangs):
            with self.assertRaisesRegex(RuntimeError, 'JDK 8'):
                wb.check_maven()


JDK21 = os.path.expanduser('~/.sdkman/candidates/java/21.0.6-amzn')
LONGSEL_POM = (
    '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>x</groupId>'
    '<artifactId>longsel</artifactId><version>1</version>'
    '<properties><maven.compiler.release>17</maven.compiler.release>'
    '<project.build.sourceEncoding>UTF-8</project.build.sourceEncoding></properties><dependencies><dependency>'
    '<groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><version>5.10.2</version>'
    '<scope>test</scope></dependency></dependencies><build><plugins><plugin>'
    '<artifactId>maven-surefire-plugin</artifactId><version>3.2.5</version></plugin></plugins></build></project>')
LONGSEL_TEST = """package p;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
public class ATest {
  @Test void one() { assertEquals(2, 1 + 1); }
  @Test void two() { assertTrue(true); }
  @Test void notSelected() { fail("must not run"); }
}
"""


@unittest.skipUnless(os.environ.get('TRACTO_MAVEN_IT') == '1' and shutil.which('mvn') and os.path.isdir(JDK21),
                     'TRACTO_MAVEN_IT=1 runs the real Maven (needs mvn and a JDK 21)')
class LongSelectorMavenTest(unittest.TestCase):
    def test_maven_reads_selector_from_config(self):
        with tempfile.TemporaryDirectory() as repo:
            write(os.path.join(repo, 'pom.xml'), LONGSEL_POM)
            write(os.path.join(repo, 'src/test/java/p/ATest.java'), LONGSEL_TEST)
            targets = [target('p.ATest', 'one'), target('p.ATest', 'two')]
            targets += [target('p.' + 'a' * 80 + '%05d' % i, 'm') for i in range(12000)]
            self.assertGreater(len(wb._test_selector(targets).encode('utf-8')), 1_000_000)
            out = wb.build_and_test(repo, targets, os.path.join(repo, 'build.log'), timeout=900)
            self.assertIsNotNone(out['jdk'])
            self.assertTrue(out['results'][('p.ATest', 'one')])
            self.assertTrue(out['results'][('p.ATest', 'two')])
            found = set()
            for root, _, files in os.walk(os.path.join(repo, 'target', 'surefire-reports')):
                for name in files:
                    if name.endswith('.xml'):
                        with open(os.path.join(root, name), encoding='utf-8') as f:
                            found.update(re.findall(r'testcase name="(\w+)', f.read()))
            self.assertEqual({'one', 'two'}, found)
            self.assertFalse(os.path.exists(os.path.join(repo, '.mvn')))


if __name__ == '__main__':
    unittest.main()
