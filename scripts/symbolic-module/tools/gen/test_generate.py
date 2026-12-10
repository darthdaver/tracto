#!/usr/bin/env python3
"""Tests of generate.py (offline): python3 -m unittest tools/gen/test_generate.py"""
import argparse
import contextlib
import csv
import hashlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import types
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import generate as g  # noqa: E402

INFO_HEADER = ['id', 'name', 'codeLines', 'lastCommitSHA']
clock = {'asleep': False}


def read_csv(path):
    with open(path, newline='') as f:
        return list(csv.DictReader(f))


def args(run_dir, **overrides):
    values = dict(run_dir=run_dir, jar='tracto.jar', config='config.json', jobs=2, xmx='1g', oracles_timeout=60,
                  tokens_timeout=60, min_free_disk_gb=0, deps_cache=None, retry_failed=False, retry_timeouts=False, keep_repos=False,
                  repos=None, force=False, accept_incomplete_deps=False, jvm_option=[])
    values.update(overrides)
    return types.SimpleNamespace(**values)


class TempDirTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def write(self, relative, text=''):
        path = os.path.join(self.dir, relative)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'w') as f:
            f.write(text)
        return path


class SelectTest(TempDirTest):
    def info(self, rows):
        path = os.path.join(self.dir, 'info.csv')
        with open(path, 'w', newline='') as f:
            writer = csv.writer(f)
            writer.writerow(INFO_HEADER)
            writer.writerows(rows)
        return path

    def test_maven_repositories_smallest_first_and_resumable(self):
        info = self.info([['1', 'a/big', '900', 'c1'], ['2', 'b/small', '10', 'c2'], ['3', 'c/gradle', '5', 'c3'],
                          ['4', 'd/flaky', '50', 'c4'], ['5', 'e/nocommit', '1', '']])
        out = os.path.join(self.dir, 'maven.csv')
        asked = []
        answers = {'a/big': True, 'b/small': True, 'c/gradle': False, 'd/flaky': None}

        def check(name, commit):
            asked.append((name, commit))
            return answers[name]
        counts = g.select(info, out, 2, check)
        self.assertEqual({'maven': 2, 'not maven': 1, 'unknown': 1}, dict(counts))
        self.assertEqual(4, len(asked))  # the repository without a commit is left out
        rows = read_csv(out)
        self.assertEqual(['2', '1'], [r['id'] for r in rows])
        self.assertEqual(['b/small', 'c2', '10'], [rows[0]['name'], rows[0]['commit'], rows[0]['codeLines']])
        # Again: only the unknown answer is asked
        asked.clear()
        answers['d/flaky'] = True
        g.select(info, out, 2, check)
        self.assertEqual([('d/flaky', 'c4')], asked)
        self.assertEqual(['2', '4', '1'], [r['id'] for r in read_csv(out)])


class ProcessTest(TempDirTest):
    def test_a_timeout_kills_the_whole_process_tree(self):
        pid_file = os.path.join(self.dir, 'child.pid')
        log_path = os.path.join(self.dir, 'log.txt')
        start = time.time()
        result = g.run_process(['sh', '-c', f'sleep 300 & echo $! > {pid_file}; sleep 300'], log_path, self.dir, 2)
        self.assertTrue(result['timeout'])
        self.assertLess(time.time() - start, 30)
        with open(pid_file) as f:
            child = int(f.read())
        time.sleep(0.5)
        with self.assertRaises(ProcessLookupError):
            os.kill(child, 0)
        with open(log_path) as f:
            self.assertIn('$ sh -c', f.read())

    def test_the_time_limit_counts_the_time_awake(self):
        # The machine asleep (a laptop with its lid closed): the wall clock jumps, the monotonic clock does not. In the
        # large run of December 2026 five repositories lost 9 to 20 hours of their limit this way
        real = time.time
        with mock.patch.object(g.time, 'time', lambda: real() + (10 * 3600 if clock['asleep'] else 0)) as _:
            clock['asleep'] = False
            started = threading.Timer(0.2, lambda: clock.__setitem__('asleep', True))
            started.start()
            result = g.run_process(['sh', '-c', 'sleep 1.5'], os.path.join(self.dir, 'log.txt'), self.dir, 30)
            started.cancel()
        self.assertFalse(result['timeout'])
        self.assertEqual(result['exit'], 0)
        # The time asleep is recorded: the wall time minus the time awake
        self.assertAlmostEqual(result['asleep_s'], 10 * 3600, delta=5)
        self.assertGreater(result['wall_s'], 10 * 3600)

    def test_a_process_that_never_slept_records_no_time_asleep(self):
        result = g.run_process(['sh', '-c', 'sleep 0.6'], os.path.join(self.dir, 'log.txt'), self.dir, 30)
        self.assertLess(result['asleep_s'], 0.5)

    def test_what_a_finished_process_leaves_behind_is_killed(self):
        # A daemon started by the stage (a Maven or Gradle daemon) does not outlive it
        pid_file = os.path.join(self.dir, 'daemon.pid')
        result = g.run_process(['sh', '-c', f'sleep 300 & echo $! > {pid_file}'], os.path.join(self.dir, 'log.txt'), self.dir, 30)
        self.assertFalse(result['timeout'])
        with open(pid_file) as f:
            daemon = int(f.read())
        time.sleep(0.5)
        with self.assertRaises(ProcessLookupError):
            os.kill(daemon, 0)

    def test_exit_status_and_usage(self):
        result = g.run_process(['sh', '-c', 'exit 3'], os.path.join(self.dir, 'log.txt'), self.dir, 30)
        self.assertEqual(3, result['exit'])
        self.assertFalse(result['timeout'])
        self.assertIn('max_rss_mb', result)

    def test_no_process_once_the_job_is_cancelled(self):
        job = g.Job({'id': 'x'})
        job.memory_kill = True
        with self.assertRaises(g.Stopped):
            g.run_process(['true'], os.path.join(self.dir, 'log.txt'), self.dir, 30, job)


class RepositoryTest(TempDirTest):
    def test_junit_tests_under_any_src_test_folder(self):
        self.write('repo/module/src/main/java/A.java', 'import org.junit.Test;')
        self.assertFalse(g.has_junit_tests(os.path.join(self.dir, 'repo')))
        self.write('repo/module/src/testing/java/B.java', 'import org.junit.Test;')
        self.assertFalse(g.has_junit_tests(os.path.join(self.dir, 'repo')))
        self.write('repo/module/src/test/java/C.java', 'class C {}')
        self.assertFalse(g.has_junit_tests(os.path.join(self.dir, 'repo')))
        self.write('repo/module/src/test/java/com/acme/DTest.java', 'import static org.junit.jupiter.api.Assertions.*;')
        self.assertTrue(g.has_junit_tests(os.path.join(self.dir, 'repo')))

    def test_clone_fetches_without_maintenance(self):
        commands = []

        def run(command, *args, **kwargs):
            commands.append(command)
            return {'exit': 0, 'timeout': False}

        with mock.patch.object(g, 'run_process', run), mock.patch.object(g.subprocess, 'run'):
            g.clone('a/b', '0' * 40, os.path.join(self.dir, 'clone'), os.path.join(self.dir, 'log.txt'))
        fetch = [c for c in commands if 'fetch' in c]
        self.assertEqual(1, len(fetch))
        self.assertEqual(['git', '-c', 'maintenance.auto=false', 'fetch'], fetch[0][:4])

    def test_clone_ignores_the_git_configuration(self):
        home, source = os.path.join(self.dir, 'home'), os.path.join(self.dir, 'source')
        os.makedirs(home)
        os.makedirs(source)
        with open(os.path.join(home, '.gitconfig'), 'w') as f:
            f.write('[filter "upper"]\n\tsmudge = tr a-z A-Z\n')
        git = ['git', '-c', 'user.name=t', '-c', 'user.email=t@t', '-c', 'commit.gpgsign=false']
        with open(os.path.join(source, '.gitattributes'), 'w') as f:
            f.write('*.txt filter=upper\n')
        with open(os.path.join(source, 'a.txt'), 'w') as f:
            f.write('lowercase\n')
        clean = dict(os.environ, HOME=home, GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM='1')
        subprocess.run(['git', 'init', '-q'], cwd=source, env=clean, check=True)
        subprocess.run(['git', 'add', '.'], cwd=source, env=clean, check=True)
        subprocess.run([*git, 'commit', '-q', '-m', 'x'], cwd=source, env=clean, check=True)
        commit = subprocess.run(['git', 'rev-parse', 'HEAD'], cwd=source, env=clean, capture_output=True, text=True,
                                check=True).stdout.strip()
        environments = []
        real = g.run_process

        def run(command, log_path, cwd, seconds, job, env):
            environments.append(env)
            if command[:3] == ['git', 'remote', 'add']:
                command = command[:4] + [source]
            return real(command, log_path, cwd, seconds, job, env)

        with mock.patch.dict(os.environ, {'HOME': home}):
            os.environ.pop('GIT_CONFIG_GLOBAL', None)
            os.environ.pop('GIT_CONFIG_NOSYSTEM', None)
            with mock.patch.object(g, 'run_process', run):
                self.assertTrue(g.clone('a/b', commit, os.path.join(self.dir, 'clone'),
                                        os.path.join(self.dir, 'log.txt')))
        with open(os.path.join(self.dir, 'clone', 'a.txt')) as f:
            self.assertEqual('lowercase\n', f.read())
        self.assertEqual(4, len(environments))
        for env in environments:
            self.assertEqual((os.devnull, '1', '0'), (env['GIT_CONFIG_GLOBAL'], env['GIT_CONFIG_NOSYSTEM'],
                                                      env['GIT_TERMINAL_PROMPT']))

    def test_admission(self):
        limit, reservation = 100 * g.GIB, 14 * g.GIB
        self.assertTrue(g.can_admit(6, reservation, limit, 10 * g.GIB))   # 7 x 14 = 98
        self.assertFalse(g.can_admit(7, reservation, limit, 10 * g.GIB))  # 8 x 14 = 112
        self.assertFalse(g.can_admit(0, reservation, limit, 81 * g.GIB))  # 81% in use
        self.assertEqual(12 * g.GIB, g.heap_bytes('12g'))
        self.assertEqual(512 << 20, g.heap_bytes('512m'))

    def test_partial_outputs_of_one_repository_removed(self):
        for kind in ('raw-oracles-dataset-training', 'raw-tokens-dataset-training'):
            self.write(f'output/{kind}/7/a.json')
            self.write(f'output/{kind}/77/a.json')
        g.remove_outputs(os.path.join(self.dir, 'output'), '7')
        for kind in ('raw-oracles-dataset-training', 'raw-tokens-dataset-training'):
            self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', kind, '7')))
            self.assertTrue(os.path.exists(os.path.join(self.dir, 'output', kind, '77', 'a.json')))

    def test_tokens_statistics_of_one_repository_removed(self):
        # The module writes them directly in the kind folder: statistics-tokens-dataset-training/
        # oracles-datapoints-<id>-<n>.json (TokensDataset.java), compressed when the repository is done
        flat = os.path.join('output', 'statistics-tokens-dataset-training')
        for name in ('oracles-datapoints-7-0.json', 'oracles-datapoints-7-12.json.zst', 'oracles-datapoints-70-1.json',
                     'oracles-datapoints-17-1.json', 'oracles-datapoints-7-x.json'):
            self.write(os.path.join(flat, name))
        g.remove_outputs(os.path.join(self.dir, 'output'), '7')
        self.assertEqual(['oracles-datapoints-17-1.json', 'oracles-datapoints-7-x.json', 'oracles-datapoints-70-1.json'],
                         sorted(os.listdir(os.path.join(self.dir, flat))))


# Recorded on the MacBook Pro M5 Pro (64 GB, macOS 27.2), 2026-11-24, with Chrome, Mail and other applications open
SYSCTL_MEMSIZE = '68719476736\n'
VM_STAT = '''Mach Virtual Memory Statistics: (page size of 16384 bytes)
Pages free:                                   329882.
Pages active:                                1591289.
Pages inactive:                              1591866.
Pages speculative:                             27505.
Pages throttled:                                   0.
Pages wired down:                             264144.
Pages purgeable:                              110511.
"Translation faults":                      443871441.
Pages copy-on-write:                        20216255.
Pages zero filled:                         485063825.
Pages reactivated:                           7204860.
Pages purged:                                4043494.
File-backed pages:                           1468505.
Anonymous pages:                             1742155.
Pages stored in compressor:                   643355.
Pages occupied by compressor:                 329113.
Decompressions:                              2153291.
Compressions:                                3294681.
Pageins:                                    11869209.
Pageouts:                                        561.
Swapins:                                           0.
Swapouts:                                          0.
Pages tagged:                                 279390.
Pages tagged resident:                        211976.
Pages tagged compressed:                       67414.
Pages tag-storage:                            131072.
Pages tag-storage holding tags:                 7626.
Pages tag-storage free:                         4060.
Pages tag-storage non-tag pageable:           119233.
Pages tag-storage non-tag wired:                 139.
Bytes of compressed tags:                    9380160.
Tagged compressions:                          196991.
Tagged decompressions:                        119321.
'''
# The formats of the Linux files (cgroup v2 memory.stat, /proc/meminfo; values in bytes and kB)
MEMORY_STAT = '''anon 30000000000
file 70000000000
kernel 1500000000
kernel_stack 40000000
pagetables 300000000
sec_pagetables 0
percpu 20000000
sock 5000000
vmalloc 1000000
shmem 200000000
file_mapped 900000000
file_dirty 1000000
inactive_anon 1000000
active_anon 29000000000
inactive_file 40000000000
active_file 30000000000
unevictable 0
slab_reclaimable 800000000
slab_unreclaimable 100000000
slab 900000000
'''
MEMINFO = '''MemTotal:       65843264 kB
MemFree:         1203456 kB
MemAvailable:   40123904 kB
Buffers:          123456 kB
Cached:         35000000 kB
SwapCached:            0 kB
'''


class MemoryTest(TempDirTest):
    """The memory limit and the memory in use (that the kernel cannot reclaim), on Linux and on macOS."""

    def commands(self, outputs):
        def command_output(command):
            return outputs[tuple(command)]
        return mock.patch.object(g, 'command_output', command_output)

    def test_macos_limit_is_the_physical_memory(self):
        with mock.patch.object(g, 'PLATFORM', 'darwin'), self.commands({('sysctl', '-n', 'hw.memsize'): SYSCTL_MEMSIZE}):
            self.assertEqual(64 * g.GIB, g.memory_limit())

    def test_macos_memory_used_is_the_anonymous_wired_and_compressed_pages(self):
        # Activity Monitor's "Memory Used": the anonymous pages but the purgeable ones, wired, occupied by the compressor
        with mock.patch.object(g, 'PLATFORM', 'darwin'), self.commands({('vm_stat',): VM_STAT}):
            self.assertEqual((1742155 - 110511 + 264144 + 329113) * 16384, g.memory_used())

    def test_macos_page_cache_is_not_memory_used(self):
        # Reading the datasets fills the page cache (file-backed pages, active or inactive): the kernel drops it under
        # pressure, so it does not stop a repository (as the `file` pages of the cgroup on Linux)
        cached = (VM_STAT.replace('Pages active:                                1591289.', 'Pages active:                                2591289.')
                  .replace('File-backed pages:                           1468505.', 'File-backed pages:                           2468505.')
                  .replace('Pages free:                                   329882.', 'Pages free:                                         0.'))
        self.assertNotEqual(VM_STAT, cached)
        self.assertEqual(g.vm_stat_used(VM_STAT), g.vm_stat_used(cached))

    def test_macos_page_size_of_the_header(self):
        # Intel Macs have 4 KiB pages
        small_pages = VM_STAT.replace('page size of 16384 bytes', 'page size of 4096 bytes')
        self.assertEqual(g.vm_stat_used(VM_STAT) // 4, g.vm_stat_used(small_pages))

    def test_macos_unexpected_output_is_an_error(self):
        with self.assertRaises(ValueError):
            g.vm_stat_used('Mach Virtual Memory Statistics: (page size of 16384 bytes)\nPages free: 1.\n')

    def linux(self, memory_max=None, memory_stat=None):
        cgroup = os.path.join(self.dir, 'cgroup')
        os.makedirs(cgroup)
        if memory_max is not None:
            self.write('cgroup/memory.max', memory_max)
        if memory_stat is not None:
            self.write('cgroup/memory.stat', memory_stat)
        meminfo = self.write('meminfo', MEMINFO)
        return mock.patch.multiple(g, PLATFORM='linux', CGROUP=cgroup, MEMINFO=meminfo)

    def test_linux_limit_of_the_cgroup(self):
        with self.linux(memory_max='157840048128\n'):
            self.assertEqual(157840048128, g.memory_limit())

    def test_linux_limit_without_cgroup_limit_is_the_total_memory(self):
        with self.linux(memory_max='max\n'):
            self.assertEqual(65843264 * 1024, g.memory_limit())
        shutil.rmtree(os.path.join(self.dir, 'cgroup'))
        with self.linux():
            self.assertEqual(65843264 * 1024, g.memory_limit())

    def test_linux_memory_used_of_the_cgroup_without_page_cache(self):
        with self.linux(memory_stat=MEMORY_STAT):
            self.assertEqual(30000000000 + 200000000 + 40000000 + 300000000 + 100000000 + 5000000, g.memory_used())

    def test_linux_memory_used_without_cgroup_is_total_minus_available(self):
        with self.linux():
            self.assertEqual((65843264 - 40123904) * 1024, g.memory_used())

    def test_the_memory_of_this_machine(self):
        physical = os.sysconf('SC_PAGE_SIZE') * os.sysconf('SC_PHYS_PAGES')
        limit, used = g.memory_limit(), g.memory_used()
        if sys.platform == 'darwin':
            self.assertEqual(physical, limit)
        self.assertGreater(limit, 0)
        self.assertTrue(0 < used < limit, (used, limit))


REPOS = [{'id': str(i), 'name': f'o/r{i}', 'commit': f'c{i}', 'codeLines': i} for i in range(1, 5)]


class FakeRunner(g.Runner):
    """generate() replaced: the outcomes by repository id, a callable for the special cases."""
    outcomes = {}

    def generate(self, job, path, result):
        os.makedirs(path, exist_ok=True)
        self.write_output(job.repo['id'])
        outcome = self.outcomes.get(job.repo['id'], {'status': 'done', 'reason': None})
        if callable(outcome):
            return outcome(job)
        return dict(outcome)

    def write_output(self, repo_id):
        directory = os.path.join(self.output, 'raw-tokens-dataset-training', repo_id)
        os.makedirs(directory, exist_ok=True)
        open(os.path.join(directory, 'oracles-datapoints-0.json'), 'w').close()


class RunnerTest(TempDirTest):
    def setUp(self):
        super().setUp()
        # The scheduling does not depend on the memory in use of the machine running the tests (else a test waits
        # forever for a memory it does not need, when other programs use 80% of it)
        patch = mock.patch.object(g, 'memory_used', lambda: 0)
        patch.start()
        self.addCleanup(patch.stop)
        # The manifest of each start (its tools are not run here)
        self.manifests = []

        def write_manifest(run_dir, a, argv):
            self.manifests.append(run_dir)
            return os.path.join(run_dir, 'manifests', '20261130T120000Z.json')
        patch = mock.patch.object(g, 'write_manifest', write_manifest)
        patch.start()
        self.addCleanup(patch.stop)
        # No process of an earlier start (the lookup is tested by LeftoverProcessesTest)
        self.lookups = []

        def processes_using(run_dir):
            self.lookups.append(run_dir)
            return self.leftovers
        self.leftovers = []
        patch = mock.patch.object(g, 'processes_using', processes_using)
        patch.start()
        self.addCleanup(patch.stop)

    def status(self, repo_id):
        path = os.path.join(self.dir, 'status', f'{repo_id}.json')
        return g.read_json(path) if os.path.exists(path) else None

    def test_statuses_outputs_and_resume(self):
        FakeRunner.outcomes = {'2': {'status': 'skipped', 'reason': 'no JUnit test'},
                               '3': {'status': 'failed', 'reason': 'oracles exit status 1'}}
        runner = FakeRunner(args(self.dir))
        self.assertEqual(0, runner.run(REPOS))
        self.assertEqual(['done', 'skipped', 'failed', 'done'], [self.status(r['id'])['status'] for r in REPOS])
        # The outputs of a repository that is not done are removed, and the clones of the final ones
        self.assertTrue(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')))
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '3')))
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'work', '1')))
        self.assertTrue(os.path.exists(os.path.join(self.dir, 'work', '3')))
        # Resume: nothing to run; with --retry-failed, the failed one only
        self.assertEqual([], FakeRunner(args(self.dir)).to_run(REPOS))
        self.assertEqual(['3'], [r['id'] for r in FakeRunner(args(self.dir, retry_failed=True)).to_run(REPOS)])
        FakeRunner.outcomes = {}
        FakeRunner(args(self.dir, retry_failed=True)).run(REPOS)
        self.assertEqual('done', self.status('3')['status'])

    def test_retry_timeouts_selects_timeouts_only(self):
        runner = FakeRunner(args(self.dir, retry_timeouts=True))
        for repo, status in zip(REPOS[:3], ('done', 'failed', 'timeout')):
            g.write_json(os.path.join(self.dir, 'status', f'{repo["id"]}.json'), {'status': status})
        self.assertEqual(['3'], [r['id'] for r in runner.to_run(REPOS)])

    def test_retry_timeouts_does_not_repeat_a_finished_retry(self):
        runner = FakeRunner(args(self.dir, retry_timeouts=True))
        statuses = [{'status': 'timeout'}, {'status': 'timeout', 'retry': {'previous': {}, 'limits': [1, 1]}},
                    {'status': 'done'}]
        for repo, status in zip(REPOS[:3], statuses):
            g.write_json(os.path.join(self.dir, 'status', f'{repo["id"]}.json'), status)
        self.assertEqual(['1'], [r['id'] for r in runner.to_run(REPOS[:3])])

    def test_retry_failed_selects_the_failed_ones_only(self):
        # The timeouts have their own pass (--retry-timeouts): a timeout is not selected, retried or not
        statuses = [{'status': 'failed', 'reason': 'memory pressure'}, {'status': 'timeout', 'reason': 'tokens'},
                    {'status': 'timeout', 'reason': 'tokens', 'retry': {'previous': {'status': 'timeout'}, 'limits': [1, 1]}},
                    {'status': 'done'}]
        runner = FakeRunner(args(self.dir, retry_failed=True))
        for repo, status in zip(REPOS, statuses):
            g.write_json(os.path.join(self.dir, 'status', f'{repo["id"]}.json'), status)
        self.assertEqual(['1'], [r['id'] for r in runner.to_run(REPOS)])
        self.assertEqual((60, 60), runner.limits())

    def test_the_stages_run_with_the_extra_jvm_options(self):
        # For instance the constant identity hash: the symbol resolution of JavaParser depends on the identity hash
        # codes of objects, so two jars can give another list of called methods for a datapoint (December 2026)
        commands = {}

        def stage(job, name, command, timeout, result):
            commands[name] = command
            if name == 'oracles':
                path = os.path.join(self.dir, 'output', 'statistics-oracles-dataset-training', '1')
                os.makedirs(path)
                g.write_json(os.path.join(path, 'statistics-1.json'), {'oracleDatapoints': 3})
                return {'timeout': False, 'exit': 0}, 'Oracles datapoints generated'
            return {'timeout': True, 'exit': 0}, ''

        def clone(name, commit, path, log_path, job):
            os.makedirs(path)
            open(os.path.join(path, 'pom.xml'), 'w').close()
            return True
        options = ['-XX:+UnlockExperimentalVMOptions', '-XX:hashCode=2']
        runner = g.Runner(args(self.dir, jvm_option=options))
        with mock.patch.object(g, 'clone', clone), mock.patch.object(g, 'run_process', lambda *a, **k: {'exit': 0, 'timeout': False}), \
                mock.patch.object(g, 'has_junit_tests', lambda p: True), mock.patch.object(runner, 'stage', stage):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        for name in ('oracles', 'tokens'):
            command = commands[name]
            self.assertEqual(['-Xmx1g', *options, '-jar'], command[1:command.index('-jar') + 1], name)
        self.assertEqual(options, result['jvmOptions'])

    def test_without_extra_jvm_options_the_stages_run_with_the_heap_only(self):
        runner = g.Runner(args(self.dir))
        self.assertEqual(['-Xmx1g'], runner.jvm)
        self.assertEqual([], runner.base_result({'id': '1', 'name': 'o/r', 'commit': 'c'})['jvmOptions'])

    def test_retry_timeouts_doubles_the_limits(self):
        limits = []

        def stage(job, name, command, timeout, result):
            limits.append((name, timeout))
            if name == 'oracles':
                path = os.path.join(self.dir, 'output', 'statistics-oracles-dataset-training', '1')
                os.makedirs(path)
                g.write_json(os.path.join(path, 'statistics-1.json'), {'oracleDatapoints': 3})
                return {'timeout': False, 'exit': 0}, 'Oracles datapoints generated'
            return {'timeout': True, 'exit': 0}, ''

        def clone(name, commit, path, log_path, job):
            os.makedirs(path)
            open(os.path.join(path, 'pom.xml'), 'w').close()
            return True
        run = lambda *a, **k: {'exit': 0, 'timeout': False}
        runner = g.Runner(args(self.dir, retry_timeouts=True, oracles_timeout=7200, tokens_timeout=43200))
        g.write_json(os.path.join(self.dir, 'status', '1.json'), {'status': 'timeout', 'reason': 'oracles'})
        with mock.patch.object(g, 'clone', clone), mock.patch.object(g, 'run_process', run), \
                mock.patch.object(g, 'has_junit_tests', lambda p: True), mock.patch.object(runner, 'stage', stage):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual([('oracles', 14400), ('tokens', 86400)], limits)
        self.assertEqual(('timeout', 'tokens'), (result['status'], result['reason']))
        self.assertEqual([14400, 86400], result['retry']['limits'])

    def test_a_clone_without_network_waits_and_clones_again(self):
        # In the large run of December 2026, 159 repositories failed with `clone` while the laptop slept or had just
        # woken up (Could not resolve host): no network is not a failure of the repository
        attempts = []

        def clone(name, commit, path, log_path, job):
            attempts.append(os.path.exists(path))  # what the attempt before left is removed
            os.makedirs(path)
            open(os.path.join(path, 'pom.xml'), 'w').close()
            return len(attempts) == 3
        network = iter([False, False])
        runner = g.Runner(args(self.dir))
        with mock.patch.object(g, 'clone', clone), mock.patch.object(g, 'network_up', lambda: next(network)), \
                mock.patch.object(g.time, 'sleep', lambda seconds: None), mock.patch.object(g, 'has_junit_tests', lambda p: False):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual([False, False, False], attempts)
        self.assertEqual(('skipped', 'no JUnit test'), (result['status'], result['reason']))
        self.assertEqual(2, result['cloneAttemptsWithoutNetwork'])

    def test_a_clone_that_fails_with_the_network_up_fails_the_repository(self):
        def clone(name, commit, path, log_path, job):
            os.makedirs(path)
            return False
        runner = g.Runner(args(self.dir))
        with mock.patch.object(g, 'clone', clone), mock.patch.object(g, 'network_up', lambda: True):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual(('failed', 'clone'), (result['status'], result['reason']))
        self.assertNotIn('cloneAttemptsWithoutNetwork', result)

    def test_a_stop_file_ends_the_wait_for_the_network(self):
        def clone(name, commit, path, log_path, job):
            os.makedirs(path)
            return False
        runner = g.Runner(args(self.dir))
        open(os.path.join(self.dir, 'STOP'), 'w').close()
        with mock.patch.object(g, 'clone', clone), mock.patch.object(g, 'network_up', lambda: False), \
                mock.patch.object(g.time, 'sleep', lambda seconds: None):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        # The repository keeps no status: it runs at the next start
        self.assertIsNone(result)
        self.assertIsNone(self.status('1'))

    def test_retry_keeps_the_previous_status(self):
        previous = {'id': '1', 'status': 'timeout', 'reason': 'oracles', 'seconds': 7200.0}
        FakeRunner.outcomes = {}
        runner = FakeRunner(args(self.dir, retry_timeouts=True))
        g.write_json(os.path.join(self.dir, 'status', '1.json'), previous)
        result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual({'previous': previous, 'limits': [120, 120]}, result['retry'])
        self.assertEqual(result, self.status('1'))
        # Without the option, no retry key
        other = FakeRunner(args(self.dir)).process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertNotIn('retry', other)

    def test_the_jvm_options_of_the_command_line(self):
        # An option of the JVM starts with a dash: it is given with `=`, once per option
        a = g.build_parser().parse_args(['run', self.dir, '--jar', 'x.jar', '--jvm-option=-XX:+UnlockExperimentalVMOptions',
                                         '--jvm-option=-XX:hashCode=2'])
        self.assertEqual(['-XX:+UnlockExperimentalVMOptions', '-XX:hashCode=2'], a.jvm_option)
        self.assertEqual([], g.build_parser().parse_args(['run', self.dir, '--jar', 'x.jar']).jvm_option)

    def test_retry_options_are_exclusive(self):
        argv = ['generate.py', 'run', self.dir, '--jar', 'x.jar', '--retry-failed', '--retry-timeouts']
        with mock.patch.object(sys, 'argv', argv), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as caught:
                g.main()
        self.assertEqual(2, caught.exception.code)

    def test_a_stopped_repository_keeps_no_status_nor_output(self):
        def stopped(job):
            raise g.Stopped()
        FakeRunner.outcomes = {'1': stopped}
        runner = FakeRunner(args(self.dir))
        runner.run(REPOS[:1])
        self.assertIsNone(self.status('1'))
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')))
        self.assertEqual(['1'], [r['id'] for r in FakeRunner(args(self.dir)).to_run(REPOS[:1])])

    def test_an_unexpected_exception_fails_the_repository_and_the_run_goes_on(self):
        # E.g. a dependencies.json cut short (the resolver killed by its timeout): read_json raises
        def broken(job):
            json.loads('{"artifacts": [')
        FakeRunner.outcomes = {'2': broken}
        runner = FakeRunner(args(self.dir, jobs=1))
        self.assertEqual(0, runner.run(REPOS))
        self.assertEqual(['done', 'failed', 'done', 'done'], [self.status(r['id'])['status'] for r in REPOS])
        status = self.status('2')
        self.assertEqual('runner error JSONDecodeError', status['reason'])
        self.assertIn('Expecting value', status['error'])
        with open(os.path.join(self.dir, 'logs', '2', 'runner-error.log')) as f:
            text = f.read()
        self.assertIn('Traceback', text)
        self.assertIn('json.decoder.JSONDecodeError', text)
        # Its outputs are removed; its clone is kept, as for any failure (the evidence)
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '2')))
        self.assertTrue(os.path.isdir(os.path.join(self.dir, 'work', '2')))
        self.assertTrue(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '3')))

    def test_a_status_that_cannot_be_written_does_not_stop_the_run(self):
        # The repository keeps no status (run again at the next start), the others run
        FakeRunner.outcomes = {}
        real = g.write_json

        def write_json(path, value):
            if path.endswith(os.path.join('status', '2.json')):
                raise OSError('No space left on device')
            return real(path, value)
        with mock.patch.object(g, 'write_json', write_json), mock.patch('builtins.print'):
            self.assertEqual(0, FakeRunner(args(self.dir, jobs=1)).run(REPOS))
        self.assertEqual(['done', None, 'done', 'done'], [(self.status(r['id']) or {}).get('status') for r in REPOS])
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '2')))

    def test_an_exception_out_of_process_does_not_stop_the_run(self):
        class Raising(FakeRunner):
            def process(self, job):
                if job.repo['id'] == '2':
                    raise RuntimeError('a bug of the runner')
                return super().process(job)
        FakeRunner.outcomes = {}
        with mock.patch('builtins.print'):
            self.assertEqual(0, Raising(args(self.dir, jobs=1)).run(REPOS))
        self.assertEqual(['done', None, 'done', 'done'], [(self.status(r['id']) or {}).get('status') for r in REPOS])

    def test_every_status_names_the_manifest_of_its_start(self):
        def memory_killed(job):
            job.memory_kill = True
            raise g.Stopped()

        def broken(job):
            raise ValueError('a bug of the runner')
        FakeRunner.outcomes = {'2': memory_killed, '3': broken, '4': {'status': 'skipped', 'reason': 'no JUnit test'}}
        self.assertEqual(0, FakeRunner(args(self.dir)).run(REPOS))
        self.assertEqual([self.dir], self.manifests)  # one manifest per start
        self.assertEqual(['done', 'failed', 'failed', 'skipped'], [self.status(r['id'])['status'] for r in REPOS])
        self.assertEqual('memory pressure', self.status('2')['reason'])
        for repo in REPOS:
            status = self.status(repo['id'])
            self.assertEqual('20261130T120000Z.json', status['manifest'])
            self.assertRegex(status['finishedAt'], r'^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$')

    def test_sighup_stops_the_run_as_sigterm(self):
        # A closed terminal or ssh session: the running stages are stopped, not left behind
        handlers = {}
        FakeRunner.outcomes = {}
        runner = FakeRunner(args(self.dir))
        with mock.patch.object(g.signal, 'signal', lambda number, handler: handlers.__setitem__(number, handler)):
            runner.run(REPOS[:1])
        for number in (g.signal.SIGINT, g.signal.SIGTERM, g.signal.SIGHUP):
            self.assertEqual(runner.stop, handlers.get(number), number)

    def test_a_signal_while_the_lock_is_held_does_not_deadlock(self):
        # The handler runs in the main thread, which may hold the lock of the runner when the signal arrives
        runner = FakeRunner(args(self.dir))
        ended = threading.Event()

        def handler_inside_the_lock():
            with runner.lock:
                runner.stop()
            ended.set()
        with mock.patch('builtins.print'):
            threading.Thread(target=handler_inside_the_lock, daemon=True).start()
            self.assertTrue(ended.wait(5))
        self.assertTrue(runner.stopping)

    def test_refuses_to_start_while_processes_use_the_run_folder(self):
        # An earlier start killed without its stages (kill -9): their JVMs would write into the outputs of this one
        self.leftovers = [4242]
        FakeRunner.outcomes = {}
        runner = FakeRunner(args(self.dir))
        with mock.patch.object(g, 'tool_text', return_value='4242 java -jar x.jar oracles 1'):
            self.assertEqual(1, runner.run(REPOS))
        self.assertEqual([runner.run_dir], self.lookups)
        self.assertEqual([None] * 4, [self.status(r['id']) for r in REPOS])
        self.assertEqual([], self.manifests)  # not a start
        # Nor when they cannot be looked up
        self.leftovers = None
        self.assertEqual(1, FakeRunner(args(self.dir)).run(REPOS))
        self.assertEqual([None] * 4, [self.status(r['id']) for r in REPOS])
        # --force: no lookup, the run starts
        self.leftovers, self.lookups = [4242], []
        self.assertEqual(0, FakeRunner(args(self.dir, force=True)).run(REPOS))
        self.assertEqual([], self.lookups)
        self.assertEqual(['done'] * 4, [self.status(r['id'])['status'] for r in REPOS])

    def test_memory_pressure_queues_again_then_fails(self):
        attempts = []

        def memory_killed(job):
            attempts.append(job.repo['id'])
            if job.repo['id'] == '1' or len([a for a in attempts if a == '2']) == 1:
                job.memory_kill = True
                raise g.Stopped()
            return {'status': 'done', 'reason': None}
        FakeRunner.outcomes = {'1': memory_killed, '2': memory_killed}
        runner = FakeRunner(args(self.dir, jobs=1))
        runner.run(REPOS[:2])
        # '1' is stopped twice: failed; '2' once, then done (a stopped one goes back to the front of the queue)
        self.assertEqual(['1', '1', '2', '2'], attempts)
        self.assertEqual(('failed', 'memory pressure'), (self.status('1')['status'], self.status('1')['reason']))
        self.assertEqual('done', self.status('2')['status'])

    def test_a_repository_stopped_for_memory_goes_back_to_the_front_of_the_queue(self):
        # The order of the run (tools/gen/run_order.py) decides what is done when the run is stopped
        attempts = []

        def stopped_once(job):
            attempts.append(job.repo['id'])
            if attempts.count(job.repo['id']) == 1 and job.repo['id'] == '1':
                job.memory_kill = True
                raise g.Stopped()
            return {'status': 'done', 'reason': None}
        FakeRunner.outcomes = {r['id']: stopped_once for r in REPOS[:3]}
        FakeRunner(args(self.dir, jobs=1)).run(REPOS[:3])
        self.assertEqual(['1', '1', '2', '3'], attempts)
        self.assertEqual(['done'] * 3, [self.status(r['id'])['status'] for r in REPOS[:3]])

    def test_the_memory_pressure_failure_of_a_retry_keeps_the_previous_status(self):
        previous = {'id': '1', 'status': 'timeout', 'reason': 'tokens', 'seconds': 43200.0}

        def memory_killed(job):
            job.memory_kill = True
            raise g.Stopped()
        FakeRunner.outcomes = {'1': memory_killed}
        runner = FakeRunner(args(self.dir, retry_timeouts=True, jobs=1))
        g.write_json(os.path.join(self.dir, 'status', '1.json'), previous)
        runner.run(REPOS[:1])
        status = self.status('1')
        self.assertEqual(('failed', 'memory pressure'), (status['status'], status['reason']))
        self.assertEqual({'previous': previous, 'limits': [120, 120]}, status['retry'])
        self.assertEqual(('o/r1', 'c1', 1), (status['name'], status['commit'], status['codeLines']))

    def test_finishing_while_compressing(self):
        seen = []

        def compress(output, repo_id, log_path, job=None):
            seen.append(job.finishing)
            return {'files': 0, 'bytes': 0, 'compressedBytes': 0}
        FakeRunner.outcomes = {}
        runner = FakeRunner(args(self.dir))
        job = g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner)
        with mock.patch.object(g, 'compress_outputs', compress):
            self.assertEqual('done', runner.process(job)['status'])
        self.assertEqual([True], seen)
        self.assertFalse(job.finishing)

    def test_a_job_stopped_for_memory_before_compressing_is_not_compressed(self):
        def killed_at_the_end(job):
            job.memory_kill = True  # the watcher, between the end of the tokens stage and the compression
            return {'status': 'done', 'reason': None}
        FakeRunner.outcomes = {'1': killed_at_the_end}
        runner = FakeRunner(args(self.dir))
        with mock.patch.object(g, 'compress_outputs', side_effect=AssertionError('compressed')):
            self.assertIsNone(runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner)))
        self.assertIsNone(self.status('1'))

    def test_a_stop_file_drains_the_run(self):
        # <run>/STOP: the running repositories end, no new one starts (logged once)
        def creates_the_stop_file(job):
            open(os.path.join(self.dir, 'STOP'), 'w').close()
            return {'status': 'done', 'reason': None}
        FakeRunner.outcomes = {'1': creates_the_stop_file}
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertEqual(3, FakeRunner(args(self.dir, jobs=1)).run(REPOS))
        self.assertEqual(['done', None, None, None], [(self.status(r['id']) or {}).get('status') for r in REPOS])
        self.assertEqual(1, output.getvalue().count('STOP exists'))
        # Still there at the next start: nothing starts
        FakeRunner.outcomes = {}
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(3, FakeRunner(args(self.dir, jobs=1)).run(REPOS))
        self.assertEqual([None] * 3, [self.status(r['id']) for r in REPOS[1:]])
        os.remove(os.path.join(self.dir, 'STOP'))
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, FakeRunner(args(self.dir, jobs=1)).run(REPOS))
        self.assertEqual(['done'] * 4, [self.status(r['id'])['status'] for r in REPOS])

    def test_no_repository_starts_when_the_disk_is_full(self):
        FakeRunner.outcomes = {}
        runner = FakeRunner(args(self.dir, min_free_disk_gb=10 ** 9))
        self.assertEqual(2, runner.run(REPOS))
        self.assertEqual([None] * 4, [self.status(r['id']) for r in REPOS])

    def watched(self, percent_used):
        runner = FakeRunner(args(self.dir))
        runner.limit = 100 * g.GIB
        for repo_id, started, pid in (('old', 1.0, 101), ('young', 2.0, 102)):
            job = g.Job({'id': repo_id}, runner)
            job.started, job.process = started, types.SimpleNamespace(pid=pid)
            runner.running[repo_id] = job
        return runner, mock.patch.object(g, 'memory_used', lambda: percent_used * g.GIB)

    def test_memory_pressure_stops_the_repository_started_last(self):
        runner, memory = self.watched(91)
        killed = []
        with memory, mock.patch.object(g, 'kill_group', killed.append):
            self.assertTrue(runner.check_memory())
        self.assertEqual([102], killed)
        self.assertEqual([False, True], [runner.running[i].memory_kill for i in ('old', 'young')])
        runner, memory = self.watched(89)
        with memory, mock.patch.object(g, 'kill_group', killed.append):
            self.assertFalse(runner.check_memory())
            self.assertFalse(runner.admits(0))  # 89% is over the admission threshold
        self.assertEqual([102], killed)

    def test_memory_pressure_spares_a_job_that_is_compressing(self):
        # Stopping it frees nothing (zstd) and throws its finished stages away
        runner, memory = self.watched(91)
        runner.running['young'].finishing = True
        killed = []
        with memory, mock.patch.object(g, 'kill_group', killed.append):
            self.assertTrue(runner.check_memory())
        self.assertEqual([101], killed)
        self.assertEqual([True, False], [runner.running[i].memory_kill for i in ('old', 'young')])

    def test_a_memory_measurement_that_fails_stops_nothing_and_admits_nothing(self):
        # On macOS the measurement runs vm_stat: if it fails once (no process can be started), the watcher goes on
        runner, _ = self.watched(0)
        killed = []

        def fails():
            raise OSError('Resource temporarily unavailable')
        with mock.patch.object(g, 'memory_used', fails), mock.patch.object(g, 'kill_group', killed.append):
            self.assertFalse(runner.check_memory())
            self.assertFalse(runner.admits(0))
        self.assertEqual([], killed)
        with mock.patch.object(g, 'memory_used', lambda: 0):
            self.assertTrue(runner.admits(0))

    def test_report(self):
        FakeRunner.outcomes = {'2': {'status': 'skipped', 'reason': 'no JUnit test'},
                               '3': lambda job: {'status': 'done', 'reason': None, 'datapoints': 5, 'javaVersionSource': 'detected',
                                                 'oracles': {'cpu_s': 3600, 'max_rss_mb': 100}}}
        FakeRunner(args(self.dir)).run(REPOS)
        summary = g.report(self.dir)
        self.assertEqual({'done': 3, 'skipped': 1}, summary['byStatus'])
        self.assertEqual(5, summary['datapoints'])
        self.assertEqual(1.0, summary['cpuHours'])
        self.assertEqual({'detected': 1}, summary['javaVersionSource'])
        self.assertEqual({'networkErrors': 0, 'otherRepositoriesUnreachable': 0, 'incompleteDepsAccepted': 0},
                         summary['doneDeps'])

    def test_report_counts_the_done_repositories_with_network_lines(self):
        line = 'Could not transfer artifact a:b:pom:1 from/to devmart-other (https://n/): status code: 503'
        statuses = {
            '1': {'status': 'done', 'deps': {'networkErrors': [line], 'otherRepositoriesUnreachable': True}},
            '2': {'status': 'done', 'deps': {'networkErrors': [line]}, 'incompleteDepsAccepted': True},
            '3': {'status': 'done', 'deps': {'networkErrors': []}},
            '4': {'status': 'done', 'deps': {'networkErrors': [], 'timeout': True}, 'incompleteDepsAccepted': True},
            '5': {'status': 'done'},  # no dependencies (written before them)
            '6': {'status': 'skipped', 'reason': 'no pom.xml'},
            # not in the dataset: not counted
            '7': {'status': 'failed', 'reason': 'oracles exit status 1', 'incompleteDepsAccepted': True,
                  'deps': {'networkErrors': [line], 'otherRepositoriesUnreachable': True}},
            '8': {'status': 'failed', 'reason': 'dependencies network', 'deps': {'networkErrors': [line]}},
        }
        os.makedirs(os.path.join(self.dir, 'status'))
        for repo_id, status in statuses.items():
            g.write_json(os.path.join(self.dir, 'status', f'{repo_id}.json'), status)
        summary = g.report(self.dir)
        self.assertEqual({'networkErrors': 2, 'otherRepositoriesUnreachable': 1, 'incompleteDepsAccepted': 2},
                         summary['doneDeps'])
        with open(os.path.join(self.dir, 'report.json')) as f:
            self.assertEqual(summary['doneDeps'], json.load(f)['doneDeps'])


class LeftoverProcessesTest(TempDirTest):
    def test_lookup_of_the_processes_of_the_run_folder(self):
        run_dir = os.path.join(self.dir, 'run+1')
        calls = []

        def run(command, **kwargs):
            calls.append(command)
            return subprocess.CompletedProcess(command, 0, f'123\n{os.getpid()}\n45\n', '')
        with mock.patch.object(g.subprocess, 'run', run):
            self.assertEqual([45, 123], g.processes_using(run_dir))  # this process left out
        # A path inside the folder, the folder itself escaped (an extended regular expression)
        pattern = os.path.realpath(run_dir).replace('+', '\\+') + os.sep
        self.assertIn(['pgrep', '-f', pattern], calls)
        with mock.patch.object(g.subprocess, 'run', lambda c, **k: subprocess.CompletedProcess(c, 1, '', '')):
            self.assertEqual([], g.processes_using(run_dir))
        with mock.patch.object(g.subprocess, 'run', lambda c, **k: subprocess.CompletedProcess(c, 3, '', 'fatal')):
            self.assertIsNone(g.processes_using(run_dir))
        with mock.patch.object(g.subprocess, 'run', side_effect=FileNotFoundError('pgrep')):
            self.assertIsNone(g.processes_using(run_dir))

    @unittest.skipIf(shutil.which('pgrep') is None, 'pgrep is not installed')
    def test_a_process_naming_a_path_of_the_run_folder_is_found(self):
        run_dir = os.path.join(self.dir, 'run')
        other = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)', os.path.join(run_dir, 'output', 'x')])
        try:
            self.assertIn(other.pid, g.processes_using(run_dir))
            self.assertNotIn(other.pid, g.processes_using(os.path.join(self.dir, 'ru')))  # another folder
        finally:
            other.kill()
            other.wait()
        self.assertEqual([], g.processes_using(run_dir))


class FingerprintTest(TempDirTest):
    def test_comments_and_whitespace_do_not_count(self):
        self.assertEqual(g.normalize_java('int a = 1; // x\n/* y */ int b;'), g.normalize_java('int a=1;\n\tint b;'))

    def test_literals_keep_their_content(self):
        self.assertIn('"http://x/*y*/"', g.normalize_java('String s = "http://x/*y*/";'))
        self.assertIn("'/'", g.normalize_java("char c = '/'; // c"))
        self.assertIn('//kept', g.normalize_java('String t = """\n  //kept\n  """;'))  # text block kept as is
        self.assertIn('"a b"', g.normalize_java('String s = "a b";'))
        self.assertIn('"\\"//x"', g.normalize_java('String s = "\\"//x"; // c'))  # escaped quote does not end it
        self.assertEqual("'\\''x", g.normalize_java("'\\'' /* c */ x"))

    def test_files_sorted_target_and_git_left_out(self):
        self.write('b/B.java', 'class B {}\n')
        self.write('A.java', 'class A {}\n\n')
        self.write('pom.xml', '<project/>')
        self.write('target/T.java', 'class T {}')
        self.write('m/pom.xml', '<project/>')
        self.write('m/target/U.java', 'class U {}')
        self.write('.git/G.java', 'class G {}')
        self.write('notes.txt', 'x')
        result = g.java_fingerprints(self.dir)
        self.assertEqual(['A.java', 'b/B.java'], [r[0] for r in result])
        self.assertEqual(2, result[0][2])
        self.assertEqual(1, result[1][2])
        self.assertEqual(hashlib.sha256(b'classA{}').hexdigest(), result[0][1])

    def test_a_target_folder_without_a_pom_is_a_java_package(self):
        # Only Maven's build output (`target` next to a pom.xml) is left out
        self.write('pom.xml', '<project/>')
        self.write('src/main/java/com/acme/target/Kept.java', 'class Kept {}')
        self.write('lib/target/AlsoKept.java', 'class AlsoKept {}')
        self.write('target/Built.java', 'class Built {}')
        self.assertEqual(['lib/target/AlsoKept.java', 'src/main/java/com/acme/target/Kept.java'],
                         [r[0] for r in g.java_fingerprints(self.dir)])

    def binary(self, name, data):
        with open(os.path.join(self.dir, name), 'wb') as f:
            f.write(data)

    def test_bom_and_line_terminators_do_not_count(self):
        # A text block keeps its line terminators, which the compiler turns into \n: CRLF, CR and LF are the same code
        code = 'class A {\n  String t = \"\"\"\n    x\n    \"\"\"; // c\n}\n'
        self.binary('Lf.java', code.encode())
        self.binary('Bom.java', b'\xef\xbb\xbf' + code.encode())
        self.binary('Crlf.java', code.replace('\n', '\r\n').encode())
        self.binary('Cr.java', code.replace('\n', '\r').encode())
        self.binary('BomCrlf.java', b'\xef\xbb\xbf' + code.replace('\n', '\r\n').encode())
        rows = {r[0]: r[1:] for r in g.java_fingerprints(self.dir)}
        self.assertEqual({rows['Lf.java']}, set(rows.values()))
        self.assertEqual((hashlib.sha256(g.normalize_java(code).encode()).hexdigest(), 5), rows['Lf.java'])
        self.assertNotEqual(rows['Lf.java'][0], hashlib.sha256(g.normalize_java(code.replace('\n', '\r\n')).encode()).hexdigest())

    def test_a_symlink_is_recorded_not_followed(self):
        self.write('A.java', 'class A {}')
        os.symlink(os.path.join(self.dir, 'A.java'), os.path.join(self.dir, 'Link.java'))
        os.symlink(os.path.join(self.dir, 'missing'), os.path.join(self.dir, 'Broken.java'))
        rows = g.java_fingerprints(self.dir)
        self.assertEqual([('A.java', hashlib.sha256(b'classA{}').hexdigest(), 1), ('Broken.java', 'symlink', 0),
                          ('Link.java', 'symlink', 0)], rows)

    def test_invalid_utf8_is_fingerprinted(self):
        with open(os.path.join(self.dir, 'Bad.java'), 'wb') as f:
            f.write(b'class B { String s = "\xff\xfe"; }\n')
        result = g.java_fingerprints(self.dir)
        self.assertEqual(['Bad.java'], [r[0] for r in result])
        self.assertEqual(64, len(result[0][1]))

    def test_written_after_the_clone(self):
        def fake_clone(repo, commit, path, log_path, job=None):
            os.makedirs(os.path.join(path, 'src'))
            for name in ('A.java', 'src/B.java'):
                with open(os.path.join(path, name), 'w') as f:
                    f.write('class X {}')
            return True
        runner = g.Runner(args(self.dir))
        job = g.Job({'id': '7', 'name': 'o/r', 'commit': 'c'})
        os.makedirs(os.path.join(runner.logs, '7'))
        result = {}
        with mock.patch.object(g, 'clone', fake_clone):
            outcome = runner.generate(job, os.path.join(runner.work, '7'), result)
        self.assertEqual('no pom.xml', outcome['reason'])
        self.assertEqual(2, result['javaFiles'])
        with open(os.path.join(self.dir, 'fingerprints', '7.tsv')) as f:
            lines = f.read().splitlines()
        self.assertEqual('path\tsha256\tlines', lines[0])
        self.assertEqual(['A.java', 'src/B.java'], [line.split('\t')[0] for line in lines[1:]])
        self.assertEqual([], [n for n in os.listdir(os.path.join(self.dir, 'fingerprints')) if n != '7.tsv'])

    def generate_with_clone(self, files, symlinks=(), unreadable=()):
        def fake_clone(repo, commit, path, log_path, job=None):
            os.makedirs(path)
            for name in files + list(unreadable):
                with open(os.path.join(path, name), 'w') as f:
                    f.write('class X {}')
            for name in unreadable:
                os.chmod(os.path.join(path, name), 0)
            for name in symlinks:
                os.symlink(os.path.join(path, 'missing-target'), os.path.join(path, name))
            return True
        runner = g.Runner(args(self.dir))
        job = g.Job({'id': '7', 'name': 'o/r', 'commit': 'c'})
        os.makedirs(os.path.join(runner.logs, '7'))
        result = {}
        with mock.patch.object(g, 'clone', fake_clone):
            outcome = runner.generate(job, os.path.join(runner.work, '7'), result)
        return outcome, result

    @unittest.skipIf(os.geteuid() == 0, 'root reads a file without read permission')
    def test_unreadable_file_is_listed_and_counted(self):
        outcome, result = self.generate_with_clone(['A.java'], ['Link.java'], ['Secret.java'])
        self.assertEqual('no pom.xml', outcome['reason'])
        self.assertEqual((3, 1, 1), (result['javaFiles'], result['javaFilesUnreadable'], result['javaFilesSymlinks']))
        with open(os.path.join(self.dir, 'fingerprints', '7.tsv')) as f:
            rows = [line.split('\t') for line in f.read().splitlines()[1:]]
        self.assertEqual(['A.java', 'Link.java', 'Secret.java'], [r[0] for r in rows])
        self.assertEqual([['symlink', '0'], ['unreadable', '0']], [r[1:] for r in rows[1:]])
        self.assertNotIn(rows[0][1], ('unreadable', 'symlink'))

    def test_write_failure_fails_the_repository_and_leaves_no_temp_file(self):
        with mock.patch.object(g.os, 'replace', side_effect=OSError('No space left on device')):
            outcome, _ = self.generate_with_clone(['A.java'])
        self.assertEqual('failed', outcome['status'])
        self.assertEqual(('fingerprints failed', 'fingerprints/7.tsv', 'No space left on device'),
                         (outcome['reason'], outcome['failedPath'], outcome['error']))
        self.assertEqual([], os.listdir(os.path.join(self.dir, 'fingerprints')))

@unittest.skipIf(shutil.which('zstd') is None, 'zstd is not installed')
class CompressionTest(TempDirTest):
    def outputs(self, repo_id='7'):
        out = os.path.join(self.dir, 'output')
        files = {}
        for relative, text in (('raw-tokens-dataset-training/%s/a/b/x.json' % repo_id, '{"a": 1}' * 100),
                               ('statistics-oracles-dataset-training/%s/y.json' % repo_id, '[1, 2, 3]'),
                               ('statistics-oracles-dataset-training/%s/note.txt' % repo_id, 'keep')):
            files[relative] = text
            self.write(os.path.join('output', relative), text)
        return out, files

    def log_path(self):
        os.makedirs(os.path.join(self.dir, 'logs'), exist_ok=True)
        return os.path.join(self.dir, 'logs', 'compression.log')

    def test_every_json_compressed_and_round_trips(self):
        out, files = self.outputs()
        result = g.compress_outputs(out, '7', self.log_path())
        self.assertEqual(2, result['files'])
        self.assertEqual(len(files['raw-tokens-dataset-training/7/a/b/x.json']) + 9, result['bytes'])
        self.assertEqual(sum(os.path.getsize(os.path.join(root, f)) for root, _, fs in os.walk(out) for f in fs
                             if f.endswith('.zst')), result['compressedBytes'])
        for relative, text in files.items():
            path = os.path.join(out, relative)
            if relative.endswith('.json'):
                self.assertFalse(os.path.exists(path))
                data = subprocess.run(['zstd', '-d', '-q', '-c', path + '.zst'], capture_output=True, check=True).stdout
                self.assertEqual(text.encode(), data)
            else:
                self.assertTrue(os.path.exists(path))

    def files(self, out):
        return sorted(os.path.relpath(os.path.join(root, n), out) for root, _, names in os.walk(out) for n in names)

    def test_the_layout_of_the_module(self):
        # The tokens statistics are written directly in the kind folder (TokensDataset.java): compressed with the
        # repository, removed with it; repository 7 leaves the files of repository 70 alone
        out = os.path.join(self.dir, 'output')
        ours = ['raw-oracles-dataset-training/7/oracles-datapoints-7-0.json',
                'raw-tokens-dataset-training/7/oracles-datapoints-7-0.json',
                'statistics-oracles-dataset-training/7/statistics-7.json',
                'statistics-tokens-dataset-training/oracles-datapoints-7-0.json',
                'statistics-tokens-dataset-training/oracles-datapoints-7-1.json']
        theirs = ['raw-tokens-dataset-training/70/oracles-datapoints-70-1.json',
                  'statistics-tokens-dataset-training/oracles-datapoints-70-1.json']
        for relative in ours + theirs:
            self.write(os.path.join('output', relative), '{"a": 1}')
        result = g.compress_outputs(out, '7', self.log_path())
        self.assertEqual(len(ours), result['files'])
        self.assertEqual(sorted([r + '.zst' for r in ours] + theirs), self.files(out))
        g.remove_outputs(out, '7')
        self.assertEqual(sorted(theirs), self.files(out))

    def test_other_repositories_untouched(self):
        out, _ = self.outputs('7')
        other, _ = self.outputs('70')
        g.compress_outputs(out, '7', self.log_path())
        self.assertTrue(os.path.exists(os.path.join(out, 'raw-tokens-dataset-training', '70', 'a', 'b', 'x.json')))
        self.assertFalse(os.path.exists(os.path.join(out, 'raw-tokens-dataset-training', '70', 'a', 'b', 'x.json.zst')))

    def test_a_failure_keeps_the_file_and_raises(self):
        out, _ = self.outputs()
        real = g.run_process

        def fake(command, log_path, cwd, timeout, job=None, env=None):
            if '-t' in command:
                return {'exit': 1, 'timeout': False}
            return real(command, log_path, cwd, timeout, job, env)
        with mock.patch.object(g, 'run_process', fake):
            with self.assertRaises(g.CompressionError) as caught:
                g.compress_outputs(out, '7', self.log_path())
        self.assertIn('raw-tokens-dataset-training/7/a/b/x.json', caught.exception.path)
        self.assertTrue(os.path.exists(os.path.join(out, 'raw-tokens-dataset-training', '7', 'a', 'b', 'x.json')))
        self.assertFalse(os.path.exists(os.path.join(out, 'raw-tokens-dataset-training', '7', 'a', 'b', 'x.json.zst')))

    def test_status_failed_on_compression_error(self):
        runner = CompressedFakeRunner(args(self.dir))
        with mock.patch.object(g, 'compress_outputs', side_effect=g.CompressionError('k/1/x.json', 'exit status 1')):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual('failed', result['status'])
        self.assertEqual(('compression failed', 'output/k/1/x.json', 'exit status 1'),
                         (result['reason'], result['failedPath'], result['error']))
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')))
        self.assertEqual('failed', g.read_json(os.path.join(self.dir, 'status', '1.json'))['status'])

    def test_report_groups_the_compression_failures(self):
        # The path and the error are in their own keys: one reason, whatever the file
        for repo_id, path in (('1', 'k/1/x.json'), ('2', 'k/2/y.json')):
            runner = CompressedFakeRunner(args(self.dir))
            with mock.patch.object(g, 'compress_outputs', side_effect=g.CompressionError(path, 'exit status 1')):
                runner.process(g.Job({'id': repo_id, 'name': 'o/r', 'commit': 'c'}, runner))
        with mock.patch('builtins.print'):
            summary = g.report(self.dir)
        self.assertEqual({'failed: compression failed': 2}, summary['byReason'])

    def test_status_of_a_done_repository_and_report(self):
        runner = CompressedFakeRunner(args(self.dir))
        result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual('done', result['status'])
        self.assertEqual(1, result['compression']['files'])
        self.assertTrue(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1',
                                                    'oracles-datapoints-0.json.zst')))
        with mock.patch('builtins.print'):
            summary = g.report(self.dir)
        self.assertEqual(result['compression']['compressedBytes'], summary['compressedBytes'])

    def process_with(self, **patches):
        runner = CompressedFakeRunner(args(self.dir))
        real_remove, real_run = os.remove, g.run_process

        def remove(path, *a, **k):
            if path.endswith('.json'):
                raise OSError('Read-only file system')
            return real_remove(path, *a, **k)

        def run(command, *a, **k):
            if patches.get('popen') and '-t' not in command:
                raise OSError('No space left on device')
            return real_run(command, *a, **k)
        with mock.patch.object(g.os, 'remove', remove if patches.get('remove') else real_remove), \
                mock.patch.object(g, 'run_process', run):
            return runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))

    def assert_failed_and_cleaned(self, result, reason):
        self.assertEqual('failed', result['status'])
        self.assertEqual('compression failed', result['reason'])
        self.assertIn(reason, result['error'])
        self.assertEqual('output/raw-tokens-dataset-training/1/oracles-datapoints-0.json', result['failedPath'])
        self.assertEqual('failed', g.read_json(os.path.join(self.dir, 'status', '1.json'))['status'])
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')))

    def test_an_os_error_removing_the_source_fails_the_repository(self):
        self.assert_failed_and_cleaned(self.process_with(remove=True), 'Read-only file system')

    def test_an_os_error_starting_zstd_fails_the_repository(self):
        self.assert_failed_and_cleaned(self.process_with(popen=True), 'No space left on device')

    def test_a_kind_without_this_repository_is_not_an_error(self):
        runner = CompressedFakeRunner(args(self.dir))
        os.makedirs(os.path.join(self.dir, 'output', 'statistics-oracles-dataset-training', '2'))
        os.makedirs(os.path.join(self.dir, 'output', 'other-kind', '2'))
        result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual('done', result['status'])
        self.assertEqual(1, result['compression']['files'])

    def test_done_without_any_output_file(self):
        runner = CompressedFakeRunner(args(self.dir))
        os.makedirs(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '2'))
        with mock.patch.object(CompressedFakeRunner, 'write_output', lambda self, repo_id: None):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual('done', result['status'])
        self.assertEqual(0, result['compression']['files'])

    def test_a_walk_error_names_the_directory_relative_to_the_output(self):
        out, _ = self.outputs()
        def broken(top, onerror=None, **k):
            onerror(PermissionError(13, 'Permission denied', os.path.join(top, 'a')))
            return iter(())
        with mock.patch.object(g.os, 'walk', broken):
            with self.assertRaises(g.CompressionError) as caught:
                g.compress_outputs(out, '7', self.log_path())
        self.assertEqual(os.path.join('raw-tokens-dataset-training', '7', 'a'), caught.exception.path)

    def test_a_permission_error_on_the_repository_directory_fails_the_repository(self):
        runner = CompressedFakeRunner(args(self.dir))
        real = os.stat
        target = os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')

        def stat(path, *a, **k):
            if os.fspath(path) == target:
                raise PermissionError(13, 'Permission denied', target)
            return real(path, *a, **k)
        with mock.patch.object(g.os, 'stat', stat):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertEqual('failed', result['status'])
        self.assertEqual(('compression failed', 'output/raw-tokens-dataset-training/1'), (result['reason'], result['failedPath']))
        self.assertIn('Permission denied', result['error'])
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')))

    def test_stopped_during_compression_leaves_no_status(self):
        runner = CompressedFakeRunner(args(self.dir))
        with mock.patch.object(g, 'compress_outputs', side_effect=g.Stopped()):
            result = runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertIsNone(result)
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'status', '1.json')))
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '1')))


class ManifestTest(TempDirTest):
    def write(self, name, text):
        path = os.path.join(self.dir, name)
        with open(path, 'w') as f:
            f.write(text)
        return path

    def sha(self, text):
        return hashlib.sha256(text.encode()).hexdigest()

    git_status = None  # a callable replacing `git status`

    def fake_run(self, command, **kwargs):
        if command[0] == 'git' and 'rev-parse' in command:
            return subprocess.CompletedProcess(command, 0, 'abc123\n', '')
        if command[0] == 'git':
            self.git_commands.append(command)
            if self.git_status is not None:
                return self.git_status(command)
            return subprocess.CompletedProcess(command, 0, ' M src/A.java\n', '')
        if command[0].endswith('java'):
            return subprocess.CompletedProcess(command, 0, '', 'openjdk version "21.0.6"\nmore\n')
        if command[0] == 'mvn':
            raise FileNotFoundError('mvn: not found')
        return subprocess.CompletedProcess(command, 0, '*** zstd v1.5.6\n', '')

    def manifest(self, run_dir, **overrides):
        self.git_commands = []
        values = dict(jar=self.write('t.jar', 'jar'), config=self.write('c.json', '{}'), repos=self.write('r.csv', 'id\n1\n'))
        values.update(overrides)
        a = args(run_dir, **values)
        with mock.patch.object(g.subprocess, 'run', self.fake_run), mock.patch.object(g.platform, 'platform', return_value='TestOS-1'):
            return g.write_manifest(run_dir, a, ['generate.py', 'run', run_dir])

    def test_manifest_fields(self):
        run_dir = os.path.join(self.dir, 'run')
        os.makedirs(run_dir)
        path = self.manifest(run_dir)
        self.assertEqual(os.path.dirname(path), os.path.join(run_dir, 'manifests'))
        m = read_json_file(path)
        self.assertEqual(m['argv'], ['generate.py', 'run', run_dir])
        self.assertEqual(m['jarSha256'], self.sha('jar'))
        self.assertEqual(m['configSha256'], self.sha('{}'))
        self.assertEqual(m['reposSha256'], self.sha('id\n1\n'))
        self.assertEqual(m['gitCommit'], 'abc123')
        self.assertTrue(m['gitDirty'])
        self.assertEqual(m['java'], 'openjdk version "21.0.6"')
        self.assertIn('not found', m['mvn'])
        self.assertEqual(m['zstd'], '*** zstd v1.5.6')
        self.assertEqual(m['python'], sys.version.split()[0])
        self.assertEqual(m['platform'], 'TestOS-1')
        self.assertEqual(m['cutoff'], '2026-03-02T00:00:00Z')
        self.assertEqual(m['seeds'], {'walk': 20261127, 'order': 20261128})
        for key in ('seartSha256', 'splitSha256'):
            self.assertIn(key, m)
        self.assertRegex(os.path.basename(path), r'^\d{8}T\d{6}Z\.json$')
        # The code of the run: the module, the runner and the resolver
        self.assertEqual([['git', 'status', '--porcelain', '--', 'scripts/symbolic-module/src',
                           'scripts/symbolic-module/tools/gen', 'scripts/symbolic-module/tools/deps']], self.git_commands)
        with open(g.__file__, 'rb') as f:
            self.assertEqual(hashlib.sha256(f.read()).hexdigest(), m['generateSha256'])
        with open(g.RESOLVE_MAVEN, 'rb') as f:
            self.assertEqual(hashlib.sha256(f.read()).hexdigest(), m['resolveMavenSha256'])
        self.assertEqual('SEART GitHub Search export of 2026-11-26: main language Java, at least 100 commits, 10 '
                         'contributors, 10 stars, 50 issues, last commit on or after 2026-03-15; forks and non-permissive '
                         'licences removed (tools/gen/repo_list.py)', m['source'])

    def test_manifest_maven_settings(self):
        run_dir = os.path.join(self.dir, 'run')
        os.makedirs(run_dir)
        settings = self.write('s.xml', '<settings/>')
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': settings}):
            m = read_json_file(self.manifest(run_dir))
        self.assertEqual({'path': settings, 'sha256': self.sha('<settings/>')}, m['mavenSettings'])
        with mock.patch.dict(os.environ):
            os.environ.pop('TRACTO_MAVEN_SETTINGS', None)
            m = read_json_file(self.manifest(run_dir))
        self.assertEqual(g.sha256_file(g.resolve_maven.MAVEN_SETTINGS), m['mavenSettings']['sha256'])
        self.assertTrue(m['mavenSettings']['path'].endswith(os.path.join('tools', 'maven-settings.xml')))
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': ''}):  # Maven Central itself
            m = read_json_file(self.manifest(run_dir))
        self.assertIn('mavenSettings', m)
        self.assertIsNone(m['mavenSettings'])

    def test_git_failure_is_not_dirty_but_unknown(self):
        run_dir = os.path.join(self.dir, 'run')
        os.makedirs(run_dir)
        self.git_status = lambda command: subprocess.CompletedProcess(command, 128, '', 'fatal: not a git repository\n')
        self.assertIsNone(read_json_file(self.manifest(run_dir))['gitDirty'])

        def missing(command):
            raise FileNotFoundError('git')
        self.git_status = missing
        self.assertIsNone(read_json_file(self.manifest(run_dir))['gitDirty'])
        self.git_status = lambda command: subprocess.CompletedProcess(command, 0, '', '')
        self.assertIs(False, read_json_file(self.manifest(run_dir))['gitDirty'])

    def test_missing_file_is_null(self):
        run_dir = os.path.join(self.dir, 'run')
        os.makedirs(run_dir)
        m = read_json_file(self.manifest(run_dir, jar=os.path.join(self.dir, 'none.jar')))
        self.assertIsNone(m['jarSha256'])

    def test_run_refuses_to_start_without_the_settings_file(self):
        missing = os.path.join(self.dir, 'none.xml')
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': missing}):
            with self.assertRaises(SystemExit) as caught:
                g.Runner(args(self.dir)).run(REPOS)
        self.assertIn(missing, str(caught.exception))
        self.assertFalse(os.path.exists(os.path.join(self.dir, 'manifests')))

    def test_each_start_writes_a_new_manifest(self):
        run_dir = os.path.join(self.dir, 'run')
        os.makedirs(run_dir)
        with mock.patch.object(g.time, 'gmtime', return_value=time.gmtime(1800000000)):
            first, second, third = (self.manifest(run_dir) for _ in range(3))
        self.assertEqual(len({first, second, third}), 3)
        self.assertTrue(second.endswith('-2.json') and third.endswith('-3.json'))
        self.assertEqual(len(os.listdir(os.path.join(run_dir, 'manifests'))), 3)


def read_json_file(path):
    with open(path) as f:
        return json.load(f)



def pom_xml(licences=(), parent=None, namespace=True):
    ns = ' xmlns="http://maven.apache.org/POM/4.0.0"' if namespace else ''
    lic = ''.join(f'<license><name>{n}</name></license>' for n in licences)
    par = '' if parent is None else (f'<parent><groupId>{parent[0]}</groupId><artifactId>{parent[1]}</artifactId>'
                                     f'<version>{parent[2]}</version></parent>')
    return f'<project{ns}>{par}<licenses>{lic}</licenses></project>' if licences else f'<project{ns}>{par}</project>'


REFUSED_LOG = """[ERROR] [ERROR] Some problems were encountered while processing the POMs:
[ERROR]   
[ERROR]   The project tracto.deps:whole:1 (/tmp/tracto-deps-x/whole/pom.xml) has 1 error
[ERROR]     'repositories.repository.id' must be unique: central -> https://a/ vs https://b/ @ line 1, column 706
[ERROR] 
"""


class DependencyLicencesTest(TempDirTest):
    def pom(self, g_, a, v, text, root='m2'):
        return self.write(os.path.join(root, *g_.split('.'), a, v, f'{a}-{v}.pom'), text)

    def artifact(self, g_, a, v, classifier='', provided='jar'):
        return {'groupId': g_, 'artifactId': a, 'version': v, 'classifier': classifier, 'provided': provided}

    def rows(self, *artifacts):
        return g.dependency_licences({'artifacts': list(artifacts)}, os.path.join(self.dir, 'm2'))

    def test_licence_of_the_pom(self):
        self.pom('org.x', 'a', '1', pom_xml(['Zed', 'Apache 2'], namespace=False))
        row = self.rows(self.artifact('org.x', 'a', '1'))[0]
        self.assertEqual(row['licences'], 'Apache 2;Zed')
        self.assertEqual(row['licenceSource'], 'pom')

    def test_licence_inherited_from_the_parent(self):
        self.pom('org.x', 'a', '1', pom_xml(parent=('org.x', 'p', '2')))
        self.pom('org.x', 'p', '2', pom_xml(parent=('org.x', 'gp', '3')))
        self.pom('org.x', 'gp', '3', pom_xml(['MIT']))
        row = self.rows(self.artifact('org.x', 'a', '1'))[0]
        self.assertEqual(row['licences'], 'MIT')
        self.assertEqual(row['licenceSource'], 'parent org.x:gp:3')

    def test_no_licence_found(self):
        self.pom('org.x', 'a', '1', pom_xml())
        row = self.rows(self.artifact('org.x', 'a', '1'))[0]
        self.assertEqual((row['licences'], row['licenceSource']), ('', 'no licence declared'))
        self.assertEqual(row['provided'], 'jar')

    def test_missing_pom_is_not_found_not_an_error(self):
        self.pom('org.x', 'a', '1', pom_xml(parent=('org.x', 'missing', '1')))
        self.pom('org.x', 'b', '1', '<project><not closed')
        for a in ('a', 'b', 'nothing'):
            row = self.rows(self.artifact('org.x', a, '1'))[0]
            self.assertEqual(row['licenceSource'], 'pom missing')

    def test_parent_cycle_ends(self):
        self.pom('org.x', 'a', '1', pom_xml(parent=('org.x', 'a', '1')))
        self.assertEqual(self.rows(self.artifact('org.x', 'a', '1'))[0]['licenceSource'], 'no licence declared')

    def test_rows_sorted(self):
        self.pom('org.x', 'b', '1', pom_xml(['MIT']))
        rows = self.rows(self.artifact('org.y', 'a', '1'), self.artifact('org.x', 'b', '1', 'tests'),
                         self.artifact('org.x', 'b', '1'))
        self.assertEqual([(r['groupId'], r['classifier']) for r in rows], [('org.x', ''), ('org.x', 'tests'), ('org.y', '')])

    def test_write_tsv(self):
        path = os.path.join(self.dir, 'out', 'dependencies', 'r.tsv')
        g.write_dependency_licences(path, [{'groupId': 'g', 'artifactId': 'a', 'version': '1', 'classifier': '',
                                            'provided': True, 'licences': 'MIT', 'licenceSource': 'pom'}])
        with open(path, encoding='utf-8') as f:
            lines = f.read().splitlines()
        self.assertEqual(lines[0], 'groupId\tartifactId\tversion\tclassifier\tprovided\tlicences\tlicenceSource')
        self.assertEqual(lines[1], 'g\ta\t1\t\tTrue\tMIT\tpom')

    def test_summary(self):
        self.assertIsNone(g.licence_summary(None))
        self.assertEqual(g.licence_summary([{'licenceSource': 'pom'}, {'licenceSource': 'pom missing'},
                                            {'licenceSource': 'no licence declared'}, {'licenceSource': 'parent a:b:1'}]),
                         {'artifacts': 4, 'withLicence': 2, 'noLicenceDeclared': 1, 'pomMissing': 1})

    def generate(self, report, fail=None, deps=None, maven_log=None, process=False, calls=None, **overrides):
        """runner.generate (runner.process with process=True) with the clone, the resolver (`deps`: its run_process
        answer; `calls`: a list that gets the arguments of each run_process call) and the stages replaced; the report
        and the maven.log are what the resolver left in the clone."""
        runner = g.Runner(args(self.dir, **overrides))
        if not os.environ.get('TRACTO_MAVEN_LOCAL_REPO'):
            runner.m2 = os.path.join(self.dir, 'm2')
        job = g.Job({'id': '7', 'name': 'o/r', 'commit': 'c'}, runner)
        os.makedirs(os.path.join(runner.logs, '7'))

        def clone(name, commit, path, log_path, job):
            os.makedirs(os.path.join(path, 'processed_libs'))
            open(os.path.join(path, 'pom.xml'), 'w').close()
            if report is not None:
                g.write_json(os.path.join(path, 'processed_libs', 'dependencies.json'), report)
            if maven_log is not None:
                with open(os.path.join(path, 'processed_libs', 'maven.log'), 'w') as f:
                    f.write(maven_log)
            return True
        def run_process(*arguments):
            if calls is not None:
                calls.append(arguments)
            return deps or {'exit': 0, 'timeout': False}
        runner.stage_mock = mock.Mock(return_value=({'timeout': True, 'exit': 0}, ''))
        result = {}
        with mock.patch.object(g, 'clone', clone), mock.patch.object(g, 'has_junit_tests', lambda p: True), \
                mock.patch.object(g, 'run_process', run_process), mock.patch.object(runner, 'stage', runner.stage_mock):
            if process:
                return runner, runner.process(job), result
            if fail:
                with mock.patch.object(g, 'dependency_licences', side_effect=fail):
                    outcome = runner.generate(job, os.path.join(runner.work, '7'), result)
            else:
                outcome = runner.generate(job, os.path.join(runner.work, '7'), result)
        return runner, outcome, result

    def test_wiring_success(self):
        self.pom('org.x', 'a', '1', pom_xml(['MIT']))
        runner, outcome, result = self.generate({'cached': True, 'artifacts': [self.artifact('org.x', 'a', '1')]})
        self.assertEqual(result['dependencyLicences'], {'artifacts': 1, 'withLicence': 1, 'noLicenceDeclared': 0,
                                                        'pomMissing': 0, 'cached': True})
        self.assertTrue(os.path.exists(os.path.join(runner.run_dir, 'dependencies', '7.tsv')))

    def test_wiring_no_report(self):
        runner, outcome, result = self.generate(None)
        self.assertIsNone(result['dependencyLicences'])
        self.assertFalse(os.path.exists(os.path.join(runner.run_dir, 'dependencies', '7.tsv')))

    def test_wiring_exception_is_recorded_and_generation_goes_on(self):
        runner, outcome, result = self.generate({'artifacts': []}, fail=RecursionError('deep'))
        self.assertIn('RecursionError', result['dependencyLicences']['error'])
        self.assertEqual(outcome, {'status': 'timeout', 'reason': 'oracles'})

    def test_non_dict_artifact_does_not_fail(self):
        runner, outcome, result = self.generate({'artifacts': ['x']})
        self.assertIn('error', result['dependencyLicences'])
        self.assertEqual(outcome['status'], 'timeout')

    LINE = '[WARNING] Could not transfer artifact a:b:pom:1: status code: 429'

    def assert_incomplete(self, reason, report=None, **options):
        """The repository fails with `reason` before any stage, by the normal path of a failure."""
        runner, outcome, result = self.generate(report, **options)
        self.assertEqual({'status': 'failed', 'reason': reason}, outcome)
        self.assertEqual(0, runner.stage_mock.call_count)  # no stage ran
        # as any failure: outputs removed, clone kept, --retry-failed runs it again
        output = os.path.join(self.dir, 'output', 'raw-tokens-dataset-training', '7', 'x')
        os.makedirs(os.path.dirname(output))
        open(output, 'w').close()
        shutil.rmtree(os.path.join(self.dir, 'work', '7'))  # a fresh attempt below
        shutil.rmtree(os.path.join(self.dir, 'logs', '7'))
        runner, status, _ = self.generate(report, process=True, **options)
        self.assertEqual(('failed', reason), (status['status'], status['reason']))
        self.assertFalse(os.path.exists(output))
        self.assertTrue(os.path.isdir(os.path.join(runner.work, '7')))
        self.assertEqual(['7'], [r['id'] for r in g.Runner(args(self.dir, retry_failed=True)).to_run([{'id': '7'}])])
        return status

    def test_dependencies_network_fails_the_repository(self):
        status = self.assert_incomplete('dependencies network', {'cached': False, 'artifacts': [], 'networkErrors': [self.LINE]})
        self.assertEqual([self.LINE], status['deps']['networkErrors'])

    OTHER = ('[WARNING] Could not transfer metadata a:b:1-SNAPSHOT/maven-metadata.xml from/to devmart-other '
             '(https://nexuslite.gcnt.net/repos/other/): status code: 500')
    CENTRAL = 'Could not transfer artifact a:b:pom:1 from/to google-central (https://x/maven2/): status code: 429'

    def test_other_repository_lines_ok_resolution_goes_on(self):
        report = {'status': 'ok', 'artifacts': [], 'networkErrors': [self.OTHER] * 3, 'centralNetworkErrors': []}
        runner, outcome, result = self.generate(report)
        self.assertEqual({'status': 'timeout', 'reason': 'oracles'}, outcome)  # the stages ran
        self.assertEqual(1, runner.stage_mock.call_count)
        self.assertTrue(result['deps']['otherRepositoriesUnreachable'])
        self.assertEqual([self.OTHER] * 3, result['deps']['networkErrors'])
        self.assertEqual([], result['deps']['centralNetworkErrors'])
        self.assertNotIn('incompleteDepsAccepted', result)

    def test_other_repository_lines_partial_fails(self):
        self.assert_incomplete('dependencies network', {'status': 'partial', 'artifacts': [], 'networkErrors': [self.OTHER],
                                                        'centralNetworkErrors': []})

    def test_central_line_ok_resolution_fails(self):
        status = self.assert_incomplete('dependencies network', {'status': 'ok', 'artifacts': [], 'networkErrors': [self.OTHER],
                                                                 'centralNetworkErrors': [self.CENTRAL]})
        self.assertEqual([self.CENTRAL], status['deps']['centralNetworkErrors'])

    def test_no_report_counts_as_not_ok(self):
        self.assert_incomplete('dependencies network', deps={'exit': -9, 'timeout': True}, maven_log='$ mvn x\n' + self.OTHER + '\n')

    def test_no_report_central_lines_beyond_the_first_20(self):
        log = '$ mvn x\n' + (self.OTHER + '\n') * 25 + self.CENTRAL + '\n'
        status = self.assert_incomplete('dependencies network', deps={'exit': -9, 'timeout': True}, maven_log=log)
        self.assertEqual([self.CENTRAL], status['deps']['centralNetworkErrors'])

    def test_no_report_the_log_of_the_killed_resolver_is_read(self):
        # killed at its time limit before its report: the maven.log it left shows the 429 (capped at 20 lines)
        log = '$ mvn x\n' + (self.LINE + '\n') * 30
        status = self.assert_incomplete('dependencies network', deps={'exit': -9, 'timeout': True}, maven_log=log)
        self.assertEqual([self.LINE] * 20, status['deps']['networkErrors'])

    def test_resolver_timeout_without_network_line_fails(self):
        status = self.assert_incomplete('dependencies timeout', deps={'exit': -9, 'timeout': True}, maven_log='$ mvn x\n')
        self.assertEqual([], status['deps']['networkErrors'])
        # no log at all: the same
        self.generate_clean_dir()
        self.assert_incomplete('dependencies timeout', deps={'exit': -9, 'timeout': True})

    def generate_clean_dir(self):
        for name in ('work', 'logs', 'output', 'status'):
            shutil.rmtree(os.path.join(self.dir, name), ignore_errors=True)

    def test_maven_timeouts_in_the_report_fail(self):
        status = self.assert_incomplete('dependencies timeout', {'cached': False, 'artifacts': [], 'mavenTimeouts': 2})
        self.assertEqual(2, status['deps']['mavenTimeouts'])

    REFUSED = ("Maven refused a POM of the resolver: 'repositories.repository.id' must be unique: central -> "
               "https://repo.maven.apache.org/maven2 vs https://repo1.maven.org/maven2 @ line 1, column 706")

    def test_a_pom_of_the_resolver_refused_fails_the_repository(self):
        report = {'status': 'failed', 'artifacts': [], 'error': self.REFUSED, 'networkErrors': []}
        status = self.assert_incomplete('dependencies resolver', report)
        self.assertEqual(self.REFUSED, status['deps']['error'])
        self.generate_clean_dir()
        status = self.assert_incomplete('dependencies resolver', report, accept_incomplete_deps=True)
        self.assertEqual(self.REFUSED, status['deps']['error'])

    def test_a_refusal_in_the_log_without_a_report_fails_the_repository(self):
        log = '$ mvn x\n' + REFUSED_LOG
        for options in ({}, {'accept_incomplete_deps': True}):
            self.generate_clean_dir()
            status = self.assert_incomplete('dependencies resolver', deps={'exit': -9, 'timeout': True},
                                            maven_log=log + self.LINE + '\n', **options)
            self.assertTrue(status['deps']['error'].startswith('Maven refused a POM of the resolver: '))
            self.assertIn('must be unique', status['deps']['error'])

    def test_another_failed_report_is_treated_as_before(self):
        report = {'status': 'failed', 'artifacts': [], 'error': 'help:effective-pom failed (see maven.log)'}
        runner, outcome, result = self.generate(report)
        self.assertEqual({'status': 'timeout', 'reason': 'oracles'}, outcome)  # the stages ran
        self.assertEqual(1, runner.stage_mock.call_count)

    def test_network_wins_over_timeout(self):
        self.assert_incomplete('dependencies network', {'artifacts': [], 'networkErrors': [self.LINE], 'mavenTimeouts': 1})

    def test_accept_incomplete_deps_goes_on(self):
        cases = [({'artifacts': [], 'networkErrors': ['status code: 503']}, None),
                 ({'artifacts': [], 'mavenTimeouts': 1}, None),
                 (None, {'exit': -9, 'timeout': True})]
        for report, deps in cases:
            self.generate_clean_dir()
            runner, outcome, result = self.generate(report, deps=deps, accept_incomplete_deps=True)
            self.assertEqual({'status': 'timeout', 'reason': 'oracles'}, outcome)  # the stages ran
            self.assertEqual(1, runner.stage_mock.call_count)
            self.assertTrue(result['incompleteDepsAccepted'])
            self.assertEqual((report or {}).get('networkErrors', []), result['deps']['networkErrors'])

    def test_local_repository_of_a_run(self):
        local = os.path.join(self.dir, 'new', 'm2')
        calls = []
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_LOCAL_REPO': local}):
            runner = g.Runner(args(self.dir))
            self.assertTrue(os.path.isdir(local))
            self.assertEqual(local, runner.m2)
            self.pom('org.x', 'a', '1', pom_xml(['MIT']), root=os.path.join('new', 'm2'))
            runner, outcome, result = self.generate({'cached': True, 'artifacts': [self.artifact('org.x', 'a', '1')]},
                                                    calls=calls)
            self.assertEqual(local, calls[0][5]['TRACTO_MAVEN_LOCAL_REPO'])
            self.assertEqual(1, result['dependencyLicences']['withLicence'])  # the pom is only in the local repository
            run_dir = os.path.join(self.dir, 'run')
            os.makedirs(run_dir)
            with mock.patch.object(g.subprocess, 'run', side_effect=FileNotFoundError('x')):
                m = read_json_file(g.write_manifest(run_dir, args(run_dir, jar=self.write('t.jar', 'jar'),
                                                                  config=self.write('c.json', '{}'),
                                                                  repos=self.write('r.csv', 'id\n1\n')), ['x']))
        self.assertEqual(local, m['mavenLocalRepository'])
        # a relative path: the resolver gets it absolute
        self.generate_clean_dir()
        calls = []
        with mock.patch.dict(os.environ, {'TRACTO_MAVEN_LOCAL_REPO': 'rel/m2'}):
            self.generate({'cached': True, 'artifacts': []}, calls=calls)
        self.assertEqual(os.path.abspath('rel/m2'), calls[0][5]['TRACTO_MAVEN_LOCAL_REPO'])
        shutil.rmtree(os.path.abspath('rel'), ignore_errors=True)

    def test_default_local_repository(self):
        calls = []
        with mock.patch.dict(os.environ):
            os.environ.pop('TRACTO_MAVEN_LOCAL_REPO', None)
            self.generate({'cached': True, 'artifacts': []}, calls=calls)
            run_dir = os.path.join(self.dir, 'run')
            os.makedirs(run_dir)
            with mock.patch.object(g.subprocess, 'run', side_effect=FileNotFoundError('x')):
                m = read_json_file(g.write_manifest(run_dir, args(run_dir, jar=self.write('t.jar', 'jar'),
                                                                  config=self.write('c.json', '{}'),
                                                                  repos=self.write('r.csv', 'id\n1\n')), ['x']))
            self.assertEqual(os.path.expanduser('~/.m2/repository'), g.Runner(args(self.dir)).m2)
        self.assertNotIn('TRACTO_MAVEN_LOCAL_REPO', calls[0][5])
        self.assertEqual(os.path.expanduser('~/.m2/repository'), m['mavenLocalRepository'])

    def test_resolver_gets_the_settings_path_the_run_checked(self):
        # the run checks and hashes $TRACTO_MAVEN_SETTINGS from its own folder, the resolver runs in the module's
        for value, expected in (('rel/s.xml', os.path.abspath('rel/s.xml')), ('', ''), ('/x/s.xml', '/x/s.xml')):
            self.generate_clean_dir()
            calls = []
            with mock.patch.dict(os.environ, {'TRACTO_MAVEN_SETTINGS': value}):
                self.generate({'cached': True, 'artifacts': []}, calls=calls)
            command, _, cwd, _, _, env = calls[0]
            self.assertEqual((g.RESOLVE_MAVEN, g.MODULE), (command[1], cwd))
            self.assertEqual(expected, env['TRACTO_MAVEN_SETTINGS'], value)
        # not set: not set (the resolver's default, an absolute path)
        self.generate_clean_dir()
        calls = []
        with mock.patch.dict(os.environ):
            os.environ.pop('TRACTO_MAVEN_SETTINGS', None)
            self.generate({'cached': True, 'artifacts': []}, calls=calls)
        self.assertNotIn('TRACTO_MAVEN_SETTINGS', calls[0][5])

    def test_clean_report_has_no_network_errors(self):
        runner, outcome, result = self.generate({'cached': True, 'artifacts': []})
        self.assertEqual([], result['deps']['networkErrors'])
        self.assertNotIn('incompleteDepsAccepted', result)
        self.assertEqual('timeout', outcome['status'])

    def test_stale_tsv_removed_at_the_start_of_an_attempt(self):
        runner = FakeRunner(args(self.dir))
        stale = self.write(os.path.join('dependencies', '1.tsv'), 'old')
        FakeRunner.outcomes = {}
        runner.process(g.Job({'id': '1', 'name': 'o/r', 'commit': 'c'}, runner))
        self.assertFalse(os.path.exists(stale))


class ManualTest(unittest.TestCase):
    """The docstring is the operator manual of the run (docs/mac-generation.md)."""

    def test_every_option_of_run_is_documented(self):
        parser = g.build_parser()
        subcommands = next(a for a in parser._actions if isinstance(a, argparse._SubParsersAction))
        options = [o for action in subcommands.choices['run']._actions for o in action.option_strings
                   if o.startswith('--') and o != '--help']
        self.assertIn('--force', options)
        self.assertEqual([], [o for o in options if o not in g.__doc__])

    def test_outputs_and_operations_are_documented(self):
        for text in ('zstd (', '.json.zst', '<run-dir>/fingerprints/<id>.tsv', '<run-dir>/dependencies/<id>.tsv',
                     '<run-dir>/manifests/', '<run-dir>/STOP', 'tools/gen/run_order.py', 'SIGHUP',
                     '`--retry-failed`: the failed ones run again, not the timeouts', 'runner-error.log',
                     'statistics-tokens-dataset-training/oracles-datapoints-<id>-<n>.json'):
            self.assertIn(text, g.__doc__)


class CompressedFakeRunner(FakeRunner):
    outcomes = {}


if __name__ == '__main__':
    unittest.main()
