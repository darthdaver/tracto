#!/usr/bin/env python3
"""Tests of run_order.py (offline): python3 -m unittest tools/gen/test_run_order.py"""
import csv
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import run_order as ro  # noqa: E402

SPLIT_COLUMNS = ['id', 'name', 'commit', 'javaCodeLines', 'sizeGroup', 'createdAfterCutoff', 'set', 'junit', 'reason',
                 'walkOrder']


def split_row(id, set_, size='small'):
    return {'id': str(id), 'name': f'o/r{id}', 'commit': f'c{id}', 'javaCodeLines': '10', 'sizeGroup': size,
            'createdAfterCutoff': 'false', 'set': set_, 'junit': 'true', 'reason': '', 'walkOrder': '1',
            'codeLines': str(id * 10)}


def write_csv(path, columns, rows):
    with open(path, 'w', newline='') as f:
        writer = csv.DictWriter(f, columns, lineterminator='\n', extrasaction='ignore')
        writer.writeheader()
        writer.writerows(rows)


def read_bytes(path):
    with open(path, 'rb') as f:
        return f.read()


class RunOrderTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()

    def tearDown(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def fine_tuning(self):
        rows = []
        for i in range(10):
            rows += [split_row(100 + i, 'fine-tuning', 'small'), split_row(200 + i, 'fine-tuning', 'medium'),
                     split_row(300 + i, 'fine-tuning', 'large')]
        return rows

    def test_experiment_then_validation_then_fine_tuning(self):
        rows = [split_row(30, 'fine-tuning'), split_row(9, 'validation'), split_row(20, 'experiment'),
                split_row(100, 'validation'), split_row(3, 'experiment'), split_row(10, 'experiment')]
        got = [r['id'] for r in ro.order(rows)]
        self.assertEqual(['3', '10', '20', '9', '100', '30'], got)

    def test_excluded_never_listed(self):
        rows = [split_row(1, 'excluded'), split_row(2, 'experiment'), split_row(3, 'excluded')]
        self.assertEqual(['2'], [r['id'] for r in ro.order(rows)])

    def test_fine_tuning_round_robin_over_sizes(self):
        got = ro.order(self.fine_tuning())
        self.assertEqual(30, len(got))
        sizes = ['small', 'medium', 'large']
        by_id = {r['id']: r for r in self.fine_tuning()}
        for i, r in enumerate(got):
            self.assertEqual(sizes[i % 3], by_id[r['id']]['sizeGroup'])
        # each group in its own seeded order: a permutation, not the sorted order
        small = [r['id'] for r in got[0::3]]
        self.assertEqual(sorted(small), [str(100 + i) for i in range(10)])
        self.assertNotEqual(small, sorted(small))
        self.assertEqual(got, ro.order(self.fine_tuning()))
        self.assertNotEqual(got, ro.order(self.fine_tuning(), seed=1))

    def test_exhausted_group_lets_the_others_continue(self):
        rows = [split_row(1, 'fine-tuning', 'small'), split_row(2, 'fine-tuning', 'large'),
                split_row(3, 'fine-tuning', 'large'), split_row(4, 'fine-tuning', 'large')]
        got = [r['id'] for r in ro.order(rows)]
        self.assertEqual('1', got[0])
        self.assertEqual({'2', '3', '4'}, set(got[1:]))

    def test_output_columns(self):
        got = ro.order([split_row(2, 'experiment')])
        self.assertEqual([{'id': '2', 'name': 'o/r2', 'commit': 'c2', 'codeLines': '20'}], got)

    def run_cli(self, split, maven):
        split_path = os.path.join(self.dir, 'split.csv')
        maven_path = os.path.join(self.dir, 'maven.csv')
        out = os.path.join(self.dir, 'out', 'run.csv')
        write_csv(split_path, SPLIT_COLUMNS, split)
        write_csv(maven_path, ['id', 'name', 'commit', 'codeLines'], maven)
        ro.main(['--split', split_path, '--maven', maven_path, '--out', out])
        return out

    def test_same_input_same_bytes(self):
        split = self.fine_tuning() + [split_row(1, 'experiment'), split_row(2, 'excluded')]
        maven = [dict(r, codeLines=r['codeLines']) for r in split]
        first = read_bytes(self.run_cli(split, maven))
        second = read_bytes(self.run_cli(split, maven))
        self.assertEqual(first, second)
        self.assertNotIn(b'\r', first)
        self.assertTrue(first.startswith(b'id,name,commit,codeLines\n1,o/r1,c1,10\n'))

    def test_code_lines_from_maven_list(self):
        split = [split_row(1, 'experiment')]
        maven = [dict(split_row(1, 'experiment'), codeLines='777')]
        with open(self.run_cli(split, maven), newline='') as f:
            self.assertEqual('777', list(csv.DictReader(f))[0]['codeLines'])

    def test_id_missing_from_maven_list_raises(self):
        with self.assertRaises(ValueError):
            self.run_cli([split_row(1, 'experiment')], [split_row(2, 'experiment')])

    def test_commit_mismatch_raises(self):
        with self.assertRaises(ValueError):
            self.run_cli([split_row(1, 'experiment')], [dict(split_row(1, 'experiment'), commit='other')])


    def test_unknown_set_raises(self):
        with self.assertRaises(ValueError):
            ro.order([split_row(1, 'experiment'), split_row(2, 'finetuning')])
        with self.assertRaises(ValueError):
            self.run_cli([split_row(1, 'Experiment')], [split_row(1, 'experiment')])

    def test_repeated_id_in_split_raises(self):
        split = [split_row(1, 'experiment'), split_row(1, 'validation')]
        with self.assertRaises(ValueError):
            self.run_cli(split, [split_row(1, 'experiment')])

    def test_repeated_id_in_maven_list_raises(self):
        maven = [split_row(1, 'experiment'), dict(split_row(1, 'experiment'), codeLines='5')]
        with self.assertRaises(ValueError):
            self.run_cli([split_row(1, 'experiment')], maven)

    def test_failed_write_leaves_no_temporary_file(self):
        out = os.path.join(self.dir, 'run.csv')
        with self.assertRaises(ValueError):
            ro.write([{'id': '1', 'extra': 'x'}], out)
        self.assertEqual([], os.listdir(self.dir))


if __name__ == '__main__':
    unittest.main()
