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
      again later, it resumes). A candidate is settled when its row has the sha1 the file has now; a changed file is
      checked again. A .sha1 that is absent, unusable or different sends the check to the file itself. Verdicts: `same`,
      `different`, `not on Central` (no usable .sha1 match and no file), `missing on the copy, on Central`, `missing on
      both`, `gone` (the file vanished), `error <status>` (0: no answer). Printed: the count of each verdict, `toCheck`,
      `remaining` (0: complete) and `leftOut` (new files that are not candidates, by reason).

Usage: ../../.venv/bin/python tools/gen/verify_m2.py inventory --m2 ~/.m2/repository --out tmp/gen/m2-before-copy.tsv
"""
import argparse
import hashlib
import os
import re
import sys
import time
import urllib.error
import urllib.request

HEADER = 'path\tsize\tsha1\n'
RESULTS_HEADER = 'path\tlocalSha1\tcentralSha1\tverdict\n'
CENTRAL = 'https://repo.maven.apache.org/maven2/'
CLIENT = 'tracto-dataset-generation'
SKIPPED_SUFFIXES = ('.sha1', '.md5', '.sha256', '.sha512', '.asc', '.lastUpdated')
COPY_HOST = 'maven-central-eu.storage-download.googleapis.com'
MISSING_VERDICTS = ('missing on the copy, on Central', 'missing on both')
VERDICT = re.compile(r'same|different|not on Central|missing on the copy, on Central|missing on both|gone|error \d+')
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


def _bookkeeping(name):
    return name.endswith(SKIPPED_SUFFIXES) or name.startswith('maven-metadata') \
        or name in ('_remote.repositories', 'resolver-status.properties')


def scan(m2, before):
    """(candidates, leftOut): the relative paths to check, sorted, and the count by reason of the files new since
    `before` that are not candidates.

    A candidate is a file recorded from central/google-central that is not a checksum, metadata or bookkeeping file and
    that is new since `before`, changed, recorded from google-central, or in a folder whose `_remote.repositories` is new
    or changed since `before` (a file known from another repository may have been fetched again through central:
    over-inclusive, never fewer files compared)."""
    found = []
    left_out = {'checksum, metadata or bookkeeping': 0, 'symlink': 0, 'not recorded from central': 0}
    for root, dirs, files in os.walk(m2):
        recorded = None
        folder_changed = False
        for name in sorted(files):
            path = os.path.join(root, name)
            relative = os.path.relpath(path, m2).replace(os.sep, '/')
            new = relative not in before
            if os.path.islink(path):
                left_out['symlink'] += new
                continue
            if _bookkeeping(name):
                left_out['checksum, metadata or bookkeeping'] += new
                continue
            if recorded is None:
                recorded = _recorded(root)
                marker = os.path.join(root, '_remote.repositories')
                key = os.path.relpath(marker, m2).replace(os.sep, '/')
                folder_changed = os.path.exists(marker) and (key not in before or before[key][1] != _sha1(marker))
            ids = recorded.get(name, set())
            if not ids & set(CANDIDATE_IDS):
                left_out['not recorded from central'] += new
            elif 'google-central' in ids or new or folder_changed or before[relative][1] != _sha1(path):
                found.append(relative)
    return sorted(found), left_out


def candidates(m2, before):
    """The relative paths to check, sorted (see scan)."""
    return scan(m2, before)[0]


def missing(m2):
    """Artifact paths whose `*.lastUpdated` has, for OUR copy (the EU bucket), an empty `.error` entry (not found)."""
    found = []
    for root, dirs, files in os.walk(m2):
        for name in files:
            if not name.endswith('.lastUpdated'):
                continue
            path = os.path.join(root, name)
            with open(path, errors='replace') as f:
                for line in f:
                    key, sep, value = line.rstrip('\n').partition('=')
                    if sep and not key.startswith('#') and COPY_HOST in key \
                            and key.endswith('.error') and not value.strip():
                        relative = os.path.relpath(path, m2).replace(os.sep, '/')
                        found.append(relative[:-len('.lastUpdated')])
                        break
    return sorted(found)


def _repair(path):
    """Cuts a last line without its newline (a write that was interrupted) off the results file."""
    if os.path.exists(path):
        with open(path, 'rb+') as f:
            data = f.read()
            if data and not data.endswith(b'\n'):
                f.truncate(data.rfind(b'\n') + 1)


def _read_results(path):
    """{path: (localSha1, centralSha1, verdict)} of the last row of each path; ValueError for an unknown verdict."""
    last = {}
    if not os.path.exists(path):
        return last
    with open(path) as f:
        text = f.read()
    lines = text[:text.rfind('\n') + 1].split('\n')[:-1]  # a last line without its newline is dropped
    if not lines:
        return last
    if lines[0] + '\n' != RESULTS_HEADER:
        raise ValueError(f'{path}: not a results file')
    for number, line in enumerate(lines[1:], 2):
        parts = line.split('\t')
        if len(parts) != 4 or not VERDICT.fullmatch(parts[3]):
            raise ValueError(f'{path}:{number}: unknown row or verdict: {line!r}')
        last[parts[0]] = (parts[1], parts[2], parts[3])
    return last


def _hex40(token):
    return len(token) == 40 and all(c in '0123456789abcdef' for c in token)


def check(m2, before_path, results_path, fetch, per_second=1.0, limit=None, again_errors=False,
          clock=time.monotonic, sleep=time.sleep):
    """Checks the candidates and the missing artifacts not settled in `results_path` against Maven Central.
    `fetch(url) -> (status, body)`. Returns the count of every verdict over the last row of each path, `toCheck` (the
    paths this run looks at), `remaining` (those without a final verdict after the run: 0 means complete), `leftOut`
    (new files that are not candidates, by reason) and, if Central refused, `stopped: 429`.

    A candidate is settled when its last row has the sha1 of the file as it is now (and is no error); a missing entry
    when its last row is one of the two missing verdicts. An `error` row is asked again only with `again_errors`."""
    if not per_second > 0:
        raise ValueError('per_second must be > 0')
    before = read_inventory(before_path)
    _repair(results_path)
    done = _read_results(results_path)
    found, left_out = scan(m2, before)
    todo = [(p, False) for p in found]
    known = set(found)
    todo += [(p, True) for p in missing(m2) if p not in known]
    shas = {}
    for p, is_missing in todo:
        if not is_missing:
            try:
                shas[p] = _sha1(os.path.join(m2, p))
            except FileNotFoundError:
                shas[p] = None
    interval = 1.0 / per_second
    last_request = [None]

    def get(url):
        if last_request[0] is not None:
            wait = last_request[0] + interval - clock()
            if wait > 0:
                sleep(wait)
        last_request[0] = clock()
        return fetch(url)

    def state(path, is_missing):
        row = done.get(path)
        if row is None:
            return 'todo'
        local, _, verdict = row
        if is_missing:
            if verdict in MISSING_VERDICTS:
                return 'final'
            return 'error' if verdict.startswith('error') and local == '-' else 'todo'
        if shas[path] is None:
            return 'final' if verdict == 'gone' else 'todo'
        if local != shas[path]:
            return 'todo'
        return 'error' if verdict.startswith('error') else 'final'

    def first_token(body):
        words = body.decode('ascii', errors='replace').split()
        return words[0].lower() if words else ''

    stopped = False
    checked = 0
    with open(results_path, 'a') as out:
        if os.path.getsize(results_path) == 0:
            out.write(RESULTS_HEADER)
            out.flush()
        for path, is_missing in todo:
            if limit is not None and checked >= limit:
                break
            current = state(path, is_missing)
            if current == 'final' or (current == 'error' and not again_errors):
                continue
            checked += 1
            local = '-' if is_missing else shas[path]
            central = '-'
            verdict = None
            status = 200
            if not is_missing and local is None:
                local, verdict = '-', 'gone'
            elif is_missing:
                status, body = get(CENTRAL + path)
                if status == 200:
                    central, verdict = hashlib.sha1(body).hexdigest(), 'missing on the copy, on Central'
                elif status == 404:
                    verdict = 'missing on both'
            else:
                status, body = get(CENTRAL + path + '.sha1')
                token = first_token(body) if status == 200 else ''
                if _hex40(token) and token == local:
                    central, verdict = token, 'same'
                elif status in (200, 404):  # no usable or no matching checksum: decide from the file itself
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
    counts['toCheck'] = len(todo)
    counts['remaining'] = sum(state(p, m) != 'final' for p, m in todo)
    counts['leftOut'] = left_out
    if stopped:
        counts['stopped'] = 429
    return counts


def urllib_fetch(url):
    """(status, body); an HTTP error gives its code and body, any other failure (0, b'').
    The body is read whole into memory (the largest artifacts are some hundred MB: that is the bound)."""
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


def _positive(text):
    value = float(text)
    if not value > 0:
        raise argparse.ArgumentTypeError('must be > 0')
    return value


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
    c.add_argument('--per-second', type=_positive, default=1.0)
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
