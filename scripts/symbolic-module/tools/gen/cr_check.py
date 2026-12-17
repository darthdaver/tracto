#!/usr/bin/env python3
"""Counts the carriage returns in the Java files the module generates and in its datasets.

Usage: cr_check.py <folder> [<folder> ...]

Under every folder given, at any depth, it reads every `.java` file that is under a `test-normalize` or `test-split`
folder (the classes the oracles stage generates: the normalized, split and prefix classes, and its reports) and every
dataset file (`.json`, `.jsonl`), as bytes and in blocks (never a whole file in memory). It counts, in every file read,
the bytes 0x0D; in a dataset file, also the carriage returns escaped in its strings: `\\r`, `\\u000d`, `\\u000D` (an
escaped backslash before the letter, `\\\\r`, is not one). Since 2026-12-16 none is expected there on macOS or Linux
(design items A1 and A2 of docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md). Every other file is not
read: it is counted by its kind (a dataset compressed as `.json.zst` is not read, and is counted so).
A symlinked folder is followed; a folder met again by its real path (a loop of links, a second path to it, a folder
given twice or inside another one given) is not walked again, so no file is read twice.
Prints one line per file with a count above 0, one line per file or folder that cannot be read, a line of totals, a
line of the files not read, a line of the links when there are any, and a verdict. Exit 0 when every count is 0, at
least one file was read and every file and folder met could be read; 1 when a carriage return was found; 2 when a
file or a folder met could not be read (and no carriage return was found), when nothing was read, when a folder given
does not exist (an error before anything is read), or on a usage error.
"""
import argparse
import collections
import os
import re
import sys

BLOCK = 1 << 20
GENERATED_FOLDERS = ('test-normalize', 'test-split')
DATASET_SUFFIXES = ('.json', '.jsonl')
BACKSLASH = 0x5C
# An escaped carriage return: a backslash that starts an escape (after an even number of backslashes, each pair an
# escaped backslash), then `r` or `u000d`
ESCAPED_CR = re.compile(rb'(?<!\\)(?:\\\\)*\\(?:r|u000[dD])')


def incomplete_escape(data):
    """The end of `data` that starts an escape completed in the next block, or b'': a backslash that starts an escape,
    at the end or followed by `u` and fewer than 4 characters (at most 5 bytes)."""
    n = len(data)
    for p in range(max(0, n - 5), n):
        if data[p] != BACKSLASH or data[p + 1:p + 2] not in (b'', b'u'):
            continue
        q = p
        while q > 0 and data[q - 1] == BACKSLASH:
            q -= 1
        if (p - q) % 2 == 0:  # an even number of backslashes before it: it starts an escape
            return data[p:]
    return b''


def count_file(path, dataset, block=BLOCK):
    """(bytes 0x0D, escaped carriage returns) of a file read in blocks of `block` bytes; the escapes only for a
    dataset. The end of a block that starts an escape is read again with the next block."""
    raw = 0
    escaped = 0
    carry = b''
    with open(path, 'rb') as f:
        while True:
            chunk = f.read(block)
            if not chunk:
                break
            raw += chunk.count(b'\r')
            if dataset:
                data = carry + chunk
                carry = incomplete_escape(data)
                escaped += sum(1 for _ in ESCAPED_CR.finditer(data, 0, len(data) - len(carry)))
    return raw, escaped


def walk(folder, visited, unreadable, links):
    """The (path, name) of the files under `folder`, sorted, following the symlinked folders. A folder whose real path
    is in `visited` is not walked again (a loop, a second path to it); the folders that cannot be listed go to
    `unreadable`; `links` counts the symlinked folders followed and the folders not walked again."""
    def error(e):
        unreadable.append((e.filename, e.strerror or str(e)))
    for current, dirs, files in os.walk(folder, onerror=error, followlinks=True):
        kept = []
        for d in sorted(dirs):
            path = os.path.join(current, d)
            real = os.path.realpath(path)
            if real in visited:
                links['not walked again'] += 1
                continue
            visited.add(real)
            if os.path.islink(path):
                links['followed'] += 1
            kept.append(d)
        dirs[:] = kept
        for name in sorted(files):
            yield os.path.join(current, name), name


def under_generated_folder(path):
    """Whether a file is under a `test-normalize` or `test-split` folder, by the path walked or by its real path (a
    generated folder reached first through a link, or a link inside one)."""
    return any(part in GENERATED_FOLDERS for p in (os.path.abspath(path), os.path.realpath(path))
               for part in p.split(os.sep))


def kind(name):
    """The kind of a file not read, for the line of the files not read."""
    if name.endswith('.java'):
        return '.java outside test-normalize and test-split'
    base, ext = os.path.splitext(name)
    if ext == '.zst':
        ext = os.path.splitext(base)[1] + ext
    return ext or '(no extension)'


def main(argv):
    p = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    p.add_argument('folders', nargs='+')
    try:
        a = p.parse_args(argv)
    except SystemExit:
        return 2
    missing = [folder for folder in a.folders if not os.path.isdir(folder)]
    if missing:
        for folder in missing:
            print('%s: not a folder' % folder, file=sys.stderr)
        print('ERROR: a folder given does not exist, nothing was read', file=sys.stderr)
        return 2
    read = collections.Counter()  # 'Java', 'dataset'
    totals = collections.Counter()  # 'raw', 'escaped'
    skipped = collections.Counter()  # kind -> files
    links = collections.Counter()  # 'followed', 'not walked again'
    unreadable = []  # (path, reason)
    visited = set()
    for folder in a.folders:
        real = os.path.realpath(folder)
        if real in visited:
            print('%s: already walked (given twice, or inside another folder given), not walked again' % folder)
            continue
        visited.add(real)
        for path, name in walk(folder, visited, unreadable, links):
            if name.endswith(DATASET_SUFFIXES):
                dataset = True
            elif name.endswith('.java') and under_generated_folder(path):
                dataset = False
            else:
                skipped[kind(name)] += 1
                continue
            try:
                raw, escaped = count_file(path, dataset)
            except OSError as e:
                unreadable.append((path, e.strerror or str(e)))
                continue
            read['dataset' if dataset else 'Java'] += 1
            totals['raw'] += raw
            totals['escaped'] += escaped
            if raw or escaped:
                print('CR %s: %d bytes 0x0D%s' % (path, raw, ', %d escaped' % escaped if dataset else ''))
    for path, reason in unreadable:
        print('UNREADABLE %s: %s' % (path, reason))
    files_read = read['Java'] + read['dataset']
    print('read %d files (%d Java files under test-normalize or test-split, %d dataset files): %d bytes 0x0D, '
          '%d escaped carriage returns' % (files_read, read['Java'], read['dataset'], totals['raw'], totals['escaped']))
    print('not read: %d files%s' % (sum(skipped.values()),
                                    ''.join(', %s %d' % (k, skipped[k]) for k in sorted(skipped))))
    if links:
        print('links: %d symlinked folders followed, %d folders not walked again (already walked by their real path)'
              % (links['followed'], links['not walked again']))
    if totals['raw'] or totals['escaped']:
        print('FAIL: carriage returns found%s' % (', and %d files or folders could not be read' % len(unreadable)
                                                  if unreadable else ''))
        return 1
    if unreadable:
        print('INCOMPLETE: %d files or folders could not be read, nothing is said of them' % len(unreadable))
        return 2
    if files_read == 0:
        print('NOTHING READ: no .java file under test-normalize or test-split, no .json or .jsonl file')
        return 2
    print('PASS: no carriage return in the %d files read' % files_read)
    return 0

if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
