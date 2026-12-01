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

Usage: ../../.venv/bin/python tools/gen/verify_m2.py inventory --m2 ~/.m2/repository --out tmp/gen/m2-before-copy.tsv
"""
import argparse
import hashlib
import os
import sys

HEADER = 'path\tsize\tsha1\n'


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


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest='command', required=True)
    i = commands.add_parser('inventory')
    i.add_argument('--m2', default=os.path.expanduser('~/.m2/repository'))
    i.add_argument('--out', required=True)
    args = parser.parse_args(argv)
    if args.command == 'inventory':
        print(f'{write_inventory(args.m2, args.out)} files: {args.out}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
