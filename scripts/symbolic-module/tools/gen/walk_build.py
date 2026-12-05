#!/usr/bin/env python3
"""Builds a project and runs its target tests the way RQ2 does (`rqs/bash/rq2_correctness_all.sh`), with the first
JDK, 8 to 27, that builds it.

Tests: ../../.venv/bin/python -m unittest tools/gen/test_walk_build.py

The JDKs are tried from the Java version the pom declares upwards, then downwards. A build that fails or times out
is recorded and the next JDK is tried; with the first build that succeeds the target tests run once (failing tests
are a result, not a reason to change JDK). A target passes when its test method ran and every run of it (parameterized
and repeated tests have several) passed. Every command runs the `mvn` of the PATH found once (maven_path), with the
file locks of the Maven resolver (the builds of the walk run in parallel on one ~/.m2).
"""
import collections
import contextlib
import os
import re
import shutil
import subprocess
import sys
import threading
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'deps'))

from generate import run_process, sha256_file  # noqa: E402
import resolve_maven  # noqa: E402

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
# + -Dsigstore.skip=true (2026-12-01, also in the RQ2 scripts): the `sign` goal of sigstore-maven-plugin opens a browser
# to log in and waits (mercadopago/sdk-java timed out three times); a signature is no part of a build, as gpg's.
RQ2_FLAGS = ['-Dgpg.skip=true', '-Dspotless.check.skip=true', '-Dmaven.compiler.failOnWarning=false',
             '-Dcheckstyle.skip=true', '-Dlicense.skip=true', '-Drat.skip=true', '-Ddependency-check.skip=true',
             '-Dsigstore.skip=true']
MAVEN_SETTINGS = resolve_maven.MAVEN_SETTINGS  # the settings of the tools (-s), one definition
# The file locks of the Maven resolver, as tools/deps/resolve_maven.py: the parallel builds of the walk write the same
# local repository (~/.m2) at once.
MAVEN_LOCKS = ['-Daether.syncContext.named.factory=file-lock', '-Daether.syncContext.named.nameMapper=file-gav']
# The tests: a failing target does not skip the later modules (the results come from the reports); argLine blanked as
# RQ2 does (rqs/src/main/java/star/tracto/rqs/mutation/Main.java, `mvn test -DargLine=`).
TEST_FLAGS = ['-Dsurefire.failIfNoSpecifiedTests=false', '-DfailIfNoTests=false', '-Dmaven.test.failure.ignore=true',
              '-DargLine=']
DEFAULT_ORDER = [21, 17, 11, 8, 25, 26, 27]
MAVEN_CHECK_SECONDS = 120

_MVN = None  # the absolute path of mvn, found once (maven_path)
_MVN_LOCK = threading.Lock()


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


def multi_module(repo):
    """Whether the root pom.xml of the repository has modules (a `<modules>` of the project with a `<module>`; the
    modules of profiles left out); None when it is missing or does not parse."""
    try:
        with open(os.path.join(repo, 'pom.xml'), 'rb') as f:
            root = ET.fromstring(f.read())
    except (OSError, ET.ParseError):
        return None
    return any((m.text or '').strip() for block in _children(root, 'modules') for m in _children(block, 'module'))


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
        found = _java_major(out.stderr)
        if found != major:
            raise RuntimeError('JDK %d: %s runs Java %s' % (major, home, found))


def maven_path():
    """The `mvn` of the PATH as an absolute path, symlinks resolved, found once: every build of the walk uses the same
    Maven, whatever happens to the PATH or to a `current` link meanwhile. Raises when there is none."""
    global _MVN
    with _MVN_LOCK:
        if _MVN is None:
            found = shutil.which('mvn')
            if not found:
                raise RuntimeError('mvn is not on the PATH')
            _MVN = os.path.realpath(found)
        return _MVN


def _java_major(text):
    match = re.search(r'version:? "?(\d+)(?:\.(\d+))?', text)
    return None if not match else int(match.group(2)) if match.group(1) == '1' else int(match.group(1))


def check_maven():
    """`<mvn> -v` with each JDK (JAVA_HOME set as for a build): {'mvn': path, 'versions': {major: 'Apache Maven ...'
    line}}. Raises with the JDK and the output when Maven fails, hangs or runs on another Java (a ~/.mavenrc that sets
    JAVA_HOME, a Maven that needs a newer Java, ...)."""
    mvn = maven_path()
    versions = {}
    for major in JDK_VERSIONS:
        try:
            out = subprocess.run([mvn, '-v'], capture_output=True, text=True, env=_env(major),
                                 timeout=MAVEN_CHECK_SECONDS)
        except subprocess.TimeoutExpired:
            raise RuntimeError('Maven with JDK %d: %s -v did not end in %d s' % (major, mvn, MAVEN_CHECK_SECONDS)) \
                from None
        text = out.stdout + out.stderr
        line = re.search(r'^Apache Maven .*$', text, re.M)
        java = re.search(r'^Java version: .*$', text, re.M)
        found = _java_major(java.group(0)) if java else None
        if out.returncode != 0 or not line or found != major:
            raise RuntimeError('Maven with JDK %d (%s): %s -v gives exit %d, Java %s\n%s'
                               % (major, os.path.expanduser(JDK_HOMES[major]), mvn, out.returncode, found, text))
        versions[major] = line.group(0).strip()
    return {'mvn': mvn, 'versions': versions}


def _env(jdk):
    home = os.path.expanduser(JDK_HOMES[jdk])
    return dict(os.environ, JAVA_HOME=home, PATH=home + '/bin' + os.pathsep + os.environ.get('PATH', ''))


# `mvn` passes its arguments twice (argv and the exported MAVEN_CMD_LINE_ARGS, bin/mvn:192-195) against ARG_MAX of
# 1,048,576 bytes on macOS, so labsai/eddi (selector 986,986 bytes) and equinor/neqsim (609,789 bytes) failed with
# "Argument list too long" and no test ran. The largest selector that ran is 390,656 bytes (atmosphere/atmosphere), so
# 400,000 keeps every command so far unchanged; a longer selector goes through .mvn/maven.config. The limit is for
# macOS: Linux refuses any single argument or environment string over 128 KiB (MAX_ARG_STRLEN), so a walk there
# needs a lower one.
SELECTOR_IN_CONFIG = 400_000


def _test_selector(targets):
    by_class = collections.defaultdict(set)
    for t in targets:
        by_class[t.cls].add(t.name)
    return ','.join('%s#%s' % (cls, '+'.join(sorted(by_class[cls]))) for cls in sorted(by_class))


def _clean_reports(repo):
    for path in list(_report_files(repo)):
        os.remove(path)


def _log_size(log_path):
    try:
        return os.path.getsize(log_path)
    except OSError:
        return 0


def _network_failure(log_path, start):
    """Whether the log, from byte `start` on, shows a network failure (resolve_maven.network_lines, the one definition)."""
    try:
        with open(log_path, 'rb') as f:
            f.seek(start)
            text = f.read().decode('utf-8', 'replace')
    except OSError:
        return False
    return bool(resolve_maven.network_lines(text))


def settings_args():
    """The `-s` option of every Maven call of the walk: [] when $TRACTO_MAVEN_SETTINGS is empty."""
    return resolve_maven.settings_args()


def settings_record():
    """The settings file of the Maven calls and its sha256 (runs.json), None without one."""
    return resolve_maven.settings_record()


def build_and_test(repo, targets, log_path, timeout=1800):
    """Builds the repository with the first JDK that can (`mvn clean install -DskipTests`, the flags of RQ2) and runs
    the targets once with it: {'jdk', 'attempts': [{'jdk', 'build', 'network'}], 'test': run or None,
    'bad_reports': [relative paths of the reports that do not parse], 'results': {(cls, name): passed},
    'reported': targets that appear in the reports}. `network`: the output of that build shows a network failure.
    Without a JDK that builds, jdk and reported are None and results is empty. A target without a run is False.
    A selector longer than SELECTOR_IN_CONFIG bytes is not an argument of the test command: the line `-Dtest=<selector>`
    is appended to `<repo>/.mvn/maven.config` for that run only (an existing file is kept, a missing one is created
    with its `.mvn`) and the repository is restored byte for byte afterwards; the log shows the line."""
    try:
        with open(os.path.join(repo, 'pom.xml'), encoding='utf-8', errors='replace') as f:
            declared = declared_java_version(f.read())
    except OSError:
        declared = None
    out = {'jdk': None, 'attempts': [], 'test': None, 'results': {}, 'bad_reports': [], 'reported': None}
    mvn = maven_path()
    for jdk in jdk_order(declared):
        env = _env(jdk)
        start = _log_size(log_path)
        # -U: a dependency that a network outage left marked as missing in ~/.m2 is asked again
        build = run_process([mvn, '-B', '-ntp', '-U'] + settings_args() + MAVEN_LOCKS + ['clean', 'install', '-DskipTests']
                            + RQ2_FLAGS, log_path, repo, timeout, env=env)
        out['attempts'].append({'jdk': jdk, 'build': build, 'network': _network_failure(log_path, start)})
        if build['exit'] != 0 or build['timeout']:
            continue
        _clean_reports(repo)
        # -fn: a module whose tests cannot even start (e.g. Quarkus tests without Docker) does not skip the later
        # modules; the results come from the reports
        selector = _test_selector(targets)
        in_config = len(selector.encode('utf-8')) > SELECTOR_IN_CONFIG
        command = ([mvn, '-B', '-ntp', '-fn'] + settings_args() + MAVEN_LOCKS
                   + ['test'] + ([] if in_config else ['-Dtest=' + selector]) + TEST_FLAGS + RQ2_FLAGS)
        out['jdk'] = jdk
        if in_config:
            with open(log_path, 'a', encoding='utf-8') as log:
                log.write('# .mvn/maven.config: -Dtest=' + selector + '\n')
            with _maven_config_line('-Dtest=' + selector, repo):
                out['test'] = run_process(command, log_path, repo, timeout, env=env)
        else:
            out['test'] = run_process(command, log_path, repo, timeout, env=env)
        out['results'], out['reported'], out['bad_reports'] = _target_results(repo, targets)
        break
    return out


@contextlib.contextmanager
def _maven_config_line(line, repo):
    """`line` appended to <repo>/.mvn/maven.config inside the block; afterwards the file is as it was, byte for byte,
    or removed together with `.mvn` when this call created them."""
    folder = os.path.join(repo, '.mvn')
    path = os.path.join(folder, 'maven.config')
    made_folder = not os.path.isdir(folder)
    try:
        with open(path, 'rb') as f:
            before = f.read()
    except OSError:
        before = None
    try:
        os.makedirs(folder, exist_ok=True)
        head = b'' if before is None or before == b'' or before.endswith(b'\n') else b'\n'
        with open(path, 'wb') as f:
            f.write((before or b'') + head + line.encode('utf-8') + b'\n')
        yield
    finally:
        if before is not None:
            with open(path, 'wb') as f:
                f.write(before)
        else:
            try:
                os.remove(path)
            except OSError:
                pass
            if made_folder:
                shutil.rmtree(folder, ignore_errors=True)


def _target_results(repo, targets):
    """Passed or not for each target; the display-name runs (`[1] a, b`) of a class go to its only target without
    a run of its own; with the number of targets that have runs and the paths of the reports that do not parse."""
    runs, bad = _read(repo)
    found = _by_method(runs)
    results = {(t.cls, t.name): found.get((t.cls, t.name), False) for t in targets}
    reported = {k for k in results if k in found}
    bracket = collections.defaultdict(list)
    for cls, name, passed in runs:
        if name.startswith('['):
            bracket[cls].append(passed)
    for cls, passes in bracket.items():
        missing = [k for k in results if k[0] == cls and k not in found]
        if len(missing) == 1:
            results[missing[0]] = all(passes)
            reported.add(missing[0])
    return results, sum((t.cls, t.name) in reported for t in targets), bad
