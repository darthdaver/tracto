#!/usr/bin/env python3
"""The files of the local Maven repository (~/.m2/repository) downloaded from the copy of Maven Central
(tools/maven-settings.xml), checked against Maven Central.

Maven Central refused our downloads with "429 Too Many Requests" on 2026-11-30; from then on the tools download what
goes to Central from its copy on Google Cloud Storage. The copy is not an officially supported product, so every file
it gave is compared with the checksum Central publishes for it, at a slow pace, once Central accepts us again.

Subcommands:
  inventory --m2 DIR --out FILE
      Path (relative, `/`), size and sha1 of every file of DIR, sorted by path (a symlink: size -1, sha1 `symlink`,
      not followed): the state of the repository before the copy was used. FILE is never replaced.

  check --m2 DIR --before FILE --results FILE [--per-second 1] [--limit N] [--again-errors]
      Compares every file of DIR that came from `central` (or the trial id `google-central`) and is new or changed
      since the inventory FILE (or came from `google-central`) with the sha1 Maven Central publishes
      (https://repo.maven.apache.org/maven2/<path>.sha1; if that is absent, with the file itself). Also asks Central
      for the artifacts the copy said it did not have (new `*.lastUpdated` whose googleapis entry has an empty `.error`).
      Appends one row per path to the results TSV (path, localSha1, centralSha1, verdict; header once); a path with a
      verdict is not asked again, except an `error ...` one with --again-errors (the last row of a path is its verdict).
      At most --per-second requests per second. Exit 3 when Central answers 429 (nothing written for that path; run
      again later, it resumes). Verdicts: `same`, `different`, `not on Central` (no .sha1 and no file),
      `missing on the copy, on Central`, `missing on both`, `error <status>` (0: no answer). The counts are printed.

Usage: ../../.venv/bin/python tools/gen/verify_m2.py inventory --m2 ~/.m2/repository --out tmp/gen/m2-before-copy.tsv
"""
import argparse
import hashlib
import os
import sys
import time
import urllib.error
import urllib.request

HEADER = 'path\tsize\tsha1\n'
RESULTS_HEADER = 'path\tlocalSha1\tcentralSha1\tverdict\n'
CENTRAL = 'https://repo.maven.apache.org/maven2/'
CLIENT = 'tracto-dataset-generation'
SKIPPED_SUFFIXES = ('.sha1', '.md5', '.sha256', '.sha512', '.asc', '.lastUpdated')
CANDIDATE_IDS = ('central', 'google-central')


def _sha1(path):
    digest = hashlib.sha1()
    with open(path, 'rb') as f:
        for block in iter(lambda: f.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def inventory(m2):
    """(relative path, size, sha1) of every file under m2, sorted by path; a symlink is (path, -1, 'symlink')."""
    rows = []
    for root, dirs, files in os.walk(m2):
        links = [d for d in dirs if os.path.islink(os.path.join(root, d))]
        dirs[:] = sorted(d for d in dirs if d not in links)
        for name in sorted(files + links):
            path = os.path.join(root, name)
            relative = os.path.relpath(path, m2).replace(os.sep, '/')
            if os.path.islink(path):
                rows.append((relative, -1, 'symlink'))
            else:
                rows.append((relative, os.path.getsize(path), _sha1(path)))
    rows.sort()
    return rows


def write_inventory(m2, out):
    """Writes the inventory of m2 to `out`, whole or not at all (written aside, then linked: an existing `out` is never
    replaced, FileExistsError); the number of files."""
    if os.path.lexists(out):
        raise FileExistsError(out)
    rows = inventory(m2)
    temporary = out + '.partial'
    with open(temporary, 'w') as f:
        f.write(HEADER)
        for path, size, sha1 in rows:
            f.write(f'{path}\t{size}\t{sha1}\n')
        f.flush()
        os.fsync(f.fileno())
    try:
        os.link(temporary, out)
    finally:
        os.remove(temporary)
    return len(rows)


def read_inventory(path):
    """{relative path: (size, sha1)}."""
    with open(path) as f:
        if f.readline() != HEADER:
            raise ValueError(f'{path}: not an inventory')
        rows = {}
        for line in f:
            name, size, sha1 = line.rstrip('\n').split('\t')
            rows[name] = (int(size), sha1)
    return rows


def _recorded(folder):
    """{file name: set of repository ids} from the `_remote.repositories` of a folder (empty if none)."""
    recorded = {}
    try:
        with open(os.path.join(folder, '_remote.repositories')) as f:
            for line in f:
                line = line.strip()
                if line and not line.startswith('#') and '>' in line:
                    name, _, rest = line.partition('>')
                    recorded.setdefault(name, set()).add(rest.rsplit('=', 1)[0])
    except FileNotFoundError:
        pass
    return recorded


def candidates(m2, before):
    """Relative paths to check, sorted: files recorded from central/google-central, not checksums, metadata or
    bookkeeping, that are new since `before`, changed, or recorded from google-central."""
    found = []
    for root, dirs, files in os.walk(m2):
        recorded = None
        for name in files:
            if name.endswith(SKIPPED_SUFFIXES) or name.startswith('maven-metadata') \
                    or name in ('_remote.repositories', 'resolver-status.properties'):
                continue
            path = os.path.join(root, name)
            if os.path.islink(path):
                continue
            if recorded is None:
                recorded = _recorded(root)
            ids = recorded.get(name, set())
            if not ids & set(CANDIDATE_IDS):
                continue
            relative = os.path.relpath(path, m2).replace(os.sep, '/')
            if 'google-central' in ids or relative not in before or before[relative][1] != _sha1(path):
                found.append(relative)
    return sorted(found)


def missing(m2, before):
    """Artifact paths whose `*.lastUpdated` is new since `before` and says, for the copy, an empty `.error` (not found)."""
    found = []
    for root, dirs, files in os.walk(m2):
        for name in files:
            if not name.endswith('.lastUpdated'):
                continue
            path = os.path.join(root, name)
            relative = os.path.relpath(path, m2).replace(os.sep, '/')
            if relative in before:
                continue
            with open(path, errors='replace') as f:
                for line in f:
                    key, sep, value = line.rstrip('\n').partition('=')
                    if sep and not key.startswith('#') and 'storage-download.googleapis.com' in key \
                            and key.endswith('.error') and not value.strip():
                        found.append(relative[:-len('.lastUpdated')])
                        break
    return sorted(found)


def _read_results(path):
    """{path: (localSha1, centralSha1, verdict)} of the last row of each path."""
    last = {}
    if os.path.exists(path):
        with open(path) as f:
            if f.readline() != RESULTS_HEADER:
                raise ValueError(f'{path}: not a results file')
            for line in f:
                name, local, central, verdict = line.rstrip('\n').split('\t')
                last[name] = (local, central, verdict)
    return last


def check(m2, before_path, results_path, fetch, per_second=1.0, limit=None, again_errors=False,
          clock=time.monotonic, sleep=time.sleep):
    """Checks the candidates and the missing artifacts not yet in `results_path` against Maven Central; the counts per
    verdict over the last row of every path (plus `stopped: 429` if Central refused). `fetch(url) -> (status, body)`."""
    before = read_inventory(before_path)
    done = _read_results(results_path)
    todo = [(p, False) for p in candidates(m2, before)]
    known = {p for p, _ in todo}
    todo += [(p, True) for p in missing(m2, before) if p not in known]
    interval = 1.0 / per_second
    last_request = [None]

    def get(url):
        if last_request[0] is not None:
            wait = last_request[0] + interval - clock()
            if wait > 0:
                sleep(wait)
        last_request[0] = clock()
        return fetch(url)

    def first_token(body):
        words = body.decode('ascii', errors='replace').split()
        return words[0].lower() if words else ''

    fresh = not os.path.exists(results_path) or os.path.getsize(results_path) == 0
    stopped = False
    checked = 0
    with open(results_path, 'a') as out:
        if fresh:
            out.write(RESULTS_HEADER)
        for path, is_missing in todo:
            if limit is not None and checked >= limit:
                break
            if path in done and not (again_errors and done[path][2].startswith('error')):
                continue
            checked += 1
            local = '-' if is_missing else _sha1(os.path.join(m2, path))
            central = '-'
            verdict = None
            if is_missing:
                status, body = get(CENTRAL + path)
                if status == 200:
                    central, verdict = hashlib.sha1(body).hexdigest(), 'missing on the copy, on Central'
                elif status == 404:
                    verdict = 'missing on both'
            else:
                status, body = get(CENTRAL + path + '.sha1')
                if status == 200:
                    central = first_token(body)
                    verdict = ('same' if central == local else 'different') if central else None
                elif status == 404:
                    status, body = get(CENTRAL + path)
                    if status == 200:
                        central = hashlib.sha1(body).hexdigest()
                        verdict = 'same' if central == local else 'different'
                    elif status == 404:
                        verdict = 'not on Central'
            if status == 429:
                stopped = True
                break
            if verdict is None:
                central, verdict = '-', f'error {status}'
            out.write(f'{path}\t{local}\t{central}\t{verdict}\n')
            out.flush()
            done[path] = (local, central, verdict)
    counts = {}
    for _, _, verdict in _read_results(results_path).values():
        counts[verdict] = counts.get(verdict, 0) + 1
    if stopped:
        counts['stopped'] = 429
    return counts


def urllib_fetch(url):
    """(status, body); an HTTP error gives its code and body, any other failure (0, b'')."""
    request = urllib.request.Request(url, headers={'User-Agent': CLIENT})
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as e:
        try:
            return e.code, e.read()
        except Exception:
            return e.code, b''
    except Exception:
        return 0, b''


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest='command', required=True)
    i = commands.add_parser('inventory')
    i.add_argument('--m2', default=os.path.expanduser('~/.m2/repository'))
    i.add_argument('--out', required=True)
    c = commands.add_parser('check')
    c.add_argument('--m2', default=os.path.expanduser('~/.m2/repository'))
    c.add_argument('--before', required=True)
    c.add_argument('--results', required=True)
    c.add_argument('--per-second', type=float, default=1.0)
    c.add_argument('--limit', type=int)
    c.add_argument('--again-errors', action='store_true')
    args = parser.parse_args(argv)
    if args.command == 'inventory':
        print(f'{write_inventory(args.m2, args.out)} files: {args.out}')
    if args.command == 'check':
        counts = check(args.m2, args.before, args.results, urllib_fetch, args.per_second, args.limit,
                       args.again_errors)
        print(counts)
        return 3 if counts.get('stopped') == 429 else 0
    return 0


if __name__ == '__main__':
    sys.exit(main())
