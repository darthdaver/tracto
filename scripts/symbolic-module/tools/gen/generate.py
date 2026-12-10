#!/usr/bin/env python3
"""Generation of the training datasets over the repositories of the SEART list (Maven repositories only).

Replaces bash/oracles-dataset.sh, bash/tokens-dataset.sh and bash/dataset-parallel.sh for the generation: the same jar,
configuration and dependency resolution as the A/B runs (tools/ab/ab.py, dataset v4), with the scheduling a run of
weeks needs. Requirements: Python 3.9+, git, Maven (`mvn` on the PATH), zstd (`brew install zstd`, `apt install zstd`),
pgrep and ps, the JDK of TRACTO_JAVA_HOME (default: the project-local Corretto 21.0.6), the JDK sources in lib/.

Subcommands:
  select [--info CSV] [--out CSV] [-j N]
      The Maven repositories of the list: for each repository of the SEART information file (id, name, lastCommitSHA,
      codeLines), whether a `pom.xml` exists at the root at that commit (one request to raw.githubusercontent.com, no
      clone). Resumable (the answers are kept in <out>.jsonl; the requests that failed are asked again). Writes the
      Maven repositories (id, name, commit, codeLines), the smallest first.
  run <run-dir> --jar JAR [--config JSON] [--repos CSV] [-j/--jobs N] [--xmx 12g] [--jvm-option OPTION]... [--oracles-timeout S]
      [--tokens-timeout S] [--min-free-disk-gb G] [--retry-failed | --retry-timeouts] [--only id,...] [--limit N]
      [--keep-repos] [--deps-cache DIR] [--accept-incomplete-deps] [--force]
      Generates the oracles and the tokens datasets of the repositories of --repos, in its order: give it the file
      written by tools/gen/run_order.py (the order decides what is done when the run is stopped). At most N
      repositories at a time. At each start:
        - it refuses to start (exit status 1) while processes name a path of <run-dir> in their command line: the
          JVMs, zstd or Maven of an earlier start killed with `kill -9` would write into the outputs of this one; stop
          them, or start with --force;
        - it writes <run-dir>/manifests/<UTC time>.json: the arguments, the sha256 of the jar, configuration, list,
          generate.py and tools/deps/resolve_maven.py, the git commit and whether the code of the run is modified
          (src, tools/gen, tools/deps; null when git fails), the Maven settings file of the Maven calls (`mavenSettings`: path
          and sha256; null without one), the versions of the tools, the source of the list.
      For each repository:
        1. clones the pinned commit only (no history) into <run-dir>/work/<id> and writes
           <run-dir>/fingerprints/<id>.tsv before anything writes into the clone: path, sha256 of the code without
           comments and whitespace (read as UTF-8, a leading BOM dropped, CR line terminators turned into LF), lines of
           every Java file; a symlink is recorded (sha256 `symlink`), not followed; .git and the `target` folders next
           to a pom.xml are left out; a clone that fails while github.com does not answer (the machine asleep or
           just awake) is not a failure: the runner waits and clones again (`cloneAttemptsWithoutNetwork` in the
           status), until a STOP file or a signal;
        2. skips it when no test file under a `src/test` folder imports JUnit (`org.junit`): nothing to generate;
        3. resolves its dependencies (tools/deps/resolve_maven.py; a failure is logged, the generation goes on without
           them, as in the A/B runs, except a network failure: below) and writes <run-dir>/dependencies/<id>.tsv: their coordinates and the licences
           their POMs declare;
        4. runs the oracles stage, then the tokens stage when it produced datapoints (the JVM of both with the heap
           limit and the options given with --jvm-option, once per option and with `=` as they start with a dash:
           `--jvm-option=-XX:hashCode=2`; `jvmOptions` in the status); each stage has a heap limit and a
           timeout (the whole process tree is killed; the limit counts the time the machine is awake, not the time it
           sleeps). The outputs go to <run-dir>/output (the layout of the bash
           scripts: output/raw-tokens-dataset-training/<id>/..., and the tokens statistics directly in their folder,
           output/statistics-tokens-dataset-training/oracles-datapoints-<id>-<n>.json);
        5. when done, compresses every JSON output to `.json.zst` (zstd -3, checked with `zstd -t`, the JSON removed;
           read one with `zstd -dc <file>.json.zst`); a file that fails stays uncompressed and the repository fails
           (`compression failed`, the file in `failedPath`, the error in `error`);
        6. writes <run-dir>/status/<id>.json, last: done, skipped, failed or timeout, the reason, the time (`wall_s`,
           and `asleep_s`: the part of it the machine was asleep), CPU and peak memory of each stage, the datapoints, the dependencies, the source of the Java version, the manifest of
           the start (`manifest`) and the time it ended (`finishedAt`, UTC). The outputs of a repository that is not
           done are removed; the clone of a done or skipped one is deleted (--keep-repos keeps it).
      Maven settings: every Maven call (the resolver of the dependencies) passes `-s tools/maven-settings.xml`, which
      asks a copy of Maven Central first and Central for the files it lacks (Central answered 429), and `-U` (a retry asks again what ~/.m2
      marked missing). $TRACTO_MAVEN_SETTINGS replaces the path (a relative one from the folder of the start; the
      resolver gets it absolute); empty: no `-s`, Maven Central itself. The run refuses to start when the settings file
      does not exist (the error names it); the manifest records its path and sha256.
      Local Maven repository: $TRACTO_MAVEN_LOCAL_REPO (set and not empty; a relative path from the folder of the
      start; the resolver gets it absolute) is the local repository of every Maven call (`-Dmaven.repo.local`) and the
      one the licences are read from; the run creates it. Unset: ~/.m2/repository. The manifest records it
      (`mavenLocalRepository`). The clones ignore the user's and the system's git configuration
      (GIT_CONFIG_GLOBAL=/dev/null, GIT_CONFIG_NOSYSTEM=1): LFS files stay pointer files.
      Incomplete dependencies: a repository whose resolution may miss dependencies for a reason that passes fails with
      a stable reason, its outputs removed, and is never cached by the resolver. `dependencies network`: a line of
      maven.log (the report, or the log alone when the resolver was killed before its report; a sources or javadoc jar
      that failed is logged too) with `Could not transfer artifact|metadata`, `Too Many Requests`, `status code:
      429|502|503|504`, `Connection reset`, `Connect timed out`, `Read timed out`, `UnknownHostException` (a not-found
      is none: the copy and Central were both asked); the first 20 lines are in `deps.networkErrors` (with
      `deps.centralNetworkErrors`, the Central lines among all of them). Network lines that name only a repository the
      project declares (`from/to <id> (`, id not `central`/`google-central`, no Central host) do not fail a resolution
      whose report is `ok`: the generation goes on and `deps.otherRepositoriesUnreachable` is true; a `partial`/`failed`
      resolution, a missing report, or one Central line (id/host of Central or its copy, or no repository named) still
      fails. `dependencies timeout`: the resolver process hit its time limit, or a Maven call of it hit its own
      (`deps.mavenTimeouts`). `dependencies resolver`: Maven refused a POM that the resolver wrote (the report's error
      starts with `resolve_maven.REFUSED_POM`, or, with no report, `resolve_maven.refused_pom` finds the refusal in
      maven.log; the problem is in `deps.error`); a fault of the tools, so it wins over the other reasons and fails also
      with `--accept-incomplete-deps`. `--retry-failed` runs them again.
      Ways out of a repository that fails so on every retry (a dependency missing while a repository the project
      declares fails: `maven-default-http-blocker` for its http:// repositories, 401/403, a host that no longer exists;
      or a resolution that always hits its time limit): `TRACTO_MAVEN_SETTINGS= generate.py run <run-dir> ...
      --retry-failed` (Maven Central itself), and for the last pass `--only <ids> --retry-failed
      --accept-incomplete-deps`: the generation goes on without those dependencies, `done` as before,
      `incompleteDepsAccepted` is true in its status
      and `deps.networkErrors` / `deps.timeout` / `deps.mavenTimeouts` keep the evidence.
      An unexpected error of the runner fails its repository (`runner error <type>`, the traceback in
      <run-dir>/logs/<id>/runner-error.log, outputs removed, the clone kept as for any failure); the run goes on.
      Resumable: a repository with a status is not run again; the partial outputs of one without a status are removed
      before it runs. `--retry-failed`: the failed ones run again, not the timeouts. `--retry-timeouts`: the timeouts
      only, once, with the oracles and tokens limits doubled (the status keeps the one it replaces under `retry`).
      Memory: a repository starts only when the reservations of the running ones (heap + 2 GiB each) leave room in the
      memory limit (the cgroup limit of the container; on macOS the physical memory) and the memory in use (that the
      kernel cannot reclaim: the page cache left out; on macOS from vm_stat) is under 80%; at 90% the repository
      started last (not one compressing) is stopped and goes back to the front of the queue (stopped twice: failed,
      `memory pressure`).
      Disk: no repository starts when the free disk is under the minimum; the run ends when the running ones end (exit
      status 2).
      Drain: while the file <run-dir>/STOP exists, no repository starts; the run ends when the running ones end (exit
      status 3). Remove it before the next start.
      SIGINT, SIGTERM, SIGHUP: the running stages are stopped, their repositories keep no status (run again at the next
      start; exit status 1). A run that ends with all its repositories has exit status 0.
  report <run-dir>
      Totals of a run: the repositories by status and reason, datapoints, CPU hours, peak memory, the source of the
      Java version (how often it was not detected), the size of the output, the done repositories whose dependencies
      met network lines (`doneDeps`: with lines, only of repositories the projects declare, accepted incomplete).
      Writes <run-dir>/report.json.
"""
import argparse
import collections
import csv
import hashlib
import json
import os
import platform
import re
import shutil
import signal
import socket
import stat
import subprocess
import sys
import threading
import time
import traceback
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor

MODULE = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))
REPO_ROOT = os.path.abspath(os.path.join(MODULE, '..', '..'))
JAVA_HOME = os.environ.get('TRACTO_JAVA_HOME', os.path.join(REPO_ROOT, 'scripts', 'utils', 'resources', 'sdkman', 'candidates', 'java', '21.0.6-amzn'))
JAVA = os.path.join(JAVA_HOME, 'bin', 'java')
INFO_CSV = os.path.join(REPO_ROOT, 'resources', 'seart-github-repos-info.csv')
CONFIG = os.path.join(MODULE, 'src', 'main', 'resources', 'dataset', 'oracles-dataset_config.json')
RESOLVE_MAVEN = os.path.join(MODULE, 'tools', 'deps', 'resolve_maven.py')
sys.path.insert(0, os.path.dirname(RESOLVE_MAVEN))
import resolve_maven  # noqa: E402
JAVA_VERSION_ARG = 'auto'
OUT_OF_MEMORY = 'java.lang.OutOfMemoryError'
CGROUP = '/sys/fs/cgroup'
MEMINFO = '/proc/meminfo'
PLATFORM = sys.platform
GIB = 1 << 30
FINAL = ('done', 'skipped')
# Memory: admission and pressure, in percent of the limit; the overhead reserved per repository besides the heap (the
# JVM outside the heap, Maven, git)
ADMIT_PCT, PRESSURE_PCT, OVERHEAD_GIB = 80.0, 90.0, 2.0
MEMORY_KILLS_BEFORE_FAILURE = 2
CLONE_SECONDS, DEPS_SECONDS = 1800, 3600
NETWORK_WAIT_SECONDS = 60  # between two clones of a repository while the network is down
CUTOFF = '2026-03-02T00:00:00Z'
SEEDS = {'walk': 20261127, 'order': 20261128}
SEART_CSV = os.path.join(REPO_ROOT, 'resources', 'seart-github-repos-updated.csv')
SPLIT_CSV = os.path.join(REPO_ROOT, 'resources', 'issta2027-split.csv')
ZSTD_LEVEL, ZSTD_SECONDS = 3, 3600  # per file
# The repositories of the list (resources/seart-github-repos*.csv), for the manifest
SOURCE = ('SEART GitHub Search export of 2026-11-26: main language Java, at least 100 commits, 10 contributors, 10 stars, '
          '50 issues, last commit on or after 2026-03-15; forks and non-permissive licences removed (tools/gen/repo_list.py)')
# The code of a run: the module, the runner and the resolver (gitDirty)
CODE_PATHS = ('scripts/symbolic-module/src', 'scripts/symbolic-module/tools/gen', 'scripts/symbolic-module/tools/deps')


def log(message):
    print(time.strftime('%H:%M:%S ') + message, flush=True)


def read_text(path, errors=None):
    with open(path, errors=errors) as f:
        return f.read()


def read_json(path):
    with open(path) as f:
        return json.load(f)


def write_json(path, value):
    """Atomically (a status is either absent or complete)."""
    temporary = f'{path}.tmp{os.getpid()}'
    with open(temporary, 'w') as f:
        json.dump(value, f, indent=1)
    os.replace(temporary, path)


# ------------------------------------------------------------------------------------------------------------- select

def pom_exists(name, commit, timeout=30):
    """True / False, or None when the answer is unknown (network error, rate limit): asked again at the next select."""
    url = f'https://raw.githubusercontent.com/{name}/{commit}/pom.xml'
    request = urllib.request.Request(url, method='HEAD', headers={'User-Agent': 'tracto-dataset-generation'})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status == 200
    except urllib.error.HTTPError as e:
        return False if e.code == 404 else None
    except (urllib.error.URLError, OSError):
        return None


def read_info(path):
    """The repositories of the SEART information file: id, name, commit, codeLines (the ones without a commit left out)."""
    repos = []
    with open(path, newline='') as f:
        for row in csv.DictReader(f):
            commit = (row.get('lastCommitSHA') or '').strip()
            if not commit:
                continue
            code_lines = row.get('codeLines') or '0'
            repos.append({'id': row['id'].strip(), 'name': row['name'].strip(), 'commit': commit,
                          'codeLines': int(code_lines) if code_lines.isdigit() else 0})
    return repos


def select(info, out, jobs, check=pom_exists):
    repos = read_info(info)
    answers_path = out + '.jsonl'
    answers = {}
    if os.path.exists(answers_path):
        with open(answers_path) as f:
            for line in f:
                answer = json.loads(line)
                answers[answer['id']] = answer
    todo = [r for r in repos if answers.get(r['id'], {}).get('maven') is None]
    log(f'select: {len(repos)} repositories, {len(repos) - len(todo)} already answered, {len(todo)} to ask')
    lock = threading.Lock()
    with open(answers_path, 'a') as answers_file:
        def ask(repo):
            answer = dict(repo, maven=check(repo['name'], repo['commit']))
            with lock:
                answers[repo['id']] = answer
                answers_file.write(json.dumps(answer) + '\n')
                answers_file.flush()
        with ThreadPoolExecutor(jobs) as pool:
            list(pool.map(ask, todo))
    maven = sorted((a for a in answers.values() if a['maven']), key=lambda a: (a['codeLines'], a['id']))
    with open(out, 'w', newline='') as f:
        writer = csv.writer(f)
        writer.writerow(['id', 'name', 'commit', 'codeLines'])
        for a in maven:
            writer.writerow([a['id'], a['name'], a['commit'], a['codeLines']])
    counts = collections.Counter({True: 'maven', False: 'not maven', None: 'unknown'}[a['maven']] for a in answers.values())
    log(f'select: {dict(counts)}; {len(maven)} Maven repositories written to {out}')
    return counts


# ---------------------------------------------------------------------------------------------------------- processes

class Stopped(Exception):
    """The run is stopping (signal) or the job was stopped for memory: the repository keeps no status of this attempt."""


def run_process(command, log_path, cwd, timeout, job=None, env=None):
    """Runs a command in its own process group with its output in a log file: exit status, wall and CPU time, peak
    memory, and whether it timed out (then the whole group is killed). The time limit counts the time the machine is
    awake (the monotonic clock stands still while it sleeps: a laptop with its lid closed took 9 to 20 hours of their
    limit from five repositories of the large run); the time asleep is recorded (wall time minus time awake)."""
    if job is not None and job.cancelled():
        raise Stopped()
    start = time.time()
    awake_start = time.monotonic()
    with open(log_path, 'a') as log_file:
        log_file.write('$ ' + ' '.join(command) + '\n')
        log_file.flush()
        process = subprocess.Popen(command, cwd=cwd, stdout=log_file, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                                   start_new_session=True, env=env)
    if job is not None:
        job.process = process
    timed_out = False
    deadline = awake_start + timeout
    while True:
        pid, status, usage = os.wait4(process.pid, os.WNOHANG)
        if pid:
            break
        if time.monotonic() > deadline:
            timed_out = True
            kill_group(process.pid)
            _, status, usage = os.wait4(process.pid, 0)
            break
        time.sleep(0.5)
    kill_group(process.pid)  # what the process left behind (daemons of Maven, ...)
    if job is not None:
        job.process = None
    wall = time.time() - start
    return {
        'exit': os.waitstatus_to_exitcode(status),
        'timeout': timed_out,
        'wall_s': round(wall, 1),
        'asleep_s': round(max(0.0, wall - (time.monotonic() - awake_start)), 1),
        'cpu_s': round(usage.ru_utime + usage.ru_stime, 1),
        'max_rss_mb': round(usage.ru_maxrss / ((1 << 20) if sys.platform == 'darwin' else (1 << 10))),
    }


def kill_group(pid):
    try:
        os.killpg(pid, signal.SIGKILL)
    except (ProcessLookupError, PermissionError):
        pass


# ------------------------------------------------------------------------------------------------------------- memory

def command_output(command):
    return subprocess.run(command, capture_output=True, text=True, check=True, timeout=60, stdin=subprocess.DEVNULL).stdout


def memory_limit():
    """The cgroup limit of the container, else the total memory; on macOS the physical memory."""
    if PLATFORM == 'darwin':
        return int(command_output(['sysctl', '-n', 'hw.memsize']))
    try:
        value = read_text(os.path.join(CGROUP, 'memory.max')).strip()
        if value != 'max':
            return int(value)
    except OSError:
        pass
    return meminfo()['MemTotal']


def meminfo():
    return {line.split(':')[0]: int(line.split()[1]) * 1024 for line in read_text(MEMINFO).splitlines()}


# The memory of a cgroup the kernel cannot reclaim: the page cache (`file`, active or not) is left out, it is dropped
# under pressure (reading the datasets fills it: 69 GiB of active cache after a comparison of v3 and v4, 2026-11-18)
UNRECLAIMABLE = ('anon', 'shmem', 'kernel_stack', 'pagetables', 'slab_unreclaimable', 'sock')


# macOS: the pages of vm_stat Activity Monitor shows as "Memory Used": the anonymous pages (the purgeable ones left out,
# the kernel drops them), the wired ones and the ones the compressor occupies. The file-backed pages (the page cache,
# active or not) are left out, as the `file` pages of the cgroup on Linux: `Pages active` counts them too
VM_STAT_USED = ('Anonymous pages', 'Pages wired down', 'Pages occupied by compressor')
VM_STAT_RECLAIMABLE = ('Pages purgeable',)


def vm_stat_used(text):
    page_size = re.search(r'page size of (\d+) bytes', text)
    pages = {}
    for line in text.splitlines():
        match = re.match(r'^"?([^":]+)"?:\s+(\d+)\.$', line)
        if match:
            pages[match.group(1)] = int(match.group(2))
    missing = [key for key in VM_STAT_USED + VM_STAT_RECLAIMABLE if key not in pages]
    if page_size is None or missing:
        raise ValueError(f'unexpected output of vm_stat (page size {page_size is not None}, missing {missing})')
    return (sum(pages[key] for key in VM_STAT_USED) - sum(pages[key] for key in VM_STAT_RECLAIMABLE)) * int(page_size.group(1))


def memory_used():
    """The memory the kernel cannot reclaim: of the cgroup (memory.stat), else MemTotal - MemAvailable; on macOS from
    vm_stat."""
    if PLATFORM == 'darwin':
        return vm_stat_used(command_output(['vm_stat']))
    try:
        stat = dict(line.split() for line in read_text(os.path.join(CGROUP, 'memory.stat')).splitlines())
        return sum(int(stat[key]) for key in UNRECLAIMABLE if key in stat)
    except (OSError, ValueError):
        info = meminfo()
        return info['MemTotal'] - info['MemAvailable']


def measured_memory():
    """The memory in use, or None when it cannot be measured now (on macOS vm_stat is a process, which may fail to
    start): no repository starts and none is stopped, and the watcher of the memory goes on."""
    try:
        return memory_used()
    except (OSError, subprocess.SubprocessError, ValueError) as e:
        log(f'memory not measured: {e}')
        return None


def heap_bytes(xmx):
    units = {'k': 1 << 10, 'm': 1 << 20, 'g': 1 << 30}
    xmx = xmx.lower()
    return int(xmx[:-1]) * units[xmx[-1]] if xmx[-1] in units else int(xmx)


def can_admit(running, reservation, limit, used):
    """A new repository fits: the reservations of the running ones and its own within the limit, the memory in use under
    the admission threshold."""
    return (running + 1) * reservation <= limit and 100.0 * used / limit < ADMIT_PCT


# --------------------------------------------------------------------------------------------------------- repository

UNREADABLE, SYMLINK = 'unreadable', 'symlink'


def normalize_java(text):
    """The code of a Java file without comments and whitespace (the literals are kept exactly, text blocks included)."""
    out = []
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        two = text[i:i + 2]
        if text.startswith('"""', i):
            end = i + 3
            while end < n and not text.startswith('"""', end):
                end += 2 if text[end] == '\\' else 1
            out.append(text[i:end + 3])
            i = end + 3
        elif c in '"\'':
            end = i + 1
            while end < n and text[end] != c and text[end] != '\n':
                end += 2 if text[end] == '\\' else 1
            out.append(text[i:end + 1])
            i = end + 1
        elif two == '//':
            end = text.find('\n', i)
            i = n if end < 0 else end
        elif two == '/*':
            end = text.find('*/', i + 2)
            i = n if end < 0 else end + 2
        else:
            if not c.isspace():
                out.append(c)
            i += 1
    return ''.join(out)


def java_text(data):
    """The text of a Java file: UTF-8 (invalid bytes replaced), without a leading BOM, with the line terminators \\r\\n
    and \\r turned into \\n (as the compiler does in text blocks)."""
    text = data.decode('utf-8', errors='replace')
    if text.startswith('\ufeff'):
        text = text[1:]
    return text.replace('\r\n', '\n').replace('\r', '\n')


def java_fingerprints(repo):
    """(relative path, sha256 of the normalized text, lines) of every Java file of the checkout, sorted by path. A
    symlink is not followed (sha256 `symlink`, 0 lines); .git and Maven's build output (a `target` folder next to a
    pom.xml: a Java package may be named `target`) are left out."""
    found = []
    for root, dirs, files in os.walk(repo):
        dirs[:] = [d for d in dirs if d != '.git' and not (d == 'target' and 'pom.xml' in files)]
        for name in files:
            if name.endswith('.java'):
                path = os.path.join(root, name)
                relative = os.path.relpath(path, repo).replace(os.sep, '/')
                if os.path.islink(path):
                    found.append((relative, SYMLINK, 0))  # kept in the list: nothing is lost silently
                    continue
                try:
                    with open(path, 'rb') as f:
                        text = java_text(f.read())
                except OSError:
                    found.append((relative, UNREADABLE, 0))
                    continue
                digest = hashlib.sha256(normalize_java(text).encode('utf-8')).hexdigest()
                found.append((relative, digest, len(text.splitlines())))
    return sorted(found)


def write_fingerprints(path, fingerprints):
    """Atomically (a file is either absent or complete)."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    temporary = f'{path}.tmp{os.getpid()}'
    try:
        with open(temporary, 'w', encoding='utf-8', errors='replace') as f:
            f.write('path\tsha256\tlines\n')
            for row in fingerprints:
                f.write('\t'.join(map(str, row)) + '\n')
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.remove(temporary)


NO_LICENCE = 'no licence declared'
POM_MISSING = 'pom missing'


def read_pom(m2, group, artifact, version):
    """The root element of a POM of the local Maven repository, namespaces stripped; None if missing or unparsable."""
    if not (group and artifact and version):
        return None
    path = os.path.join(m2, *group.split('.'), artifact, version, f'{artifact}-{version}.pom')
    try:
        root = ET.parse(path).getroot()
    except (OSError, ET.ParseError, ValueError):
        return None
    for element in root.iter():
        if isinstance(element.tag, str) and '}' in element.tag:
            element.tag = element.tag.split('}', 1)[1]
    return root


def pom_licences(root):
    """The sorted, distinct names of <licenses><license><name> (empty ones ignored)."""
    names = {(n.text or '').strip() for n in root.findall('./licenses/license/name')}
    return sorted(n for n in names if n)


def dependency_licences(report, m2):
    """One row per artifact of the dependency report: coordinates and the licences its POM (else the nearest parent
    declaring some, up to 10 levels) declares. Properties in versions are not resolved: not found."""
    rows = []
    for artifact in report.get('artifacts') or []:
        group, name, version = (artifact.get(k) or '' for k in ('groupId', 'artifactId', 'version'))
        licences, source = [], NO_LICENCE
        for level in range(11):
            root = read_pom(m2, group, name, version)
            if root is None:
                source = POM_MISSING
                break
            licences = pom_licences(root)
            if licences:
                source = 'pom' if level == 0 else f'parent {group}:{name}:{version}'
                break
            parent = root.find('./parent')
            if parent is None:
                break
            group, name, version = (((parent.findtext(k) or '').strip()) for k in ('groupId', 'artifactId', 'version'))
        rows.append({'groupId': artifact.get('groupId') or '', 'artifactId': artifact.get('artifactId') or '',
                     'version': artifact.get('version') or '', 'classifier': artifact.get('classifier') or '',
                     'provided': artifact.get('provided', ''), 'licences': ';'.join(licences),
                     'licenceSource': source})
    return sorted(rows, key=lambda r: (r['groupId'], r['artifactId'], r['version'], r['classifier']))


def write_dependency_licences(path, rows):
    """Atomically (a file is either absent or complete)."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    temporary = f'{path}.tmp{os.getpid()}'
    keys = ('groupId', 'artifactId', 'version', 'classifier', 'provided', 'licences', 'licenceSource')
    try:
        with open(temporary, 'w', encoding='utf-8', errors='replace') as f:
            f.write('\t'.join(keys) + '\n')
            for row in rows:
                f.write('\t'.join(str(row[k]).replace('\t', ' ').replace('\n', ' ') for k in keys) + '\n')
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.remove(temporary)


def licence_summary(rows):
    """The counts for the status; None when there is no dependency report."""
    if rows is None:
        return None
    count = lambda source: sum(1 for r in rows if r['licenceSource'] == source)
    return {'artifacts': len(rows), 'noLicenceDeclared': count(NO_LICENCE), 'pomMissing': count(POM_MISSING),
            'withLicence': len(rows) - count(NO_LICENCE) - count(POM_MISSING)}


def has_junit_tests(repo):
    """A Java file under a `src/test` folder that imports JUnit (the pipeline generates from JUnit assertions only)."""
    for root, dirs, files in os.walk(repo):
        dirs[:] = [d for d in dirs if d not in ('.git', 'target', 'node_modules')]
        if f'{os.sep}src{os.sep}test{os.sep}' not in root + os.sep:
            continue
        for name in files:
            if name.endswith('.java'):
                try:
                    with open(os.path.join(root, name), errors='replace') as f:
                        if 'org.junit' in f.read():
                            return True
                except OSError:
                    continue
    return False


def clone(repo, commit, path, log_path, job=None):
    """The pinned commit only, no history; True if checked out. The git commands ignore the user's and the system's git
    configuration (no smudge filters: LFS files stay pointer files)."""
    env = dict(os.environ, GIT_TERMINAL_PROMPT='0', GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM='1')
    url = f'https://github.com/{repo}.git'
    os.makedirs(path)
    for command in (['git', 'init', '-q'], ['git', 'remote', 'add', 'origin', url],
                    ['git', '-c', 'maintenance.auto=false', 'fetch', '-q', '--depth', '1', '--no-tags', 'origin', commit],
                    ['git', 'checkout', '-q', '--detach', 'FETCH_HEAD']):
        result = run_process(command, log_path, path, CLONE_SECONDS, job, env)
        if result['exit'] != 0 or result['timeout']:
            return False
    head = subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=path, capture_output=True, text=True).stdout.strip()
    return head == commit


def network_up(host='github.com', port=443, timeout=10):
    """Whether the host of the clones answers: its name resolves and it accepts a connection (nothing is sent)."""
    try:
        socket.create_connection((host, port), timeout=timeout).close()
        return True
    except OSError:
        return False


def is_flat_output(name, repo_id):
    """A file of the repository written directly in a kind folder: the module writes the tokens statistics as
    statistics-tokens-dataset-training/oracles-datapoints-<id>-<n>.json (TokensDataset.java), `.zst` once compressed."""
    return re.fullmatch(rf'oracles-datapoints-{re.escape(repo_id)}-[0-9]+\.json(\.zst)?', name) is not None


def remove_outputs(output, repo_id):
    """The partial outputs of a repository (an earlier attempt that did not end): <kind>/<id> and its files directly in
    a kind folder."""
    if os.path.isdir(output):
        for kind in os.listdir(output):
            folder = os.path.join(output, kind)
            shutil.rmtree(os.path.join(folder, repo_id), ignore_errors=True)
            try:
                names = os.listdir(folder)
            except OSError:  # not a folder
                continue
            for name in names:
                if is_flat_output(name, repo_id):
                    remove_quietly(os.path.join(folder, name))


class CompressionError(Exception):
    """A JSON output that zstd could not compress or verify: it stays uncompressed."""

    def __init__(self, path, reason):
        super().__init__(f'{path}: {reason}')
        self.path = path
        self.reason = reason


def raise_error(error):
    raise error


def remove_quietly(path):
    try:
        os.remove(path)
    except OSError:
        pass


def compress_outputs(output, repo_id, log_path, job=None, timeout=ZSTD_SECONDS):
    """Every JSON output of a repository (<kind>/<id>/..., and its files directly in a kind folder) becomes
    `<file>.zst` (zstd, then `zstd -t`, then the JSON is removed). Returns the number of files and the bytes before and
    after."""
    files = []
    directory = output
    try:
        try:
            kinds = sorted(os.listdir(output))
        except FileNotFoundError:
            kinds = []
        for kind in kinds:
            directory = os.path.join(output, kind)
            try:
                names = os.listdir(directory)
            except (FileNotFoundError, NotADirectoryError):  # not a folder
                continue
            files.extend(os.path.join(directory, n) for n in names if n.endswith('.json') and is_flat_output(n, repo_id))
            directory = os.path.join(output, kind, repo_id)
            try:
                is_directory = stat.S_ISDIR(os.stat(directory).st_mode)
            except (FileNotFoundError, NotADirectoryError):  # a kind this repository has no output in
                continue
            if not is_directory:
                continue
            for root, _, names in os.walk(directory, onerror=raise_error):
                files.extend(os.path.join(root, n) for n in names if n.endswith('.json'))
    except OSError as e:
        failed = os.path.relpath(e.filename or directory, output)
        raise CompressionError(failed, str(e))
    result = {'files': 0, 'bytes': 0, 'compressedBytes': 0}
    zstd = shutil.which('zstd')
    if files and zstd is None:
        raise CompressionError(output, 'zstd is not installed')
    for path in sorted(files):
        relative = os.path.relpath(path, output)
        try:
            size = os.path.getsize(path)
            steps = ([zstd, f'-{ZSTD_LEVEL}', '-q', '--no-progress', '-o', path + '.zst', path],
                     # The zstd CLI stores the XXH64 checksum of the content it read (on by default) and `zstd -t`
                     # decompresses and checks it: a file that passes decodes to the bytes read from the source
                     [zstd, '-t', '-q', path + '.zst'])
            for command in steps:
                outcome = run_process(command, log_path, os.path.dirname(path), timeout, job)
                if job is not None and job.cancelled():
                    raise Stopped()
                if outcome['timeout'] or outcome['exit'] != 0:
                    raise CompressionError(relative, 'timeout' if outcome['timeout'] else f'exit status {outcome["exit"]}')
            os.remove(path)
            compressed = os.path.getsize(path + '.zst')
        except (OSError, CompressionError) as e:
            remove_quietly(path + '.zst')
            raise e if isinstance(e, CompressionError) else CompressionError(relative, str(e))
        except Stopped:
            remove_quietly(path + '.zst')
            raise
        result['files'] += 1
        result['bytes'] += size
        result['compressedBytes'] += compressed
    return result


class Job:
    def __init__(self, repo, runner=None):
        self.repo = repo
        self.runner = runner
        self.process = None
        self.started = None
        self.memory_kill = False
        self.finishing = False  # compressing: the memory watcher spares it

    def cancelled(self):
        """The run is stopping or the job was stopped for memory: no new process."""
        return self.memory_kill or (self.runner is not None and self.runner.stopping)


class Runner:
    def __init__(self, args):
        self.args = args
        self.run_dir = os.path.abspath(args.run_dir)
        self.output = os.path.join(self.run_dir, 'output')
        self.status_dir = os.path.join(self.run_dir, 'status')
        self.work = os.path.join(self.run_dir, 'work')
        self.logs = os.path.join(self.run_dir, 'logs')
        for d in (self.output, self.status_dir, self.work, self.logs):
            os.makedirs(d, exist_ok=True)
        self.jar = os.path.abspath(args.jar)
        self.m2 = resolve_maven.local_repository()
        if os.environ.get('TRACTO_MAVEN_LOCAL_REPO'):
            os.makedirs(self.m2, exist_ok=True)
        self.config = os.path.abspath(args.config)
        self.jvm = [f'-Xmx{args.xmx}', *args.jvm_option]
        self.reservation = heap_bytes(args.xmx) + int(OVERHEAD_GIB * GIB)
        self.limit = memory_limit()
        self.stopping = False
        # Reentrant: the signal handler (stop) runs in the main thread, which may hold it when the signal arrives
        self.lock = threading.RLock()
        self.running = {}
        self.memory_kills = collections.Counter()
        self.manifest = None  # the name of the manifest of this start (run)

    # The status of a repository: None when it has none (never run, or stopped)
    def status(self, repo_id):
        path = os.path.join(self.status_dir, f'{repo_id}.json')
        return read_json(path) if os.path.exists(path) else None

    def write_status(self, repo_id, result):
        """Last: with the manifest of this start and the time it ends (UTC)."""
        result['manifest'] = self.manifest
        result['finishedAt'] = time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
        write_json(os.path.join(self.status_dir, f'{repo_id}.json'), result)

    def to_run(self, repos):
        selected = []
        for repo in repos:
            status = self.status(repo['id'])
            if self.args.retry_timeouts:
                # The retry pass: the timeouts only, once (a status without 'retry'); none without status
                if status is not None and status['status'] == 'timeout' and not status.get('retry'):
                    selected.append(repo)
            elif status is None or (self.args.retry_failed and status['status'] == 'failed'):
                # --retry-failed: the failed ones only (the timeouts have their own pass)
                selected.append(repo)
        return selected

    # The retry pass of the timeouts runs with doubled limits
    def limits(self):
        factor = 2 if self.args.retry_timeouts else 1
        return factor * self.args.oracles_timeout, factor * self.args.tokens_timeout

    def stage(self, job, name, command, timeout, result):
        log_path = os.path.join(self.logs, job.repo['id'], f'{name}.log')
        outcome = run_process(command, log_path, MODULE, timeout, job)
        result[name] = outcome
        if self.stopping or job.memory_kill:
            raise Stopped()
        return outcome, read_text(log_path, 'replace')

    def base_result(self, repo):
        return {'id': repo['id'], 'name': repo['name'], 'commit': repo['commit'], 'codeLines': repo.get('codeLines'),
                'jar': self.jar, 'xmx': self.args.xmx, 'jvmOptions': list(self.args.jvm_option)}

    def retry_record(self, previous):
        """The retry pass of the timeouts keeps the status it replaces (None otherwise)."""
        if self.args.retry_timeouts and previous is not None:
            return {'previous': previous, 'limits': list(self.limits())}
        return None

    def process(self, job):
        """One attempt at a repository: its status, or None when it keeps none (stopped). An unexpected exception fails
        the repository (the traceback in logs/<id>/runner-error.log): one repository never stops the run."""
        repo = job.repo
        path = os.path.join(self.work, repo['id'])
        start = time.time()
        result = self.base_result(repo)
        try:
            return self.attempt(job, path, start, result)
        except Stopped:
            shutil.rmtree(path, ignore_errors=True)
            remove_outputs(self.output, repo['id'])
            return None
        except Exception as e:  # not KeyboardInterrupt nor SystemExit
            return self.runner_error(job, start, result, e)

    def runner_error(self, job, start, result, error):
        """The repository fails: traceback logged, outputs removed (the clone kept, as for any failure), then the
        status; None when even that fails (it runs again at the next start)."""
        repo_id = job.repo['id']
        name = type(error).__name__
        log(f'{repo_id}: runner error {name}: {error} (logs/{repo_id}/runner-error.log)')
        try:
            os.makedirs(os.path.join(self.logs, repo_id), exist_ok=True)
            with open(os.path.join(self.logs, repo_id, 'runner-error.log'), 'a') as f:
                f.write(''.join(traceback.format_exception(type(error), error, error.__traceback__)))
        except OSError as e:
            log(f'{repo_id}: runner-error.log not written: {e}')
        try:
            remove_outputs(self.output, repo_id)
            result.update({'status': 'failed', 'reason': f'runner error {name}', 'error': str(error),
                           'seconds': round(time.time() - start, 1)})
            self.write_status(repo_id, result)
        except Exception as e:
            log(f'{repo_id}: no status written ({type(e).__name__}: {e}): it runs again at the next start')
            return None
        return result

    def attempt(self, job, path, start, result):
        repo_id = job.repo['id']
        shutil.rmtree(os.path.join(self.logs, repo_id), ignore_errors=True)
        os.makedirs(os.path.join(self.logs, repo_id))
        shutil.rmtree(path, ignore_errors=True)
        previous = self.status(repo_id)
        remove_outputs(self.output, repo_id)
        remove_quietly(os.path.join(self.run_dir, 'dependencies', f'{repo_id}.tsv'))
        retry = self.retry_record(previous)
        if retry is not None:
            result['retry'] = retry
        result.update(self.generate(job, path, result))  # Stopped: no status (process)
        if result['status'] == 'done':
            with self.lock:  # the memory watcher stops a job under the lock
                if job.memory_kill:
                    raise Stopped()
                job.finishing = True
            try:
                result['compression'] = compress_outputs(self.output, repo_id, os.path.join(self.logs, repo_id, 'compression.log'), job)
            except CompressionError as e:  # a stable reason (report groups by it), the file and the error apart
                result.update({'status': 'failed', 'reason': 'compression failed', 'error': e.reason,
                               'failedPath': os.path.relpath(os.path.join(self.output, e.path), self.run_dir)})
            finally:
                job.finishing = False
        result['seconds'] = round(time.time() - start, 1)
        if result['status'] in FINAL and not self.args.keep_repos:
            shutil.rmtree(path, ignore_errors=True)
        if result['status'] != 'done':
            remove_outputs(self.output, repo_id)
        self.write_status(repo_id, result)
        return result

    def generate(self, job, path, result):
        repo_id = job.repo['id']
        without_network = 0
        while not clone(job.repo['name'], job.repo['commit'], path, os.path.join(self.logs, repo_id, 'clone.log'), job):
            if self.stopping or job.memory_kill:
                raise Stopped()
            if network_up():
                return {'status': 'failed', 'reason': 'clone'}
            # No network (the machine asleep or just awake, a cable): not a failure of the repository (159 `clone`
            # failures of the large run). Wait and clone again; a STOP file ends the wait, the repository keeps no
            # status and runs at the next start
            without_network += 1
            result['cloneAttemptsWithoutNetwork'] = without_network
            if without_network == 1:
                log(f'{repo_id}: no network, waiting to clone')
            shutil.rmtree(path, ignore_errors=True)
            for _ in range(NETWORK_WAIT_SECONDS // 5):
                if self.stopping or job.memory_kill or os.path.exists(os.path.join(self.run_dir, 'STOP')):
                    raise Stopped()
                time.sleep(5)
        # Before anything writes into the clone: the evidence of the leakage check
        fingerprints = java_fingerprints(path)
        result['javaFiles'] = len(fingerprints)
        result['javaFilesUnreadable'] = sum(1 for row in fingerprints if row[1] == UNREADABLE)
        result['javaFilesSymlinks'] = sum(1 for row in fingerprints if row[1] == SYMLINK)
        fingerprints_path = os.path.join(self.run_dir, 'fingerprints', f'{repo_id}.tsv')
        try:
            write_fingerprints(fingerprints_path, fingerprints)
        except OSError as e:
            return {'status': 'failed', 'reason': 'fingerprints failed', 'error': str(e),
                    'failedPath': os.path.relpath(fingerprints_path, self.run_dir)}
        if not os.path.exists(os.path.join(path, 'pom.xml')):
            return {'status': 'skipped', 'reason': 'no pom.xml'}
        if not has_junit_tests(path):
            return {'status': 'skipped', 'reason': 'no JUnit test'}
        # The dependencies (a failure is not a failure of the generation: it goes on without them)
        env = dict(os.environ, JAVA_HOME=JAVA_HOME, PYTHONDONTWRITEBYTECODE='1')
        if 'TRACTO_MAVEN_SETTINGS' in env:
            # The file the run checked and hashed (from its own folder): the resolver runs in MODULE
            settings = resolve_maven.settings_args()
            env['TRACTO_MAVEN_SETTINGS'] = settings[1] if settings else ''
        if os.environ.get('TRACTO_MAVEN_LOCAL_REPO'):
            env['TRACTO_MAVEN_LOCAL_REPO'] = self.m2  # absolute: the resolver runs in MODULE
        deps_log = os.path.join(self.logs, repo_id, 'deps.log')
        command = [sys.executable, RESOLVE_MAVEN, path, '--tracto-jar', self.jar]
        if self.args.deps_cache:
            command += ['--cache', os.path.abspath(self.args.deps_cache)]
        result['deps'] = run_process(command, deps_log, MODULE, DEPS_SECONDS, job, env)
        if self.stopping or job.memory_kill:
            raise Stopped()
        report_path = os.path.join(path, 'processed_libs', 'dependencies.json')
        report = None
        if os.path.exists(report_path):
            report = read_json(report_path)
            result['deps'].update({k: report.get(k) for k in ('status', 'mode', 'modules', 'counts', 'error', 'cached')})
            network_errors = report.get('networkErrors') or []
            # a report of an older resolver has no such field: its (first 20) network lines tell
            central_errors = report['centralNetworkErrors'] if 'centralNetworkErrors' in report \
                else resolve_maven.central_lines(network_errors)
            maven_timeouts = report.get('mavenTimeouts') or 0
        else:  # the resolver was killed before its report: what its Maven calls logged
            try:
                with open(os.path.join(path, 'processed_libs', 'maven.log'), encoding='utf-8', errors='replace') as f:
                    log_text = f.read()
                lines = resolve_maven.network_lines(log_text)
                problem = resolve_maven.refused_pom(log_text)
                if problem:
                    result['deps']['error'] = f'{resolve_maven.REFUSED_POM}: {problem}'
                network_errors, central_errors = lines[:20], resolve_maven.central_lines(lines)[:20]
            except OSError:
                network_errors, central_errors = [], []
            maven_timeouts = 0
        result['deps']['networkErrors'] = network_errors
        result['deps']['centralNetworkErrors'] = central_errors
        result['deps']['mavenTimeouts'] = maven_timeouts
        # Network lines of repositories the project declares only, with every dependency resolved (no report: not ok):
        # nothing is missing for a reason that passes, a retry cannot help
        network_fails = bool(network_errors) and (central_errors or not report or report.get('status') != 'ok')
        if network_errors and not network_fails:
            result['deps']['otherRepositoriesUnreachable'] = True
        # The dependencies may be missing for the network or a time limit only: never a `done` with fewer of them
        # unless the operator asked for it
        incomplete = 'dependencies network' if network_fails else \
            'dependencies timeout' if result['deps'].get('timeout') or maven_timeouts else None
        # Maven refused a POM of the resolver: a fault of the tools that no retry or option passes over
        if str(result['deps'].get('error') or '').startswith(resolve_maven.REFUSED_POM):
            return {'status': 'failed', 'reason': 'dependencies resolver'}
        if incomplete:
            if not self.args.accept_incomplete_deps:
                return {'status': 'failed', 'reason': incomplete}
            result['incompleteDepsAccepted'] = True
        # The declared licences of the dependencies (information: a failure here does not fail the repository)
        result['dependencyLicences'] = None
        if os.path.exists(report_path):
            try:
                rows = dependency_licences(report, self.m2)
                write_dependency_licences(os.path.join(self.run_dir, 'dependencies', f'{repo_id}.tsv'), rows)
                result['dependencyLicences'] = dict(licence_summary(rows), cached=report.get('cached'))
            except Exception as e:  # information only: never a reason to fail the repository
                result['dependencyLicences'] = {'error': f'{type(e).__name__}: {e}'}
        # The oracles stage
        outcome, text = self.stage(job, 'oracles', [JAVA, *self.jvm, '-jar', self.jar, 'oracles', repo_id, path, self.output,
                                                    MODULE, JAVA_VERSION_ARG, self.config], self.limits()[0], result)
        statistics_path = os.path.join(self.output, 'statistics-oracles-dataset-training', repo_id, f'statistics-{repo_id}.json')
        if os.path.exists(statistics_path):
            statistics = read_json(statistics_path)
            result['datapoints'] = statistics.get('oracleDatapoints')
            result['javaVersion'] = statistics.get('javaVersion')
            result['javaVersionSource'] = statistics.get('javaVersionSource')
        if outcome['timeout']:
            return {'status': 'timeout', 'reason': 'oracles'}
        if OUT_OF_MEMORY in text:
            return {'status': 'failed', 'reason': 'oracles OutOfMemoryError'}
        if outcome['exit'] != 0:
            return {'status': 'failed', 'reason': f'oracles exit status {outcome["exit"]}'}
        if not os.path.exists(statistics_path) or 'Oracles datapoints generated' not in text:
            return {'status': 'failed', 'reason': 'oracles stage did not end'}
        if not result.get('datapoints'):
            return {'status': 'done', 'reason': 'no datapoint'}
        # The tokens stage
        outcome, text = self.stage(job, 'tokens', [JAVA, *self.jvm, '-jar', self.jar, 'tokens', repo_id, path, self.output,
                                                   MODULE, JAVA_VERSION_ARG], self.limits()[1], result)
        tokens_dir = os.path.join(self.output, 'raw-tokens-dataset-training', repo_id)
        if outcome['timeout']:
            return {'status': 'timeout', 'reason': 'tokens'}
        if OUT_OF_MEMORY in text:
            return {'status': 'failed', 'reason': 'tokens OutOfMemoryError'}
        if outcome['exit'] != 0:
            return {'status': 'failed', 'reason': f'tokens exit status {outcome["exit"]}'}
        if not os.path.isdir(tokens_dir) or not os.listdir(tokens_dir):
            return {'status': 'failed', 'reason': 'no tokens dataset'}
        result['outputBytes'] = sum(os.path.getsize(os.path.join(root, f)) for root, _, files in os.walk(tokens_dir) for f in files)
        return {'status': 'done', 'reason': None}

    # ---- scheduling
    def stop(self, *_):
        if not self.stopping:
            log('stopping: the running stages are killed, their repositories keep no status')
        self.stopping = True
        with self.lock:
            for job in self.running.values():
                if job.process is not None:
                    kill_group(job.process.pid)

    def watch_memory(self):
        while not self.stopping:
            if self.check_memory():
                time.sleep(10)
            time.sleep(2)

    def check_memory(self):
        """Over the pressure threshold (True), the repository started last is stopped."""
        used = measured_memory()
        if used is None or 100.0 * used / self.limit < PRESSURE_PCT:
            return False
        with self.lock:
            candidates = [j for j in self.running.values() if not j.memory_kill and not j.finishing and j.process is not None]
            if candidates:
                youngest = max(candidates, key=lambda j: j.started)
                youngest.memory_kill = True
                log(f'memory {100.0 * used / self.limit:.1f}%: stopping {youngest.repo["id"]} (queued again)')
                kill_group(youngest.process.pid)
        return True

    def no_other_processes(self):
        """True when no process names a path of the run folder: the stages of an earlier start that was killed
        (kill -9) would write into the outputs of this one."""
        pids = processes_using(self.run_dir)
        if pids is None:
            log(f'run: refused: the processes using {self.run_dir} cannot be looked up (pgrep); --force starts anyway')
            return False
        if pids:
            log(f'run: refused: {len(pids)} processes use {self.run_dir} (an earlier start still running?):')
            print(tool_text(['ps', '-ww', '-o', 'pid=,command=', '-p', ','.join(map(str, pids))]).rstrip(), flush=True)
            log('run: stop them (kill <pid>), or start with --force')
            return False
        return True

    def admits(self, running):
        used = measured_memory()
        return used is not None and can_admit(running, self.reservation, self.limit, used)

    def run(self, repos):
        resolve_maven.check_settings()
        if shutil.which('zstd') is None:
            sys.exit('zstd is not installed: the outputs are compressed with it (brew install zstd, or apt install zstd)')
        if not self.args.force and not self.no_other_processes():
            return 1
        signal.signal(signal.SIGINT, self.stop)
        signal.signal(signal.SIGTERM, self.stop)
        signal.signal(signal.SIGHUP, self.stop)
        self.manifest = os.path.basename(write_manifest(self.run_dir, self.args, sys.argv))
        log(f'manifest: manifests/{self.manifest}')
        queue = collections.deque(self.to_run(repos))
        log(f'run: {len(repos)} repositories, {len(queue)} to run, at most {self.args.jobs} at a time, '
            f'memory limit {self.limit / GIB:.1f} GiB, reservation {self.reservation / GIB:.1f} GiB each')
        threading.Thread(target=self.watch_memory, daemon=True).start()
        pool = ThreadPoolExecutor(self.args.jobs)
        futures = {}
        disk_full = draining = False
        stop_file = os.path.join(self.run_dir, 'STOP')
        while (queue or futures) and not self.stopping:
            for future in [f for f in futures if f.done()]:
                job = futures.pop(future)
                with self.lock:
                    self.running.pop(job.repo['id'], None)
                try:
                    result = future.result()
                except Exception as e:  # the last guard: process() keeps its errors
                    log(f'{job.repo["id"]}: runner error {type(e).__name__}: {e}; no status, it runs again at the next start')
                    result = None
                if result is None and job.memory_kill:
                    self.memory_kills[job.repo['id']] += 1
                    if self.memory_kills[job.repo['id']] >= MEMORY_KILLS_BEFORE_FAILURE:
                        try:
                            status = dict(self.base_result(job.repo), status='failed', reason='memory pressure')
                            retry = self.retry_record(self.status(job.repo['id']))
                            if retry is not None:
                                status['retry'] = retry
                            self.write_status(job.repo['id'], status)
                        except Exception as e:
                            log(f'{job.repo["id"]}: no status written ({type(e).__name__}: {e}): it runs again at the next start')
                    else:
                        queue.appendleft(job.repo)  # its place in the order of the run
                elif result is not None:
                    log(f'{result["id"]}: {result["status"]}{" (" + result["reason"] + ")" if result.get("reason") else ""}, '
                        f'{result.get("datapoints") or 0} datapoints, {result["seconds"]:.0f} s')
            free = shutil.disk_usage(self.run_dir).free
            if free < self.args.min_free_disk_gb * GIB:
                if not disk_full:
                    log(f'free disk {free / GIB:.0f} GiB under {self.args.min_free_disk_gb} GiB: no new repository')
                disk_full = True
            if not draining and os.path.exists(stop_file):  # the operator drains the run
                log(f'{stop_file} exists: no new repository, the running ones end (remove it before the next start)')
                draining = True
            if queue and not disk_full and not draining and len(futures) < self.args.jobs and self.admits(len(futures)):
                job = Job(queue.popleft(), self)
                job.started = time.time()
                with self.lock:
                    self.running[job.repo['id']] = job
                futures[pool.submit(self.process, job)] = job
                continue
            if (disk_full or draining) and not futures:
                break
            time.sleep(1)
        pool.shutdown(wait=True)
        log(f'run: {"stopped" if self.stopping else "paused (disk)" if disk_full else "drained (STOP)" if draining else "complete"}')
        return 2 if disk_full else 1 if self.stopping else 3 if draining else 0


def processes_using(run_dir):
    """The pids of the processes whose command line names a path in the run folder (the module JVM, zstd, the
    resolver and Maven do), this one left out; None when they cannot be looked up."""
    roots = sorted({os.path.abspath(run_dir), os.path.realpath(run_dir)})
    pids = set()
    for root in roots:
        pattern = re.sub(r'([\\.^$|?*+()\[\]{}])', r'\\\1', os.path.join(root, ''))  # extended regular expression
        try:
            done = subprocess.run(['pgrep', '-f', pattern], capture_output=True, text=True, timeout=60,
                                  stdin=subprocess.DEVNULL)
        except (OSError, subprocess.SubprocessError):
            return None
        if done.returncode not in (0, 1):  # 1: none
            return None
        pids.update(int(p) for p in done.stdout.split() if p.isdigit())
    pids.discard(os.getpid())
    return sorted(pids)


def read_repos(path):
    with open(path, newline='') as f:
        return [{'id': r['id'], 'name': r['name'], 'commit': r['commit'],
                 'codeLines': int(r['codeLines']) if r.get('codeLines', '').isdigit() else 0} for r in csv.DictReader(f)]


# ----------------------------------------------------------------------------------------------------------- manifest

def sha256_file(path):
    """Streaming; None when the file does not exist."""
    if not path or not os.path.isfile(path):
        return None
    digest = hashlib.sha256()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def tool_text(command, cwd=None):
    """Stdout and stderr of a tool; the error text when it fails (the run goes on)."""
    try:
        done = subprocess.run(command, capture_output=True, text=True, timeout=60, cwd=cwd, stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError) as e:
        return str(e)
    text = done.stdout + done.stderr
    return text if done.returncode == 0 else f'exit status {done.returncode}: {text}'


def tool_output(command, cwd=None):
    """Stdout of a tool; None when it fails."""
    try:
        done = subprocess.run(command, capture_output=True, text=True, timeout=60, cwd=cwd, stdin=subprocess.DEVNULL)
    except (OSError, subprocess.SubprocessError):
        return None
    return done.stdout if done.returncode == 0 else None


def first_line(text):
    lines = text.strip().splitlines()
    return lines[0] if lines else ''


def write_manifest(run_dir, args, argv):
    """<run>/manifests/<UTC timestamp>.json: what a reader needs to reproduce the run; one per start."""
    git = tool_text(['git', 'rev-parse', 'HEAD'], cwd=REPO_ROOT)
    dirty = tool_output(['git', 'status', '--porcelain', '--', *CODE_PATHS], cwd=REPO_ROOT)
    manifest = {
        'argv': list(argv),
        'jarSha256': sha256_file(args.jar),
        'configSha256': sha256_file(args.config),
        'reposSha256': sha256_file(args.repos),
        'generateSha256': sha256_file(os.path.abspath(__file__)),
        'resolveMavenSha256': sha256_file(RESOLVE_MAVEN),
        # The settings of every Maven call (-s); null: no settings file, Maven Central itself
        'mavenSettings': resolve_maven.settings_record(),
        # The local Maven repository of the run ($TRACTO_MAVEN_LOCAL_REPO; else ~/.m2/repository)
        'mavenLocalRepository': resolve_maven.local_repository(),
        'gitCommit': first_line(git),
        'gitDirty': None if dirty is None else bool(dirty.strip()),  # None: git failed
        'source': SOURCE,
        'java': first_line(tool_text([JAVA, '-version'])),
        'mvn': first_line(tool_text(['mvn', '-version'])),
        'zstd': first_line(tool_text(['zstd', '--version'])),
        'python': sys.version.split()[0],
        'platform': platform.platform(),
        'cutoff': CUTOFF,
        'seeds': dict(SEEDS),
        'seartSha256': sha256_file(SEART_CSV),
        'splitSha256': sha256_file(SPLIT_CSV),
    }
    directory = os.path.join(run_dir, 'manifests')
    os.makedirs(directory, exist_ok=True)
    stamp = time.strftime('%Y%m%dT%H%M%SZ', time.gmtime())
    path, n = os.path.join(directory, f'{stamp}.json'), 1
    while os.path.exists(path):
        n += 1
        path = os.path.join(directory, f'{stamp}-{n}.json')
    write_json(path, manifest)
    return path


# ------------------------------------------------------------------------------------------------------------- report

def report(run_dir):
    statuses = []
    status_dir = os.path.join(run_dir, 'status')
    for name in sorted(os.listdir(status_dir)):
        if name.endswith('.json'):
            statuses.append(read_json(os.path.join(status_dir, name)))
    by_status = collections.Counter(s['status'] for s in statuses)
    by_reason = collections.Counter(f'{s["status"]}: {s.get("reason")}' for s in statuses if s['status'] != 'done' or s.get('reason'))
    done = [s for s in statuses if s['status'] == 'done']
    done_deps = [s.get('deps') or {} for s in done]
    cpu = sum(s.get(stage, {}).get('cpu_s', 0) for s in statuses for stage in ('deps', 'oracles', 'tokens'))
    summary = {
        'repositories': len(statuses),
        'byStatus': dict(by_status),
        'byReason': dict(by_reason.most_common()),
        'datapoints': sum(s.get('datapoints') or 0 for s in done),
        'repositoriesWithDatapoints': sum(1 for s in done if s.get('datapoints')),
        'cpuHours': round(cpu / 3600, 1),
        'peakMemoryMb': max((s.get(stage, {}).get('max_rss_mb', 0) for s in statuses for stage in ('oracles', 'tokens')), default=0),
        'javaVersionSource': dict(collections.Counter(s.get('javaVersionSource') for s in statuses if 'javaVersionSource' in s)),
        'compressedBytes': sum((s.get('compression') or {}).get('compressedBytes', 0) for s in done),
        'tokensOutputGb': round(sum(s.get('outputBytes', 0) for s in done) / GIB, 2),
        'deps': dict(collections.Counter((s.get('deps') or {}).get('status') for s in statuses if 'deps' in s)),
        # The done repositories (the dataset) whose dependencies met network lines, those of them whose lines name only
        # repositories the projects declare, and those the operator accepted incomplete (--accept-incomplete-deps)
        'doneDeps': {
            'networkErrors': sum(1 for d in done_deps if d.get('networkErrors')),
            'otherRepositoriesUnreachable': sum(1 for d in done_deps if d.get('otherRepositoriesUnreachable')),
            'incompleteDepsAccepted': sum(1 for s in done if s.get('incompleteDepsAccepted')),
        },
    }
    write_json(os.path.join(run_dir, 'report.json'), summary)
    print(json.dumps(summary, indent=1))
    return summary


def build_parser():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest='command', required=True)
    s = sub.add_parser('select')
    s.add_argument('--info', default=INFO_CSV)
    s.add_argument('--out', default=os.path.join(MODULE, 'tmp', 'gen', 'maven-repos.csv'))
    s.add_argument('-j', '--jobs', type=int, default=8)
    r = sub.add_parser('run')
    r.add_argument('run_dir')
    r.add_argument('--jar', required=True)
    r.add_argument('--config', default=CONFIG)
    r.add_argument('--repos', default=os.path.join(MODULE, 'tmp', 'gen', 'maven-repos.csv'))
    r.add_argument('-j', '--jobs', type=int, default=9)
    r.add_argument('--xmx', default='12g')
    r.add_argument('--jvm-option', action='append', default=[], metavar='OPTION')
    r.add_argument('--oracles-timeout', type=int, default=2 * 3600)
    r.add_argument('--tokens-timeout', type=int, default=12 * 3600)
    r.add_argument('--min-free-disk-gb', type=int, default=50)
    r.add_argument('--deps-cache', default=None)
    retry = r.add_mutually_exclusive_group()
    retry.add_argument('--retry-failed', action='store_true')
    retry.add_argument('--retry-timeouts', action='store_true')
    r.add_argument('--only', default=None)
    r.add_argument('--limit', type=int, default=None)
    r.add_argument('--keep-repos', action='store_true')
    r.add_argument('--force', action='store_true')
    r.add_argument('--accept-incomplete-deps', action='store_true')
    p = sub.add_parser('report')
    p.add_argument('run_dir')
    return parser


def main():
    args = build_parser().parse_args()
    if args.command == 'select':
        os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
        select(args.info, args.out, args.jobs)
    elif args.command == 'run':
        repos = read_repos(args.repos)
        if args.only:
            only = set(args.only.split(','))
            repos = [r for r in repos if r['id'] in only]
        if args.limit:
            repos = repos[:args.limit]
        os.makedirs(args.run_dir, exist_ok=True)
        sys.exit(Runner(args).run(repos))
    else:
        report(args.run_dir)


if __name__ == '__main__':
    main()
