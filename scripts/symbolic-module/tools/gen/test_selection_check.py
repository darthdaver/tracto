#!/usr/bin/env python3
"""Tests of selection_check.py (offline): python3 -m unittest tools/gen/test_selection_check.py"""
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import selection_check as sc  # noqa: E402


def row(clazz, test, index, target='assertTrue(x);', selected=True, ordinal=0, file=None):
    return {'class': clazz, 'file': file or '/src/test/java/' + clazz.replace('.', '/') + '.java', 'test': test,
            'testOrdinal': ordinal, 'index': index, 'target': target, 'group': 'g', 'variant': 'v', 'eligible': True,
            'key': 'k', 'rank': 1, 'selected': selected}


class ReferenceSplitCasesTest(unittest.TestCase):
    def test_only_the_split_cases_of_the_split_test_files(self):
        folder = tempfile.mkdtemp()
        try:
            package = os.path.join(folder, '1', 'mod', 'src', 'test', 'java', 'p')
            os.makedirs(package)
            with open(os.path.join(package, 'ATestSTARSplitTest.java'), 'w') as f:
                f.write('package p;\npublic class ATestSTARSplitTest {\n'
                        '  @Before public void setUp() {}\n'
                        '  @Test public void a_split_0() { call_split_9(); }\n'
                        '  @Test\n  public void a_split_10() throws Exception {}\n}\n')
            with open(os.path.join(package, 'ATestSTARSplitTestPrefix.java'), 'w') as f:
                f.write('package p;\npublic class ATestSTARSplitTestPrefix {\n  public void a_split_0() {}\n'
                        '  public void b_split_3() {}\n}\n')
            self.assertEqual({('p.ATest', 'a', 0), ('p.ATest', 'a', 10)}, sc.reference_split_cases(folder))
        finally:
            shutil.rmtree(folder)

    def test_a_test_name_with_split_inside(self):
        folder = tempfile.mkdtemp()
        try:
            with open(os.path.join(folder, 'BSTARSplitTest.java'), 'w') as f:
                f.write('public class BSTARSplitTest {\n  void x_split_1_split_2() {}\n}\n')
            self.assertEqual({('B', 'x_split_1', 2)}, sc.reference_split_cases(folder))
        finally:
            shutil.rmtree(folder)


class CensusCompleteTest(unittest.TestCase):
    def test_missing_and_extra(self):
        rows = [row('p.A', 't', 0), row('p.A', 't', 1)]
        reference = {('p.A', 't', 0), ('p.A', 'u', 0)}
        self.assertEqual(([('p.A', 'u', 0)], [('p.A', 't', 1)]), sc.census_complete(rows, reference))

    def test_complete(self):
        self.assertEqual(([], []), sc.census_complete([row('p.A', 't', 0)], {('p.A', 't', 0)}))

    def test_two_rows_of_one_case_count_once(self):
        rows = [row('p.A', 't', 0, ordinal=0), row('p.A', 't', 0, ordinal=1)]
        self.assertEqual(([], []), sc.census_complete(rows, {('p.A', 't', 0)}))


class TargetsAgreeTest(unittest.TestCase):
    def test_a_row_whose_target_differs(self):
        rows = [row('p.A', 't', 0, 'assertTrue(a);'), row('p.A', 't', 1, 'assertTrue(b);')]
        reference = {('p.A', 't', 0): ['assertTrue(a);'], ('p.A', 't', 1): ['assertTrue(c);']}
        self.assertEqual([rows[1]], sc.targets_agree(rows, reference))

    def test_a_row_without_datapoint_is_not_judged(self):
        self.assertEqual([], sc.targets_agree([row('p.A', 't', 0)], {}))

    def test_overloaded_tests_match_any_of_their_targets(self):
        rows = [row('p.A', 't', 0, 'x;', ordinal=1)]
        self.assertEqual([], sc.targets_agree(rows, {('p.A', 't', 0): ['w;', 'x;']}))


class SelectedAgreeTest(unittest.TestCase):
    def key(self, clazz, test, index, occurrence=0):
        return (sc.file_key('/src/test/java/' + clazz.replace('.', '/') + '.java'), f'{test}_split_{index}', occurrence)

    def test_the_four_outcomes_and_the_unselected_rows_are_ignored(self):
        rows = [row('p.A', 't', 0), row('p.A', 't', 1), row('p.A', 't', 2), row('p.A', 't', 3),
                row('p.A', 't', 4, selected=False), row('p.A', 't', 5)]
        here = {self.key('p.A', 't', 0): 'm0', self.key('p.A', 't', 1): 'x1', self.key('p.A', 't', 2): 'm2',
                self.key('p.A', 't', 4): 'm4'}
        reference = {self.key('p.A', 't', 0): 'm0', self.key('p.A', 't', 1): 'm1', self.key('p.A', 't', 3): 'm3',
                     self.key('p.A', 't', 4): 'm4'}
        same, different, absent_in_reference, absent_here = sc.selected_agree(rows, here, reference)
        self.assertEqual([rows[0]], same)
        self.assertEqual([rows[1]], different)
        self.assertEqual([rows[2]], absent_in_reference)
        self.assertEqual([rows[3]], absent_here)

    def test_overloaded_tests_when_only_the_second_is_selected(self):
        rows = [row('p.A', 't', 0, ordinal=0, selected=False), row('p.A', 't', 0, ordinal=1)]
        reference = {self.key('p.A', 't', 0, 0): 'first', self.key('p.A', 't', 0, 1): 'second'}
        here = {self.key('p.A', 't', 0, 0): 'second'}
        same, different, absent_in_reference, absent_here = sc.selected_agree(rows, here, reference)
        self.assertEqual(([rows[1]], [], [], []), (same, different, absent_in_reference, absent_here))


class OnlyNewTestsTest(unittest.TestCase):
    def test_datapoints_of_another_test(self):
        datapoints = [('p.A', 't', 0), ('p.A', 'u', 1), ('p.B', 't', 0)]
        self.assertEqual([('p.A', 'u', 1), ('p.B', 't', 0)], sc.only_new_tests(datapoints, {'p.A#t'}))

    def test_none(self):
        self.assertEqual([], sc.only_new_tests([('p.A', 't', 0)], {'p.A#t', 'p.B#u'}))


class NewTestsMissingTest(unittest.TestCase):
    def test_reference_datapoints_of_new_tests_that_are_not_generated(self):
        reference = [('p.A', 't', 0), ('p.A', 't', 1), ('p.A', 'u', 0)]
        here = [('p.A', 't', 0)]
        self.assertEqual([('p.A', 't', 1)], sc.new_tests_missing(reference, here, {'p.A#t'}))


class UnselectedGeneratedTest(unittest.TestCase):
    def test_datapoints_of_rows_that_are_not_selected(self):
        rows = [row('p.A', 't', 0), row('p.A', 't', 1, selected=False)]
        datapoints = [('p.A', 't', 0), ('p.A', 't', 1), ('p.A', 'z', 0)]
        self.assertEqual([('p.A', 't', 1), ('p.A', 'z', 0)], sc.unselected_generated(rows, datapoints))


class HashLinesTest(unittest.TestCase):
    def test_datapoint_and_class_lines(self):
        text = ('/m/src/test/java/p/ASTARSplitTest.java\tt_split_0\t0\taa\t3\tassertTrue(x);\n'
                '/m/src/test/java/p/ASTARSplitTest.java\tt_split_0\t1\tbb\t2\tassertTrue(y);\n'
                '#class\t/m/src/test/java/p/ASTARSplitTest.java\tcc\tdd\n')
        datapoints, classes = sc.parse_hash_lines(text.split('\n'))
        self.assertEqual({('m/src/test/java/p/A.java', 't_split_0', 0): 'aa',
                          ('m/src/test/java/p/A.java', 't_split_0', 1): 'bb'}, datapoints)
        self.assertEqual({'m/src/test/java/p/A.java': ('cc', 'dd')}, classes)

    def test_cases_of_hashes_use_the_class_of_the_census(self):
        rows = [row('p.A', 't', 0, file='/m/A.java')]
        datapoints = {('m/A.java', 't_split_0', 0): 'aa', ('m/Other.java', 'u_split_1', 0): 'bb'}
        self.assertEqual({('p.A', 't', 0), ('m/Other.java', 'u', 1)}, set(sc.hash_cases(datapoints, rows)))


if __name__ == '__main__':
    unittest.main()
