"""Tests of tools/maven-settings.xml: the copy of Maven Central first, Central for the files the copy lacks.

`test_maven_copy_first` and `test_classifier_network_failures` run the real Maven against fake repositories on 127.0.0.1
(nothing leaves the machine); they need `mvn`, a JDK 21 and TRACTO_MAVEN_IT=1.
"""
import http.server
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest import mock
import xml.etree.ElementTree as ET
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(os.path.dirname(HERE), 'deps'))
import resolve_maven as rm  # noqa: E402

SETTINGS = rm.MAVEN_SETTINGS
EU_URL = 'https://maven-central-eu.storage-download.googleapis.com/maven2/'
JDK21 = os.path.expanduser('~/.sdkman/candidates/java/21.0.6-amzn')
M2 = os.path.expanduser('~/.m2/repository')


def strip(element):
    for node in element.iter():
        node.tag = node.tag.split('}', 1)[1] if node.tag.startswith('{') else node.tag
    return element


class SettingsTest(unittest.TestCase):
    def test_settings_copy_first(self):
        root = strip(ET.parse(SETTINGS).getroot())
        self.assertIsNone(root.find('mirrors'))
        active = [a.text.strip() for a in root.findall('activeProfiles/activeProfile')]
        self.assertEqual(['copy-first'], active)
        profile = [p for p in root.findall('profiles/profile') if p.findtext('id') == 'copy-first']
        self.assertEqual(1, len(profile))
        for kind, group in (('repository', 'repositories'), ('pluginRepository', 'pluginRepositories')):
            repos = profile[0].findall(f'{group}/{kind}')
            self.assertEqual('google-central', repos[0].findtext('id'))
            self.assertEqual(EU_URL, repos[0].findtext('url').strip())
            self.assertEqual('true', repos[0].findtext('releases/enabled').strip())
            self.assertEqual('false', repos[0].findtext('snapshots/enabled').strip())


class FakeRepository:
    """A Maven repository on 127.0.0.1 (free port): mode `serve` serves a folder, an HTTP status (404, 429, 503)
    refuses everything with it."""

    def __init__(self, mode, root=None):
        self.requests = []  # (method, status, path)
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                self.answer(True)

            def do_HEAD(self):
                self.answer(False)

            def answer(self, body):
                path = self.path.split('?')[0].lstrip('/')
                data = b''
                if mode != 'serve':
                    code = int(mode)
                else:
                    file = os.path.join(root, path)
                    code = 200 if os.path.isfile(file) else 404
                    if code == 200:
                        with open(file, 'rb') as f:
                            data = f.read()
                outer.requests.append((self.command, code, path))
                self.send_response(code)
                self.send_header('Content-Length', str(len(data)))
                self.end_headers()
                if body and data:
                    self.wfile.write(data)

            def log_message(self, *args):
                pass

        self.server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.url = f'http://127.0.0.1:{self.server.server_address[1]}/'
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()

    def lib_requests(self):
        return [r for r in self.requests if r[2].startswith('com/example/')]


def mvn_available():
    return shutil.which('mvn') is not None and os.path.isdir(JDK21)


@unittest.skipUnless(os.environ.get('TRACTO_MAVEN_IT') == '1', 'TRACTO_MAVEN_IT=1 runs Maven against fake repositories')
@unittest.skipUnless(mvn_available(), 'needs mvn and a JDK 21')
@unittest.skipUnless(os.path.isdir(os.path.join(M2, 'org/apache/maven/plugins/maven-dependency-plugin')),
                     'the dependency plugin is not in ~/.m2 (read only, to serve it offline)')
class MavenCopyFirstTest(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.work, True)
        self.files = os.path.join(self.work, 'files')
        lib = os.path.join(self.files, 'com/example/lib')
        os.makedirs(os.path.join(lib, '1.0'))
        with open(os.path.join(lib, '1.0/lib-1.0.pom'), 'w') as out:
            out.write('<project><modelVersion>4.0.0</modelVersion><groupId>com.example</groupId>'
                      '<artifactId>lib</artifactId><version>1.0</version></project>')
        with zipfile.ZipFile(os.path.join(lib, '1.0/lib-1.0.jar'), 'w') as z:
            z.writestr('a.txt', 'a')
        with open(os.path.join(lib, 'maven-metadata.xml'), 'w') as out:
            out.write('<metadata><groupId>com.example</groupId><artifactId>lib</artifactId><versioning>'
                      '<release>1.0</release><versions><version>1.0</version></versions></versioning></metadata>')
        # the plugin, offline: ~/.m2 served read only, as a plugin repository after the copy (no dependency of the test)
        self.plugins = FakeRepository('serve', M2)
        self.addCleanup(self.plugins.close)
        self.pom = os.path.join(self.work, 'pom.xml')

    def repositories(self, copy_mode, central_mode):
        """The fake copy and Central, and the settings file that points to them (the plugins served offline)."""
        copy = FakeRepository(copy_mode, self.files)
        central = FakeRepository(central_mode, self.files)
        self.addCleanup(copy.close)
        self.addCleanup(central.close)
        with open(SETTINGS) as f:
            text = f.read()
        self.assertIn(EU_URL, text)
        text = text.replace(EU_URL, copy.url)
        text = text.replace('</pluginRepositories>', f'<pluginRepository><id>test-plugins</id><url>{self.plugins.url}'
                            '</url></pluginRepository></pluginRepositories>', 1)
        text = text.replace('<profiles>', f'<mirrors><mirror><id>central</id><url>{central.url}</url>'
                            '<mirrorOf>central</mirrorOf></mirror></mirrors><profiles>', 1)
        settings = os.path.join(self.work, 'settings.xml')
        with open(settings, 'w') as out:
            out.write(text)
        return copy, central, settings

    def run_maven(self, copy_mode, central_mode, version):
        copy, central, settings = self.repositories(copy_mode, central_mode)
        with open(self.pom, 'w') as out:
            out.write('<project><modelVersion>4.0.0</modelVersion><groupId>t</groupId><artifactId>t</artifactId>'
                      '<version>1</version><packaging>pom</packaging><dependencies><dependency>'
                      f'<groupId>com.example</groupId><artifactId>lib</artifactId><version>{version}</version>'
                      '</dependency></dependencies></project>')
        local = os.path.join(self.work, 'repo-' + str(len(os.listdir(self.work))))
        env = dict(os.environ, JAVA_HOME=JDK21)
        done = subprocess.run(['mvn', '-B', '-ntp', '-s', settings, f'-Dmaven.repo.local={local}', '-f', self.pom,
                               rm.DEPENDENCY_PLUGIN + ':resolve'], env=env, stdin=subprocess.DEVNULL,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=300)
        return done, copy, central

    def test_maven_copy_first(self):
        # the copy refuses the file (404) or the request (429): the file comes from Central
        for mode in ('404', '429'):
            done, copy, central = self.run_maven(mode, 'serve', '1.0')
            self.assertEqual(0, done.returncode, done.stdout)
            self.assertIn(('GET', 200, 'com/example/lib/1.0/lib-1.0.jar'), central.requests, mode)
            self.assertTrue(copy.lib_requests(), mode)
        # a working copy: Central receives only the maven-metadata.xml requests, here of a version range
        done, copy, central = self.run_maven('serve', '404', '[1.0,2.0)')
        self.assertEqual(0, done.returncode, done.stdout)
        self.assertIn(('GET', 200, 'com/example/lib/1.0/lib-1.0.jar'), copy.requests)
        self.assertTrue(central.lib_requests())
        self.assertEqual([], [r for r in central.lib_requests() if not r[2].endswith('maven-metadata.xml')])
        # neither has the file: a real absence, no network failure
        done, copy, central = self.run_maven('404', '404', '1.0')
        self.assertNotEqual(0, done.returncode)
        self.assertEqual([], rm.network_lines(done.stdout), done.stdout)
        # the copy does not have it and Central refuses (429): a network failure
        done, copy, central = self.run_maven('404', '429', '1.0')
        self.assertNotEqual(0, done.returncode)
        self.assertTrue(rm.network_lines(done.stdout), done.stdout)

    def resolve_classifier(self, copy_mode, central_mode, classifier, declared_mode=None):
        """The resolver's own calls (rm.copy_dependencies) on a project that depends on com.example:lib:1.0: the
        binaries, then the jars of `classifier`, which no fake repository has. `declared_mode`: the project declares a
        third fake repository. Returns the log of the classifier call and the jars it copied."""
        copy, central, settings = self.repositories(copy_mode, central_mode)
        repositories = ''
        if declared_mode:
            declared = FakeRepository(declared_mode, self.files)
            self.addCleanup(declared.close)
            repositories = f'<repositories><repository><id>declared-repo</id><url>{declared.url}</url></repository>' \
                           '</repositories>'
        project = tempfile.mkdtemp(dir=self.work)
        with open(os.path.join(project, 'pom.xml'), 'w') as out:
            out.write('<project><modelVersion>4.0.0</modelVersion><groupId>t</groupId><artifactId>t</artifactId>'
                      f'<version>1</version><packaging>pom</packaging>{repositories}<dependencies><dependency>'
                      '<groupId>com.example</groupId><artifactId>lib</artifactId><version>1.0</version>'
                      '</dependency></dependencies></project>')
        env = {'TRACTO_MAVEN_SETTINGS': settings, 'JAVA_HOME': JDK21,
               'MAVEN_OPTS': '-Dmaven.repo.local=' + os.path.join(project, 'local')}
        binaries_log, log = os.path.join(project, 'binaries.log'), os.path.join(project, 'maven.log')
        with mock.patch.dict(os.environ, env):
            status = rm.copy_dependencies(project, os.path.join(project, 'binaries'), binaries_log)
            with open(binaries_log) as f:
                self.assertEqual(0, status, f.read())
            rm.copy_dependencies(project, os.path.join(project, 'out'), log, classifier=classifier, fail_at_end=True)
        with open(log) as f:
            text = f.read()
        copied = [name for _, _, names in os.walk(os.path.join(project, 'out')) for name in names]
        return text, copied

    def test_classifier_network_failures(self):
        # the dependency plugin logs a sources or javadoc jar it could not resolve only at debug: the copy does not
        # have it and Central refuses (429), or the copy refuses: a network failure, a Central line
        for copy_mode, central_mode, classifier, repository in (('serve', '429', 'sources', 'central'),
                                                                 ('serve', '429', 'javadoc', 'central'),
                                                                 ('429', 'serve', 'sources', 'google-central')):
            log, copied = self.resolve_classifier(copy_mode, central_mode, classifier)
            case = f'copy {copy_mode}, Central {central_mode}, {classifier}\n{log}'
            self.assertEqual([], copied, case)
            self.assertIn(f'error resolving: com.example:lib:jar:{classifier}:1.0', log, case)
            lines = rm.network_lines(log)
            self.assertTrue(lines, case)
            self.assertTrue(rm.central_lines(lines), case)
            self.assertTrue(all(f'from/to {repository} (' in line for line in lines), case)
            # the stack trace cut to its exception
            details = [line for line in log.splitlines() if line.lstrip().startswith(('at ', 'Caused by:'))]
            self.assertEqual([], details, case)
        # neither has it: a real absence, logged, no network line
        log, copied = self.resolve_classifier('serve', 'serve', 'sources')
        self.assertEqual([], copied, log)
        self.assertIn('Could not find artifact com.example:lib:jar:sources:1.0', log)
        self.assertEqual([], rm.network_lines(log), log)
        # a repository the project declares refuses (503): a network line that names it, not a Central line
        log, copied = self.resolve_classifier('serve', 'serve', 'sources', declared_mode='503')
        lines = rm.network_lines(log)
        self.assertTrue(lines, log)
        self.assertEqual([], rm.central_lines(lines), log)


if __name__ == '__main__':
    unittest.main()
