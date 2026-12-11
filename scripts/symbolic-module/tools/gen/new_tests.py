#!/usr/bin/env python3
"""The new test methods of the experiment and validation projects.

Usage: new_tests.py <targets.csv> <output folder>

Reads `walk/targets.csv` (one row per oracle of every new test method) and writes `<output folder>/<id>.txt`, one
`<qualified class>#<method>` per line, sorted and unique, for the Java module. No row is filtered out. The files are
read and written in UTF-8, whatever the locale. An output folder that already holds `.txt` files is refused (they
could be stale files of another list, and the module would read them). Standard library only. Same input, same bytes.
"""
import csv
import os
import sys


def new_tests(rows):
    """Project id -> sorted unique `class#method` of the rows."""
    found = {}
    for r in rows:
        found.setdefault(r['id'], set()).add(f"{r['class']}#{r['method']}")
    return {i: sorted(found[i]) for i in sorted(found, key=int)}


def main(argv):
    if len(argv) != 3:
        sys.exit('usage: new_tests.py <targets.csv> <output folder>')
    if os.path.isdir(argv[2]):
        stale = sorted(n for n in os.listdir(argv[2]) if n.endswith('.txt'))
        if stale:
            sys.exit(f'{argv[2]} already holds {len(stale)} .txt files ({", ".join(stale[:3])}'
                     f'{", ..." if len(stale) > 3 else ""}): use an empty folder')
    with open(argv[1], newline='', encoding='utf-8') as f:
        tests = new_tests(list(csv.DictReader(f)))
    os.makedirs(argv[2], exist_ok=True)
    for project, names in tests.items():
        with open(os.path.join(argv[2], f'{project}.txt'), 'w', newline='', encoding='utf-8') as f:
            f.write(''.join(n + '\n' for n in names))
    print(f'{len(tests)} projects, {sum(len(v) for v in tests.values())} tests')


if __name__ == '__main__':
    main(sys.argv)
