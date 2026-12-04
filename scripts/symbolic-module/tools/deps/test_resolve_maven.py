#!/usr/bin/env python3
"""Tests of resolve_maven.py. The unit tests run offline; the integration test needs Maven and the network and runs
only with TRACTO_DEPS_IT=1:

  python3 -m unittest tools/deps/test_resolve_maven.py
  TRACTO_DEPS_IT=1 python3 -m unittest tools/deps/test_resolve_maven.py
"""
import json
import os
import shutil
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import resolve_maven as rm  # noqa: E402

EFFECTIVE_POM = """<?xml version="1.0" encoding="UTF-8"?>
<projects>
  <project xmlns="http://maven.apache.org/POM/4.0.0">
    <groupId>x</groupId><artifactId>m1</artifactId><version>1-SNAPSHOT</version>
    <dependencyManagement><dependencies>
      <dependency><groupId>managed.only</groupId><artifactId>never</artifactId><version>1</version></dependency>
    </dependencies></dependencyManagement>
    <dependencies>
      <dependency><groupId>com.google.guava</groupId><artifactId>guava</artifactId><version>33.2.1-jre</version></dependency>
      <dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.12</version><scope>test</scope>
        <exclusions><exclusion><groupId>org.hamcrest</groupId><artifactId>hamcrest-core</artifactId></exclusion></exclusions>
      </dependency>
      <dependency><groupId>bad</groupId><artifactId>unset</artifactId><version>${missing.version}</version></dependency>
    </dependencies>
    <repositories><repository><id>central</id><url>https://repo.maven.apache.org/maven2</url></repository></repositories>
    <build><plugins><plugin><artifactId>p</artifactId>
      <dependencies><dependency><groupId>plugin.only</groupId><artifactId>dep</artifactId><version>1</version></dependency></dependencies>
    </plugin></plugins></build>
  </project>
  <project xmlns="http://maven.apache.org/POM/4.0.0">
    <groupId>x</groupId><artifactId>m2</artifactId><version>1-SNAPSHOT</version>
    <dependencies>
      <dependency><groupId>x</groupId><artifactId>m1</artifactId><version>1-SNAPSHOT</version></dependency>
      <dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.13.2</version><scope>test</scope></dependency>
      <dependency><groupId>x</groupId><artifactId>m1</artifactId><version>1-SNAPSHOT</version><type>test-jar</type><scope>test</scope></dependency>
    </dependencies>
  </project>
</projects>
"""


class VersionOrderTest(unittest.TestCase):

    def test_numbers_compare_as_numbers(self):
        self.assertGreater(rm.version_key('4.13.2'), rm.version_key('4.9'))
        self.assertGreater(rm.version_key('1.10'), rm.version_key('1.9.9'))

    def test_a_release_is_after_its_qualifiers(self):
        self.assertGreater(rm.version_key('1.0'), rm.version_key('1.0-RC1'))
        self.assertGreater(rm.version_key('1.0'), rm.version_key('1.0-SNAPSHOT'))


class ExternalDependenciesTest(unittest.TestCase):

    def setUp(self):
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work)
        self.path = os.path.join(self.work, 'effective.xml')
        with open(self.path, 'w') as out:
            out.write(EFFECTIVE_POM)

    def test_the_modules_of_the_repository_are_left_out_and_one_version_is_kept(self):
        projects = rm.effective_projects(self.path)
        self.assertEqual(2, len(projects))
        dependencies, repositories, unresolvable = rm.external_dependencies(projects)
        coordinates = [(d['groupId'], d['artifactId'], d['version']) for d in dependencies]
        # Not the sibling module (jar nor test-jar), not the managed-only nor the plugin dependencies; the highest JUnit
        self.assertEqual([('com.google.guava', 'guava', '33.2.1-jre'), ('junit', 'junit', '4.13.2')], coordinates)
        self.assertEqual({'https://repo.maven.apache.org/maven2': 'central'}, repositories)
        self.assertEqual(['bad'], [d['groupId'] for d in unresolvable])

    def test_the_synthetic_pom_keeps_scope_and_exclusions(self):
        dependencies, repositories, _ = rm.external_dependencies(rm.effective_projects(self.path))
        dependencies = [dict(d, exclusions=[('org.hamcrest', 'hamcrest-core')]) if d['artifactId'] == 'junit' else d
                        for d in dependencies]
        pom = rm.synthetic_pom('whole', dependencies, repositories)
        self.assertIn('<scope>test</scope>', pom)
        self.assertIn('<artifactId>hamcrest-core</artifactId>', pom)
        self.assertIn('<packaging>pom</packaging>', pom)

    def test_synthetic_pom_repository_ids_are_unique(self):
        repositories = {'https://repo.maven.apache.org/maven2': 'central', 'https://repo1.maven.org/maven2': 'central',
                        'https://a.example/r': 'central-2', 'https://b.example/r': 'x', 'https://c.example/r': 'x'}
        root = ET.fromstring(rm.synthetic_pom('whole', [], repositories))
        found = [(r.find('{%s}id' % rm.POM_NS).text, r.find('{%s}url' % rm.POM_NS).text)
                 for r in root.iter('{%s}repository' % rm.POM_NS)]
        self.assertEqual([('central-2', 'https://a.example/r'), ('x', 'https://b.example/r'),
                          ('x-2', 'https://c.example/r'), ('central', 'https://repo.maven.apache.org/maven2'),
                          ('central-3', 'https://repo1.maven.org/maven2')], found)

    def test_synthetic_pom_without_a_repeated_id_is_unchanged(self):
        dependency = {'groupId': 'g', 'artifactId': 'a', 'version': '1.0', 'exclusions': []}
        repositories = {'https://repo.maven.apache.org/maven2': 'central', 'https://r.example/m2': 'r'}
        self.assertEqual(
            '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>'
            '<groupId>tracto.deps</groupId><artifactId>whole</artifactId><version>1</version>'
            '<packaging>pom</packaging><repositories><repository><id>r</id><url>https://r.example/m2</url>'
            '</repository><repository><id>central</id><url>https://repo.maven.apache.org/maven2</url></repository>'
            '</repositories><dependencies><dependency><groupId>g</groupId><artifactId>a</artifactId>'
            '<version>1.0</version></dependency></dependencies></project>',
            rm.synthetic_pom('whole', [dependency], repositories))


class MavenSettingsTest(unittest.TestCase):

    def test_settings_args(self):
        self.assertTrue(os.path.isabs(rm.MAVEN_SETTINGS))
        self.assertTrue(rm.MAVEN_SETTINGS.endswith(os.path.join('tools', 'maven-settings.xml')))
        with mock.patch.dict(os.environ):
            os.environ.pop('TRACTO_MAVEN_SETTINGS', None)
            self.assertEqual(['-s', rm.MAVEN_SETTINGS], rm.settings_args())
            os.environ['TRACTO_MAVEN_SETTINGS'] = ''
            self.assertEqual([], rm.settings_args())
            os.environ['TRACTO_MAVEN_SETTINGS'] = '/x/other.xml'
            self.assertEqual(['-s', '/x/other.xml'], rm.settings_args())

    def test_maven_command(self):
        with tempfile.TemporaryDirectory() as work, mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': '/x/s.xml'}), \
                mock.patch.object(rm.subprocess, 'run') as run:
            run.return_value.returncode = 0
            rm.maven(['validate'], '.', os.path.join(work, 'maven.log'))
        # the settings right after the batch options; -U: a retry asks again what ~/.m2 marked missing
        self.assertEqual(['mvn', '-B', '-ntp', '-s', '/x/s.xml', '-U'], run.call_args[0][0][:6])

    def test_local_repository(self):
        default = os.path.expanduser('~/.m2/repository')
        for value in (None, ''):
            with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': '/x/s.xml'}):
                if value is None:
                    os.environ.pop('TRACTO_MAVEN_LOCAL_REPO', None)
                else:
                    os.environ['TRACTO_MAVEN_LOCAL_REPO'] = value
                self.assertEqual(default, rm.local_repository())
                self.assertEqual([], rm.local_repository_args())
                self.assertFalse([a for a in self.command() if a.startswith('-Dmaven.repo.local')])
        absolute = os.path.abspath('repo/m2')
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': '/x/s.xml', 'TRACTO_MAVEN_LOCAL_REPO': 'repo/m2'}):
            self.assertEqual(absolute, rm.local_repository())
            self.assertEqual([f'-Dmaven.repo.local={absolute}'], rm.local_repository_args())
            self.assertEqual(['-s', '/x/s.xml', f'-Dmaven.repo.local={absolute}', '-U'], self.command()[3:7])
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': '', 'TRACTO_MAVEN_LOCAL_REPO': 'repo/m2'}):
            self.assertEqual(['-ntp', f'-Dmaven.repo.local={absolute}', '-U'], self.command()[2:5])

    def command(self):
        with tempfile.TemporaryDirectory() as work, mock.patch.object(rm.subprocess, 'run') as run:
            run.return_value.returncode = 0
            rm.maven(['validate'], '.', os.path.join(work, 'maven.log'))
        return run.call_args[0][0]

    def test_settings_path_is_absolute_and_checked(self):
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': 'rel/s.xml'}):
            self.assertEqual(['-s', os.path.abspath('rel/s.xml')], rm.settings_args())
            with self.assertRaises(SystemExit) as caught:
                rm.check_settings()
            self.assertIn(os.path.abspath('rel/s.xml'), str(caught.exception))
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': ''}):
            rm.check_settings()  # no settings file: nothing to check
            self.assertIsNone(rm.settings_record())
        with mock.patch.dict(os.environ):
            os.environ.pop('TRACTO_MAVEN_SETTINGS', None)
            rm.check_settings()
            self.assertEqual(rm.MAVEN_SETTINGS, rm.settings_record()['path'])
            self.assertEqual(64, len(rm.settings_record()['sha256']))


class NetworkLinesTest(unittest.TestCase):
    COPY = 'https://maven-central-eu.storage-download.googleapis.com/maven2/'

    def test_network_lines(self):
        network = [
            '[WARNING] Could not transfer artifact a:b:pom:1 from/to central (https://repo.maven.apache.org/maven2)',
            '[WARNING] Could not transfer metadata a:b/maven-metadata.xml from/to central',
            '[ERROR] reason phrase: Too Many Requests (429)',
            'status code: 429, reason phrase: x', 'STATUS CODE: 502', 'status code: 503', 'status code: 504',
            'Caused by: java.net.SocketException: Connection reset',
            'Caused by: org.apache.http.conn.ConnectTimeoutException: Connect timed out',
            'Caused by: java.net.SocketTimeoutException: Read timed out',
            'Caused by: java.net.UnknownHostException: repo.maven.apache.org',
            'Could not transfer artifact g:a:pom:1 from/to central (https://repo.maven.apache.org/maven2): status code: '
            '429, reason phrase: Too Many Requests (429)',
            'Could not transfer artifact g:a:pom:1 from/to google-central (%s): status code: 429, reason phrase: Too '
            'Many Requests (429)' % self.COPY,
            # a 429 on a sources jar is a network failure all the same
            'Could not transfer artifact a:b:jar:sources:1 from/to central: status code: 429',
        ]
        other = [
            'Could not find artifact com.example:absent:jar:9.9 in google-central (%s)' % self.COPY,
            'Could not find artifact a:b:jar:1 in central (%s)' % self.COPY,
            'a:b:pom:1 was not found in %s during a previous attempt.' % self.COPY,
            'Could not find artifact a:b:jar:sources:1 in central (%s)' % self.COPY,
            'a:b:jar:javadoc:1.2 was not found in %s during a previous attempt.' % self.COPY,
            'Could not find artifact a:b:jar:1 in jboss (https://repository.jboss.org/maven2)',
            '[INFO] Downloaded from central: https://maven-central-eu.storage-download.googleapis.com/maven2/a.pom',
            '[ERROR] COMPILATION ERROR : cannot find symbol',
            'Could not resolve dependencies for project a:x:jar:1',
        ]
        for line in network:
            self.assertEqual([line.strip()], rm.network_lines('first\n  %s  \nlast\n' % line), line)
        for line in other:
            self.assertEqual([], rm.network_lines('first\n%s\nlast\n' % line), line)
        self.assertEqual(['status code: 503', 'Connection reset'], rm.network_lines('status code: 503\nok\nConnection reset'))
        self.assertEqual([], rm.network_lines(''))


class NetworkResolutionTest(unittest.TestCase):
    POM = '<project><modelVersion>4.0.0</modelVersion></project>'

    def setUp(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work)
        self.repo, self.cache = os.path.join(work, 'repo'), os.path.join(work, 'cache')
        os.makedirs(self.repo)
        with open(os.path.join(self.repo, 'pom.xml'), 'w') as out:
            out.write(self.POM)

    def resolve(self, log_lines, maven_call=None):
        def resolve_repository(repo, cache, log_path, tracto_jar):
            with open(log_path, 'a') as log:
                log.write('\n'.join(log_lines) + '\n')
            if maven_call:
                maven_call(log_path)
            return {'status': 'ok', 'mode': 'none', 'modules': 1, 'artifacts': [], 'failed': [], 'unresolvable': [],
                    'error': None}
        with mock.patch.object(rm, 'resolve_repository', resolve_repository):
            return rm.run(self.repo, self.cache)

    def resolutions(self):
        directory = os.path.join(self.cache, 'resolutions')
        return os.listdir(directory) if os.path.isdir(directory) else []

    def test_network_resolution_not_cached(self):
        report = self.resolve(['$ mvn x', '[WARNING] Could not transfer artifact a:b:pom:1: status code: 429'] + ['status code: 503'] * 30)
        self.assertEqual([], self.resolutions())
        self.assertEqual(20, len(report['networkErrors']))
        self.assertIn('status code: 429', report['networkErrors'][0])
        self.assertFalse(report['cached'])
        with open(os.path.join(self.repo, rm.LIBS, 'dependencies.json')) as f:
            self.assertEqual(report['networkErrors'], json.load(f)['networkErrors'])

    def test_central_errors_over_all_lines(self):
        other = '[WARNING] Could not transfer metadata a:b/maven-metadata.xml from/to devmart-other (https://n.example/o/): status code: 500'
        central = 'Could not transfer artifact a:b:pom:1 from/to google-central (https://x/maven2/): status code: 429'
        report = self.resolve(['$ mvn x'] + [other] * 21 + [central] + [other] * 3)
        self.assertEqual(20, len(report['networkErrors']))
        self.assertEqual([central], report['centralNetworkErrors'])
        with open(os.path.join(self.repo, rm.LIBS, 'dependencies.json')) as f:
            self.assertEqual([central], json.load(f)['centralNetworkErrors'])
        self.assertEqual([], self.resolve(['$ mvn x'])['centralNetworkErrors'])

    def test_a_maven_call_that_hits_its_limit_is_not_cached(self):
        def call(log_path):
            with mock.patch.object(rm.subprocess, 'run', side_effect=rm.subprocess.TimeoutExpired('mvn', 1)):
                self.assertEqual(124, rm.maven(['validate'], self.repo, log_path))
        report = self.resolve(['$ mvn x'], call)
        self.assertEqual(1, report['mavenTimeouts'])
        self.assertEqual([], report['networkErrors'])
        self.assertEqual([], self.resolutions())

    def test_a_limit_hit_after_a_line_without_newline_is_counted(self):
        def maven_output(command, stdout, **kwargs):
            os.write(stdout.fileno(), b'[INFO] Downloading from central: https://repo.maven.apache.org/maven2/a.pom')
            raise rm.subprocess.TimeoutExpired('mvn', 1)

        def call(log_path):
            with mock.patch.object(rm.subprocess, 'run', side_effect=maven_output):
                self.assertEqual(124, rm.maven(['validate'], self.repo, log_path))
        report = self.resolve(['$ mvn x'], call)
        self.assertEqual(1, report['mavenTimeouts'])
        self.assertEqual([], self.resolutions())

    def test_clean_resolution_cached(self):
        report = self.resolve(['$ mvn x', '[INFO] BUILD SUCCESS'])
        self.assertEqual(([], 0), (report['networkErrors'], report['mavenTimeouts']))
        self.assertEqual(1, len(self.resolutions()))
        again = rm.run(self.repo, self.cache)  # from the cache: no Maven run, no network line
        self.assertTrue(again['cached'])
        self.assertEqual(([], 0), (again['networkErrors'], again['mavenTimeouts']))


class ClassifierCallsTest(unittest.TestCase):
    """The calls of the sources and javadoc jars log the jars the dependency plugin could not resolve (at debug), their
    stack traces cut to the line of the exception."""
    TRACE = [
        '[DEBUG] error resolving: com.example:lib:jar:sources:1.0',
        'org.eclipse.aether.resolution.ArtifactResolutionException: The following artifacts could not be resolved: '
        'com.example:lib:jar:sources:1.0 (absent): Could not transfer artifact com.example:lib:jar:sources:1.0 from/to '
        'declared-repo (http://127.0.0.1:1/): Connection reset',
        '    at org.eclipse.aether.internal.impl.DefaultArtifactResolver.resolve (DefaultArtifactResolver.java:472)',
        '\tat org.apache.maven.cli.MavenCli.main(MavenCli.java:206)',
        'Caused by: org.eclipse.aether.transfer.ArtifactTransferException: Could not transfer artifact '
        'com.example:lib:jar:sources:1.0 from/to declared-repo (http://127.0.0.1:1/): Connection reset',
        '    at org.eclipse.aether.connector.basic.ArtifactTransportListener.transferFailed (Listener.java:44)',
        '    ... 12 more',
        'Caused by: java.net.SocketException: Connection reset',
        '\t... 3 more',
        '[INFO] BUILD SUCCESS',
    ]

    EARLIER = 'earlier call\n    at x.Y.z (Y.java:1)\nCaused by: java.net.SocketException: Connection reset\n'

    def run_maven(self, output, **kwargs):
        """rm.copy_dependencies with a fake Maven that prints `output` into a log that has the output of an earlier
        call; returns (command, log)."""
        commands = []

        def maven_run(command, stdout, **_):
            commands.append(command)
            os.write(stdout.fileno(), output.encode())
            return mock.Mock(returncode=0)
        with tempfile.TemporaryDirectory() as work, mock.patch.object(rm.subprocess, 'run', side_effect=maven_run):
            log_path = os.path.join(work, 'maven.log')
            with open(log_path, 'w') as log:
                log.write(self.EARLIER)
            rm.copy_dependencies(work, os.path.join(work, 'out'), log_path, **kwargs)
            with open(log_path) as log:
                return commands[0], log.read()

    def test_the_classifier_calls_log_at_debug(self):
        for classifier in ('sources', 'javadoc'):
            command, _ = self.run_maven('', classifier=classifier, fail_at_end=True)
            self.assertIn('-Dclassifier=' + classifier, command)
            self.assertIn(rm.DEPENDENCY_PLUGIN_DEBUG, command)
        command, _ = self.run_maven('')
        self.assertNotIn(rm.DEPENDENCY_PLUGIN_DEBUG, command)
        self.assertEqual('-Dorg.slf4j.simpleLogger.log.org.apache.maven.plugins.dependency=debug',
                         rm.DEPENDENCY_PLUGIN_DEBUG)

    def test_traces_cut_to_their_exception(self):
        command, log = self.run_maven('\n'.join(self.TRACE) + '\n', classifier='sources', fail_at_end=True)
        # the output of an earlier call is left as it is; the frames and causes of this call are left out
        kept = self.TRACE[:2] + self.TRACE[-1:]
        self.assertEqual(self.EARLIER + '$ ' + ' '.join(command) + '\n' + '\n'.join(kept) + '\n', log)
        # the line kept names the repository: the bare cause would have counted as a Central line
        lines = rm.network_lines(log[len(self.EARLIER):])
        self.assertEqual([self.TRACE[1]], lines)
        self.assertEqual([], rm.central_lines(lines))

    def test_traces_of_the_binaries_call_kept(self):
        command, log = self.run_maven('\n'.join(self.TRACE) + '\n')
        self.assertTrue(log.endswith('$ ' + ' '.join(command) + '\n' + '\n'.join(self.TRACE) + '\n'))

    def test_cut_traces(self):
        with tempfile.TemporaryDirectory() as work:
            path = os.path.join(work, 'maven.log')
            with open(path, 'wb') as log:
                log.write(b'    at kept.Before (A.java:1)\n')
                start = log.tell()
                log.write(b'[INFO] x\n    at a.B.c (B.java:3)\n\tat a.B.c(B.java:3)\n    ... 7 more\n\t... 7 more\n'
                          b'Caused by: a.E: m\n\tCaused by: a.F\n    Suppressed: a.G: n\n[INFO] at the end\n'
                          b'[INFO] no newline at \xc3\xa9nd')
            rm.cut_traces(path, start)
            with open(path, 'rb') as log:
                self.assertEqual(b'    at kept.Before (A.java:1)\n[INFO] x\n    Suppressed: a.G: n\n[INFO] at the end\n'
                                 b'[INFO] no newline at \xc3\xa9nd', log.read())


class CentralLinesTest(unittest.TestCase):
    def test_central_lines(self):
        central = [
            'Could not transfer artifact a:b:pom:1 from/to central (https://repo.maven.apache.org/maven2): status code: 429',
            'Could not transfer artifact a:b:pom:1 from/to google-central (https://x/maven2/): status code: 429',
            'Could not transfer artifact a:b:pom:1: status code: 503 https://repo.maven.apache.org/maven2/a/b',
            'Could not transfer artifact a:b:pom:1: status code: 503 https://repo1.maven.org/maven2/a/b',
            'Could not transfer artifact a:b:pom:1: status code: 503 '
            'https://maven-central-eu.storage-download.googleapis.com/maven2/a/b',
            'Caused by: java.net.SocketException: Connection reset']
        other = [
            '[WARNING] Could not transfer metadata com.sk89q.worldguard:worldguard-legacy:7.0.0-SNAPSHOT/maven-metadata.xml '
            'from/to devmart-other (https://nexuslite.gcnt.net/repos/other/): status code: 500, reason phrase: x (500)',
            '[WARNING] Could not transfer artifact a:b:pom:1-SNAPSHOT: Could not transfer artifact a:b:pom:1-SNAPSHOT '
            'failed to transfer from https://nexuslite.gcnt.net/repos/other/ during a previous attempt. This failure was '
            'cached; from/to devmart-other (https://nexuslite.gcnt.net/repos/other/): status code: 500',
            'Could not transfer metadata a:b/maven-metadata.xml from/to maven-default-http-blocker (http://0.0.0.0/): blocked',
            'Could not transfer artifact a:b:pom:1 from/to maven.yugabyte.repo (s3://repository.yugabyte.com/maven): x']
        for line in central:
            self.assertEqual([line], rm.central_lines([line]), line)
        for line in other:
            self.assertEqual([], rm.central_lines([line]), line)
        self.assertEqual([central[1], central[0]], rm.central_lines([other[0], central[1], other[2], central[0]]))


class LayoutTest(unittest.TestCase):

    def test_coordinates_from_the_repository_layout(self):
        root = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, root)
        for relative in ('com/google/guava/guava/33.2.1-jre/guava-33.2.1-jre.jar',
                         'com/google/guava/guava/33.2.1-jre/guava-33.2.1-jre-sources.jar',
                         'junit/junit/4.12/junit-4.12.jar', 'junit/junit/4.13.2/junit-4.13.2.jar'):
            os.makedirs(os.path.join(root, os.path.dirname(relative)), exist_ok=True)
            open(os.path.join(root, relative), 'w').close()
        found = rm.artifacts_in_layout(root)
        self.assertIn(('com.google.guava', 'guava', '33.2.1-jre', ''), found)
        self.assertIn(('com.google.guava', 'guava', '33.2.1-jre', 'sources'), found)
        highest = rm.highest_versions(found)
        self.assertIn(('junit', 'junit', '4.13.2', ''), highest)
        self.assertNotIn(('junit', 'junit', '4.12', ''), highest)


class HasClassesTest(unittest.TestCase):

    def test_a_jar_with_only_a_module_descriptor_has_no_classes(self):
        import zipfile
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work)
        cases = {'module.jar': ['META-INF/versions/11/module-info.class'], 'root-module.jar': ['module-info.class'],
                 'classes.jar': ['module-info.class', 'org/lib/Box.class'], 'empty.jar': ['META-INF/MANIFEST.MF']}
        for name, entries in cases.items():
            with zipfile.ZipFile(os.path.join(work, name), 'w') as jar:
                for entry in entries:
                    jar.writestr(entry, b'')
        self.assertEqual({'module.jar': False, 'root-module.jar': False, 'classes.jar': True, 'empty.jar': False},
                         {name: rm.has_classes(os.path.join(work, name)) for name in cases})


LOMBOK_JAR = os.path.expanduser('~/.m2/repository/org/projectlombok/lombok/1.18.42/lombok-1.18.42.jar')
TRACTO_JAR = rm.DEFAULT_TRACTO_JAR


@unittest.skipUnless(os.path.exists(LOMBOK_JAR) and os.path.exists(TRACTO_JAR) and shutil.which('java'),
                     'needs java, the Lombok jar in ~/.m2 and the jar of the module')
class DelombokTest(unittest.TestCase):
    """The delomboked copies of the files that use Lombok (Step 43), for the symbol solver only."""

    def write(self, path, text):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'w') as out:
            out.write(text)

    def test_the_files_that_use_lombok_are_copied_delomboked(self):
        repo = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, repo)
        protocol = ('package com.acme;\n\nimport lombok.Getter;\n\n@Getter\npublic enum Protocol {\n    V16("1.6");\n\n'
                    '    private final String version;\n\n    Protocol(String version) {\n        // the version\n'
                    '        this.version = version;\n    }\n}\n')
        self.write(os.path.join(repo, 'core/src/main/java/com/acme/Protocol.java'), protocol)
        self.write(os.path.join(repo, 'core/src/main/java/com/acme/Plain.java'), 'package com.acme;\n\npublic class Plain {\n}\n')
        self.write(os.path.join(repo, 'core/src/test/java/com/acme/Dto.java'),
                   'package com.acme;\n\n@lombok.Data\npublic class Dto {\n    private int size;\n}\n')
        self.write(os.path.join(repo, 'core/src/test/java/com/acme/DtoTestSTARSplitTest.java'),
                   'package com.acme;\n\n@lombok.Data\npublic class DtoTestSTARSplitTest {\n    private int size;\n}\n')
        self.write(os.path.join(repo, 'core/target/generated-sources/com/acme/Gen.java'), 'package com.acme;\n@lombok.Data class Gen {}\n')
        libs = os.path.join(repo, rm.LIBS)
        os.makedirs(libs)

        report = rm.delombok(repo, libs, LOMBOK_JAR, os.path.join(libs, 'maven.log'), TRACTO_JAR)

        self.assertEqual('ok', report['status'], report)
        self.assertTrue(report['merged'])
        self.assertEqual(2, report['files'])
        delombok = os.path.join(libs, 'delombok')
        with open(os.path.join(delombok, 'roots.json')) as manifest:
            self.assertEqual({'roots': [{'folder': 'core__src__main__java', 'sourceRoot': 'core/src/main/java'},
                                        {'folder': 'core__src__test__java', 'sourceRoot': 'core/src/test/java'}]},
                             json.load(manifest))
        with open(os.path.join(delombok, 'core__src__main__java/com/acme/Protocol.java')) as copy:
            text = copy.read()
        self.assertIn('public String getVersion()', text)
        self.assertNotIn('Generated by delombok at', text)  # no date: the same output at each run
        # The original file, unchanged, with the generated members before the closing brace of the type
        self.assertTrue(text.startswith(protocol[:protocol.rindex('}')]), text)
        with open(os.path.join(delombok, 'core__src__test__java/com/acme/Dto.java')) as copy:
            self.assertIn('public int getSize()', copy.read())
        # Only the files that use Lombok, not the classes generated by the pipeline; the sources unchanged
        self.assertFalse(os.path.exists(os.path.join(delombok, 'core__src__main__java/com/acme/Plain.java')))
        self.assertFalse(os.path.exists(os.path.join(delombok, 'core__src__test__java/com/acme/DtoTestSTARSplitTest.java')))
        with open(os.path.join(repo, 'core/src/main/java/com/acme/Protocol.java')) as source:
            self.assertEqual(protocol, source.read())

    def test_no_file_using_lombok_writes_nothing(self):
        repo = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, repo)
        self.write(os.path.join(repo, 'src/main/java/com/acme/Plain.java'), 'package com.acme;\n\npublic class Plain {\n}\n')
        libs = os.path.join(repo, rm.LIBS)
        os.makedirs(libs)
        report = rm.delombok(repo, libs, LOMBOK_JAR, os.path.join(libs, 'maven.log'))
        self.assertEqual({'status': 'ok', 'files': 0}, {k: report[k] for k in ('status', 'files')})
        self.assertFalse(os.path.exists(os.path.join(libs, 'delombok')))


@unittest.skipUnless(os.environ.get('TRACTO_DEPS_IT') == '1', 'needs Maven and the network (TRACTO_DEPS_IT=1)')
class MultiModuleIntegrationTest(unittest.TestCase):
    """A module depending on a sibling module that is not built, a missing artifact, a managed version."""

    PARENT = """<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>x</groupId><artifactId>parent</artifactId><version>1-SNAPSHOT</version><packaging>pom</packaging>
<modules><module>m1</module><module>m2</module></modules>
<dependencyManagement><dependencies><dependency><groupId>junit</groupId><artifactId>junit</artifactId>
<version>4.13.2</version></dependency></dependencies></dependencyManagement></project>"""
    M1 = """<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<parent><groupId>x</groupId><artifactId>parent</artifactId><version>1-SNAPSHOT</version></parent><artifactId>m1</artifactId>
<dependencies><dependency><groupId>junit</groupId><artifactId>junit</artifactId><scope>test</scope></dependency>
<dependency><groupId>does.not</groupId><artifactId>exist</artifactId><version>1.0</version></dependency></dependencies></project>"""
    M2 = """<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<parent><groupId>x</groupId><artifactId>parent</artifactId><version>1-SNAPSHOT</version></parent><artifactId>m2</artifactId>
<dependencies><dependency><groupId>x</groupId><artifactId>m1</artifactId><version>1-SNAPSHOT</version></dependency></dependencies></project>"""

    def test_resolves_the_external_dependencies(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work)
        repo, cache = os.path.join(work, 'repo'), os.path.join(work, 'cache')
        for relative, content in (('pom.xml', self.PARENT), ('m1/pom.xml', self.M1), ('m2/pom.xml', self.M2)):
            os.makedirs(os.path.dirname(os.path.join(repo, relative)), exist_ok=True)
            with open(os.path.join(repo, relative), 'w') as out:
                out.write(content)
        report = rm.run(repo, cache)
        self.assertEqual('partial', report['status'])
        self.assertEqual('per-dependency', report['mode'])
        self.assertEqual(['does.not:exist:1.0'], report['failed'])
        provided = {(a['artifactId'], a['version']): a['provided'] for a in report['artifacts']}
        self.assertEqual({('junit', '4.13.2'): 'sources', ('hamcrest-core', '1.3'): 'sources'}, provided)
        libs = os.path.join(repo, rm.LIBS)
        self.assertTrue(os.path.isfile(os.path.join(libs, 'decompiled', 'junit__junit-4.13.2', 'org', 'junit', 'Assert.java')))
        self.assertEqual(report['counts'], json.load(open(os.path.join(libs, 'dependencies.json')))['counts'])
        # Second run: from the cache, the same artifacts
        again = rm.run(repo, cache)
        self.assertTrue(again['cached'])
        self.assertEqual(provided, {(a['artifactId'], a['version']): a['provided'] for a in again['artifacts']})


REFUSED_LOG = """[ERROR] [ERROR] Some problems were encountered while processing the POMs:
[ERROR] 'repositories.repository.id' must be unique: central -> https://repo.maven.apache.org/maven2 vs https://repo1.maven.org/maven2 @ line 1, column 706
 @ 
[ERROR] The build could not read 1 project -> [Help 1]
[ERROR]   
[ERROR]   The project tracto.deps:whole:1 (/private/var/folders/T/tracto-deps-4z7vwnn0/whole/pom.xml) has 1 error
[ERROR]     'repositories.repository.id' must be unique: central -> https://repo.maven.apache.org/maven2 vs https://repo1.maven.org/maven2 @ line 1, column 706
[ERROR] 
"""
PROBLEM = ("'repositories.repository.id' must be unique: central -> https://repo.maven.apache.org/maven2 "
           "vs https://repo1.maven.org/maven2 @ line 1, column 706")


class RefusedPomTest(unittest.TestCase):
    def test_refused_pom(self):
        self.assertEqual(PROBLEM, rm.refused_pom(REFUSED_LOG))
        project = REFUSED_LOG.replace('tracto.deps:whole:1 (/private/var/folders/T/tracto-deps-4z7vwnn0/whole',
                                      'org.example:app:1.0 (/x')
        self.assertIsNone(rm.refused_pom(project))
        self.assertIsNone(rm.refused_pom('[ERROR] Failed to execute goal: Could not find artifact a:b:jar:1 in central\n'))
        self.assertIsNone(rm.refused_pom(''))

    def setUp(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work)
        self.repo, self.cache = os.path.join(work, 'repo'), os.path.join(work, 'cache')
        os.makedirs(self.repo)
        with open(os.path.join(self.repo, 'pom.xml'), 'w') as out:
            out.write('<project><modelVersion>4.0.0</modelVersion></project>')

    def run_with(self, before, during, status):
        """run() with the Maven calls replaced: the effective POM call succeeds and logs `before`; the others log
        `during` and end with `status`."""
        def maven(arguments, cwd, log_path, traces=True):
            with open(log_path, 'a') as log:
                if any(a.startswith('-Doutput=') for a in arguments):
                    log.write(before)
                    with open(next(a for a in arguments if a.startswith('-Doutput='))[len('-Doutput='):], 'w') as out:
                        out.write(EFFECTIVE_POM)
                    return 0
                log.write(during)
            return status
        with mock.patch.object(rm, 'maven', maven), mock.patch.object(rm, 'generated_stubs', return_value=None):
            return rm.run(self.repo, self.cache)

    def resolutions(self):
        directory = os.path.join(self.cache, 'resolutions')
        return os.listdir(directory) if os.path.isdir(directory) else []

    def test_a_refused_pom_fails_the_resolution(self):
        report = self.run_with('', REFUSED_LOG, 1)
        self.assertEqual('failed', report['status'])
        self.assertTrue(report['error'].startswith(rm.REFUSED_POM))
        self.assertIn('must be unique', report['error'])
        self.assertEqual(([], []), (report['artifacts'], report['failed']))
        self.assertEqual([], self.resolutions())

    def test_lines_of_an_earlier_resolution_do_not_fail_this_one(self):
        report = self.run_with(REFUSED_LOG, '', 0)
        self.assertNotEqual('failed', report['status'])


class OlderResolverCacheTest(unittest.TestCase):
    def setUp(self):
        work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, work)
        self.repo, self.cache = os.path.join(work, 'repo'), os.path.join(work, 'cache')
        os.makedirs(self.repo)
        with open(os.path.join(self.repo, 'pom.xml'), 'w') as out:
            out.write('<project><modelVersion>4.0.0</modelVersion></project>')
        self.path = os.path.join(self.cache, 'resolutions', rm.pom_hash(self.repo) + '.json')
        self.calls = 0

    def cached(self, status, resolver=None):
        resolution = {'status': status, 'mode': 'none', 'modules': 1, 'artifacts': [], 'failed': [],
                      'unresolvable': [], 'error': None}
        if resolver is not None:
            resolution['resolver'] = resolver
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        with open(self.path, 'w') as out:
            json.dump(resolution, out)

    def run_again(self):
        def resolve_repository(repo, cache, log_path, tracto_jar):
            self.calls += 1
            return {'status': 'ok', 'mode': 'none', 'modules': 1, 'artifacts': [], 'failed': [], 'unresolvable': [],
                    'error': None}
        with mock.patch.object(rm, 'resolve_repository', resolve_repository):
            return rm.run(self.repo, self.cache)

    def written(self):
        with open(self.path) as f:
            return json.load(f)

    def test_cached_resolutions_of_the_older_resolver(self):
        self.cached('partial')
        self.assertFalse(self.run_again()['cached'])
        self.assertEqual((1, 2, 'ok'), (self.calls, self.written()['resolver'], self.written()['status']))
        self.cached('ok')
        self.assertTrue(self.run_again()['cached'])
        self.assertEqual(1, self.calls)
        self.cached('partial', 2)
        report = self.run_again()
        self.assertTrue(report['cached'])
        self.assertEqual(('partial', 1), (report['status'], self.calls))

    def test_the_old_file_is_kept_when_the_new_resolution_is_not_cacheable(self):
        self.cached('partial')
        with open(self.path) as f:
            old = f.read()
        for resolution in ({'status': 'failed', 'artifacts': [], 'failed': [], 'unresolvable': [], 'error': 'x'},
                           {'status': 'ok', 'mode': 'none', 'modules': 1, 'artifacts': [], 'failed': [],
                            'unresolvable': [], 'error': None}):
            def resolve_repository(repo, cache, log_path, tracto_jar):
                with open(log_path, 'a') as log:
                    log.write('Could not transfer artifact a:b:pom:1 from/to central (https://x/): status code: 429\n'
                              if resolution['status'] == 'ok' else '')
                return resolution
            with mock.patch.object(rm, 'resolve_repository', resolve_repository):
                report = rm.run(self.repo, self.cache)
            self.assertFalse(report['cached'])
            self.assertEqual(resolution['status'], report['status'])
            with open(self.path) as f:
                self.assertEqual(old, f.read())



if __name__ == '__main__':
    unittest.main()
