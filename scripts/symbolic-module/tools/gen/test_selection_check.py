#!/usr/bin/env python3
"""Tests of selection_check.py (offline): python3 -m unittest tools/gen/test_selection_check.py"""
import collections
import contextlib
import hashlib
import io
import json
import os
import re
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
            with open(os.path.join(package, 'ATest_SplitTest.java'), 'w') as f:
                f.write('package p;\npublic class ATest_SplitTest {\n'
                        '  @Before public void setUp() {}\n'
                        '  @Test public void a_split_0() { call_split_9(); }\n'
                        '  @Test\n  public void a_split_10() throws Exception {}\n}\n')
            with open(os.path.join(package, 'ATest_SplitTestPrefix.java'), 'w') as f:
                f.write('package p;\npublic class ATest_SplitTestPrefix {\n  public void a_split_0() {}\n'
                        '  public void b_split_3() {}\n}\n')
            self.assertEqual({('p.ATest', 'a', 0): 1, ('p.ATest', 'a', 10): 1}, sc.reference_split_cases(folder))
        finally:
            shutil.rmtree(folder)

    def test_a_test_name_with_split_inside(self):
        folder = tempfile.mkdtemp()
        try:
            with open(os.path.join(folder, 'B_SplitTest.java'), 'w') as f:
                f.write('public class B_SplitTest {\n  void x_split_1_split_2() {}\n}\n')
            self.assertEqual({('B', 'x_split_1', 2): 1}, sc.reference_split_cases(folder))
        finally:
            shutil.rmtree(folder)


class ReferenceSplitCasesOverloadTest(unittest.TestCase):
    def test_a_case_declared_twice_counts_twice(self):
        folder = tempfile.mkdtemp()
        try:
            with open(os.path.join(folder, 'C_SplitTest.java'), 'w') as f:
                f.write('public class C_SplitTest {\n  void t_split_0() {}\n  void t_split_0(int x) {}\n}\n')
            self.assertEqual({('C', 't', 0): 2}, sc.reference_split_cases(folder))
        finally:
            shutil.rmtree(folder)


class CensusCompleteTest(unittest.TestCase):
    def test_missing_and_extra(self):
        rows = [row('p.A', 't', 0), row('p.A', 't', 1)]
        reference = {('p.A', 't', 0): 1, ('p.A', 'u', 0): 1}
        self.assertEqual(([('p.A', 'u', 0)], [('p.A', 't', 1)]), sc.census_complete(rows, reference))

    def test_complete(self):
        self.assertEqual(([], []), sc.census_complete([row('p.A', 't', 0)], {('p.A', 't', 0): 1}))

    def test_two_rows_of_one_case_match_two_declarations(self):
        rows = [row('p.A', 't', 0, ordinal=0), row('p.A', 't', 0, ordinal=1)]
        self.assertEqual(([], []), sc.census_complete(rows, {('p.A', 't', 0): 2}))

    def test_a_census_missing_one_of_two_overloaded_tests(self):
        rows = [row('p.A', 't', 0)]
        self.assertEqual(([('p.A', 't', 0)], []), sc.census_complete(rows, {('p.A', 't', 0): 2}))
        self.assertEqual('FAIL', sc.complete_verdict([('p.A', 't', 0)], []))

    def test_a_census_with_one_row_more(self):
        rows = [row('p.A', 't', 0, ordinal=0), row('p.A', 't', 0, ordinal=1)]
        self.assertEqual(([], [('p.A', 't', 0)]), sc.census_complete(rows, {('p.A', 't', 0): 1}))

    def test_the_rows_of_a_test_case_left_whole_are_left_out(self):
        rows = [row('p.A', 't', 0), row('p.A', 'w', -1)]
        self.assertEqual(([], []), sc.census_complete(rows, {('p.A', 't', 0): 1}))
        self.assertEqual(1, sc.whole_rows(rows))


class IdentifierTest(unittest.TestCase):
    def test_the_identifier_of_a_row(self):
        self.assertEqual('t_split_3', sc.identifier(row('p.A', 't', 3)))
        self.assertEqual('setX', sc.identifier(row('p.A', 'setX', -1)))

    def test_a_datapoint_identifier_is_a_split_case_or_a_test_case_left_whole(self):
        self.assertEqual(('t', 3), sc.parse_identifier('t_split_3', set()))
        self.assertEqual(('x_split_1', 2), sc.parse_identifier('x_split_1_split_2', set()))
        self.assertEqual(('setX', -1), sc.parse_identifier('setX', {'setX'}))
        self.assertIsNone(sc.parse_identifier('setX', set()))
        self.assertIsNone(sc.parse_identifier('t_split_x', set()))

    def test_the_tests_left_whole_by_file(self):
        rows = [row('p.A', 'w', -1), row('p.A', 't', 0), row('p.B', 'v', -1, file='/m/B.java')]
        self.assertEqual({'src/test/java/p/A.java': {'w'}, 'm/B.java': {'v'}}, sc.whole_tests(rows))


class TargetsAgreeTest(unittest.TestCase):
    def test_a_row_whose_target_differs(self):
        rows = [row('p.A', 't', 0, 'assertTrue(a);'), row('p.A', 't', 1, 'assertTrue(b);')]
        reference = {('p.A', 't', 0): ['assertTrue(a);'], ('p.A', 't', 1): ['assertTrue(c);']}
        self.assertEqual([rows[1]], sc.targets_agree(rows, reference))

    def test_a_row_without_datapoint_is_not_judged(self):
        self.assertEqual([], sc.targets_agree([row('p.A', 't', 0)], {}))

    def test_overloaded_tests_compare_as_multisets_whatever_the_order(self):
        rows = [row('p.A', 't', 0, 'x;', ordinal=0), row('p.A', 't', 0, 'w;', ordinal=1)]
        self.assertEqual([], sc.targets_agree(rows, {('p.A', 't', 0): ['w;', 'x;']}))

    def test_overloaded_tests_with_a_target_the_census_does_not_have(self):
        rows = [row('p.A', 't', 0, 'x;', ordinal=0), row('p.A', 't', 0, 'x;', ordinal=1)]
        self.assertEqual(1, len(sc.targets_agree(rows, {('p.A', 't', 0): ['x;', 'z;']})))

    def test_overloaded_tests_with_fewer_reference_datapoints_agree(self):
        rows = [row('p.A', 't', 0, 'x;', ordinal=0), row('p.A', 't', 0, 'w;', ordinal=1)]
        self.assertEqual([], sc.targets_agree(rows, {('p.A', 't', 0): ['w;']}))

    def test_the_same_target_twice_in_the_reference_needs_two_rows(self):
        rows = [row('p.A', 't', 0, 'x;', ordinal=0), row('p.A', 't', 0, 'w;', ordinal=1)]
        self.assertEqual(1, len(sc.targets_agree(rows, {('p.A', 't', 0): ['x;', 'x;']})))


class SelectedAgreeTest(unittest.TestCase):
    def key(self, clazz, test, index, occurrence=0):
        return (sc.file_key('/src/test/java/' + clazz.replace('.', '/') + '.java'), f'{test}_split_{index}', occurrence)

    def test_the_four_outcomes_and_the_unselected_rows_are_ignored(self):
        rows = [row('p.A', 't', 0), row('p.A', 't', 1), row('p.A', 't', 2), row('p.A', 't', 3),
                row('p.A', 't', 4, selected=False), row('p.A', 't', 5)]
        here = {self.key('p.A', 't', 0): 'm0', self.key('p.A', 't', 1): 'x1', self.key('p.A', 't', 2): 'm2'}
        reference = {self.key('p.A', 't', 0): 'm0', self.key('p.A', 't', 1): 'm1', self.key('p.A', 't', 3): 'm3',
                     self.key('p.A', 't', 4): 'm4'}
        same, different, absent_in_reference, absent_here = sc.selected_agree(rows, here, reference)
        self.assertEqual([rows[0]], same)
        self.assertEqual([rows[1]], different)
        self.assertEqual([rows[2]], absent_in_reference)
        self.assertEqual([rows[3]], absent_here)

    def overloaded(self, here_md5s, reference_md5s, selected=(True, True)):
        rows = [row('p.A', 't', 0, ordinal=n, selected=s) for n, s in enumerate(selected)]
        here = {self.key('p.A', 't', 0, n): m for n, m in enumerate(here_md5s)}
        reference = {self.key('p.A', 't', 0, n): m for n, m in enumerate(reference_md5s)}
        return rows, sc.selected_agree(rows, here, reference)

    def test_overloaded_md5s_swapped_in_order_agree(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(['b', 'a'], ['a', 'b'])
        self.assertEqual((2, [], [], []), (len(same), different, absent_in_reference, absent_here))

    def test_overloaded_md5_not_in_the_reference_differs(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(['a', 'z'], ['a', 'b'])
        self.assertEqual((1, 1), (len(same), len(different)))

    def test_overloaded_with_one_selected_and_the_reference_complete(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(
            ['second'], ['first', 'second'], selected=(False, True))
        self.assertEqual(([rows[1]], [], [], []), (same, different, absent_in_reference, absent_here))

    def test_overloaded_reference_with_a_missing_datapoint_does_not_shift(self):
        # the first overload has no datapoint in the reference: the second one is still found, the first is different
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(['a', 'b'], ['b'])
        self.assertEqual((1, 1, 0), (len(same), len(different), len(absent_in_reference)))

    def test_a_surplus_datapoint_of_an_unselected_sibling_differs(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(
            ['good', 'bad'], ['good', 'other'], selected=(True, False))
        self.assertEqual(([rows[0]], 1), (same, len(different)))
        self.assertEqual('FAIL', sc.selected_verdict(1, len(same), len(different), len(absent_here)))

    def test_a_surplus_datapoint_of_a_single_row_differs(self):
        rows = [row('p.A', 't', 0)]
        here = {self.key('p.A', 't', 0, 0): 'good', self.key('p.A', 't', 0, 1): 'bad'}
        reference = {self.key('p.A', 't', 0, 0): 'good'}
        same, different, absent_in_reference, absent_here = sc.selected_agree(rows, here, reference)
        self.assertEqual((1, 1), (len(same), len(different)))
        self.assertEqual('FAIL', sc.selected_verdict(1, len(same), len(different), len(absent_here)))

    def test_a_datapoint_equal_to_one_of_two_reference_datapoints_with_one_selected_row_agrees(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(
            ['b'], ['a', 'b'], selected=(True, False))
        self.assertEqual(([rows[0]], [], [], []), (same, different, absent_in_reference, absent_here))
        self.assertEqual('PASS', sc.selected_verdict(1, 1, 0, 0))

    def test_a_datapoint_of_a_case_without_selected_row_differs(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded(
            ['a'], ['a'], selected=(False, False))
        self.assertEqual((0, 1), (len(same), len(different)))

    def test_a_test_case_left_whole_is_compared_by_its_name(self):
        rows = [row('p.A', 'setX', -1), row('p.A', 't', 0)]
        whole = (sc.file_key('/src/test/java/p/A.java'), 'setX', 0)
        here = {whole: 'w', self.key('p.A', 't', 0): 'a'}
        reference = {whole: 'w', self.key('p.A', 't', 0): 'a'}
        same, different, absent_in_reference, absent_here = sc.selected_agree(rows, here, reference)
        self.assertEqual((rows, [], [], []), (same, different, absent_in_reference, absent_here))

    def test_overloaded_with_no_datapoint_here(self):
        rows, (same, different, absent_in_reference, absent_here) = self.overloaded([], ['a', 'b'])
        self.assertEqual((0, 0, 0, 2), (len(same), len(different), len(absent_in_reference), len(absent_here)))


class VerdictTest(unittest.TestCase):
    def test_census_is_empty_without_rows_or_without_selected_rows(self):
        self.assertEqual('EMPTY', sc.census_verdict(0, 0))
        self.assertEqual('EMPTY', sc.census_verdict(5, 0))
        self.assertEqual('PASS', sc.census_verdict(5, 1))

    def test_targets(self):
        self.assertEqual('EMPTY', sc.targets_verdict(0, 0))
        self.assertEqual('FAIL', sc.targets_verdict(3, 1))
        self.assertEqual('PASS', sc.targets_verdict(3, 0))

    def test_selected(self):
        self.assertEqual('EMPTY', sc.selected_verdict(0, 0, 0, 0))
        self.assertEqual('EMPTY', sc.selected_verdict(4, 0, 0, 0))
        self.assertEqual('FAIL', sc.selected_verdict(4, 0, 0, 4))
        self.assertEqual('FAIL', sc.selected_verdict(4, 2, 1, 0))
        self.assertEqual('FAIL', sc.selected_verdict(4, 2, 0, 1))
        self.assertEqual('PASS', sc.selected_verdict(4, 3, 0, 0))

    def test_selected_with_rows_only_in_the_reference_or_neither(self):
        # 5 selected, 3 same, the other 2 only here or in neither (not arguments: they do not fail): passes
        self.assertEqual('PASS', sc.selected_verdict(5, 3, 0, 0))

    def test_only_selected(self):
        self.assertEqual('EMPTY', sc.only_selected_verdict(0, 0))
        self.assertEqual('FAIL', sc.only_selected_verdict(4, 1))
        self.assertEqual('PASS', sc.only_selected_verdict(4, 0))

    def test_class_records(self):
        self.assertEqual('EMPTY', sc.class_records_verdict(0, 0, 0))
        self.assertEqual('FAIL', sc.class_records_verdict(3, 1, 0))
        self.assertEqual('FAIL', sc.class_records_verdict(3, 0, 1))
        self.assertEqual('PASS', sc.class_records_verdict(3, 0, 0))

    def test_new_tests(self):
        self.assertEqual('EMPTY', sc.new_tests_verdict(0, 0, 0, 5))
        self.assertEqual('EMPTY', sc.new_tests_verdict(0, 0, 3, 0))
        self.assertEqual('FAIL', sc.new_tests_verdict(1, 0, 3, 5))
        self.assertEqual('FAIL', sc.new_tests_verdict(0, 1, 3, 5))
        self.assertEqual('PASS', sc.new_tests_verdict(0, 0, 3, 5))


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


class OracleDatapointsTest(unittest.TestCase):
    def test_the_datapoints_of_a_dataset_file_with_a_test_case_left_whole(self):
        folder = tempfile.mkdtemp()
        try:
            path = os.path.join(folder, 'oracles-datapoints-1-0.json')
            with open(path, 'w', encoding='utf-8') as f:
                json.dump([{'testClass': {'identifier': 'ATest_SplitTest', 'packageIdentifier': 'p',
                                          'filePath': '/m/p/ATest_SplitTest.java'},
                            'datapoints': [{'testPrefix': {'identifier': 'setX'}, 'target': 'fail();'},
                                           {'testPrefix': {'identifier': 't_split_0'}, 'target': 'assertTrue(a);'},
                                           {'testPrefix': {'identifier': 't_split_0'}, 'target': 'assertTrue(b);'},
                                           {'testPrefix': {'identifier': 'getX'}, 'target': 'fail();'}]}], f)
            rows = [row('p.ATest', 'setX', -1, file='/m/p/ATest.java'), row('p.ATest', 't', 0, file='/m/p/ATest.java')]
            found = sc.oracle_datapoints([path], rows)
            self.assertEqual([('p.ATest', 'setX', -1), ('p.ATest', 't', 0)], found.cases)
            self.assertEqual({('p.ATest', 'setX', -1): ['fail();'], ('p.ATest', 't', 0): ['assertTrue(a);', 'assertTrue(b);']},
                             found.targets)
            self.assertEqual({('m/p/ATest.java', 'setX'): 1, ('m/p/ATest.java', 't_split_0'): 2,
                              ('m/p/ATest.java', 'getX'): 1}, dict(found.keys))
            self.assertEqual(['m/p/ATest.java#getX'], found.unknown)
        finally:
            shutil.rmtree(folder)


class SelectedWithoutDatapointTest(unittest.TestCase):
    def test_selected_rows_minus_datapoints_by_file_as_many_times_as_missing(self):
        rows = [row('p.A', 't', 0, file='/m1/p/A.java'), row('p.A', 't', 0, file='/m2/p/A.java'),
                row('p.A', 't', 0, file='/m2/p/A.java', ordinal=1), row('p.A', 'w', -1, file='/m2/p/A.java'),
                row('p.A', 'u', 0, file='/m2/p/A.java', selected=False)]
        keys = {('m1/p/A.java', 't_split_0'): 1}
        self.assertEqual(['m2/p/A.java#t_split_0', 'm2/p/A.java#t_split_0', 'm2/p/A.java#w'],
                         sc.selected_without_datapoint(rows, keys))
        self.assertEqual(['m2/p/A.java#t_split_0'], sc.selected_without_datapoint(
            rows, {('m1/p/A.java', 't_split_0'): 1, ('m2/p/A.java', 't_split_0'): 1, ('m2/p/A.java', 'w'): 1}))

    def test_the_names_of_the_statistics_are_compared_by_file_key(self):
        self.assertEqual(['m2/p/A.java#t_split_0', 'm2/p/A.java#w'],
                         sc.statistics_names(['/m2/p/A.java#w', '/m2/p/A.java#t_split_0']))


class RanksTest(unittest.TestCase):
    SEED = 20261211

    def ranked(self, rows, max_rank=10):
        for r, (key, rank, selected) in zip(rows, sc.recompute_ranks(rows, self.SEED, '7', max_rank)):
            r['key'], r['rank'], r['selected'] = key, rank, selected
        return rows

    def test_the_key_is_the_sha256_of_the_seed_and_of_the_row(self):
        r = row('org.apache.curator.utils.TestZKPaths', 'testMakePath', 0,
                file='/curator-client/src/test/java/org/apache/curator/utils/TestZKPaths.java')
        text = ('20261211\n1029084\n/curator-client/src/test/java/org/apache/curator/utils/TestZKPaths.java\n'
                'org.apache.curator.utils.TestZKPaths\n0\ntestMakePath\n0')
        self.assertEqual(hashlib.sha256(text.encode('utf-8')).hexdigest(), sc.rank_key(self.SEED, '1029084', r))
        # the vector pinned in OracleRankingTest (shasum -a 256 of the text above)
        self.assertEqual('233997be2ca9d30d12afc9bb0bef76a576031e0e0416b76a2150aadf528c46e4',
                         sc.rank_key(self.SEED, '1029084', r))

    def test_the_first_of_each_variant_come_first_and_the_limit_selects(self):
        rows = [dict(row('p.A', 't', i), variant=v, group='g') for i, v in enumerate('AAABC')]
        ranked = self.ranked(rows, max_rank=3)
        by_rank = sorted(ranked, key=lambda r: r['rank'])
        self.assertEqual(['A', 'B', 'C'], sorted(r['variant'] for r in by_rank[:3]))
        self.assertEqual(['A', 'A'], [r['variant'] for r in by_rank[3:]])
        self.assertEqual([True, True, True, False, False], [r['selected'] for r in by_rank])
        keys = [r['key'] for r in by_rank[:3]]
        self.assertEqual(sorted(keys), keys)

    def test_a_census_ranked_as_the_module_ranks_has_no_difference(self):
        rows = self.ranked([dict(row('p.A', 't', i), variant='V%d' % (i % 2), group='g%d' % (i % 3)) for i in range(9)])
        self.assertEqual([], sc.ranks_differ(rows, self.SEED, '7', 10))

    def test_any_difference_is_reported(self):
        rows = self.ranked([dict(row('p.A', 't', i), group='g') for i in range(3)])
        rows[0]['rank'], rows[1]['selected'], rows[2]['key'] = 99, False, 'x'
        self.assertEqual(rows, sc.ranks_differ(rows, self.SEED, '7', 10))
        self.assertEqual('FAIL', sc.ranks_verdict(3, 3))
        self.assertEqual('PASS', sc.ranks_verdict(3, 0))
        self.assertEqual('EMPTY', sc.ranks_verdict(0, 0))

    def test_without_a_limit_every_eligible_row_is_selected_and_a_row_not_eligible_has_nothing(self):
        rows = [dict(row('p.A', 't', i), group='g') for i in range(12)]
        rows[0]['eligible'] = False
        ranked = self.ranked(rows, max_rank=None)
        self.assertEqual((None, None, False), (ranked[0]['key'], ranked[0]['rank'], ranked[0]['selected']))
        self.assertTrue(all(r['selected'] for r in ranked[1:]))
        self.assertEqual(list(range(1, 12)), sorted(r['rank'] for r in ranked[1:]))

    def test_two_rows_that_differ_only_by_their_file_have_two_keys(self):
        a, b = row('p.A', 't', 0, file='/m1/p/A.java'), row('p.A', 't', 0, file='/m2/p/A.java')
        self.assertNotEqual(sc.rank_key(self.SEED, '7', a), sc.rank_key(self.SEED, '7', b))


class HashLinesTest(unittest.TestCase):
    def test_datapoint_and_class_lines(self):
        text = ('/m/src/test/java/p/A_SplitTest.java\tt_split_0\t0\taa\t3\tassertTrue(x);\n'
                '/m/src/test/java/p/A_SplitTest.java\tt_split_0\t1\tbb\t2\tassertTrue(y);\n'
                '#class\t/m/src/test/java/p/A_SplitTest.java\tcc\tdd\n')
        datapoints, classes = sc.parse_hash_lines(text.split('\n'))
        self.assertEqual({('m/src/test/java/p/A.java', 't_split_0', 0): 'aa',
                          ('m/src/test/java/p/A.java', 't_split_0', 1): 'bb'}, datapoints)
        self.assertEqual({'m/src/test/java/p/A.java': ('cc', 'dd')}, classes)

    def test_cases_of_hashes_use_the_class_of_the_census(self):
        rows = [row('p.A', 't', 0, file='/m/A.java')]
        datapoints = {('m/A.java', 't_split_0', 0): 'aa', ('m/Other.java', 'u_split_1', 0): 'bb'}
        counts, unknown = sc.hash_case_counts(datapoints, rows)
        self.assertEqual({('p.A', 't', 0), ('m/Other.java', 'u', 1)}, set(counts))
        self.assertEqual([], unknown)

    def test_a_datapoint_of_a_test_case_left_whole_and_an_unknown_one(self):
        rows = [row('p.A', 'setX', -1, file='/m/A.java')]
        datapoints = {('m/A.java', 'setX', 0): 'aa', ('m/A.java', 'getX', 0): 'bb'}
        counts, unknown = sc.hash_case_counts(datapoints, rows)
        self.assertEqual([('p.A', 'setX', -1)], sorted(counts))
        self.assertEqual(['m/A.java#getX'], unknown)


TRUE_TARGETS = ['assertEquals(3, CalcTest_SplitTest.three());', 'new CalcTest_SplitTest()',
                'CalcTest_SplitTest::three', '(CalcTest_SplitTest) x', 'List<CalcTest_SplitTest>',
                'CalcTest_SplitTest.class', 'com.acme.CalcTest.three()', 'Consumer<CalcTest>',
                'f(CalcTest_NormalizedTest.x, "a")', 'g(CalcTest_SplitTestPrefix.y)',
                'assertEquals("a", CalcTest.s("b")); // c', 'h("""\n x\n""", CalcTest.z)']
FALSE_TARGETS = ['assertEquals("CalcTest_SplitTest.json", name)', 'assertTrue(s.contains("CalcTest"))',
                 'OtherCalcTest.three()', 'CalcTest_SplitTestHelper.x()', 'calcTest.three()',
                 'assertTrue(x /* CalcTest */)', 'assertTrue(x); // CalcTest', "f('\"', \"CalcTest\")",
                 'h("""\n CalcTest \"""", y)']


class NamesOwnTestClassTest(unittest.TestCase):
    """Kept in step by hand with OwnTestClassTest.java (the same targets)."""

    def test_a_target_that_names_its_class_in_code(self):
        for target in TRUE_TARGETS:
            self.assertTrue(sc.names_own_test_class('com.acme.CalcTest', target), target)

    def test_a_target_that_does_not(self):
        for target in FALSE_TARGETS:
            self.assertFalse(sc.names_own_test_class('com.acme.CalcTest', target), target)

    def test_a_class_without_a_package(self):
        self.assertTrue(sc.names_own_test_class('CalcTest', 'CalcTest.x()'))


def excluded_row(clazz, test, index, target, excluded=None, **fields):
    r = dict(row(clazz, test, index, target=target), excluded=excluded)
    if excluded:
        r.update(eligible=False, key=None, rank=None, selected=False)
    r.update(fields)
    return r


class ExcludedTest(unittest.TestCase):
    NAMING = 'assertEquals(3, CalcTest.three());'

    def test_a_consistent_census(self):
        rows = [excluded_row('p.CalcTest', 't', 0, self.NAMING, sc.OWN_TEST_CLASS),
                excluded_row('p.CalcTest', 't', 1, 'assertTrue(x);')]
        self.assertEqual(([], []), (sc.excluded_differ(rows), sc.excluded_inconsistent(rows)))
        self.assertEqual('PASS', sc.excluded_verdict(2, 0, 0))

    def test_a_row_that_names_its_class_and_is_not_excluded(self):
        rows = [excluded_row('p.CalcTest', 't', 0, self.NAMING)]
        self.assertEqual(rows, sc.excluded_differ(rows))
        self.assertEqual('FAIL', sc.excluded_verdict(1, 1, 0))

    def test_a_row_excluded_without_naming_its_class(self):
        rows = [excluded_row('p.CalcTest', 't', 0, 'assertTrue(x);', sc.OWN_TEST_CLASS)]
        self.assertEqual(rows, sc.excluded_differ(rows))

    def test_an_excluded_row_that_is_eligible_ranked_or_selected(self):
        for field, value in (('eligible', True), ('rank', 1), ('selected', True), ('key', 'k')):
            rows = [excluded_row('p.CalcTest', 't', 0, self.NAMING, sc.OWN_TEST_CLASS, **{field: value})]
            self.assertEqual(rows, sc.excluded_inconsistent(rows), field)
            self.assertEqual([], sc.excluded_differ(rows))
            self.assertEqual('FAIL', sc.excluded_verdict(1, 0, 1))

    def test_a_row_without_the_field_is_read_as_not_excluded(self):
        rows = [row('p.CalcTest', 't', 0, target='assertTrue(x);')]
        self.assertEqual([], sc.excluded_differ(rows))

    def test_empty(self):
        self.assertEqual('EMPTY', sc.excluded_verdict(0, 0, 0))


LEFT_WHOLE = 'test-case-left-whole'


class ExcludedReasonsTest(unittest.TestCase):
    """Task 23: the reasons of the census since items 22 and 25 (`test-case-left-whole`, `names-own-test-class`) and
    the origin of a row (`inlinedFrom`) on the line `excluded`."""
    NAMING = 'assertEquals(3, CalcTest.three());'
    PASSING = ('4 rows, 2 excluded (test-case-left-whole: 1, names-own-test-class: 1, not-a-junit-assertion: 0), 0 with '
               'another value, 0 excluded rows eligible, ranked or selected; 2 rows from a helper method, 0 of unknown '
               'origin')

    def test_the_reason_expected_from_the_row_alone(self):
        self.assertEqual(LEFT_WHOLE, sc.expected_excluded(excluded_row('p.CalcTest', 'w', -1, 'fail();')))
        # both apply: the test case left whole is written
        self.assertEqual(LEFT_WHOLE, sc.expected_excluded(excluded_row('p.CalcTest', 'w', -1, self.NAMING)))
        self.assertEqual(sc.OWN_TEST_CLASS, sc.expected_excluded(excluded_row('p.CalcTest', 't', 0, self.NAMING)))
        self.assertIsNone(sc.expected_excluded(excluded_row('p.CalcTest', 't', 0, 'assertTrue(x);')))

    def test_a_row_left_whole_excluded_as_left_whole(self):
        rows = [excluded_row('p.CalcTest', 'w', -1, self.NAMING, LEFT_WHOLE),
                excluded_row('p.CalcTest', 'v', -1, 'fail();', LEFT_WHOLE)]
        self.assertEqual(([], []), (sc.excluded_differ(rows), sc.excluded_inconsistent(rows)))

    def test_a_row_left_whole_not_excluded_or_with_the_other_reason(self):
        for reason in (None, sc.OWN_TEST_CLASS):
            rows = [excluded_row('p.CalcTest', 'w', -1, self.NAMING, reason)]
            self.assertEqual(rows, sc.excluded_differ(rows), reason)

    def test_a_row_excluded_as_left_whole_that_is_split(self):
        rows = [excluded_row('p.CalcTest', 't', 0, 'assertTrue(x);', LEFT_WHOLE)]
        self.assertEqual(rows, sc.excluded_differ(rows))

    def test_a_census_of_the_first_task_20_with_the_three_old_reasons_fails_the_line(self):
        old = (('inlined-from-helper-method', 'check(int)'), ('origin-unknown', '<unknown>'),
               ('shown-by-method-of-test-class', None))
        rows = [excluded_row('p.CalcTest', 't', n, 'assertTrue(x);', reason, inlinedFrom=origin)
                for n, (reason, origin) in enumerate(old)]
        self.assertEqual(rows, sc.excluded_differ(rows))
        self.assertEqual(('FAIL', '3 rows, 3 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                                  'not-a-junit-assertion: 0, inlined-from-helper-method: 1, origin-unknown: 1, '
                                  'shown-by-method-of-test-class: 1), 3 '
                                  'with another value, 0 excluded rows eligible, ranked or selected; 1 rows from a helper '
                                  'method, 1 of unknown origin e.g. p.CalcTest#t[0]; p.CalcTest#t[1]'),
                         sc.excluded_line(rows))

    def test_the_line_of_a_census_that_passes(self):
        rows = [excluded_row('p.CalcTest', 'w', -1, 'fail();', LEFT_WHOLE, inlinedFrom=None),
                excluded_row('p.CalcTest', 't', 0, self.NAMING, sc.OWN_TEST_CLASS, inlinedFrom='check(int)'),
                excluded_row('p.CalcTest', 't', 1, 'assertTrue(x);', inlinedFrom='check(int)'),
                excluded_row('p.CalcTest', 't', 2, 'assertTrue(y);', inlinedFrom=None)]
        self.assertEqual(('PASS', self.PASSING), sc.excluded_line(rows))

    def test_a_row_of_unknown_origin_fails_the_line(self):
        rows = [excluded_row('p.CalcTest', 't', 0, 'assertTrue(x);', inlinedFrom='<unknown>'),
                excluded_row('p.CalcTest', 't', 1, 'assertTrue(y);', inlinedFrom=None)]
        self.assertEqual(('FAIL', '2 rows, 0 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                                  'not-a-junit-assertion: 0), 0 with another value, 0 excluded rows eligible, ranked or '
                                  'selected; 0 rows from a helper method, 1 of unknown origin e.g. p.CalcTest#t[0]'),
                         sc.excluded_line(rows))
        self.assertEqual('FAIL', sc.excluded_verdict(2, 0, 0, 1))

    def test_the_excluded_rows_are_counted_by_row(self):
        # two test cases of one name: two rows of one case, both excluded
        rows = [excluded_row('p.CalcTest', 't', 0, self.NAMING, sc.OWN_TEST_CLASS, inlinedFrom=None, testOrdinal=n)
                for n in range(2)]
        self.assertEqual('PASS', sc.excluded_line(rows)[0])
        self.assertIn('2 rows, 2 excluded (test-case-left-whole: 0, names-own-test-class: 2, not-a-junit-assertion: 0)',
                      sc.excluded_line(rows)[1])

    def test_an_excluded_row_that_is_selected_fails_the_line(self):
        rows = [excluded_row('p.CalcTest', 'w', -1, 'fail();', LEFT_WHOLE, inlinedFrom=None, selected=True)]
        status, text = sc.excluded_line(rows)
        self.assertEqual('FAIL', status)
        self.assertIn('0 with another value, 1 excluded rows eligible, ranked or selected;', text)

    def test_an_empty_census(self):
        self.assertEqual(('EMPTY', '0 rows, 0 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                                   'not-a-junit-assertion: 0), 0 with another value, 0 excluded rows eligible, ranked or '
                                   'selected; 0 rows from a helper method, 0 of unknown origin'), sc.excluded_line([]))


NOT_JUNIT = 'not-a-junit-assertion'
ENUM = os.path.join(sc.MODULE, 'src', 'main', 'java', 'star', 'tracto', 'data', 'enums', 'JUnitAssertionType.java')
# The targets of design item 26 whose first token is not the name of a JUnit assertion, and some that are
NOT_JUNIT_TARGETS = ['assert x != null;', 'assert bs.head() == E.V2;', 'assert x : "message";',
                     'this.assertThat(x).isTrue();', 'softly.assertThat(x).isTrue();', 'snapshot.assertAll();',
                     'final IllegalStateException e = assertThrows(IllegalStateException.class, () -> f());',
                     'Helper.assertEquals(1, x);', 'org.junit.assertEquals(1, x);', 'TestEvent.assertEquals(a, b);',
                     'DruidExceptionMatcher.assertThat(e);', 'failure(x);', 'assertEqualsDeep(a, b);',
                     '(assertTrue(x));', '', '  \n ',
                     # a character above U+007F is part of an identifier for the lexer, U+00A0 and U+2003 included
                     'assertEquals\u00e9(a, b);', '\u00a0assertTrue(x);', 'fail\U0001F600();', '\u2003assertTrue(x);']
JUNIT_TARGETS = ['assertEquals(1, x);', 'fail("never");', 'fail();', 'assertThat(x, is(1));',
                 'assertThat(x).isEqualTo(1);', '  \n\tassertTrue(x);', 'assertThrows(X.class, () -> f());',
                 'assertAll(() -> assertTrue(x));', 'assertTimeoutPreemptively(d, () -> f());',
                 # the lexer hides white space and comments and drops a character it has no rule for
                 ' \t\r\n\f assertTrue(x);', '/* c */ assertTrue(x);', '// c\nfail();', '#fail();', '\x0bfail();']


def enum_constants(source):
    """The constants of a Java enum, whatever their form: the entries, separated by commas outside brackets, from the
    brace that opens the enum to the semicolon (or the closing brace) that ends its constants; comments and the text of
    string literals do not count."""
    code = re.sub(r'"(?:\\.|[^"\\])*"', '""', re.sub(r'/\*.*?\*/|//[^\n]*', ' ', source, flags=re.DOTALL))
    entries, depth, current = [], 0, ''
    for c in code[code.index('{', re.search(r'\benum\b', code).end()) + 1:]:
        if depth == 0 and c in ',;}':
            entries.append(current.strip())
            current = ''
            if c != ',':
                break
            continue
        depth += (c in '([{') - (c in ')]}')
        current += c
    return [e for e in entries if e]


class NotAJUnitAssertionTest(unittest.TestCase):
    """Task 28 (design item 26): the third reason of the census, `not-a-junit-assertion`, decided from the row alone:
    the first token of the target (a leading Java identifier, else the first character that is not white space) is
    not the name of a `JUnitAssertionType`; the first reason that applies is written."""
    NAMING = 'assertEquals(3, CalcTest.three());'

    def test_the_reasons_and_their_order(self):
        self.assertEqual(NOT_JUNIT, sc.NOT_JUNIT)
        self.assertEqual((LEFT_WHOLE, sc.OWN_TEST_CLASS, NOT_JUNIT), sc.REASONS)

    def test_the_names_are_those_of_the_enum(self):
        with open(ENUM, encoding='utf-8') as f:
            names = re.findall(r'^\s*[A-Z][A-Z0-9_]*\("([^"]*)"\)\s*[,;]', f.read(), re.MULTILINE)
        # the constants are read (`NAME("assertSomething")`), not an empty list
        self.assertIn('assertEquals', names)
        self.assertIn('fail', names)
        self.assertEqual(names, list(sc.JUNIT_ASSERTIONS))
        self.assertIsInstance(sc.JUNIT_ASSERTIONS, tuple)
        # a constant written in another form, which the expression above does not read, is counted
        with open(ENUM, encoding='utf-8') as f:
            self.assertEqual(len(sc.JUNIT_ASSERTIONS), len(enum_constants(f.read())))

    def test_the_constants_of_an_enum_are_counted_whatever_their_form(self):
        source = ('package p;\n/* enum X { A, B } */\npublic enum E {\n    A("a, b;"),\n    B,\n    @Deprecated C("c") {\n'
                  '        void f() { g(1, 2); }\n    },\n    D(1, "d"), // E,\n    ;\n    private final String s;\n}\n')
        self.assertEqual(['A("")', 'B', '@Deprecated C("") {\n        void f() { g(1, 2); }\n    }', 'D(1, "")'],
                         enum_constants(source))
        self.assertEqual(['A', 'B'], enum_constants('enum F { A, B }'))

    def test_the_first_token(self):
        for target, token in (('assertEquals(1, x);', 'assertEquals'), ('  \n\tfail();', 'fail'),
                              ('assert x != null;', 'assert'), ('this.assertThat(x);', 'this'),
                              ('final X e = assertThrows(X.class, () -> f());', 'final'),
                              ('org.junit.assertEquals(1, x);', 'org'), ('$x.assertTrue(y);', '$x'),
                              ('_a1.b();', '_a1'), ('assertEquals2(x);', 'assertEquals2'), ('(x).y();', '('),
                              ('@A x', '@'), ('1 + 2', '1'), ('', None), ('  \n ', None)):
            self.assertEqual(token, sc.first_token(target), repr(target))

    def test_the_first_token_of_the_lexer(self):
        # The first token of the module's lexer (Antlr4Utils.tokenizeSnippet, tmp/gen/ab/sel5.jar), recorded on
        # 2026-12-16 for each of these texts: a character above U+007F is part of an identifier (U+00A0, U+2003, U+0085
        # too); white space is space, tab, line feed, carriage return and form feed; comments are hidden; a character
        # without a rule (another control character, `#`, `\`, a backtick) is dropped
        for target, token in (('assertEquals\u00e9(a, b);', 'assertEquals\u00e9'), ('\u00a0assertTrue(x);', '\u00a0assertTrue'),
                              ('assertTrue\u00a0(x);', 'assertTrue\u00a0'), ('\u0430\u0441\u0441(x);', '\u0430\u0441\u0441'),
                              ('fail\U0001F600();', 'fail\U0001F600'), ('\u2003assertTrue(x);', '\u2003assertTrue'),
                              ('\x85assertTrue(x);', '\x85assertTrue'), ('\u200bassertTrue(x);', '\u200bassertTrue'),
                              (' \t\r\n\f assertTrue(x);', 'assertTrue'), ('/* c */ assertTrue(x);', 'assertTrue'),
                              ('// c\nassertTrue(x);', 'assertTrue'), ('/** doc */fail();', 'fail'),
                              ('/* unterminated assertTrue(x);', '/'), ('/*/fail();', '/'), ('#assertTrue(x);', 'assertTrue'),
                              ('\\assertTrue(x);', 'assertTrue'), ('`fail();', 'fail'), ('\x01fail();', 'fail'),
                              ('\x0bassertTrue(x);', 'assertTrue'), ('\x7ffail();', 'fail'), ('# \x00 /**/ fail', 'fail')):
            self.assertEqual(token, sc.first_token(target), repr(target))

    def test_where_the_tool_differs_from_the_lexer(self):
        # An unfinished literal at the start: the lexer drops it and the character after it (here `"x` and the line
        # feed), and its first token is `assertTrue`; the tool takes `"`. A target printed by JavaParser never starts so
        self.assertEqual('"', sc.first_token('"x\nassertTrue(y);'))
        self.assertEqual("'", sc.first_token("'\nfail();"))
        # The lexer's token is longer, and neither is a JUnit name (lexer: `"s"`, `1.5f`, `->`, `...`, `non-sealed`)
        for target, token in (('"s".equals(x);', '"'), ('1.5f', '1'), ('->', '-'), ('...', '.'), ('non-sealed', 'non')):
            self.assertEqual(token, sc.first_token(target), target)

    def test_a_target_that_does_not_start_with_a_junit_assertion(self):
        for target in NOT_JUNIT_TARGETS:
            self.assertEqual(NOT_JUNIT, sc.expected_excluded(excluded_row('p.CalcTest', 't', 0, target)), repr(target))

    def test_a_target_that_starts_with_a_junit_assertion(self):
        for target in JUNIT_TARGETS:
            self.assertIsNone(sc.expected_excluded(excluded_row('p.CalcTest', 't', 0, target)), repr(target))

    def test_the_first_reason_that_applies_is_written(self):
        self.assertEqual(LEFT_WHOLE, sc.expected_excluded(excluded_row('p.CalcTest', 'w', -1, 'assert x;')))
        for target in ('CalcTest.assertEquals(1, x);', 'assert CalcTest.three() == 3;'):
            self.assertEqual(sc.OWN_TEST_CLASS, sc.expected_excluded(excluded_row('p.CalcTest', 't', 0, target)), target)

    def test_the_line_of_a_census_with_the_three_reasons(self):
        rows = [excluded_row('p.CalcTest', 'w', -1, 'assert x;', LEFT_WHOLE, inlinedFrom=None),
                excluded_row('p.CalcTest', 't', 0, self.NAMING, sc.OWN_TEST_CLASS, inlinedFrom=None),
                excluded_row('p.CalcTest', 't', 1, 'assert x != null;', NOT_JUNIT, inlinedFrom=None),
                excluded_row('p.CalcTest', 't', 2, 'TestEvent.assertEquals(a, b);', NOT_JUNIT, inlinedFrom='check(int)'),
                excluded_row('p.CalcTest', 't', 3, 'assertTrue(x);', inlinedFrom=None)]
        self.assertEqual(([], []), (sc.excluded_differ(rows), sc.excluded_inconsistent(rows)))
        self.assertEqual(('PASS', '5 rows, 4 excluded (test-case-left-whole: 1, names-own-test-class: 1, '
                                  'not-a-junit-assertion: 2), 0 with another value, 0 excluded rows eligible, ranked or '
                                  'selected; 1 rows from a helper method, 0 of unknown origin'), sc.excluded_line(rows))

    def test_a_census_of_the_code_before_fails_on_its_rows_that_start_with_assert(self):
        # the module before item 26 left these rows eligible, and the ranking selected them
        rows = [excluded_row('p.BitSetTest', 'testEnums', 0, 'assert bs.head() == E.V2;', inlinedFrom=None),
                excluded_row('p.BitSetTest', 'testEnums', 1, 'assertTrue(x);', inlinedFrom=None),
                excluded_row('p.BitSetTest', 'testEnums', 2, 'assert !bs.contains(E.V2);', inlinedFrom=None)]
        self.assertEqual([rows[0], rows[2]], sc.excluded_differ(rows))
        self.assertEqual(('FAIL', '3 rows, 0 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                                  'not-a-junit-assertion: 0), 2 with another value, 0 excluded rows eligible, ranked or '
                                  'selected; 0 rows from a helper method, 0 of unknown origin e.g. '
                                  'p.BitSetTest#testEnums[0]; p.BitSetTest#testEnums[2]'), sc.excluded_line(rows))

    def test_a_row_excluded_as_not_a_junit_assertion_with_another_reason(self):
        for clazz, test, index, target in (('p.CalcTest', 't', 0, 'assertTrue(x);'),  # starts with a JUnit assertion
                                           ('p.CalcTest', 't', 0, 'assert CalcTest.x();'),  # names its class first
                                           ('p.CalcTest', 'w', -1, 'assert x;')):  # left whole first
            rows = [excluded_row(clazz, test, index, target, NOT_JUNIT, inlinedFrom=None)]
            self.assertEqual(rows, sc.excluded_differ(rows), target)
            self.assertEqual('FAIL', sc.excluded_line(rows)[0], target)

    def test_an_excluded_row_that_is_eligible_ranked_or_selected(self):
        for field, value in (('eligible', True), ('rank', 1), ('selected', True), ('key', 'k')):
            rows = [excluded_row('p.CalcTest', 't', 0, 'assert x;', NOT_JUNIT, inlinedFrom=None, **{field: value})]
            self.assertEqual(([], rows), (sc.excluded_differ(rows), sc.excluded_inconsistent(rows)), field)
            status, text = sc.excluded_line(rows)
            self.assertEqual('FAIL', status, field)
            self.assertIn('0 with another value, 1 excluded rows eligible, ranked or selected;', text)


class GenerationFixture(unittest.TestCase):
    """A generation `tmp/gen/ab/L/7/output` (and a full generation `tmp/gen/ab/R/7/output`, the reference) under a
    temporary module folder. The two datasets of each go through a stand-in of `DatapointHashes.java` (the hashes are
    given here), so the test runs offline."""
    SEED, PROJECT = 20261211, '7'
    FILE = '/src/test/java/p/CalcTest.java'
    SPLIT_FILE = '/src/test/java/p/CalcTest_SplitTest.java'
    TARGETS = ['assertTrue(x);', 'assertTrue(y);', 'assert x != null;']

    def setUp(self):
        self.folder = tempfile.mkdtemp()
        self.module, self.hashes_function = sc.MODULE, sc.dataset_hashes
        sc.MODULE = self.folder
        self.hashes = {}
        sc.dataset_hashes = self.fake_hashes
        # the default jar must exist (the stand-in of DatapointHashes does not read it)
        self.jar = os.path.join(self.folder, sc.DEFAULT_JAR)
        self.write(self.jar, '')

    def tearDown(self):
        sc.MODULE, sc.dataset_hashes = self.module, self.hashes_function
        shutil.rmtree(self.folder)

    def fake_hashes(self, files, jar):
        datapoints, classes = {}, {}
        for path in files:
            d, c = self.hashes[path]
            datapoints.update(d)
            classes.update(c)
        return datapoints, classes

    def output(self, label):
        return os.path.join(self.folder, 'tmp', 'gen', 'ab', label, self.PROJECT, 'output')

    def write(self, path, content):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'w', encoding='utf-8') as f:
            f.write(content if isinstance(content, str) else json.dumps(content))

    def rows(self, new_tests=False):
        """Two selected rows (one copied from the helper `check(int)`) and one excluded as not a JUnit assertion."""
        rows = [excluded_row('p.CalcTest', 't', 0, self.TARGETS[0], inlinedFrom=None, file=self.FILE),
                excluded_row('p.CalcTest', 't', 1, self.TARGETS[1], inlinedFrom='check(int)', file=self.FILE),
                excluded_row('p.CalcTest', 't', 2, self.TARGETS[2], NOT_JUNIT, inlinedFrom=None, file=self.FILE)]
        limit = None if new_tests else 10
        for r, (key, rank, selected) in zip(rows, sc.recompute_ranks(rows, self.SEED, self.PROJECT, limit)):
            r['key'], r['rank'], r['selected'] = key, rank, selected
        return rows

    def dataset(self, label, kind, indexes, extra=()):
        """A dataset of the kind with the datapoints of the split test cases `indexes`, and one datapoint for each
        identifier of `extra` (a name that is neither a split test case nor a test case of the census)."""
        path = os.path.join(self.output(label), f'raw-{kind}-dataset-training', self.PROJECT,
                            f'{kind}-datapoints-{self.PROJECT}-0.json')
        self.write(path,
                   [{'testClass': {'identifier': 'CalcTest_SplitTest', 'packageIdentifier': 'p', 'filePath': self.SPLIT_FILE,
                                   'auxiliaryMethods': [helper('check', 'private void check(int x)', [parameter('int')])],
                                   'setupTearDownMethods': []},
                     'datapoints': [{'testPrefix': {'identifier': f't_split_{i}'}, 'target': self.TARGETS[i]}
                                    for i in indexes]
                                   + [{'testPrefix': {'identifier': name}, 'target': 'assertTrue(z);'} for name in extra]}])
        key = sc.file_key(self.SPLIT_FILE)
        self.hashes[path] = ({**{(key, f't_split_{i}', 0): f'{kind}{i}' for i in indexes},
                              **{(key, name, 0): f'{kind}-{name}' for name in extra}}, {key: ('c', 'f')})

    def generation(self, new_tests=False, indexes=(0, 1), extra=()):
        """The generation with the selection: the census, the statistics, the two datasets."""
        here = self.output('L')
        self.write(os.path.join(here, 'oracles-census', self.PROJECT, f'census-{self.PROJECT}.jsonl'),
                   ''.join(json.dumps(r) + '\n' for r in self.rows(new_tests)))
        self.write(os.path.join(here, 'statistics-oracles-dataset-training', self.PROJECT,
                                f'statistics-{self.PROJECT}.json'), {'selectedWithoutDatapoint': []})
        for kind in sc.KINDS:
            self.dataset('L', kind, indexes, extra)

    def reference(self, indexes=(0, 1, 2), extra=()):
        """The full generation: every split test case and its datapoints."""
        self.write(os.path.join(self.output('R'), 'test-split', self.PROJECT, 'regular', 'src', 'test', 'java', 'p',
                                'CalcTest_SplitTest.java'),
                   'package p;\npublic class CalcTest_SplitTest {\n'
                   + ''.join(f'  @Test public void t_split_{i}() {{}}\n' for i in range(3)) + '}\n')
        for kind in sc.KINDS:
            self.dataset('R', kind, indexes, extra)
        return os.path.join('tmp', 'gen', 'ab', 'R', self.PROJECT, 'output')

    def main(self, *options):
        out, err = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            status = sc.main(['selection_check.py', self.PROJECT, 'L', *options])
        return status, out.getvalue().splitlines(), err.getvalue()


class RunWithoutReferenceTest(GenerationFixture):
    """Task 28: `--reference` has no default; without it every check that compares with a reference prints
    `SKIP (no reference)` and does not fail, the checks that read the generation alone run as with a reference."""

    def test_no_default_reference(self):
        self.assertFalse(hasattr(sc, 'DEFAULT_REFERENCE'))
        self.assertNotIn('issta2027/run', sc.__doc__)

    def test_the_lines_of_the_reference_skip_and_the_others_pass(self):
        self.generation()
        status, lines, err = self.main()
        excluded = ('PASS 7 L excluded: 3 rows, 1 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                    'not-a-junit-assertion: 1), 0 with another value, 0 excluded rows eligible, ranked or selected; 1 rows '
                    'from a helper method, 0 of unknown origin')
        self.assertEqual(['PASS 7 L census: 3 rows, 2 selected',
                          'PASS 7 L ranks: 2 eligible rows (seed 20261211, max rank 10), 0 with another key, rank or selected',
                          excluded,
                          'SKIP 7 L census complete: no reference',
                          'SKIP 7 L targets: no reference',
                          'PASS 7 L selected without datapoint: 0 in the statistics, 0 selected rows minus the datapoints here',
                          'PASS 7 L origins: 1 selected rows from a helper method, 1 helpers, 0 not found, 0 with a body',
                          'SKIP 7 L selected oracles: no reference',
                          'SKIP 7 L class records oracles: no reference',
                          'SKIP 7 L selected tokens: no reference',
                          'SKIP 7 L class records tokens: no reference',
                          'PASS 7 L identifiers oracles: 2 datapoints here: 0 identifiers neither a split test case nor a '
                          'test case left whole of the census; no reference',
                          'PASS 7 L identifiers tokens: 2 datapoints here: 0 identifiers neither a split test case nor a '
                          'test case left whole of the census; no reference',
                          'PASS 7 L only selected oracles: 2 datapoints, 0 of a row that is not selected',
                          'PASS 7 L only selected tokens: 2 datapoints, 0 of a row that is not selected'], lines)
        self.assertEqual((0, ''), (status, err))

    def test_a_check_that_reads_the_generation_alone_still_fails(self):
        # a datapoint of the row that is not selected (the excluded one), in both datasets
        self.generation(indexes=(0, 1, 2))
        status, lines, _ = self.main()
        self.assertEqual(1, status)
        self.assertIn('FAIL 7 L only selected oracles: 3 datapoints, 1 of a row that is not selected e.g. '
                      "('p.CalcTest', 't', 2)", lines)
        self.assertIn('FAIL 7 L only selected tokens: 3 datapoints, 1 of a row that is not selected e.g. '
                      "('p.CalcTest', 't', 2)", lines)
        self.assertEqual([], [l for l in lines if l.startswith('SKIP') and not l.endswith(': no reference')])

    def test_a_generation_without_a_tokens_dataset_fails(self):
        self.generation()
        shutil.rmtree(os.path.join(self.output('L'), 'raw-tokens-dataset-training'))
        status, lines, _ = self.main()
        self.assertEqual(1, status)
        self.assertIn('EMPTY 7 L only selected tokens: 0 datapoints, 0 of a row that is not selected', lines)
        self.assertIn('EMPTY 7 L identifiers tokens: 0 datapoints here: 0 identifiers neither a split test case nor a '
                      'test case left whole of the census; no reference', lines)

    def test_the_census_of_the_code_before_fails_on_the_line_excluded(self):
        self.generation()
        census = os.path.join(self.output('L'), 'oracles-census', self.PROJECT, f'census-{self.PROJECT}.jsonl')
        rows = self.rows()
        rows[2].update(excluded=None)  # the module before item 26: no reason
        self.write(census, ''.join(json.dumps(r) + '\n' for r in rows))
        status, lines, _ = self.main()
        self.assertEqual(1, status)
        self.assertIn('FAIL 7 L excluded: 3 rows, 0 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                      'not-a-junit-assertion: 0), 1 with another value, 0 excluded rows eligible, ranked or selected; 1 '
                      'rows from a helper method, 0 of unknown origin e.g. p.CalcTest#t[2]', lines)

    def test_new_tests_without_reference(self):
        self.generation(new_tests=True)
        new_tests = os.path.join(self.folder, 'new-tests.txt')
        self.write(new_tests, 'p.CalcTest#t\n')
        status, lines, _ = self.main('--new-tests', new_tests)
        self.assertIn('PASS 7 L ranks: 2 eligible rows (seed 20261211, max rank none), 0 with another key, rank or selected',
                      lines)
        self.assertIn('SKIP 7 L new tests oracles: no reference; 2 datapoints here: 0 of another test', lines)
        self.assertIn('SKIP 7 L new tests tokens: no reference; 2 datapoints here: 0 of another test', lines)
        self.assertEqual(0, status)

    def test_new_tests_without_reference_with_a_datapoint_of_another_test(self):
        # the half of the line that reads the generation alone still judges: a datapoint of a test that is not new
        self.generation(new_tests=True)
        new_tests = os.path.join(self.folder, 'new-tests.txt')
        self.write(new_tests, 'p.CalcTest#u\n')
        status, lines, _ = self.main('--new-tests', new_tests)
        self.assertIn("FAIL 7 L new tests oracles: no reference; 2 datapoints here: 2 of another test e.g. "
                      "('p.CalcTest', 't', 0); ('p.CalcTest', 't', 1)", lines)
        self.assertEqual(1, status)

    def test_a_reference_that_does_not_exist_is_an_error(self):
        self.generation()
        status, lines, err = self.main('--reference', 'tmp/gen/ab/nowhere/7/output')
        self.assertEqual(2, status)
        self.assertEqual([], lines)
        self.assertIn(os.path.join(self.folder, 'tmp/gen/ab/nowhere/7/output'), err)


class RunWithReferenceTest(GenerationFixture):
    """Task 28: with `--reference` every line compares as before (no line says `no reference`)."""

    def test_every_line_compares_with_the_reference(self):
        self.generation()
        status, lines, err = self.main('--reference', self.reference())
        self.assertEqual(['PASS 7 L census: 3 rows, 2 selected',
                          'PASS 7 L ranks: 2 eligible rows (seed 20261211, max rank 10), 0 with another key, rank or selected',
                          'PASS 7 L excluded: 3 rows, 1 excluded (test-case-left-whole: 0, names-own-test-class: 0, '
                          'not-a-junit-assertion: 1), 0 with another value, 0 excluded rows eligible, ranked or selected; 1 '
                          'rows from a helper method, 0 of unknown origin',
                          'PASS 7 L census complete: 0 missing, 0 extra, 0 rows of a test case left whole not compared',
                          'PASS 7 L targets: 3 rows with a datapoint in the reference, 0 with another target',
                          'PASS 7 L selected without datapoint: 0 in the statistics, 0 selected rows minus the datapoints here',
                          'PASS 7 L origins: 1 selected rows from a helper method, 1 helpers, 0 not found, 0 with a body',
                          'PASS 7 L selected oracles: 2 selected: 2 same, 0 different, 0 only in the reference, 0 only here, '
                          '0 in neither',
                          'PASS 7 L class records oracles: 1 classes here: 1 same, 0 different, 0 not in the reference',
                          'PASS 7 L selected tokens: 2 selected: 2 same, 0 different, 0 only in the reference, 0 only here, '
                          '0 in neither',
                          'PASS 7 L class records tokens: 1 classes here: 1 same, 0 different, 0 not in the reference',
                          'PASS 7 L identifiers oracles: 2 datapoints here and 3 in the reference: 0 identifiers here and 0 '
                          'in the reference neither a split test case nor a test case left whole of the census',
                          'PASS 7 L identifiers tokens: 2 datapoints here and 3 in the reference: 0 identifiers here and 0 '
                          'in the reference neither a split test case nor a test case left whole of the census',
                          'PASS 7 L only selected oracles: 2 datapoints, 0 of a row that is not selected',
                          'PASS 7 L only selected tokens: 2 datapoints, 0 of a row that is not selected'], lines)
        self.assertEqual((0, ''), (status, err))

    def test_new_tests_with_the_reference(self):
        self.generation(new_tests=True)
        new_tests = os.path.join(self.folder, 'new-tests.txt')
        self.write(new_tests, 'p.CalcTest#t\n')
        status, lines, _ = self.main('--reference', self.reference(), '--new-tests', new_tests)
        for kind in sc.KINDS:
            self.assertIn(f'PASS 7 L new tests {kind}: 2 datapoints here: 0 of another test, 0 of the 3 reference '
                          f'datapoints of a new test not generated, 1 left out because their row is excluded', lines)
        self.assertEqual(0, status)


class IdentifiersTest(GenerationFixture):
    """Fix round 1 of Task 28: the line `identifiers <kind>` fails on a datapoint whose identifier is neither a split
    test case nor a test case left whole of the census (here, or in the reference when one is given), and is EMPTY when
    it judged no datapoint; with and without a reference, for both kinds."""
    TEXT = 'neither a split test case nor a test case left whole of the census'
    UNKNOWN = 'src/test/java/p/CalcTest.java#getX'

    def failing(self, lines):
        return [l for l in lines if not l.startswith(('PASS', 'SKIP'))]

    def test_an_unknown_identifier_here_without_a_reference(self):
        self.generation(extra=('getX',))
        status, lines, _ = self.main()
        self.assertEqual([f'FAIL 7 L identifiers {kind}: 3 datapoints here: 1 identifiers {self.TEXT}; no reference e.g. '
                          f'{self.UNKNOWN}' for kind in sc.KINDS], self.failing(lines))
        self.assertEqual(1, status)

    def test_an_unknown_identifier_here_with_a_reference(self):
        self.generation(extra=('getX',))
        status, lines, _ = self.main('--reference', self.reference())
        self.assertEqual([f'FAIL 7 L identifiers {kind}: 3 datapoints here and 3 in the reference: 1 identifiers here and '
                          f'0 in the reference {self.TEXT} e.g. {self.UNKNOWN}' for kind in sc.KINDS], self.failing(lines))
        self.assertEqual(1, status)

    def test_an_unknown_identifier_in_the_reference(self):
        self.generation()
        status, lines, _ = self.main('--reference', self.reference(extra=('getX',)))
        self.assertEqual([f'FAIL 7 L identifiers {kind}: 2 datapoints here and 4 in the reference: 0 identifiers here and '
                          f'1 in the reference {self.TEXT} e.g. {self.UNKNOWN}' for kind in sc.KINDS], self.failing(lines))
        self.assertEqual(1, status)

    def test_no_datapoint_judged_without_a_reference(self):
        self.generation(indexes=())
        status, lines, _ = self.main()
        for kind in sc.KINDS:
            self.assertIn(f'EMPTY 7 L identifiers {kind}: 0 datapoints here: 0 identifiers {self.TEXT}; no reference', lines)
        self.assertEqual(1, status)

    def test_no_datapoint_judged_with_a_reference(self):
        self.generation(indexes=())
        status, lines, _ = self.main('--reference', self.reference(indexes=()))
        for kind in sc.KINDS:
            self.assertIn(f'EMPTY 7 L identifiers {kind}: 0 datapoints here and 0 in the reference: 0 identifiers here '
                          f'and 0 in the reference {self.TEXT}', lines)
        self.assertEqual(1, status)

    def test_the_datapoints_of_the_reference_are_judged_when_there_is_none_here(self):
        self.generation(indexes=())
        status, lines, _ = self.main('--reference', self.reference())
        for kind in sc.KINDS:
            self.assertIn(f'PASS 7 L identifiers {kind}: 0 datapoints here and 3 in the reference: 0 identifiers here and '
                          f'0 in the reference {self.TEXT}', lines)


class JarTest(GenerationFixture):
    """Ruling on Task 28: the default jar is the jar Maven builds for the module; a jar that does not exist (given or
    default) stops the tool before any work, with a message and exit 2, not with a RuntimeError of DatapointHashes."""
    JAR = 'target/tracto-jar-with-dependencies.jar'

    def test_the_default_jar_is_the_jar_of_the_module(self):
        self.assertTrue(sc.DEFAULT_JAR.endswith(self.JAR), sc.DEFAULT_JAR)
        self.assertNotIn('cand5', sc.__doc__ + sc.DEFAULT_JAR)

    def assert_stopped(self, result, jar):
        status, lines, err = result
        self.assertEqual((2, []), (status, lines))
        for text in (jar, '--jar', 'build the module'):
            self.assertIn(text, err)

    def test_a_missing_default_jar_is_an_error(self):
        self.generation()
        os.remove(self.jar)
        self.assert_stopped(self.main(), os.path.join(self.folder, self.JAR))

    def test_a_missing_given_jar_is_an_error(self):
        self.generation()
        self.assert_stopped(self.main('--jar', 'tmp/nowhere.jar'), os.path.join(self.folder, 'tmp/nowhere.jar'))
        self.assert_stopped(self.main('--jar', '/nowhere/x.jar', '--reference', self.reference()), '/nowhere/x.jar')

    def test_a_given_jar_that_exists_is_taken(self):
        self.generation()
        os.remove(self.jar)
        other = os.path.join(self.folder, 'other.jar')
        self.write(other, '')
        status, lines, err = self.main('--jar', other)
        self.assertEqual((0, ''), (status, err))
        self.assertIn('PASS 7 L only selected tokens: 2 datapoints, 0 of a row that is not selected', lines)


class CensusWithoutOriginTest(unittest.TestCase):
    """Task 23: a census without the field `inlinedFrom` (the module before Task 20) is refused with one line."""

    def setUp(self):
        self.folder = tempfile.mkdtemp()
        self.module = sc.MODULE
        sc.MODULE = self.folder

    def tearDown(self):
        sc.MODULE = self.module
        shutil.rmtree(self.folder)

    def census(self, rows):
        folder = os.path.join(self.folder, 'tmp', 'gen', 'ab', 'L', '7', 'output', 'oracles-census', '7')
        os.makedirs(folder)
        with open(os.path.join(folder, 'census-7.jsonl'), 'w', encoding='utf-8') as f:
            f.writelines(json.dumps(r) + '\n' for r in rows)

    def test_the_rows_without_the_field(self):
        rows = [excluded_row('p.A', 't', 0, 'assertTrue(x);'), excluded_row('p.A', 't', 1, 'assertTrue(x);', inlinedFrom=None)]
        self.assertEqual(rows[:1], sc.without_origin(rows))

    def test_a_census_without_the_field_is_refused_with_one_line(self):
        self.census([excluded_row('p.A', 't', 0, 'assertTrue(x);'), excluded_row('p.A', 't', 1, 'assertTrue(y);'),
                     excluded_row('p.A', 't', 2, 'assertTrue(z);', inlinedFrom=None)])
        lines = []
        self.assertEqual(1, sc.run('7', 'L', 'reference', None, 'x.jar', out=lines.append))
        self.assertEqual(['FAIL 7 L census: 2 of 3 rows without the field inlinedFrom (a census of the module before '
                          'Task 20): refused, nothing checked e.g. p.A#t[0]; p.A#t[1]'], lines)

    def test_the_exit_status_is_1(self):
        self.census([excluded_row('p.A', 't', 0, 'assertTrue(x);')])
        # the default jar must exist, or the tool stops before reading the census (ruling on Task 28)
        jar = os.path.join(self.folder, sc.DEFAULT_JAR)
        os.makedirs(os.path.dirname(jar), exist_ok=True)
        open(jar, 'w').close()
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            status = sc.main(['selection_check.py', '7', 'L'])
        self.assertEqual(1, status)
        self.assertEqual(1, len(out.getvalue().splitlines()), out.getvalue())


def parameter(type_, array_level=0):
    """A parameter record as the class record writes it: the type as written, its arrays in `arrayLevel`."""
    return {'name': 'p', 'type': {'identifier': type_, 'fullyQualifiedIdentifiers': [], 'isVoid': False,
                                  'isPrimitive': type_ in ('int', 'boolean', 'long', 'byte'), 'isGeneric': False,
                                  'arrayLevel': array_level, 'clazzes': []}}


def helper(identifier, signature, parameters, body=None):
    """A method record of `auxiliaryMethods` (`signature` is the declaration as the record writes it)."""
    return {'identifier': identifier, 'annotations': [], 'modifiers': ['private'], 'signature': signature,
            'thrownExceptions': [], 'parameters': parameters, 'returnType': {'identifier': 'void', 'isVoid': True},
            'javadoc': '', 'body': None if body is None else signature + body, 'invokedMethods': None}


class OriginsTest(unittest.TestCase):
    """Final review of the round, Important 1: the helper an oracle is copied from (`inlinedFrom`) is a record of the
    class record of its class without body."""

    # The forms of the census (JavaParser's getSignature().asString() of the helper) and the records they name
    RECORDS = [
        ('check(Invocation)', helper('check', 'private void check(Invocation invocation)', [parameter('Invocation')])),
        ('assertExpr(String, Object, Expr.ObjectBinding, ExprMacroTable)', helper(
            'assertExpr', 'public static void assertExpr(final String expression, @Nullable final Object expectedResult, '
                          'Expr.ObjectBinding bindings, ExprMacroTable macroTable)',
            [parameter('String'), parameter('Object'), parameter('Expr.ObjectBinding'), parameter('ExprMacroTable')])),
        ('doTest(ClusterBy, boolean, Iterable, BiConsumer)', helper(
            'doTest', 'private void doTest(ClusterBy clusterBy, boolean descending, Iterable<Pair<String, Integer>> rows, '
                      'BiConsumer<Long, List<Object>> check)',
            [parameter('ClusterBy'), parameter('boolean'), parameter('Iterable<Pair<String, Integer>>'),
             parameter('BiConsumer<Long, List<Object>>')])),
        ('testRotation(int, int, Map.Entry)', helper(
            'testRotation', 'void testRotation(int expectedX, int expectedY, @NotNull Map.Entry<Integer, Integer> coordinates)',
            [parameter('int'), parameter('int'), parameter('Map.Entry<Integer, Integer>')])),
        # an array: its levels in arrayLevel
        ('checkBinary(int[][], String)', helper('checkBinary', 'private void checkBinary(int[][] expected, String s)',
                                                [parameter('int', 2), parameter('String')])),
        # a variable arity parameter: `...` in the signature only (arrayLevel 0), an array in the census
        ('assertClosed(TestCloseable[])', helper('assertClosed', 'private static void assertClosed(final TestCloseable... closeables)',
                                                 [parameter('TestCloseable')])),
        ('validateConstantExpression(String, Object[])', helper(
            'validateConstantExpression', 'private void validateConstantExpression(String expression, Object... args) throws Exception',
            [parameter('String'), parameter('Object')])),
        ('testFullRead(byte[][], byte[])', helper('testFullRead', 'void testFullRead(byte[][] chunks, @Size(max = 3) byte... expected)',
                                                  [parameter('byte', 2), parameter('byte')])),
        # JavaParser keeps the type arguments of an array of a generic type (`List<String>[]`) and of a scope
        ('merge(List<String>[], Outer<String>.Inner)', helper(
            'merge', 'void merge(List<String>[] lists, Outer<String>.Inner<Integer> inner)',
            [parameter('List<String>', 1), parameter('Outer<String>.Inner<Integer>')])),
    ]

    def test_the_signature_of_a_record_is_the_one_of_the_census(self):
        for census, record in self.RECORDS:
            self.assertEqual(sc.comparable_signature(census), sc.comparable_signature(sc.record_signature(record)), census)

    def test_another_signature_is_not_the_one_of_the_census(self):
        records = dict(self.RECORDS)
        for census, other in (('check(Invocation[])', 'check(Invocation)'), ('checkBinary(int[], String)', 'checkBinary(int[][], String)'),
                              ('assertClosed(TestCloseable)', 'assertClosed(TestCloseable[])'),
                              ('doTest(ClusterBy, Iterable, BiConsumer)', 'doTest(ClusterBy, boolean, Iterable, BiConsumer)')):
            self.assertNotEqual(sc.comparable_signature(census), sc.comparable_signature(sc.record_signature(records[other])),
                                census)

    def test_a_form_of_the_own_test_class_is_its_name(self):
        record = helper('compare', 'private void compare(CalcTest_SplitTest other)', [parameter('CalcTest_SplitTest')])
        self.assertEqual(sc.comparable_signature('compare(CalcTest)', 'CalcTest'),
                         sc.comparable_signature(sc.record_signature(record), 'CalcTest'))

    def rows(self):
        return [excluded_row('p.CalcTest', 't', 0, 'assertTrue(x);', inlinedFrom='check(Invocation)'),
                excluded_row('p.CalcTest', 't', 1, 'assertTrue(y);', inlinedFrom='check(Invocation)'),
                excluded_row('p.CalcTest', 'u', 0, 'assertTrue(z);', inlinedFrom='assertClosed(TestCloseable[])'),
                excluded_row('p.CalcTest', 'u', 1, 'assertTrue(z);', inlinedFrom=None),
                excluded_row('p.CalcTest', 'v', 0, 'assertTrue(w);', inlinedFrom='<unknown>'),
                excluded_row('p.CalcTest', 'w', 0, 'assertTrue(w);', inlinedFrom='gone(int)', selected=False)]

    @staticmethod
    def helpers(**bodies):
        """file key -> {comparable signature: whether the record has a body} for p.CalcTest."""
        return {'src/test/java/p/CalcTest.java': {sc.comparable_signature(signature, 'CalcTest'): body
                                                   for signature, body in bodies.items()}}

    def test_the_helpers_of_the_selected_rows_are_records_without_body(self):
        helpers = self.helpers(**{'check(Invocation)': False, 'assertClosed(TestCloseable[])': False, 'limit()': True})
        self.assertEqual(('PASS', '3 selected rows from a helper method, 2 helpers, 0 not found, 0 with a body'),
                         sc.origins_line(self.rows(), helpers))

    def test_a_helper_that_is_not_a_record_of_the_class_record(self):
        status, text = sc.origins_line(self.rows(), self.helpers(**{'check(Invocation)': False}))
        self.assertEqual('FAIL', status)
        self.assertEqual('3 selected rows from a helper method, 2 helpers, 1 not found, 0 with a body e.g. '
                         'src/test/java/p/CalcTest.java#assertClosed(TestCloseable[])', text)

    def test_a_helper_with_a_body(self):
        status, text = sc.origins_line(self.rows(), self.helpers(**{'check(Invocation)': True,
                                                                     'assertClosed(TestCloseable[])': False}))
        self.assertEqual(('FAIL', '3 selected rows from a helper method, 2 helpers, 0 not found, 1 with a body e.g. '
                                  'src/test/java/p/CalcTest.java#check(Invocation)'), (status, text))

    def test_the_rows_of_a_class_without_a_class_record_are_not_judged(self):
        rows = self.rows() + [excluded_row('p.OtherTest', 't', 0, 'assertTrue(x);', inlinedFrom='check(int)')]
        helpers = self.helpers(**{'check(Invocation)': False, 'assertClosed(TestCloseable[])': False})
        self.assertEqual(('PASS', '3 selected rows from a helper method, 2 helpers, 0 not found, 0 with a body; 1 rows '
                                  'not judged: their class has no class record here'), sc.origins_line(rows, helpers))
        self.assertEqual(('EMPTY', '0 selected rows from a helper method, 0 helpers, 0 not found, 0 with a body; 1 rows '
                                   'not judged: their class has no class record here'),
                         sc.origins_line(rows[-1:], helpers))

    def test_no_selected_row_from_a_helper_method(self):
        self.assertEqual(('SKIP', 'no selected row from a helper method'), sc.origins_line(self.rows()[3:], {}))

    def test_the_helpers_of_the_class_records_of_an_oracles_dataset(self):
        folder = tempfile.mkdtemp()
        try:
            path = os.path.join(folder, 'oracles-datapoints-1-0.json')
            with open(path, 'w', encoding='utf-8') as f:
                json.dump([{'testClass': {'identifier': 'CalcTest_SplitTest', 'packageIdentifier': 'p',
                                          'filePath': '/src/test/java/p/CalcTest_SplitTest.java', 'testCases': [],
                                          'auxiliaryMethods': [dict(self.RECORDS[0][1]),
                                                               helper('limit', 'int limit()', [], '{\n    return 3;\n}')],
                                          'setupTearDownMethods': [helper('setUp', 'public void setUp()', [])]},
                            'datapoints': [{'testPrefix': {'identifier': 't_split_0'}, 'target': 'assertTrue(x);'}]}], f)
            found = sc.oracle_datapoints([path], [])
            self.assertEqual({'src/test/java/p/CalcTest.java': {'check(Invocation)': False, 'limit()': True, 'setUp()': False}},
                             found.helpers)
        finally:
            shutil.rmtree(folder)


class NewTestsExcludedTest(unittest.TestCase):
    def test_a_reference_datapoint_of_an_excluded_row_is_not_missing(self):
        reference = [('p.A', 't', 0), ('p.A', 't', 1)]
        here = [('p.A', 't', 1)]
        excluded = {('p.A', 't', 0)}
        self.assertEqual([], sc.new_tests_missing(reference, here, {'p.A#t'}, excluded))
        self.assertEqual([('p.A', 't', 0)], sc.new_tests_missing(reference, here, {'p.A#t'}))
        self.assertEqual(1, sc.new_tests_left_out(reference, here, {'p.A#t'}, excluded))
        self.assertEqual(0, sc.new_tests_left_out(reference, here, {'p.A#u'}, excluded))

    def test_one_excluded_row_accounts_for_one_datapoint_only(self):
        # Two test cases of one name in p.A: two rows and two reference datapoints of the case ('p.A', 't', 0). The row
        # of one is excluded; the datapoint of the other is missing here: the line fails
        reference = [('p.A', 't', 0), ('p.A', 't', 0)]
        excluded = collections.Counter({('p.A', 't', 0): 1})
        missing = sc.new_tests_missing(reference, [], {'p.A#t'}, excluded)
        self.assertEqual([('p.A', 't', 0)], missing)
        self.assertEqual(1, sc.new_tests_left_out(reference, [], {'p.A#t'}, excluded))
        self.assertEqual('FAIL', sc.new_tests_verdict(0, len(missing), len(reference), 0))
        # The datapoint of the other is here: nothing is missing, one is left out
        here = [('p.A', 't', 0)]
        self.assertEqual([], sc.new_tests_missing(reference, here, {'p.A#t'}, excluded))
        self.assertEqual(1, sc.new_tests_left_out(reference, here, {'p.A#t'}, excluded))
        # Both rows excluded, no datapoint here: nothing is missing
        both = collections.Counter({('p.A', 't', 0): 2})
        self.assertEqual([], sc.new_tests_missing(reference, [], {'p.A#t'}, both))
        self.assertEqual(2, sc.new_tests_left_out(reference, [], {'p.A#t'}, both))

    def test_the_datapoints_of_a_case_are_counted(self):
        # The cases of the datapoints, one per datapoint: from the targets of the oracles dataset and from the hashes
        targets = {('p.A', 't', 0): ['assertTrue(a);', 'assertTrue(b);'], ('p.A', 'u', 1): ['fail();']}
        self.assertEqual({('p.A', 't', 0): 2, ('p.A', 'u', 1): 1}, dict(sc.target_counts(targets)))
        rows = [row('p.A', 't', 0, file='/m/A.java'), row('p.A', 't', 0, file='/m/A.java')]
        datapoints = {('m/A.java', 't_split_0', 0): 'aa', ('m/A.java', 't_split_0', 1): 'bb', ('m/A.java', 'getX', 0): 'cc'}
        counts, unknown = sc.hash_case_counts(datapoints, rows)
        self.assertEqual({('p.A', 't', 0): 2}, dict(counts))
        self.assertEqual(['m/A.java#getX'], unknown)



class NewTestsLineTest(unittest.TestCase):
    def test_every_number_of_the_line_counts_datapoints(self):
        # Two test cases of one name in p.A: the case ('p.A', 't', 0) has two reference datapoints and the row of one is
        # excluded; here only the datapoint of the other, the one of ('p.A', 't', 1) missing, and two datapoints of a
        # test that is not new (two test cases of one name in p.B)
        reference = collections.Counter({('p.A', 't', 0): 2, ('p.A', 't', 1): 1})
        here = collections.Counter({('p.A', 't', 0): 1, ('p.B', 'u', 0): 2})
        excluded = collections.Counter({('p.A', 't', 0): 1})
        self.assertEqual(('FAIL', "3 datapoints here: 2 of another test, 1 of the 3 reference datapoints of a new test not "
                                  "generated, 1 left out because their row is excluded e.g. ('p.B', 'u', 0) e.g. "
                                  "('p.A', 't', 1)"),
                         sc.new_tests_line(reference, here, {'p.A#t'}, excluded))

    def test_a_line_that_passes_with_test_cases_of_one_name(self):
        reference = collections.Counter({('p.A', 't', 0): 2})
        excluded = collections.Counter({('p.A', 't', 0): 1})
        self.assertEqual(('PASS', '1 datapoints here: 0 of another test, 0 of the 2 reference datapoints of a new test not '
                                  'generated, 1 left out because their row is excluded'),
                         sc.new_tests_line(reference, collections.Counter({('p.A', 't', 0): 1}), {'p.A#t'}, excluded))


if __name__ == '__main__':
    unittest.main()
