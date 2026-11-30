#!/usr/bin/env python3
"""Builds a project and runs its target tests the way RQ2 does (`rqs/bash/rq2_correctness_all.sh`), with the first
JDK, 8 to 27, that builds it.

Tests: ../../.venv/bin/python -m unittest tools/gen/test_walk_build.py

The JDKs are tried from the Java version the pom declares upwards, then downwards. A build that fails or times out
is recorded and the next JDK is tried; with the first build that succeeds the target tests run once (failing tests
are a result, not a reason to change JDK). A target passes when its test method ran and every run of it (parameterized
and repeated tests have several) passed.
"""
import collections
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
from generate import run_process  # noqa: E402

JDK_VERSIONS = [8, 11, 17, 21, 25, 26, 27]
_SDKMAN = '~/.sdkman/candidates/java/'
JDK_HOMES = {
    8: '~/Library/Java/JavaVirtualMachines/corretto-1.8.0_482/Contents/Home',
    11: _SDKMAN + '11.0.30-amzn',
    17: _SDKMAN + '17.0.21.1.2-amzn',
    21: _SDKMAN + '21.0.6-amzn',
    25: _SDKMAN + '25.0.5.1.2-amzn',
    26: _SDKMAN + '26.0.2.0+11.1-amzn',
    27: _SDKMAN + '27.0.1.1.4-amzn',
}
# `rqs/bash/rq2_correctness_all.sh:88`
RQ2_FLAGS = ['-Dgpg.skip=true', '-Dspotless.check.skip=true', '-Dmaven.compiler.failOnWarning=false',
             '-Dcheckstyle.skip=true', '-Dlicense.skip=true', '-Drat.skip=true', '-Ddependency-check.skip=true']
DEFAULT_ORDER = [21, 17, 11, 8, 25, 26, 27]


def _local(tag):
    return tag.rsplit('}', 1)[-1]


def _children(element, name):
    return [c for c in element if _local(c.tag) == name]


def _version(text):
    match = re.fullmatch(r'(?:1\.)?(\d+)', (text or '').strip())
    return int(match.group(1)) if match else None


def declared_java_version(pom):
    """The Java version the root pom declares (`maven.compiler.release`, the release of maven-compiler-plugin,
    `maven.compiler.target`, `maven.compiler.source`, the plugin's source, `java.version`; the first that gives a
    version, `${property}` resolved from the properties; 1.8 is 8), or None."""
    try:
        root = ET.fromstring(pom)
    except ET.ParseError:
        return None
    properties = {}
    for block in _children(root, 'properties'):
        for p in block:
            properties[_local(p.tag)] = (p.text or '').strip()

    def resolve(text):
        for _ in range(5):
            match = re.fullmatch(r'\$\{([^}]+)\}', (text or '').strip())
            if not match:
                break
            text = properties.get(match.group(1))
        return _version(text)

    def plugin(name):
        for p in root.iter():
            if _local(p.tag) == 'plugin' and any(_local(c.tag) == 'artifactId' and (c.text or '').strip() ==
                                                  'maven-compiler-plugin' for c in p):
                for configuration in _children(p, 'configuration'):
                    for c in _children(configuration, name):
                        return c.text
        return None

    candidates = [properties.get('maven.compiler.release'), plugin('release'), properties.get('maven.compiler.target'),
                  properties.get('maven.compiler.source'), plugin('source'), properties.get('java.version')]
    for text in candidates:
        version = resolve(text)
        if version is not None:
            return version
    return None


def jdk_order(declared):
    """The JDKs to try: those from the declared version up (ascending), then the older ones (descending)."""
    if declared is None:
        return list(DEFAULT_ORDER)
    return [v for v in JDK_VERSIONS if v >= declared] + [v for v in reversed(JDK_VERSIONS) if v < declared]


def _report_files(repo):
    for folder, dirs, files in os.walk(repo):
        dirs[:] = [d for d in dirs if d != '.git']
        if folder.replace(os.sep, '/').endswith('/target/surefire-reports'):
            for name in files:
                if name.startswith('TEST-') and name.endswith('.xml'):
                    yield os.path.join(folder, name)


def _read(repo):
    """The reports of the repository: every testcase (class, name as reported, passed) and the relative paths
    (sorted) of the reports that do not parse (cut by a kill, ...): their tests count as not run."""
    runs = []
    bad = []
    for path in sorted(_report_files(repo)):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            bad.append(os.path.relpath(path, repo))
            continue
        for case in root.iter('testcase'):
            passed = not any(_local(c.tag) in ('failure', 'error', 'skipped') for c in case)
            runs.append((case.get('classname') or '', case.get('name') or '', passed))
    return runs, sorted(bad)


def _by_method(runs):
    results = {}
    for cls, name, passed in runs:
        method = re.split(r'[(\[]', name, 1)[0]
        if method:
            results[(cls, method)] = results.get((cls, method), True) and passed
    return results


def surefire_results(repo):
    """(class binary name, method) -> passed, from every `TEST-*.xml` of a `target/surefire-reports` folder of the
    repository. A run `m(String)[1]` or `m()[2]` belongs to `m`, which passes when all its runs do; a run whose name
    starts with `[` (a display name) has no method here."""
    return _by_method(_read(repo)[0])


def check_jdks():
    """Raises when a JDK home is missing or its `java -version` is not the major version of its home."""
    for major, home in JDK_HOMES.items():
        home = os.path.expanduser(home)
        if not os.path.isdir(home):
            raise RuntimeError('JDK %d: %s is missing' % (major, home))
        out = subprocess.run([home + '/bin/java', '-version'], capture_output=True, text=True)
        match = re.search(r'version "(\d+)(?:\.(\d+))?', out.stderr)
        found = None if not match else int(match.group(2)) if match.group(1) == '1' else int(match.group(1))
        if found != major:
            raise RuntimeError('JDK %d: %s runs Java %s' % (major, home, found))


def _env(jdk):
    home = os.path.expanduser(JDK_HOMES[jdk])
    return dict(os.environ, JAVA_HOME=home, PATH=home + '/bin' + os.pathsep + os.environ.get('PATH', ''))


def _test_selector(targets):
    by_class = collections.defaultdict(set)
    for t in targets:
        by_class[t.cls].add(t.name)
    return ','.join('%s#%s' % (cls, '+'.join(sorted(by_class[cls]))) for cls in sorted(by_class))


def _clean_reports(repo):
    for path in list(_report_files(repo)):
        os.remove(path)


def build_and_test(repo, targets, log_path, timeout=1800):
    """Builds the repository with the first JDK that can (`mvn clean install -DskipTests`, the flags of RQ2) and runs
    the targets once with it: {'jdk', 'attempts': [{'jdk', 'build'}], 'test': run or None,
    'bad_reports': [relative paths of the reports that do not parse], 'results': {(cls, name): passed}}. Without a JDK that builds, jdk is None and results is empty. A target without a run is False."""
    try:
        with open(os.path.join(repo, 'pom.xml'), encoding='utf-8', errors='replace') as f:
            declared = declared_java_version(f.read())
    except OSError:
        declared = None
    out = {'jdk': None, 'attempts': [], 'test': None, 'results': {}, 'bad_reports': []}
    for jdk in jdk_order(declared):
        env = _env(jdk)
        build = run_process(['mvn', '-B', '-ntp', 'clean', 'install', '-DskipTests'] + RQ2_FLAGS, log_path, repo,
                            timeout, env=env)
        out['attempts'].append({'jdk': jdk, 'build': build})
        if build['exit'] != 0 or build['timeout']:
            continue
        _clean_reports(repo)
        command = ['mvn', '-B', '-ntp', 'test', '-Dtest=' + _test_selector(targets),
                   '-Dsurefire.failIfNoSpecifiedTests=false', '-DfailIfNoTests=false'] + RQ2_FLAGS
        out['jdk'] = jdk
        out['test'] = run_process(command, log_path, repo, timeout, env=env)
        out['results'], out['bad_reports'] = _target_results(repo, targets)
        break
    return out


def _target_results(repo, targets):
    """Passed or not for each target; the display-name runs (`[1] a, b`) of a class go to its only target without
    a run of its own; with the paths of the reports that do not parse."""
    runs, bad = _read(repo)
    found = _by_method(runs)
    results = {(t.cls, t.name): found.get((t.cls, t.name), False) for t in targets}
    bracket = collections.defaultdict(list)
    for cls, name, passed in runs:
        if name.startswith('['):
            bracket[cls].append(passed)
    for cls, passes in bracket.items():
        missing = [k for k in results if k[0] == cls and k not in found]
        if len(missing) == 1:
            results[missing[0]] = all(passes)
    return results, bad
