#!/usr/bin/env python3
"""The order of the repositories of the large run (docs/mac-generation.md).

Usage: run_order.py [--split CSV] [--maven CSV] --out CSV [--seed N]

Reads the split written by the selection walk (`resources/issta2027-split.csv`) and writes the repositories of the
large run in the order `generate.py run --repos` processes them (it stops after a time limit, so the order decides
what is done): the experiment projects, the validation projects, then the fine-tuning repositories. Each of the first
two is sorted by numeric id. The fine-tuning repositories of each size group are sorted by id, shuffled with one
`random.Random(seed)` (small, medium, large in that order) and interleaved round-robin small, medium, large, so what is
done when the limit stops the run is a fair sample of sizes. `excluded` is never listed.

`codeLines` is taken from the Maven list by id; an id missing there, or with another commit, is an error.
Standard library only. Same input, same bytes.
"""
import argparse
import csv
import os
import random
import sys

REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', '..', '..'))
RESOURCES = os.path.join(REPO_ROOT, 'resources')
COLUMNS = ['id', 'name', 'commit', 'codeLines']
SIZE_GROUPS = ['small', 'medium', 'large']
DEFAULT_SEED = 20261128
SETS = {'experiment', 'validation', 'fine-tuning', 'excluded'}


def _by_id(rows):
    return sorted(rows, key=lambda r: int(r['id']))


def _project(row):
    return {c: row[c] for c in COLUMNS}


def order(rows, seed=DEFAULT_SEED):
    """The rows (split rows with `codeLines`) of the experiment, validation and fine-tuning sets, in run order."""
    unknown_sets = {r['set'] for r in rows} - SETS
    if unknown_sets:
        raise ValueError(f'unknown set: {sorted(unknown_sets)}')
    result = _by_id([r for r in rows if r['set'] == 'experiment']) + _by_id([r for r in rows if r['set'] == 'validation'])
    fine_tuning = [r for r in rows if r['set'] == 'fine-tuning']
    unknown = {r['sizeGroup'] for r in fine_tuning} - set(SIZE_GROUPS)
    if unknown:
        raise ValueError(f'unknown size group: {sorted(unknown)}')
    rng = random.Random(seed)
    groups = []
    for size in SIZE_GROUPS:
        group = _by_id([r for r in fine_tuning if r['sizeGroup'] == size])
        rng.shuffle(group)
        groups.append(group)
    for i in range(max(len(g) for g in groups) if groups else 0):
        result += [g[i] for g in groups if i < len(g)]
    return [_project(r) for r in result]


def with_code_lines(split_rows, maven_rows):
    """The listed split rows with `codeLines` of the Maven list; raises on a missing id or another commit."""
    maven = {}
    for r in maven_rows:
        if r['id'] in maven:
            raise ValueError(f"repository {r['id']} is repeated in the Maven list")
        maven[r['id']] = r
    seen = set()
    rows = []
    for r in split_rows:
        if r['id'] in seen:
            raise ValueError(f"repository {r['id']} is repeated in the split")
        seen.add(r['id'])
        if r['set'] == 'excluded':
            continue
        m = maven.get(r['id'])
        if m is None:
            raise ValueError(f"repository {r['id']} ({r['name']}) of the split is not in the Maven list")
        if m['commit'] != r['commit']:
            raise ValueError(f"repository {r['id']} ({r['name']}): commit {r['commit']} in the split, "
                             f"{m['commit']} in the Maven list")
        rows.append(dict(r, codeLines=m['codeLines']))
    return rows


def _read(path):
    with open(path, newline='') as f:
        return list(csv.DictReader(f))


def write(rows, out_path):
    """Atomic: a temporary file next to the output, then a rename."""
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    temporary = out_path + '.tmp'
    try:
        with open(temporary, 'w', newline='') as f:
            writer = csv.DictWriter(f, COLUMNS, lineterminator='\n')
            writer.writeheader()
            writer.writerows(rows)
        os.replace(temporary, out_path)
    except BaseException:
        if os.path.exists(temporary):
            os.remove(temporary)
        raise


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('--split', default=os.path.join(RESOURCES, 'issta2027-split.csv'))
    parser.add_argument('--maven', default=os.path.join(RESOURCES, 'issta2027-maven-repositories.csv'))
    parser.add_argument('--out', required=True)
    parser.add_argument('--seed', type=int, default=DEFAULT_SEED)
    args = parser.parse_args(argv)
    rows = order(with_code_lines(_read(args.split), _read(args.maven)), args.seed)
    write(rows, args.out)
    print(f'{len(rows)} repositories -> {args.out}')


if __name__ == '__main__':
    sys.exit(main())
