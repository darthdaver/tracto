#!/usr/bin/env python3
"""Counts the carriage returns in the Java files the module generates and in its datasets.

Usage: cr_check.py <folder> [<folder> ...]

Under every folder given, at any depth, it reads every `.java` file that is under a `test-normalize` or `test-split`
folder (the classes the oracles stage generates: the normalized, split and prefix classes, and its reports) and every
dataset file (`.json`, `.jsonl`), as bytes and in blocks (never a whole file in memory). It counts, in every file read,
the bytes 0x0D; in a dataset file, also the carriage returns escaped in its strings: `\\r`, `\\u000d`, `\\u000D` (an
escaped backslash before the letter, `\\\\r`, is not one). Since 2026-12-16 the module writes none (design items A1 and
A2 of docs/superpowers/specs/2026-12-14-javaparser-corrections-design.md). Every other file is not read: it is counted
by its kind (a dataset compressed as `.json.zst` is not read, and is counted so).
Prints one line per file with a count above 0, a line of totals, a line of the files not read, and a verdict. Exit 0
when every count is 0 and at least one file was read, 1 when a carriage return was found, 2 when nothing was read (no
file to read, or no folder) or on a usage error.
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


def under_generated_folder(path):
    return any(part in GENERATED_FOLDERS for part in os.path.abspath(path).split(os.sep))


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
    read = collections.Counter()  # 'Java', 'dataset'
    totals = collections.Counter()  # 'raw', 'escaped'
    skipped = collections.Counter()  # kind -> files
    for folder in a.folders:
        if not os.path.isdir(folder):
            print('%s: not a folder, nothing read there' % folder)
            continue
        for current, dirs, files in os.walk(folder):
            dirs.sort()
            for name in sorted(files):
                path = os.path.join(current, name)
                if name.endswith(DATASET_SUFFIXES):
                    dataset = True
                elif name.endswith('.java') and under_generated_folder(path):
                    dataset = False
                else:
                    skipped[kind(name)] += 1
                    continue
                raw, escaped = count_file(path, dataset)
                read['dataset' if dataset else 'Java'] += 1
                totals['raw'] += raw
                totals['escaped'] += escaped
                if raw or escaped:
                    print('CR %s: %d bytes 0x0D%s' % (path, raw, ', %d escaped' % escaped if dataset else ''))
    files_read = read['Java'] + read['dataset']
    print('read %d files (%d Java files under test-normalize or test-split, %d dataset files): %d bytes 0x0D, '
          '%d escaped carriage returns' % (files_read, read['Java'], read['dataset'], totals['raw'], totals['escaped']))
    print('not read: %d files%s' % (sum(skipped.values()),
                                    ''.join(', %s %d' % (k, skipped[k]) for k in sorted(skipped))))
    if files_read == 0:
        print('NOTHING READ: no .java file under test-normalize or test-split, no .json or .jsonl file')
        return 2
    if totals['raw'] or totals['escaped']:
        print('FAIL: carriage returns found')
        return 1
    print('PASS: no carriage return in the %d files read' % files_read)
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
