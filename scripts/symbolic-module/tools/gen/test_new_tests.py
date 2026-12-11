#!/usr/bin/env python3
"""Tests of new_tests.py (offline): python3 -m unittest tools/gen/test_new_tests.py"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import new_tests as nt  # noqa: E402

COLUMNS = 'id,name,file,class,method,oracle,startLine,endLine,junit,passed,oldLines,duplicate,seen,similarity,mostSimilar'


def row(id, cls, method, oracle):
    return {'id': id, 'class': cls, 'method': method, 'oracle': oracle}


ROWS = [row('7', 'a.T', 'm', '1'), row('7', 'a.T', 'm', '2'), row('7', 'a.T', 'n', '1'), row('9', 'b.U', 'k', '1')]


class NewTestsTest(unittest.TestCase):
    def test_groups_sorted_unique_per_project(self):
        self.assertEqual(nt.new_tests(ROWS), {'7': ['a.T#m', 'a.T#n'], '9': ['b.U#k']})

    def test_command_writes_one_file_per_project(self):
        tmp = tempfile.mkdtemp()
        try:
            csv_path = os.path.join(tmp, 'targets.csv')
            with open(csv_path, 'w') as f:
                f.write(COLUMNS + '\n')
                for r in ROWS:
                    f.write(f"{r['id']},o/r,F.java,{r['class']},{r['method']},{r['oracle']},1,2,true,true,,,,,\n")
            out = os.path.join(tmp, 'out')
            run = subprocess.run([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), 'new_tests.py'),
                                  csv_path, out], capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr)
            with open(os.path.join(out, '7.txt')) as f:
                self.assertEqual(f.read(), 'a.T#m\na.T#n\n')
            self.assertEqual(sorted(os.listdir(out)), ['7.txt', '9.txt'])
            self.assertIn('2 projects', run.stdout)
            self.assertIn('3 tests', run.stdout)
        finally:
            shutil.rmtree(tmp)


if __name__ == '__main__':
    unittest.main()
