#!/usr/bin/env python3
"""Tests of candidates_check.py: python3 -m unittest discover -s tools/gen -p 'test_candidates_check.py'

The rule is tested on parsed lines; the tests of the whole tool run CandidateLists.java on dataset folders they write
(they need jackson-core in ~/.m2, present after any build of the module: they fail without it)."""
import contextlib
import copy
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import candidates_check as cc  # noqa: E402

MODULE = os.path.abspath(os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..'))
FILE = '/src/test/java/p/ATest_SplitTest.java'


def datapoint(candidates, identifier='t_split_0', md5='m', fields=None, steps=None):
    """A parsed datapoint line of CandidateLists.java: one step per list of candidates; the md5s of the forms (rule 3,
    the form of the name of the own test class) and of the canonical order (rule 4) are the plain ones."""
    fields = fields if fields is not None else {'testPrefix': 'p', 'target': 'g'}
    steps = steps if steps is not None else [{'partialSnippet': 's%d' % i, 'target': 't%d' % i} for i in range(len(candidates))]
    return {'file': FILE, 'identifier': identifier, 'md5': md5, 'formsMd5': md5, 'orderMd5': md5,
            'fields': fields, 'formsFields': copy.deepcopy(fields), 'orderFields': copy.deepcopy(fields),
            'steps': steps, 'formsSteps': copy.deepcopy(steps), 'orderSteps': copy.deepcopy(steps), 'candidates': candidates}


def line(record):
    return json.dumps(record)


class JavaOrderTest(unittest.TestCase):
    def test_the_order_of_string_compare_to(self):
        # upper case before lower case; UTF-16 code units: a supplementary character (a surrogate pair, D83D) before
        # U+FF5E, unlike the order of the code points
        self.assertEqual(['B', 'ZOO', 'Zebra', 'a', 'b', '\U0001F600', '～'],
                         cc.java_sorted(['b', '～', 'Zebra', 'a', '\U0001F600', 'ZOO', 'B']))


class AllowedChangeTest(unittest.TestCase):
    def test_the_class_names_sorted(self):
        self.assertEqual(0, cc.allowed_change(['Zebra', 'Apple', 'Mango', 'com', 'java', 'size'],
                                              ['Apple', 'Mango', 'Zebra', 'com', 'java', 'size']))

    def test_the_generated_names_removed(self):
        old = ['Zebra', 'ATest_SplitTest', 'Apple', 'ATest_SplitTestPrefix', 'ATest_NormalizedTest', 'com', 'x']
        self.assertEqual(3, cc.allowed_change(old, ['Apple', 'Zebra', 'com', 'x']))

    def test_a_list_of_class_names_only(self):
        self.assertEqual(1, cc.allowed_change(['B', 'ATest_SplitTest', 'A', 'C'], ['A', 'B', 'C']))

    def test_a_name_removed_that_is_not_generated(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'com'], ['A', 'com']))

    def test_a_name_added(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'com'], ['A', 'B', 'C', 'com']))

    def test_a_generated_name_in_the_new_list(self):
        self.assertIsNone(cc.allowed_change(['B', 'ATest_SplitTest', 'com'], ['ATest_SplitTest', 'B', 'com']))

    def test_a_candidate_after_the_class_names_moved(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'com', 'x', 'y'], ['A', 'B', 'com', 'y', 'x']))

    def test_the_class_names_in_another_order_than_sorted(self):
        self.assertIsNone(cc.allowed_change(['A', 'B', 'C', 'com'], ['B', 'A', 'C', 'com']))


class OwnTestClassTest(unittest.TestCase):
    """The rule of Step 56 on the candidates and on the strings of a datapoint."""

    def test_the_forms_of_the_own_test_class(self):
        self.assertEqual({'ATest', 'ATest_SplitTest', 'ATest_SplitTestPrefix', 'ATest_NormalizedTest'},
                         cc.own_forms('ATest'))
        self.assertEqual(set(), cc.own_forms(None))

    def test_the_own_test_class_removed(self):
        self.assertEqual(0, cc.allowed_change(['ATest', 'Apple', 'BTest', 'com'], ['Apple', 'BTest', 'com'], 'ATest'))

    def test_the_own_test_class_and_its_generated_classes_removed_and_the_names_sorted(self):
        old = ['Zebra', 'ATest_SplitTest', 'ATest', 'Apple', 'ATest_SplitTestPrefix', 'com']
        self.assertEqual(2, cc.allowed_change(old, ['Apple', 'Zebra', 'com'], 'ATest'))

    def test_another_test_class_removed(self):
        self.assertIsNone(cc.allowed_change(['ATest', 'Apple', 'BTest', 'com'], ['Apple', 'com'], 'ATest'))

    def test_the_own_test_class_kept_in_a_changed_list(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'ATest', 'com'], ['A', 'ATest', 'B', 'com'], 'ATest'))

    def test_without_an_own_test_class_its_name_is_not_allowed_to_go(self):
        self.assertIsNone(cc.allowed_change(['ATest', 'Apple', 'com'], ['Apple', 'com']))

    def test_the_own_test_class_removed_from_the_candidates(self):
        old = dict(datapoint([[], ['ATest', 'Apple', 'BTest', 'com'], ['ATest', 'x']]), ownClass='ATest')
        new = dict(datapoint([[], ['Apple', 'BTest', 'com'], ['x']]), ownClass='ATest')
        self.assertEqual(('allowed', 2, 0, [], 2, False, 0), cc.compare_datapoints(old, new))

    def test_a_new_list_that_holds_a_form_of_the_own_test_class(self):
        for form in ('ATest', 'ATest_SplitTest', 'ATest_SplitTestPrefix', 'ATest_NormalizedTest'):
            old = dict(datapoint([['B', 'A', form]]), ownClass='ATest')
            new = dict(datapoint([['A', 'B', form]]), ownClass='ATest')
            result = cc.compare_datapoints(old, new)
            self.assertEqual('other', result.status, form)
            self.assertIn('a form of the own test class ATest', result.differences[0][1])

    def test_a_new_list_equal_to_the_old_one_that_holds_the_own_test_class(self):
        old = dict(datapoint([['A', 'ATest', 'B']]), ownClass='ATest')
        result = cc.compare_datapoints(old, copy.deepcopy(old))
        self.assertEqual(('other', [(0, 'nextPossibleProjectTokens (a form of the own test class ATest)')]),
                         (result.status, result.differences))

    def test_the_prefix_class_renamed_in_the_old_strings(self):
        old = dict(datapoint([['A']]), ownClass='ATest', renamed=3)
        new = dict(datapoint([['A']]), ownClass='ATest', renamed=0)
        self.assertEqual(('allowed', 0, 0, [], 0, True, 0), cc.compare_datapoints(old, new))

    def test_the_prefix_class_renamed_with_another_difference(self):
        old = dict(datapoint([['A']]), ownClass='ATest', renamed=1)
        new = dict(datapoint([['A']], fields={'testPrefix': 'p', 'target': 'x'}), ownClass='ATest')
        result = cc.compare_datapoints(old, new)
        self.assertEqual(('other', True), (result.status, result.renamed))

    def test_the_datapoints_and_classes_with_another_difference_listed(self):
        counts = cc.Counts()
        counts.add('a', cc.Comparison('other', 0, 0, [(2, 'contextualInfos'), (3, 'contextualInfos')], 0, False))
        counts.add('b', cc.Comparison('allowed', 1, 0, [], 1, False))
        counts.class_difference('f', 'the order of the datapoints (...)')
        self.assertNotIn('other datapoint: a (2 differences, the first: step 2 field contextualInfos)', counts.report())
        self.assertEqual(['other datapoint: a (2 differences, the first: step 2 field contextualInfos)',
                          'other datapoint: f (1 differences, the first: step - field the order of the datapoints (...))'],
                         [line for line in counts.report(list_other=True) if line.startswith('other datapoint: ')])

    def test_the_counts(self):
        counts = cc.Counts()
        counts.add('a', cc.Comparison('allowed', 1, 0, [], 1, True))
        counts.add('b', cc.Comparison('allowed', 0, 0, [], 0, True))
        counts.add('c', cc.Comparison('other', 1, 0, [('-', 'target')], 1, True))
        self.assertEqual((2, 1, 3), (counts.allowed, counts.own_removed, counts.renamed))
        self.assertEqual('own test class (Step 56): 1 names removed from the candidates, the prefix class renamed in 3 '
                         'old datapoints', counts.report()[1])


class OwnTestMethodsTest(unittest.TestCase):
    """Step 56, rule 2: the test methods of the own class of a datapoint (`ownTestMethods`, `ownTestMethodRecords`)."""

    def test_the_names_of_the_test_methods_that_the_new_list_does_not_hold_removed(self):
        old = ['Apple', 'testSetFormat', 'testSetFormat_split_0', 'x']
        self.assertEqual(0, cc.allowed_change(old, ['Apple', 'x'], 'ATest', ['testSetFormat', 'testSetFormat_split_0']))

    def test_a_name_of_a_test_method_that_the_new_list_holds_stays(self):
        old = ['B', 'A', 'testSetFormat', 'x']
        self.assertEqual(0, cc.allowed_change(old, ['A', 'B', 'testSetFormat', 'x'], 'ATest', ['testSetFormat']))
        self.assertIsNone(cc.allowed_change(old, ['A', 'B', 'x', 'testSetFormat'], 'ATest', ['testSetFormat']))

    def test_another_name_removed_with_them(self):
        self.assertIsNone(cc.allowed_change(['Apple', 'testSetFormat', 'x'], ['Apple'], 'ATest', ['testSetFormat']))

    @staticmethod
    def lines(old_candidates, new_candidates, old_records, new_records):
        old = dict(datapoint(old_candidates), ownClass='ATest', ownTestMethodRecords=old_records,
                   ownTestMethods=['testSetFormat', 'testSetFormat_split_0'])
        new = dict(datapoint(new_candidates), ownClass='ATest', ownTestMethodRecords=new_records,
                   ownTestMethods=['testSetFormat', 'testSetFormat_split_0'])
        return old, new

    def test_the_test_methods_dropped_from_the_old_datapoint(self):
        old, new = self.lines([['A', 'testSetFormat'], ['testSetFormat_split_0', 'x']], [['A'], ['x']], 3, 0)
        self.assertEqual(('allowed', 2, 0, [], 0, False, 0), cc.compare_datapoints(old, new))

    def test_records_of_test_methods_dropped_from_the_context_only(self):
        old, new = self.lines([['A']], [['A']], 1, 0)
        self.assertEqual(('allowed', 0, 0, [], 0, False, 0), cc.compare_datapoints(old, new))

    def test_a_record_of_a_test_method_in_the_new_datapoint(self):
        old, new = self.lines([['A']], [['A']], 1, 1)
        result = cc.compare_datapoints(old, new)
        self.assertEqual(('other', [('-', 'ownTestMethodRecords')]), (result.status, result.differences))
        old, new = self.lines([['A']], [['A']], 0, 2)
        self.assertEqual('other', cc.compare_datapoints(old, new).status)

    def test_a_name_of_a_test_method_still_offered(self):
        old, new = self.lines([['A', 'testSetFormat'], ['testSetFormat']], [['A', 'testSetFormat'], ['testSetFormat']], 0, 0)
        result = cc.compare_datapoints(old, new)
        self.assertEqual(('identical', 2), (result.status, result.still_offered))
        counts = cc.Counts()
        counts.add('a', result)
        counts.add('b', cc.compare_datapoints(*self.lines([['A']], [['A']], 0, 0)))
        self.assertEqual('own test method names still offered: 2 in 1 datapoints', counts.report()[2])


class NameFormTest(unittest.TestCase):
    """Task 14: the strings that differ only in the form of the name of the own test class (`formsMd5`, `formsFields`,
    `formsSteps`, `formsTestClass`, `formsFocalClass`)."""

    @staticmethod
    def lines(old_target, new_target, forms_target='ATest.json', **new_fields):
        old = dict(datapoint([['A']], fields={'testPrefix': 'p', 'target': old_target}), ownClass='ATest')
        new = dict(datapoint([['A']], fields={'testPrefix': 'p', 'target': new_target}), ownClass='ATest', **new_fields)
        old['formsFields']['target'] = new['formsFields']['target'] = forms_target
        return old, new

    def test_a_datapoint_equal_by_the_md5s_of_the_forms(self):
        result = cc.compare_datapoints(*self.lines('ATest_SplitTest.json', 'ATest.json'))
        self.assertEqual(('name form', [('-', 'target')]), (result.status, result.differences))

    def test_another_difference_besides_the_form_of_the_name(self):
        old, new = self.lines('ATest_SplitTest.json', 'ATest.json')
        new['steps'][0]['target'] = new['formsSteps'][0]['target'] = 'changed'
        self.assertEqual('other', cc.compare_datapoints(old, new).status)

    def test_a_candidate_difference_besides_the_form_of_the_name(self):
        old, new = self.lines('ATest_SplitTest.json', 'ATest.json')
        new['candidates'] = [['A', 'B']]
        self.assertEqual('other', cc.compare_datapoints(old, new).status)

    def test_a_new_string_that_names_the_prefix_class(self):
        result = cc.compare_datapoints(*self.lines('ATest_SplitTest.LIMIT', 'ATest_SplitTestPrefix.LIMIT',
                                                   'ATest.LIMIT', prefixClassNamed=1))
        self.assertEqual('other', result.status)
        self.assertIn(('-', 'prefixClassNamed'), result.differences)

    def test_a_new_string_that_names_the_normalized_class(self):
        # Equal by the md5s of the forms (the normalized class is a form too), but a new string names it (fix wave 2)
        result = cc.compare_datapoints(*self.lines('ATest_SplitTest.json', 'ATest_NormalizedTest.json',
                                                   normalizedClassNamed=1))
        self.assertEqual('other', result.status)
        self.assertIn(('-', 'normalizedClassNamed'), result.differences)

    def test_counted_apart_and_listed_on_request(self):
        counts = cc.Counts()
        counts.add('a', cc.compare_datapoints(*self.lines('ATest_SplitTest.json', 'ATest.json')))
        counts.class_name_form('f')
        self.assertEqual((1, 0, 1, 0, 0), (counts.compared, counts.allowed, counts.name_form_datapoints, counts.other,
                                           counts.exit_status()))
        self.assertEqual('differ only in the form of the name of their own test class: 1 datapoints, 1 class records',
                         counts.report()[3])
        self.assertNotIn('name form: a', counts.report())
        self.assertEqual(['name form: a', 'name form: f'],
                         [line for line in counts.report(list_other=True) if line.startswith('name form: ')])


class AnotherOrderTest(unittest.TestCase):
    """Rule 4: a datapoint from which own test methods were removed, compared once more with its lists in a canonical
    order (`orderMd5`, `orderFields`, `orderSteps`; the candidates as multisets)."""

    @staticmethod
    def lines(old_candidates, new_candidates, old_records=1, context_reordered=True):
        """The lines of a datapoint of one step; with `context_reordered`, its contextual information in another order
        (other plain and forms md5s, the same md5 in the canonical order)."""
        old = dict(datapoint([old_candidates]), ownClass='ATest', ownTestMethodRecords=old_records,
                   ownTestMethods=['t_split_0', 'testSetFormat'])
        new = dict(datapoint([new_candidates]), ownClass='ATest', ownTestMethodRecords=0,
                   ownTestMethods=['t_split_0', 'testSetFormat'])
        for line_, context in ((old, 'c1'), (new, 'c2' if context_reordered else 'c1')):
            line_['steps'][0]['contextualInfos'] = line_['formsSteps'][0]['contextualInfos'] = context
            line_['orderSteps'][0]['contextualInfos'] = 'sorted'
        return old, new

    def test_records_of_test_methods_removed_and_the_context_in_another_order(self):
        result = cc.compare_datapoints(*self.lines(['A', 'x'], ['A', 'x']))
        self.assertEqual(('another order', [(0, 'contextualInfos')]), (result.status, result.differences))

    def test_a_name_of_a_test_method_removed_and_the_candidates_in_another_order(self):
        result = cc.compare_datapoints(*self.lines(['B', 'A', 'testSetFormat', 'x', 'y'], ['A', 'B', 'y', 'x'], 0, False))
        self.assertEqual(('another order', [(0, 'nextPossibleProjectTokens')]), (result.status, result.differences))

    def test_the_same_reordering_without_a_test_method_removed(self):
        self.assertEqual('other', cc.compare_datapoints(*self.lines(['A', 'x'], ['A', 'x'], 0)).status)
        self.assertEqual('other', cc.compare_datapoints(*self.lines(['B', 'A', 'x', 'y'], ['A', 'B', 'y', 'x'], 0, False)).status)
        # a name of a test method that the new list still holds did not leave the candidates
        result = cc.compare_datapoints(*self.lines(['testSetFormat', 'x', 'y'], ['testSetFormat', 'y', 'x'], 0, False))
        self.assertEqual('other', result.status)

    def test_a_name_missing_besides_the_order(self):
        self.assertEqual('other', cc.compare_datapoints(*self.lines(['A', 'x', 'y', 'z'], ['A', 'y', 'x'])).status)
        # the same names, not the same number of times
        self.assertEqual('other', cc.compare_datapoints(*self.lines(['A', 'x', 'x', 'y'], ['A', 'y', 'x'])).status)
        self.assertEqual('other', cc.compare_datapoints(*self.lines(['A', 'x', 'y'], ['A', 'y', 'x', 'x'])).status)

    def test_the_requirements_of_the_new_list_that_do_not_depend_on_its_order(self):
        for name in ('ATest', 'ATest_SplitTest', 'ZTest_SplitTest'):
            result = cc.compare_datapoints(*self.lines(['A', name, 'x', 'y'], ['A', name, 'y', 'x']))
            self.assertEqual('other', result.status, name)

    def test_a_mark_of_the_new_datapoint_stays_a_difference(self):
        for mark in ('ownTestMethodRecords', 'prefixClassNamed', 'normalizedClassNamed'):
            old, new = self.lines(['A', 'x'], ['A', 'x'])
            new[mark] = 1
            result = cc.compare_datapoints(old, new)
            self.assertEqual('other', result.status, mark)
            self.assertIn(('-', mark), result.differences)

    def test_another_difference_in_the_canonical_order(self):
        old, new = self.lines(['A', 'x'], ['A', 'x'])
        new['orderSteps'][0]['contextualInfos'] = 'other'
        self.assertEqual('other', cc.compare_datapoints(old, new).status)

    def test_the_statuses_are_disjoint_and_the_counts_add_up(self):
        counts = cc.Counts()
        counts.add('i', cc.Comparison('identical', 0, 0, [], 0, False))
        counts.add('a', cc.Comparison('allowed', 1, 0, [], 1, False))
        counts.add('n', cc.Comparison('name form', 1, 0, [('-', 'target')], 1, False))
        counts.add('o1', cc.Comparison('another order', 1, 0, [(0, 'contextualInfos')], 1, False), file='/a.java')
        counts.add('o2', cc.Comparison('another order', 0, 0, [(0, 'contextualInfos')], 0, False), file='/a.java')
        counts.add('x', cc.Comparison('other', 0, 0, [('-', 'target')], 0, False))
        counts.class_difference('/b.java', 'the order of the datapoints (...)')
        report = counts.report(list_other=True)
        self.assertEqual('compared 6, identical 1, changed as allowed 1 (1 steps changed, 0 generated names removed), '
                         'name form only 1, another order 2, other differences 1, test classes with datapoints in another '
                         'order 1, only in the old folder 0, only in the new folder 0', report[0])
        self.assertEqual(counts.compared, counts.identical + counts.allowed + counts.name_form_datapoints +
                         counts.another_order + counts.other)
        self.assertEqual('own test class (Step 56): 1 names removed from the candidates, the prefix class renamed in 0 '
                         'old datapoints', report[1])
        self.assertEqual('same content in another order: 2 datapoints in 1 classes', report[4])
        self.assertEqual(['another order: o1', 'another order: o2'], [l for l in report if l.startswith('another order: ')])
        self.assertNotIn('another order: o1', counts.report())
        self.assertEqual(1, counts.exit_status())


class CompareDatapointsTest(unittest.TestCase):
    def test_identical(self):
        old = datapoint([[], ['A', 'B', 'com']])
        result = cc.compare_datapoints(old, copy.deepcopy(old))
        self.assertEqual(('identical', 0, 0, [], 0, False, 0), result)

    def test_changed_as_allowed(self):
        old = datapoint([[], ['B', 'ATest_SplitTest', 'A', 'com'], ['C', 'A', 'x']])
        new = datapoint([[], ['A', 'B', 'com'], ['A', 'C', 'x']])
        self.assertEqual(('allowed', 2, 1, [], 0, False, 0), cc.compare_datapoints(old, new))

    def test_a_candidate_removed_that_is_not_generated(self):
        result = cc.compare_datapoints(datapoint([['B', 'A', 'com']]), datapoint([['A', 'com']]))
        self.assertEqual(('other', [(0, 'nextPossibleProjectTokens')]), (result.status, result.differences))

    def test_another_field_of_a_step(self):
        new = datapoint([['A']], steps=[{'partialSnippet': 's0', 'target': 'changed'}])
        result = cc.compare_datapoints(datapoint([['A']]), new)
        self.assertEqual(('other', [(0, 'target')]), (result.status, result.differences))

    def test_another_field_of_the_datapoint(self):
        result = cc.compare_datapoints(datapoint([['A']]), datapoint([['A']], fields={'testPrefix': 'p', 'target': 'x'}))
        self.assertEqual(('other', [('-', 'target')]), (result.status, result.differences))

    def test_a_step_more(self):
        result = cc.compare_datapoints(datapoint([['A']]), datapoint([['A'], ['B']]))
        self.assertEqual('other', result.status)
        self.assertEqual('-', result.differences[0][0])

    def test_the_same_fields_with_another_md5(self):
        result = cc.compare_datapoints(datapoint([['A']]), datapoint([['A']], md5='other'))
        self.assertEqual('other', result.status)

    def test_a_step_without_candidates_on_one_side(self):
        result = cc.compare_datapoints(datapoint([['A']]), datapoint([None]))
        self.assertEqual(('other', [(0, 'nextPossibleProjectTokens')]), (result.status, result.differences))


class CompareClassTest(unittest.TestCase):
    def test_a_new_datapoint_that_shows_a_hidden_body_of_its_test_class_is_a_problem(self):
        old = dict(datapoint([['A']]), ownHiddenBodyShown=4)
        new = dict(datapoint([['A']]), ownHiddenBodyShown=2, ownHiddenBodyShownOverride=1, fieldDeclaratorWithAssertion=3)
        counts = cc.Counts()
        cc.compare_class(FILE, [('t_split_0', line(old))], [('t_split_0', line(new))], counts)
        self.assertEqual([FILE + '#t_split_0: shows 2 bodies with an assertion of methods of its own test class that its '
                                 'class record has without body, in the new folder (1 of them in a list without class, of a '
                                 'method annotated with Override)'], counts.problems)
        self.assertEqual((1, 1, 1), (counts.identical, counts.exit_status(), counts.own_hidden_body_datapoints))
        self.assertIn('bodies of the own test class shown: 2 in 1 datapoints of the new folder', counts.report())
        self.assertIn('note: field declarators with an assertion (counted, not judged), in the new folder: 0 in the class '
                      'records, 3 in the datapoints', counts.report())

    def test_an_old_datapoint_that_shows_one_is_not_judged(self):
        counts = cc.Counts()
        cc.compare_class(FILE, [('t_split_0', line(dict(datapoint([['A']]), ownHiddenBodyShown=4)))],
                         [('t_split_0', line(datapoint([['A']])))], counts)
        self.assertEqual(([], 0), (counts.problems, counts.exit_status()))

    def test_two_datapoints_with_one_name_are_compared_in_their_order(self):
        first, second = datapoint([['B', 'A']], md5='1'), datapoint([['D', 'C']], md5='2')
        sorted_first, sorted_second = datapoint([['A', 'B']], md5='1'), datapoint([['C', 'D']], md5='2')
        counts = cc.Counts()
        cc.compare_class(FILE, [('t_split_0', line(first)), ('t_split_0', line(second))],
                         [('t_split_0', line(sorted_first)), ('t_split_0', line(sorted_second))], counts)
        self.assertEqual((2, 2, 0), (counts.compared, counts.allowed, counts.other))
        counts = cc.Counts()
        cc.compare_class(FILE, [('t_split_0', line(first)), ('t_split_0', line(second))],
                         [('t_split_0', line(sorted_second)), ('t_split_0', line(sorted_first))], counts)
        self.assertEqual((2, 0, 2), (counts.compared, counts.allowed, counts.other))
        self.assertEqual(FILE + '#t_split_0[1]', counts.differences[-1][0])

    def test_a_datapoint_only_in_one_folder(self):
        counts = cc.Counts()
        dp = datapoint([['A']])
        cc.compare_class(FILE, [('t_split_0', line(dp)), ('u_split_0', line(datapoint([['A']], 'u_split_0')))],
                         [('t_split_0', line(dp)), ('t_split_0', line(dp))], counts)
        self.assertEqual((1, 1), (counts.compared, counts.identical))
        self.assertEqual(([FILE + '#u_split_0'], [FILE + '#t_split_0[1]']), (counts.only_old, counts.only_new))
        self.assertEqual(1, counts.exit_status())


class DatapointOrderTest(unittest.TestCase):
    def test_the_same_datapoints_in_another_order_are_another_difference_of_the_class(self):
        a, b = datapoint([['A']], 'a_split_0'), datapoint([['A']], 'b_split_0')
        counts = cc.Counts()
        cc.compare_class(FILE, [('a_split_0', line(a)), ('b_split_0', line(b))],
                         [('b_split_0', line(b)), ('a_split_0', line(a))], counts)
        self.assertEqual((2, 2, 0, 1), (counts.compared, counts.identical, counts.other, counts.classes_reordered))
        self.assertEqual((FILE, '-'), counts.differences[0][:2])
        self.assertIn('order of the datapoints', counts.differences[0][2])
        self.assertEqual(1, counts.exit_status())

    def test_a_datapoint_of_one_folder_only_is_not_an_order_difference(self):
        a, b, c = (datapoint([['A']], name) for name in ('a_split_0', 'b_split_0', 'c_split_0'))
        counts = cc.Counts()
        cc.compare_class(FILE, [('a_split_0', line(a)), ('b_split_0', line(b)), ('c_split_0', line(c))],
                         [('a_split_0', line(a)), ('c_split_0', line(c))], counts)
        self.assertEqual((2, 2, 0, [FILE + '#b_split_0']), (counts.compared, counts.identical, counts.other, counts.only_old))
        self.assertEqual([], counts.differences)

    def test_two_datapoints_with_one_name_in_their_order_are_not_an_order_difference(self):
        t, u = datapoint([['A']]), datapoint([['A']], 'u_split_0')
        counts = cc.Counts()
        cc.compare_class(FILE, [('t_split_0', line(t)), ('u_split_0', line(u)), ('t_split_0', line(t))],
                         [('t_split_0', line(t)), ('u_split_0', line(u)), ('t_split_0', line(t))], counts)
        self.assertEqual((3, 3, 0), (counts.compared, counts.identical, counts.other))


class NothingComparedTest(unittest.TestCase):
    def test_nothing_compared_and_nothing_to_report_is_an_error(self):
        self.assertEqual(2, cc.Counts().exit_status())

    def test_a_datapoint_of_one_folder_only_without_a_comparison_stays_a_difference(self):
        counts = cc.Counts()
        counts.only_in('old', [FILE + '#t_split_0'])
        self.assertEqual(1, counts.exit_status())


class StreamsTest(unittest.TestCase):
    @staticmethod
    def lines(*classes):
        result = []
        for file, datapoints in classes:
            result.extend(line(dict(d, file=file)) for d in datapoints)
            result.append(line(StreamsTest.class_line(file)))
        return result

    @staticmethod
    def class_line(file, **fields):
        """A parsed class line of CandidateLists.java, with `fields` changed."""
        return dict({'class': file, 'testClass': 'tc', 'focalClass': 'fc', 'formsTestClass': 'tc', 'formsFocalClass': 'fc',
                     'testClassPrefixClassNamed': 0, 'focalClassPrefixClassNamed': 0, 'testClassNormalizedClassNamed': 0,
                     'focalClassNormalizedClassNamed': 0, 'classRecordBodyWithAssertion': 0,
                     'fieldDeclaratorWithAssertion': 0}, **fields)

    def test_the_test_classes_of_a_stream(self):
        dp = datapoint([['A']])
        classes = list(cc.test_classes(self.lines(('/a.java', [dp]), ('/b.java', []))))
        self.assertEqual(['/a.java', '/b.java'], [record['class'] for record, _ in classes])
        self.assertEqual([('t_split_0', line(dict(dp, file='/a.java')))], classes[0][1])
        self.assertEqual([], classes[1][1])

    def test_the_same_test_classes(self):
        dp = datapoint([['A']])
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]))), iter(self.lines(('/a.java', [dp]))), counts)
        self.assertEqual((1, 1, [], 0), (counts.compared, counts.identical, counts.problems, counts.exit_status()))

    def test_test_classes_in_another_order(self):
        dp = datapoint([['A']])
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]), ('/b.java', [dp]))),
                           iter(self.lines(('/b.java', [dp]), ('/a.java', [dp]))), counts)
        self.assertEqual(1, len(counts.problems))
        self.assertIn('/a.java', counts.problems[0])
        self.assertEqual(1, counts.exit_status())

    def test_a_test_class_only_in_one_folder(self):
        dp = datapoint([['A']])
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]), ('/b.java', [dp]))),
                           iter(self.lines(('/a.java', [dp]))), counts)
        self.assertEqual((1, ['/b.java#t_split_0']), (counts.compared, counts.only_old))
        self.assertEqual(1, counts.exit_status())

    def test_another_class_record(self):
        dp = datapoint([['A']])
        new = self.lines(('/a.java', [dp]))
        new[-1] = line(self.class_line('/a.java', focalClass='other', formsFocalClass='other'))
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]))), iter(new), counts)
        self.assertEqual(1, len(counts.problems))
        self.assertEqual(1, counts.exit_status())

    def test_a_class_record_that_differs_only_in_the_form_of_the_name(self):
        dp = datapoint([['A']])
        new = self.lines(('/a.java', [dp]))
        new[-1] = line(self.class_line('/a.java', testClass='other'))
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]))), iter(new), counts)
        self.assertEqual(([], 1, ['/a.java'], 0), (counts.problems, counts.name_form_classes, counts.name_forms,
                                                   counts.exit_status()))

    # Task 23: a class record of the new folder must show no body of a test case and no body with an assertion

    def test_a_new_class_record_with_a_body_that_shows_a_test_or_an_assertion(self):
        dp = datapoint([['A']])
        new = self.lines(('/a.java', [dp]))
        new[-1] = line(self.class_line('/a.java', testClass='other', classRecordBodyWithAssertion=2))
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]))), iter(new), counts)
        self.assertEqual(['f.json: the testClass record of /a.java shows 2 bodies of a test case or with an assertion in '
                          'the new folder (testCases, auxiliaryMethods, setupTearDownMethods)'], counts.problems)
        # a problem of the record: not counted as a record that differs only in the form of the name
        self.assertEqual((0, 1, 1), (counts.name_form_classes, counts.identical, counts.exit_status()))

    def test_the_field_declarators_of_a_new_class_record_are_counted_not_judged(self):
        dp = datapoint([['A']])
        old, new = self.lines(('/a.java', [dp])), self.lines(('/a.java', [dp]))
        old[-1] = line(self.class_line('/a.java', fieldDeclaratorWithAssertion=5))
        new[-1] = line(self.class_line('/a.java', fieldDeclaratorWithAssertion=2))
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(old), iter(new), counts)
        self.assertEqual(([], 0), (counts.problems, counts.exit_status()))
        self.assertIn('note: field declarators with an assertion (counted, not judged), in the new folder: 2 in the class '
                      'records, 0 in the datapoints', counts.report())

    def test_an_old_class_record_with_such_bodies_is_not_a_problem(self):
        dp = datapoint([['A']])
        old = self.lines(('/a.java', [dp]))
        old[-1] = line(self.class_line('/a.java', classRecordBodyWithAssertion=3))
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(old), iter(self.lines(('/a.java', [dp]))), counts)
        self.assertEqual(([], 0), (counts.problems, counts.exit_status()))

    # Rule 1: a test class that only one folder has

    def compare(self, old_files, new_files):
        counts = cc.Counts()
        dp = datapoint([['A']])
        cc.compare_streams('f.json', iter(self.lines(*((file, [dp]) for file in old_files))),
                           iter(self.lines(*((file, [dp]) for file in new_files))), counts)
        return counts

    def test_a_test_class_only_in_the_new_folder_between_two_common_ones(self):
        counts = self.compare(['/a.java', '/c.java'], ['/a.java', '/b.java', '/c.java'])
        self.assertEqual((2, 2, [], 1), (counts.compared, counts.identical, counts.problems, counts.exit_status()))
        self.assertEqual(([], [('/b.java', 1)], 1, ['/b.java#t_split_0']),
                         (counts.only_old_classes, counts.only_new_classes, counts.only_new_count, counts.only_new))
        self.assertIn('only in the new folder: test class /b.java (1 datapoints)', counts.report())

    def test_a_test_class_only_in_the_old_folder(self):
        counts = self.compare(['/a.java', '/b.java', '/c.java'], ['/a.java', '/c.java'])
        self.assertEqual((2, [], 1), (counts.compared, counts.problems, counts.exit_status()))
        self.assertEqual(([('/b.java', 1)], []), (counts.only_old_classes, counts.only_new_classes))
        self.assertIn('only in the old folder: test class /b.java (1 datapoints)', counts.report())

    def test_test_classes_of_each_folder_only(self):
        counts = self.compare(['/x1.java', '/x2.java', '/x3.java', '/a.java', '/x.java', '/c.java'],
                              ['/a.java', '/y.java', '/c.java', '/y1.java'])
        self.assertEqual((2, [], 1), (counts.compared, counts.problems, counts.exit_status()))
        self.assertEqual(['/x1.java', '/x2.java', '/x3.java', '/x.java'], [file for file, _ in counts.only_old_classes])
        self.assertEqual(['/y.java', '/y1.java'], [file for file, _ in counts.only_new_classes])

    def test_a_test_class_without_datapoints_only_in_one_folder(self):
        counts = cc.Counts()
        dp = datapoint([['A']])
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]))), iter(self.lines(('/a.java', [dp]), ('/b.java', []))),
                           counts)
        self.assertEqual(([('/b.java', 0)], 0, 1), (counts.only_new_classes, counts.only_new_count, counts.exit_status()))

    def test_common_test_classes_in_another_order_stop_the_comparison_of_the_file(self):
        counts = self.compare(['/a.java', '/b.java', '/c.java'], ['/b.java', '/a.java', '/c.java'])
        self.assertEqual(['f.json: test class /a.java comes before /b.java in the old folder and after it in the new folder '
                          '(the rest of the file is not compared)'], counts.problems)
        self.assertEqual((1, [], []), (counts.compared, counts.only_old_classes, counts.only_new_classes))
        self.assertEqual(1, counts.exit_status())


def jackson_jar():
    """jackson-core of the version of the module (pom.xml) in ~/.m2."""
    with open(os.path.join(MODULE, 'pom.xml'), encoding='utf-8') as f:
        version = re.search(r'<artifactId>jackson-databind</artifactId>\s*<version>([^<]+)</version>', f.read()).group(1)
    return os.path.expanduser(f'~/.m2/repository/com/fasterxml/jackson/core/jackson-core/{version}/jackson-core-{version}.jar')


def step(partial, candidates, target='IDENTIFIER:x'):
    return {'partialSnippet': partial, 'nextPossibleProjectTokens': candidates, 'nextPossibleJavaTokens': ['('],
            'nextPossibleGenericTokens': [], 'isSyntaxCorrect': False, 'target': target,
            'contextualInfos': [{'infoType': 'IDENTIFIER', 'currentClasses': [], 'enumConstants': []}]}


def class_record(name, datapoints, test_cases=None):
    return {'junitVersion': '5',
            'testClass': {'identifier': name + '_SplitTest', 'packageIdentifier': 'p',
                          'filePath': f'/src/test/java/p/{name}_SplitTest.java',
                          'prefixFilePath': f'/src/test/java/p/{name}_SplitTestPrefix.java',
                          'testCases': test_cases if test_cases is not None else [{'identifier': 'x'}]},
            'focalClass': {'identifier': name[:-4], 'filePath': f'/src/main/java/p/{name[:-4]}.java'},
            'datapoints': datapoints}


def tokens_datapoint(identifier, steps, target='assertTrue(x);', signature=None):
    prefix = {'identifier': identifier, 'body': '{ }'} if signature is None else \
        {'identifier': identifier, 'signature': signature, 'body': '{ }'}
    return {'testPrefix': prefix, 'target': target, 'tokenSteps': steps}


def case_record(identifier, annotations=('@Test',), parameters=(), returns='void'):
    """A method record of `testClass.testCases`, with its `parameters` given as (type, name), as the module writes it
    since design item 25: without its body and its Javadoc (`"body": null`, `"javadoc": ""`)."""
    return {'identifier': identifier, 'annotations': list(annotations),
            'signature': f"public {returns} {identifier}({', '.join(f'{t} {n}' for t, n in parameters)})",
            'parameters': [{'name': n, 'type': {'identifier': t, 'isVoid': False}} for t, n in parameters],
            'returnType': {'identifier': returns, 'isVoid': returns == 'void'}, 'javadoc': '', 'body': None}


def context_record(case):
    """The record of the method of a test case in the contextual information, as the module writes it: the identifier,
    annotations and signature of the test case, no return type, no parameter, another body; no body when the record of
    the class record has none (design item 25 hides the same bodies in both places)."""
    return {'identifier': case['identifier'], 'annotations': case['annotations'], 'signature': case['signature'],
            'parameters': [], 'returnType': None, 'body': None if case.get('body') is None else '{ }', 'invokedMethods': []}


# The test cases of an ATest that overrides a test case of its superclass with `@Override` only (the stub and the copy
# the split leaves), with two methods the split leaves whole (`removeCommon`, `check`: `@Override`, a parameter) and a helper
T_SPLIT = case_record('t_split_0')
STUB = case_record('testSetFormat', ['@Override'])
COPY = case_record('testSetFormat_split_0', ['@Override'])
REMOVE_COMMON = case_record('removeCommon', ['@Override'], [('List<String>', 'command')], 'List<String>')
CHECK = case_record('check', ['@Override'], [('int', 'index')])
LIMIT = case_record('limit', [], returns='int')
TEST_CASES = [REMOVE_COMMON, T_SPLIT, STUB, COPY, CHECK, LIMIT]
# The stub the split leaves of an overriding test case without split point (or not selected): its body as the records
# of the code before design item 25 write a body, the signature followed by the one statement of the split
LONE_STUB = dict(case_record('shouldSub', ['@Override']),
                 body='public void shouldSub(){\n    System.out.println("Method Overriding!");\n}')
# The same stub as the module writes it since design item 25 (a test method of the class): without its body
HIDDEN_STUB = case_record('shouldSub', ['@Override'])


class JarTest(unittest.TestCase):
    """Ruling on Task 28: the default jar is the jar Maven builds for the module (the constant of selection_check.py);
    a jar that does not exist (given or default) stops the tool before any work, with a message and exit 2, not with
    the error of CandidateLists.java."""
    JAR = 'target/tracto-jar-with-dependencies.jar'

    def setUp(self):
        self.folder = tempfile.mkdtemp()
        self.module = cc.MODULE
        for name in ('old', 'new'):
            os.makedirs(os.path.join(self.folder, name))
            with open(os.path.join(self.folder, name, 'oracles-datapoints-1-0.json'), 'w', encoding='utf-8') as f:
                f.write('[]')

    def tearDown(self):
        cc.MODULE = self.module
        shutil.rmtree(self.folder)

    def run_tool(self, *options):
        lines = []
        status = cc.main(['candidates_check.py', os.path.join(self.folder, 'old'), os.path.join(self.folder, 'new'),
                          *options], out=lines.append)
        return status, lines

    def test_the_default_jar_is_the_jar_of_the_module(self):
        self.assertTrue(cc.DEFAULT_JAR.endswith(self.JAR), cc.DEFAULT_JAR)

    def assert_stopped(self, result, jar):
        status, lines = result
        self.assertEqual(2, status)
        self.assertEqual(1, len(lines), lines)
        for text in (jar, '--jar', 'build the module'):
            self.assertIn(text, lines[0])

    def test_a_missing_given_jar_is_an_error(self):
        jar = os.path.join(self.folder, 'nowhere.jar')
        self.assert_stopped(self.run_tool('--jar', jar), jar)

    def test_a_missing_default_jar_is_an_error(self):
        cc.MODULE = self.folder
        self.assert_stopped(self.run_tool(), os.path.join(self.folder, self.JAR))


class WholeToolTest(unittest.TestCase):
    """The tool with CandidateLists.java on two dataset folders."""

    # The generated classes of another test class of the package: a new list that holds a form of the own test class of
    # its datapoint (ATest, BTest) fails, also when it equals the old one (Step 56)
    OLD_STEPS = [step('', []),
                 step('assertTrue(', ['Zebra', 'ZooTest_SplitTest', 'Apple', 'ZooTest_NormalizedTest', 'com', 'x'])]
    NEW_STEPS = [step('', []), step('assertTrue(', ['Apple', 'Zebra', 'com', 'x'])]

    def setUp(self):
        self.jar = jackson_jar()
        if not os.path.isfile(self.jar):
            self.fail(f'no jackson-core jar {self.jar}: build the module first')
        self.folder = tempfile.mkdtemp()

    def tearDown(self):
        shutil.rmtree(self.folder)

    def dataset(self, name, classes, file='oracles-datapoints-1-0.json'):
        folder = os.path.join(self.folder, name)
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, file), 'w', encoding='utf-8') as f:
            json.dump(classes, f)
        return folder

    def run_tool(self, old, new, *options):
        out = io.StringIO()
        status = cc.main(['candidates_check.py', old, new, '--jar', self.jar, *options], out=lambda text: print(text, file=out))
        return status, out.getvalue()

    def two_datapoints(self, steps, target='assertTrue(x);'):
        return [class_record('ATest', [tokens_datapoint('t_split_0', steps, target),
                                       tokens_datapoint('t_split_0', copy.deepcopy(steps), target)]),
                class_record('BTest', [tokens_datapoint('u_split_0', copy.deepcopy(steps), target)])]

    def test_identical_datasets(self):
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(self.OLD_STEPS)))
        self.assertEqual(0, status, out)
        self.assertIn('compared 3, identical 3, changed as allowed 0 (0 steps changed, 0 generated names removed), '
                      'name form only 0, another order 0, other differences 0, test classes with datapoints in '
                      'another order 0, only in the old folder 0, only in the new folder 0', out)

    def test_class_names_sorted_and_generated_names_removed(self):
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(self.NEW_STEPS)))
        self.assertEqual(0, status, out)
        self.assertIn('compared 3, identical 0, changed as allowed 3 (3 steps changed, 6 generated names removed), '
                      'name form only 0, another order 0, other differences 0', out)

    def test_another_field_of_a_step(self):
        changed = copy.deepcopy(self.NEW_STEPS)
        changed[1]['contextualInfos'][0]['infoType'] = 'METHOD_CALL'
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(changed)))
        self.assertEqual(1, status, out)
        self.assertIn('changed as allowed 0 (0 steps changed, 0 generated names removed), name form only 0, another '
                      'order 0, other differences 3', out)
        self.assertIn('/src/test/java/p/ATest_SplitTest.java#t_split_0 step 1 field contextualInfos', out)

    def test_a_candidate_removed_that_is_not_generated(self):
        changed = copy.deepcopy(self.NEW_STEPS)
        changed[1]['nextPossibleProjectTokens'].remove('x')
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(changed)))
        self.assertEqual(1, status, out)
        self.assertIn('step 1 field nextPossibleProjectTokens', out)

    def test_a_candidate_after_the_class_names_moved(self):
        changed = copy.deepcopy(self.NEW_STEPS)
        changed[1]['nextPossibleProjectTokens'] = ['Apple', 'Zebra', 'x', 'com']
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(changed)))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 3', out)
        self.assertIn('step 1 field nextPossibleProjectTokens', out)

    def test_a_datapoint_only_in_one_folder(self):
        classes = self.two_datapoints(self.OLD_STEPS)
        old = self.dataset('old', classes)
        fewer = copy.deepcopy(classes)
        fewer[0]['datapoints'].pop()
        status, out = self.run_tool(old, self.dataset('new', fewer))
        self.assertEqual(1, status, out)
        self.assertIn('compared 2, identical 2', out)
        self.assertIn('only in the old folder 1, only in the new folder 0', out)

    # Step 56: the own test class of a datapoint

    @staticmethod
    def own_class_steps(candidates, body):
        """The steps of a datapoint of ATest whose second step offers `candidates` and describes a helper `body`."""
        steps = [step('', []), step('assertTrue(', candidates)]
        steps[1]['contextualInfos'][0]['invokedMethods'] = [{'identifier': 'limit', 'signature': 'int limit()', 'body': body}]
        return steps

    OLD_OWN = ['ATest', 'ATest_SplitTest', 'Apple', 'BTest', 'Zebra', 'com', 'x']
    NEW_OWN = ['Apple', 'BTest', 'Zebra', 'com', 'x']
    OLD_BODY = '{ return ATest_SplitTestPrefix.LIMIT + ATest_SplitTestPrefix.LIMIT; }'
    NEW_BODY = '{ return ATest_SplitTest.LIMIT + ATest_SplitTest.LIMIT; }'

    def own_class_dataset(self, name, candidates, body):
        return self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', self.own_class_steps(candidates, body)),
                                                          tokens_datapoint('u_split_0', self.own_class_steps(candidates, 'x'))])])

    def test_the_own_test_class_removed_and_the_prefix_class_renamed(self):
        old = self.own_class_dataset('old', self.OLD_OWN, self.OLD_BODY)
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, self.NEW_BODY))
        self.assertEqual(0, status, out)
        self.assertIn('compared 2, identical 0, changed as allowed 2 (2 steps changed, 2 generated names removed), '
                      'name form only 0, another order 0, other differences 0', out)
        self.assertIn('own test class (Step 56): 2 names removed from the candidates, the prefix class renamed in 1 '
                      'old datapoints', out)

    def test_identical_datasets_of_step_56(self):
        old = self.own_class_dataset('old', self.NEW_OWN, self.NEW_BODY)
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, self.NEW_BODY))
        self.assertEqual(0, status, out)
        self.assertIn('compared 2, identical 2', out)
        self.assertIn('the prefix class renamed in 0 old datapoints', out)

    def test_a_new_string_that_still_names_the_prefix_class(self):
        old = self.own_class_dataset('old', self.OLD_OWN, self.OLD_BODY)
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, self.OLD_BODY))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('the prefix class renamed in 1 old datapoints', out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_another_change_of_a_string_than_the_name_of_the_prefix_class(self):
        old = self.own_class_dataset('old', self.OLD_OWN, self.OLD_BODY)
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, self.NEW_BODY.replace('+', '-')))
        self.assertEqual(1, status, out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_the_prefix_class_of_another_test_class_is_not_renamed(self):
        old = self.own_class_dataset('old', self.NEW_OWN, '{ return BTest_SplitTestPrefix.LIMIT; }')
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, '{ return BTest_SplitTest.LIMIT; }'))
        self.assertEqual(1, status, out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_a_longer_name_that_starts_with_the_prefix_class_is_not_renamed(self):
        old = self.own_class_dataset('old', self.NEW_OWN, '{ return ATest_SplitTestPrefixes.LIMIT; }')
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, '{ return ATest_SplitTestes.LIMIT; }'))
        self.assertEqual(1, status, out)

    def test_a_prefix_file_path_in_a_datapoint_is_not_renamed(self):
        classes = []
        for _ in range(2):
            datapoint_ = tokens_datapoint('t_split_0', self.own_class_steps(self.NEW_OWN, self.NEW_BODY))
            datapoint_['testPrefix']['prefixFilePath'] = '/src/test/java/p/ATest_SplitTestPrefix.java'
            classes.append([class_record('ATest', [datapoint_])])
        status, out = self.run_tool(self.dataset('old', classes[0]), self.dataset('new', classes[1]))
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 1', out)

    def test_a_new_list_that_still_holds_the_own_test_class(self):
        old = self.own_class_dataset('old', self.OLD_OWN, self.NEW_BODY)
        new_own = ['ATest', 'Apple', 'BTest', 'Zebra', 'com', 'x']
        status, out = self.run_tool(old, self.own_class_dataset('new', new_own, self.NEW_BODY))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 2', out)
        self.assertIn('field nextPossibleProjectTokens (a form of the own test class ATest)', out)

    def test_every_datapoint_with_another_difference_listed_on_request(self):
        # A change of the context that no rule allows (Step 56: the record of the own test class without its test
        # methods, after a value of the class), in 12 datapoints: more than the 10 differences shown
        old_steps = self.own_class_steps(self.NEW_OWN, self.NEW_BODY)
        new_steps = copy.deepcopy(old_steps)
        new_steps[1]['contextualInfos'][0]['invokedMethods'][0]['body'] = '{ }'
        names = [f't{n:02d}_split_0' for n in range(12)]
        old = self.dataset('old', [class_record('ATest', [tokens_datapoint(name, copy.deepcopy(old_steps)) for name in names])])
        new = self.dataset('new', [class_record('ATest', [tokens_datapoint(name, copy.deepcopy(new_steps)) for name in names])])
        status, out = self.run_tool(old, new)
        self.assertEqual(1, status, out)
        self.assertEqual(10, out.count('other difference: '), out)
        self.assertNotIn('other datapoint: ', out)
        status, out = self.run_tool(old, new, '--list-other')
        self.assertEqual(1, status, out)
        listed = [line for line in out.splitlines() if line.startswith('other datapoint: ')]
        self.assertEqual([f'other datapoint: /src/test/java/p/ATest_SplitTest.java#{name} (1 differences, the first: step 1 '
                          f'field contextualInfos)' for name in names], listed)

    def test_a_compressed_dataset_against_a_plain_one(self):
        if not shutil.which('zstd'):
            self.fail('no zstd')
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        new = self.dataset('new', self.two_datapoints(self.NEW_STEPS))
        path = os.path.join(new, 'oracles-datapoints-1-0.json')
        subprocess.run(['zstd', '-q', '--rm', path], check=True)
        status, out = self.run_tool(old, new)
        self.assertEqual(0, status, out)
        self.assertIn('changed as allowed 3', out)

    def test_an_empty_or_missing_folder_is_an_error(self):
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        empty = os.path.join(self.folder, 'empty')
        os.makedirs(empty)
        self.assertEqual(2, self.run_tool(old, empty)[0])
        self.assertEqual(2, self.run_tool(empty, old)[0])
        self.assertEqual(2, self.run_tool(old, os.path.join(self.folder, 'missing'))[0])

    def test_a_file_only_in_one_folder(self):
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        self.dataset('old', self.two_datapoints(self.OLD_STEPS), file='oracles-datapoints-1-1.json')
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(self.OLD_STEPS)))
        self.assertEqual(1, status, out)
        self.assertIn('oracles-datapoints-1-1.json', out)

    def test_nothing_compared_is_an_error(self):
        old, new = self.dataset('old', []), self.dataset('new', [])
        self.dataset('old', [], file='oracles-datapoints-1-1.json')
        self.dataset('new', [], file='oracles-datapoints-1-1.json')
        status, out = self.run_tool(old, new)
        self.assertEqual(2, status, out)
        self.assertIn('nothing was compared', out)

    def test_the_same_datapoints_of_a_class_in_another_order(self):
        steps = self.OLD_STEPS
        old = self.dataset('old', [class_record('ATest', [tokens_datapoint('t_split_0', steps),
                                                          tokens_datapoint('v_split_0', copy.deepcopy(steps))])])
        new = self.dataset('new', [class_record('ATest', [tokens_datapoint('v_split_0', copy.deepcopy(steps)),
                                                          tokens_datapoint('t_split_0', copy.deepcopy(steps))])])
        status, out = self.run_tool(old, new)
        self.assertEqual(1, status, out)
        self.assertIn('compared 2, identical 2', out)
        self.assertIn('other differences 0, test classes with datapoints in another order 1, only in the old folder 0', out)
        self.assertIn('other difference: /src/test/java/p/ATest_SplitTest.java step - field the order of the datapoints', out)

    def test_a_decompression_that_fails_after_its_output(self):
        if not shutil.which('zstd'):
            self.fail('no zstd')
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        new = self.dataset('new', self.two_datapoints(self.OLD_STEPS))
        path = os.path.join(new, 'oracles-datapoints-1-0.json')
        subprocess.run(['zstd', '-q', '--rm', path], check=True)
        # a whole zstd frame, then bytes that are not one: zstd writes the whole dataset, then fails (status 1)
        with open(path + '.zst', 'ab') as f:
            f.write(b'garbage!')
        with stderr_of_children() as stderr:
            status, out = self.run_tool(old, new)
        self.assertEqual(2, status, out)
        self.assertIn('zstd failed', out)
        self.assertIn('oracles-datapoints-1-0.json.zst', out)
        self.assertIn(b'zstd', stderr.getvalue())

    def test_a_file_both_plain_and_compressed_in_one_folder(self):
        if not shutil.which('zstd'):
            self.fail('no zstd')
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        path = os.path.join(old, 'oracles-datapoints-1-0.json')
        subprocess.run(['zstd', '-q', '-k', path], check=True)
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(self.OLD_STEPS)))
        self.assertEqual(2, status, out)
        self.assertIn('oracles-datapoints-1-0.json', out)
        self.assertIn('oracles-datapoints-1-0.json.zst', out)

    # Rule 1: a test class that only one folder has

    def classes(self, *names):
        return [class_record(name, [tokens_datapoint(f'{name[0].lower()}_split_0', copy.deepcopy(self.OLD_STEPS))])
                for name in names]

    def test_a_test_class_only_in_the_new_folder_between_two_common_ones(self):
        old = self.dataset('old', self.classes('ATest', 'CTest'))
        status, out = self.run_tool(old, self.dataset('new', self.classes('ATest', 'BTest', 'CTest')))
        self.assertEqual(1, status, out)
        self.assertIn('compared 2, identical 2, changed as allowed 0 (0 steps changed, 0 generated names removed), '
                      'name form only 0, another order 0, other differences 0, test classes with datapoints in '
                      'another order 0, only in the old folder 0, only in the new folder 1', out)
        self.assertIn('only in the new folder: test class /src/test/java/p/BTest_SplitTest.java (1 datapoints)', out)
        self.assertNotIn('problem: ', out)

    def test_a_test_class_only_in_the_old_folder(self):
        old = self.dataset('old', self.classes('ATest', 'BTest', 'CTest'))
        status, out = self.run_tool(old, self.dataset('new', self.classes('ATest', 'CTest')))
        self.assertEqual(1, status, out)
        self.assertIn('compared 2, identical 2', out)
        self.assertIn('only in the old folder 1, only in the new folder 0', out)
        self.assertIn('only in the old folder: test class /src/test/java/p/BTest_SplitTest.java (1 datapoints)', out)
        self.assertNotIn('problem: ', out)

    def test_two_common_test_classes_in_another_order(self):
        old = self.dataset('old', self.classes('ATest', 'BTest'))
        status, out = self.run_tool(old, self.dataset('new', self.classes('BTest', 'ATest')))
        self.assertEqual(1, status, out)
        self.assertIn('problem: oracles-datapoints-1-0.json: test class /src/test/java/p/ATest_SplitTest.java comes before '
                      '/src/test/java/p/BTest_SplitTest.java in the old folder and after it in the new folder (the rest of '
                      'the file is not compared)', out)

    # Step 56, rule 2: the test methods of the own class

    @staticmethod
    def method_steps(records, candidates, classes=None):
        """The steps of a datapoint whose second step describes the method `records` and offers `candidates`."""
        steps = [step('', []), step('assertTrue(', candidates)]
        steps[1]['contextualInfos'][0]['invokedMethods'] = [context_record(record) for record in records]
        if classes is not None:
            steps[1]['contextualInfos'][0]['currentClasses'] = classes
        return steps

    def methods_dataset(self, name, records, candidates, datapoint_records=None):
        """ATest with a datapoint t_split_0 (the method `records` described, `candidates` offered) and, with
        `datapoint_records`, a datapoint of the method left whole `check` (those methods described)."""
        datapoints = [tokens_datapoint('t_split_0', self.method_steps(records, candidates), signature=T_SPLIT['signature'])]
        if datapoint_records is not None:
            datapoints.append(tokens_datapoint('check', self.method_steps(datapoint_records, ['Apple']),
                                               signature=CHECK['signature']))
        return self.dataset(name, [class_record('ATest', datapoints, TEST_CASES)])

    OLD_METHODS = [LIMIT, STUB, REMOVE_COMMON, COPY, CHECK]
    OLD_CANDIDATES = ['Apple', 'limit', 'removeCommon', 'testSetFormat', 'testSetFormat_split_0', 'x']
    NEW_CANDIDATES = ['Apple', 'limit', 'removeCommon', 'x']

    def test_the_stub_and_the_copy_of_an_overriding_test_case_removed(self):
        old = self.methods_dataset('old', self.OLD_METHODS, self.OLD_CANDIDATES)
        status, out = self.run_tool(old, self.methods_dataset('new', [LIMIT, REMOVE_COMMON, CHECK], self.NEW_CANDIDATES))
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 1 (1 steps changed, 0 generated names removed), '
                      'name form only 0, another order 0, other differences 0', out)
        self.assertIn('own test method names still offered: 0 in 0 datapoints', out)

    def test_the_stub_still_described_in_the_new_folder(self):
        old = self.methods_dataset('old', self.OLD_METHODS, self.OLD_CANDIDATES)
        status, out = self.run_tool(old, self.methods_dataset('new', [LIMIT, STUB, REMOVE_COMMON, CHECK], self.NEW_CANDIDATES))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('#t_split_0 step - field ownTestMethodRecords', out)

    def test_a_method_left_whole_removed_from_the_context_of_another_datapoint(self):
        # check: `@Override` and void like the stub, but with a parameter: not a test method of t_split_0
        old = self.methods_dataset('old', self.OLD_METHODS, self.OLD_CANDIDATES)
        status, out = self.run_tool(old, self.methods_dataset('new', [LIMIT, REMOVE_COMMON], self.NEW_CANDIDATES))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_an_overriding_helper_and_a_void_helper_are_not_test_methods(self):
        # getBuilder: `@Override` without parameters, not void; reset: void without parameters, without `@Override`
        get_builder, reset = case_record('getBuilder', ['@Override'], returns='Builder'), case_record('reset', [])
        datapoints = {}
        for name, removed in (('old', False), ('new', True)):
            datapoints[name] = self.dataset(name, [class_record('ATest', [
                tokens_datapoint('t_split_0', self.method_steps([LIMIT] if removed else [LIMIT, get_builder], ['Apple']),
                                 signature=T_SPLIT['signature']),
                tokens_datapoint('u_split_0', self.method_steps([LIMIT] if removed else [reset, LIMIT], ['Apple']),
                                 signature='public void u_split_0()')], TEST_CASES + [get_builder, reset])])
        status, out = self.run_tool(datapoints['old'], datapoints['new'])
        self.assertEqual(1, status, out)
        self.assertIn('other differences 2', out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)
        self.assertIn('#u_split_0 step 1 field contextualInfos', out)

    def test_the_method_of_a_datapoint_left_whole_removed_from_its_own_datapoint(self):
        old = self.methods_dataset('old', [LIMIT, CHECK], ['Apple'], datapoint_records=[LIMIT, REMOVE_COMMON, CHECK])
        status, out = self.run_tool(old, self.methods_dataset('new', [LIMIT, CHECK], ['Apple'],
                                                              datapoint_records=[LIMIT, REMOVE_COMMON]))
        self.assertEqual(0, status, out)
        self.assertIn('compared 2, identical 1, changed as allowed 1 (0 steps changed, 0 generated names removed), '
                      'name form only 0, another order 0, other differences 0', out)

    def test_the_method_of_a_datapoint_matched_after_the_renaming_of_the_prefix_class(self):
        # Before Step 56 the record built from the file of the prefix class names the prefix class in its signature; the
        # test case and the test prefix name the split class
        check = case_record('check', ['@Override'], [('ATest_SplitTest', 'other')])
        old_record = dict(context_record(check), signature='public void check(ATest_SplitTestPrefix other)')
        datapoints = {}
        for name, records in (('old', [context_record(LIMIT), old_record]), ('new', [context_record(LIMIT)])):
            steps = self.method_steps([], ['Apple'])
            steps[1]['contextualInfos'][0]['invokedMethods'] = records
            datapoints[name] = self.dataset(name, [class_record('ATest', [tokens_datapoint('check', steps, signature=check['signature'])],
                                                                [T_SPLIT, check, LIMIT])])
        status, out = self.run_tool(datapoints['old'], datapoints['new'])
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 1', out)

    def test_a_name_of_a_test_method_still_offered(self):
        old = self.methods_dataset('old', self.OLD_METHODS, self.OLD_CANDIDATES)
        still = ['Apple', 'limit', 'removeCommon', 'testSetFormat', 'x']
        status, out = self.run_tool(old, self.methods_dataset('new', [LIMIT, REMOVE_COMMON, CHECK], still))
        self.assertEqual(0, status, out)
        self.assertIn('changed as allowed 1 (1 steps changed, 0 generated names removed), name form only 0, another '
                      'order 0, other differences 0', out)
        self.assertIn('own test method names still offered: 1 in 1 datapoints', out)

    def class_methods_dataset(self, name, classes):
        steps = self.method_steps([LIMIT], ['Apple'], classes)
        return self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', steps, signature=T_SPLIT['signature'])],
                                                TEST_CASES)])

    def test_the_test_methods_removed_from_the_record_of_a_form_of_the_own_test_class(self):
        old = self.class_methods_dataset('old', [
            {'identifier': 'ATest_SplitTestPrefix', 'methods': [context_record(m) for m in (LIMIT, STUB, COPY)]},
            {'identifier': 'ATest', 'methods': [context_record(m) for m in (COPY, LIMIT)]}])
        status, out = self.run_tool(old, self.class_methods_dataset('new', [
            {'identifier': 'ATest_SplitTest', 'methods': [context_record(LIMIT)]},
            {'identifier': 'ATest', 'methods': [context_record(LIMIT)]}]))
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 1', out)

    # The stub of an overriding test case without copies (fix wave 2, item 2): a stub without `test` in its name is not a
    # test case for the oracles stage, so its record is in `testClass.auxiliaryMethods`; recognised by its body

    def stub_dataset(self, name, records, candidates, auxiliary):
        """ATest with a datapoint t_split_0 (the method `records` described, `candidates` offered) and the records
        `auxiliary` in `testClass.auxiliaryMethods`."""
        record = class_record('ATest', [tokens_datapoint('t_split_0', self.method_steps(records, candidates),
                                                         signature=T_SPLIT['signature'])], [T_SPLIT, LIMIT])
        record['testClass']['auxiliaryMethods'] = auxiliary
        return self.dataset(name, [record])

    def test_the_stub_of_an_overriding_test_case_without_copies_removed(self):
        old = self.stub_dataset('old', [LIMIT, LONE_STUB], ['Apple', 'limit', 'shouldSub', 'x'], [LIMIT, LONE_STUB])
        status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT], ['Apple', 'limit', 'x'], [LIMIT, LONE_STUB]))
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 1 (1 steps changed, 0 generated names removed), '
                      'name form only 0, another order 0, other differences 0', out)

    def test_the_stub_of_an_overriding_test_case_without_copies_still_described_in_the_new_folder(self):
        old = self.stub_dataset('old', [LIMIT, LONE_STUB], ['Apple', 'limit', 'x'], [LIMIT, LONE_STUB])
        status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT, LONE_STUB], ['Apple', 'limit', 'x'], [LIMIT, LONE_STUB]))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('#t_split_0 step - field ownTestMethodRecords', out)

    def test_an_overriding_void_helper_with_another_body_is_not_a_stub(self):
        reset = dict(case_record('reset', ['@Override']), body='public void reset(){\n    count = 0;\n}')
        old = self.stub_dataset('old', [LIMIT, reset], ['Apple', 'limit', 'x'], [LIMIT, reset])
        status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT], ['Apple', 'limit', 'x'], [LIMIT, reset]))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    # Task 23: since design item 25 the stub has no body in the class record (a test method of the class); it is told
    # by what it is: a record of `auxiliaryMethods` with `@Override`, `void`, no parameter and no body

    def test_the_stub_without_body_of_an_overriding_test_case_without_copies_removed(self):
        old = self.stub_dataset('old', [LIMIT, HIDDEN_STUB], ['Apple', 'limit', 'shouldSub', 'x'], [LIMIT, HIDDEN_STUB])
        status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT], ['Apple', 'limit', 'x'], [LIMIT, HIDDEN_STUB]))
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 1 (1 steps changed, 0 generated names removed), '
                      'name form only 0, another order 0, other differences 0', out)

    def test_the_stub_without_body_still_described_in_the_new_folder(self):
        old = self.stub_dataset('old', [LIMIT, HIDDEN_STUB], ['Apple', 'limit', 'x'], [LIMIT, HIDDEN_STUB])
        status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT, HIDDEN_STUB], ['Apple', 'limit', 'x'],
                                                           [LIMIT, HIDDEN_STUB]))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('#t_split_0 step - field ownTestMethodRecords', out)

    def test_the_stub_without_body_still_offered_in_the_new_folder(self):
        old = self.stub_dataset('old', [LIMIT, HIDDEN_STUB], ['Apple', 'limit', 'shouldSub', 'x'], [LIMIT, HIDDEN_STUB])
        status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT], ['Apple', 'limit', 'shouldSub', 'x'],
                                                           [LIMIT, HIDDEN_STUB]))
        self.assertEqual(0, status, out)
        self.assertIn('own test method names still offered: 1 in 1 datapoints', out)

    def test_an_overriding_method_without_body_that_is_not_void_or_has_a_parameter_is_not_a_stub(self):
        for record in (case_record('check', ['@Override'], [('int', 'index')]),
                       case_record('getBuilder', ['@Override'], returns='Builder'),
                       case_record('reset', ['@Deprecated'])):
            old = self.stub_dataset('old', [LIMIT, record], ['Apple', 'limit', 'x'], [LIMIT, record])
            status, out = self.run_tool(old, self.stub_dataset('new', [LIMIT], ['Apple', 'limit', 'x'], [LIMIT, record]))
            self.assertEqual(1, status, out)
            self.assertIn('other differences 1', out)
            self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_a_method_of_another_class_with_the_signature_of_a_test_method(self):
        old = self.class_methods_dataset('old', [
            {'identifier': 'BaseTest', 'methods': [context_record(m) for m in (LIMIT, STUB)]}])
        status, out = self.run_tool(old, self.class_methods_dataset('new', [
            {'identifier': 'BaseTest', 'methods': [context_record(LIMIT)]}]))
        self.assertEqual(1, status, out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_datapoints_before_their_test_class_is_an_error(self):
        record = class_record('ATest', [tokens_datapoint('t_split_0', self.method_steps([LIMIT], ['Apple']))], TEST_CASES)
        reordered = {'junitVersion': '5', 'datapoints': record['datapoints'], 'testClass': record['testClass'],
                     'focalClass': record['focalClass']}
        old = self.dataset('old', [record])
        with stderr_of_children() as stderr:
            status, out = self.run_tool(old, self.dataset('new', [reordered]))
        self.assertEqual(2, status, out)
        self.assertIn('CandidateLists failed', out)
        self.assertIn(b'datapoints before its testClass', stderr.getvalue())

    def test_a_test_prefix_after_the_token_steps_is_an_error(self):
        datapoint_ = tokens_datapoint('t_split_0', self.method_steps([LIMIT], ['Apple']), signature=T_SPLIT['signature'])
        reordered = {'tokenSteps': datapoint_['tokenSteps'], 'target': datapoint_['target'], 'testPrefix': datapoint_['testPrefix']}
        old = self.dataset('old', [class_record('ATest', [datapoint_], TEST_CASES)])
        with stderr_of_children() as stderr:
            status, out = self.run_tool(old, self.dataset('new', [class_record('ATest', [reordered], TEST_CASES)]))
        self.assertEqual(2, status, out)
        self.assertIn(b'testPrefix after its tokenSteps', stderr.getvalue())

    # Task 14: the form of the name of the own test class

    def form_dataset(self, name, signature, body, target='IDENTIFIER:x'):
        steps = [step('', []), step('assertTrue(', ['Apple'], target)]
        steps[1]['contextualInfos'][0]['invokedMethods'] = [{'identifier': 'load', 'signature': signature, 'body': body}]
        return self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', steps)])])

    OLD_FORM = ('void load(Consumer<ATest> c)', '{ read("ATest_SplitTest.json"); }')
    NEW_FORM = ('void load(Consumer<ATest_SplitTest> c)', '{ read("ATest.json"); }')

    def test_strings_that_differ_only_in_the_form_of_the_name_of_the_own_test_class(self):
        old = self.form_dataset('old', *self.OLD_FORM)
        status, out = self.run_tool(old, self.form_dataset('new', *self.NEW_FORM), '--list-other')
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 0 (0 steps changed, 0 generated names removed), '
                      'name form only 1, another order 0, other differences 0', out)
        self.assertIn('differ only in the form of the name of their own test class: 1 datapoints, 0 class records', out)
        self.assertIn('name form: /src/test/java/p/ATest_SplitTest.java#t_split_0', out)

    def test_the_form_of_the_name_and_another_difference(self):
        old = self.form_dataset('old', *self.OLD_FORM)
        status, out = self.run_tool(old, self.form_dataset('new', *self.NEW_FORM, target='IDENTIFIER:y'))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('differ only in the form of the name of their own test class: 0 datapoints, 0 class records', out)

    def test_a_new_string_that_holds_the_name_of_the_prefix_class(self):
        old = self.form_dataset('old', 'int limit()', '{ return ATest_SplitTest.LIMIT; }')
        status, out = self.run_tool(old, self.form_dataset('new', 'int limit()', '{ return ATest_SplitTestPrefix.LIMIT; }'))
        self.assertEqual(1, status, out)
        self.assertIn('other differences 1', out)
        self.assertIn('#t_split_0 step - field prefixClassNamed', out)

    # Fix wave 2, item 6: the name of the normalized class of the own test class has the guard of the prefix class

    def test_a_new_string_that_holds_the_name_of_the_normalized_class(self):
        old = self.form_dataset('old', *self.OLD_FORM)
        status, out = self.run_tool(old, self.form_dataset('new', 'void load(Consumer<ATest_NormalizedTest> c)',
                                                           self.OLD_FORM[1]), '--list-other')
        self.assertEqual(1, status, out)
        self.assertIn('name form only 0, another order 0, other differences 1', out)
        self.assertIn('#t_split_0 step - field normalizedClassNamed', out)
        self.assertNotIn('name form: ', out)

    def test_the_name_of_the_normalized_class_in_a_file_path_is_not_counted(self):
        steps = [step('', []), step('assertTrue(', ['Apple'])]
        steps[1]['contextualInfos'][0]['currentClasses'] = [
            {'identifier': 'Helper', 'filePath': '/src/test/java/p/ATest_NormalizedTest.java', 'methods': []}]
        folders = [self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(steps))])])
                   for name in ('old', 'new')]
        status, out = self.run_tool(*folders)
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 1', out)

    # Rule 4: another order of the lists of a datapoint from which own test methods were removed

    def order_dataset(self, name, records, candidates, java_tokens=('(',)):
        steps = self.method_steps([], candidates)
        steps[1]['contextualInfos'][0]['invokedMethods'] = records
        steps[1]['nextPossibleJavaTokens'] = list(java_tokens)
        return self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', steps, signature=T_SPLIT['signature'])],
                                                TEST_CASES)])

    # the old records: a stub and a copy, `check` with two annotations; the new ones: without the stub and the copy, in
    # another order, the annotations of `check` (an array two levels down) in another order too
    ORDER_OLD = [context_record(LIMIT), context_record(STUB), context_record(REMOVE_COMMON), context_record(COPY),
                 dict(context_record(CHECK), annotations=['@Override', '@Deprecated'])]
    ORDER_NEW = [dict(context_record(CHECK), annotations=['@Deprecated', '@Override']), context_record(REMOVE_COMMON),
                 context_record(LIMIT)]
    ORDER_OLD_CANDIDATES = ['Apple', 'limit', 'removeCommon', 'testSetFormat', 'x']
    ORDER_NEW_CANDIDATES = ['Apple', 'removeCommon', 'limit', 'x']

    def test_a_stub_removed_and_the_other_methods_in_another_order(self):
        old = self.order_dataset('old', self.ORDER_OLD, self.ORDER_OLD_CANDIDATES)
        status, out = self.run_tool(old, self.order_dataset('new', self.ORDER_NEW, self.ORDER_NEW_CANDIDATES), '--list-other')
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 0, changed as allowed 0 (0 steps changed, 0 generated names removed), name '
                      'form only 0, another order 1, other differences 0', out)
        self.assertIn('same content in another order: 1 datapoints in 1 classes', out)
        self.assertIn('another order: /src/test/java/p/ATest_SplitTest.java#t_split_0', out)

    def test_the_objects_of_the_contextual_information_of_a_step_in_another_order(self):
        # only the arrays inside the objects of `contextualInfos` are sorted, not the list of the objects
        folders = []
        for name, records, candidates in (('old', self.ORDER_OLD, self.ORDER_OLD_CANDIDATES),
                                          ('new', self.ORDER_NEW, self.ORDER_NEW_CANDIDATES)):
            steps = self.method_steps([], candidates)
            context = steps[1]['contextualInfos']
            context[0]['invokedMethods'] = records
            second = {'infoType': 'METHOD_CALL', 'currentClasses': [], 'enumConstants': []}
            context.insert(0 if name == 'new' else 1, second)
            folders.append(self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', steps,
                                                                                       signature=T_SPLIT['signature'])],
                                                            TEST_CASES)]))
        status, out = self.run_tool(*folders)
        self.assertEqual(1, status, out)
        self.assertIn('another order 0, other differences 1', out)

    def test_the_same_reordering_in_a_datapoint_without_a_test_method_removed(self):
        old_records = [r for r in self.ORDER_OLD if r['identifier'] not in ('testSetFormat', 'testSetFormat_split_0')]
        old_candidates = [c for c in self.ORDER_OLD_CANDIDATES if c != 'testSetFormat']
        old = self.order_dataset('old', old_records, old_candidates)
        status, out = self.run_tool(old, self.order_dataset('new', self.ORDER_NEW, self.ORDER_NEW_CANDIDATES))
        self.assertEqual(1, status, out)
        self.assertIn('another order 0, other differences 1', out)
        self.assertIn('same content in another order: 0 datapoints in 0 classes', out)

    def test_a_reordering_and_a_record_missing(self):
        old = self.order_dataset('old', self.ORDER_OLD, self.ORDER_OLD_CANDIDATES)
        new_records = [r for r in self.ORDER_NEW if r['identifier'] != 'removeCommon']
        status, out = self.run_tool(old, self.order_dataset('new', new_records, self.ORDER_NEW_CANDIDATES))
        self.assertEqual(1, status, out)
        self.assertIn('another order 0, other differences 1', out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_a_reordered_array_outside_the_contextual_information(self):
        old = self.order_dataset('old', self.ORDER_OLD, self.ORDER_OLD_CANDIDATES, java_tokens=('(', ')'))
        status, out = self.run_tool(old, self.order_dataset('new', self.ORDER_NEW, self.ORDER_NEW_CANDIDATES,
                                                            java_tokens=(')', '(')))
        self.assertEqual(1, status, out)
        self.assertIn('another order 0, other differences 1', out)
        self.assertIn('#t_split_0 step 1 field nextPossibleJavaTokens', out)

    # Fix round 2: the forms are never reduced in a file path nor in the identifier of the testClass record, and the
    # line of a class has its own guard of the prefix class

    PREFIX_FILE = '/src/test/java/p/ATest_SplitTestPrefix.java'
    SPLIT_FILE = '/src/test/java/p/ATest_SplitTest.java'

    def records(self, change_new):
        """Two folders of one ATest datapoint; `change_new` changes the record of the new one."""
        folders = []
        for name in ('old', 'new'):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
            if name == 'new':
                change_new(record)
            folders.append(self.dataset(name, [record]))
        return self.run_tool(*folders, '--list-other')

    def assert_not_a_name_form(self, out):
        self.assertIn('differ only in the form of the name of their own test class: 0 datapoints, 0 class records', out)
        self.assertNotIn('name form: ', out)

    def test_the_prefix_file_path_of_the_test_class_changed_into_another_form(self):
        status, out = self.records(lambda record: record['testClass'].update(prefixFilePath=self.SPLIT_FILE))
        self.assertEqual(1, status, out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the testClass record of {self.SPLIT_FILE} differs', out)
        self.assert_not_a_name_form(out)

    def test_the_prefix_file_path_of_a_datapoint_changed_into_another_form(self):
        def change(record):
            record['datapoints'][0]['testPrefix']['prefixFilePath'] = self.SPLIT_FILE
        old = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
        old['datapoints'][0]['testPrefix']['prefixFilePath'] = self.PREFIX_FILE
        new = copy.deepcopy(old)
        change(new)
        status, out = self.run_tool(self.dataset('old', [old]), self.dataset('new', [new]), '--list-other')
        self.assertEqual(1, status, out)
        self.assertIn('name form only 0, another order 0, other differences 1', out)
        self.assertIn('#t_split_0 step - field testPrefix', out)
        self.assert_not_a_name_form(out)

    def test_a_file_path_of_the_contextual_information_changed_into_another_form(self):
        def steps(file):
            steps_ = copy.deepcopy(self.NEW_STEPS)
            steps_[1]['contextualInfos'][0]['currentClasses'] = [{'identifier': 'Helper', 'filePath': file, 'methods': []}]
            return steps_
        old = class_record('ATest', [tokens_datapoint('t_split_0', steps(self.SPLIT_FILE))])
        new = class_record('ATest', [tokens_datapoint('t_split_0', steps('/src/test/java/p/ATest.java'))])
        status, out = self.run_tool(self.dataset('old', [old]), self.dataset('new', [new]), '--list-other')
        self.assertEqual(1, status, out)
        self.assertIn('name form only 0, another order 0, other differences 1', out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)
        self.assert_not_a_name_form(out)

    def test_the_identifier_of_the_test_class_changed_into_another_form(self):
        status, out = self.records(lambda record: record['testClass'].update(identifier='ATest_SplitTestPrefix'))
        self.assertEqual(1, status, out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the testClass record of {self.SPLIT_FILE} differs', out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the testClass record of {self.SPLIT_FILE} names the prefix '
                      f'class in the new folder (1 strings outside prefixFilePath)', out)
        self.assert_not_a_name_form(out)

    def test_a_type_record_that_differs_only_in_the_form_of_the_name_is_still_a_name_form(self):
        def accept(type_):
            return {'identifier': 'accept', 'signature': 'void accept(Consumer c)',
                    'parameters': [{'name': 'c', 'type': {'identifier': type_, 'isVoid': False}}]}
        folders = []
        for name, type_ in (('old', 'Consumer<ATest>'), ('new', 'Consumer<ATest_SplitTest>')):
            steps = copy.deepcopy(self.NEW_STEPS)
            steps[1]['contextualInfos'][0]['invokedMethods'] = [accept(type_)]
            record = class_record('ATest', [tokens_datapoint('t_split_0', steps)])
            record['testClass']['auxiliaryMethods'] = [accept(type_)]
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders, '--list-other')
        self.assertEqual(0, status, out)
        self.assertIn('name form only 1, another order 0, other differences 0', out)
        self.assertIn('differ only in the form of the name of their own test class: 1 datapoints, 1 class records', out)

    def test_a_new_test_class_record_that_names_the_prefix_class(self):
        folders = []
        for name, body in (('old', '{ return ATest_SplitTest.LIMIT; }'), ('new', '{ return ATest_SplitTestPrefix.LIMIT; }')):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
            record['testClass']['auxiliaryMethods'] = [{'identifier': 'limit', 'signature': 'int limit()', 'body': body}]
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders, '--list-other')
        self.assertEqual(1, status, out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the testClass record of {self.SPLIT_FILE} names the prefix '
                      f'class in the new folder (1 strings outside prefixFilePath)', out)
        self.assert_not_a_name_form(out)

    def test_a_new_test_class_record_that_names_the_normalized_class(self):
        folders = []
        for name, signature in (('old', 'void load(Consumer<ATest> c)'), ('new', 'void load(Consumer<ATest_NormalizedTest> c)')):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
            record['testClass']['auxiliaryMethods'] = [{'identifier': 'load', 'signature': signature, 'body': '{ }'}]
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders, '--list-other')
        self.assertEqual(1, status, out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the testClass record of {self.SPLIT_FILE} names the normalized '
                      f'class in the new folder (1 strings outside filePath and prefixFilePath)', out)
        self.assert_not_a_name_form(out)

    def test_a_focal_class_record_that_names_the_normalized_class_in_both_folders(self):
        folders = []
        for name in ('old', 'new'):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
            record['focalClass']['fields'] = [{'declarator': 'ATest_NormalizedTest helper'}]
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders)
        self.assertEqual(1, status, out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the focalClass record of {self.SPLIT_FILE} names the '
                      f'normalized class in the new folder (1 strings outside filePath and prefixFilePath)', out)

    def test_a_focal_class_record_that_names_the_prefix_class_in_both_folders(self):
        folders = []
        for name in ('old', 'new'):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
            record['focalClass']['fields'] = [{'declarator': 'ATest_SplitTestPrefix helper'}]
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders)
        self.assertEqual(1, status, out)
        self.assertIn(f'problem: oracles-datapoints-1-0.json: the focalClass record of {self.SPLIT_FILE} names the prefix '
                      f'class in the new folder (1 strings outside prefixFilePath)', out)

    def test_a_class_record_that_differs_only_in_the_form_of_the_name_of_the_own_test_class(self):
        records = []
        for name, (signature, body) in (('old', self.OLD_FORM), ('new', self.NEW_FORM)):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
            record['testClass']['auxiliaryMethods'] = [{'identifier': 'load', 'signature': signature, 'body': body}]
            records.append(self.dataset(name, [record]))
        status, out = self.run_tool(*records, '--list-other')
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 1', out)
        self.assertIn('differ only in the form of the name of their own test class: 0 datapoints, 1 class records', out)
        self.assertIn('name form: /src/test/java/p/ATest_SplitTest.java\n', out)
        self.assertNotIn('problem: ', out)

    # Task 23: the class record of a datapoint shows no body of a test case and no body that holds an assertion (design
    # item 25); `classRecordBodyWithAssertion` counts the records that do

    @staticmethod
    def method(identifier, block, annotations=(), signature=None):
        """A method record of a class record whose body is its signature followed by `block` (None: no body)."""
        signature = signature or f'public void {identifier}()'
        return {'identifier': identifier, 'annotations': list(annotations), 'modifiers': ['public'], 'signature': signature,
                'thrownExceptions': [], 'parameters': [], 'returnType': {'identifier': 'void', 'isVoid': True},
                'javadoc': '', 'body': None if block is None else signature + block, 'invokedMethods': None}

    def class_line(self, change):
        """The class line of CandidateLists.java for one ATest whose testClass record `change` changes."""
        record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))])
        change(record['testClass'])
        folder = self.dataset('one', [record])
        with cc.candidate_lines(os.path.join(folder, 'oracles-datapoints-1-0.json'), self.jar) as lines:
            return [json.loads(text) for text in lines if text.strip()][-1]

    def test_the_records_with_a_body_that_shows_a_test_or_an_assertion_are_counted(self):
        method = self.method

        def change(test_class):
            test_class['testCases'] = [method('t_split_0', '{\n    int x = 1;\n}', ['@Test']),  # a body in testCases
                                       method('u_split_0', None, ['@Test']),
                                       dict(method('v_split_0', None, ['@Test']), body='')]  # no body text
            test_class['auxiliaryMethods'] = [
                method('check', '{\n    assertEquals(1, x);\n}'),
                method('verify', '{\n    org.junit.Assert.assertTrue (x);\n}'),  # qualified, a space before (
                method('positive', '{\n    assert x > 0 : "positive";\n}'),  # an assert statement
                method('hidden', None),
                method('helper', '{\n    return failure(x) + myassertTrue(y) + assertion + fail;\n}'),  # no whole name + (
                # the name of an assertion in the signature only: a helper of the test class named like one
                method('assertThat', '{\n    return new BooleanAssert(actual) {\n    };\n}',
                       signature='protected BooleanAssert assertThat(Boolean actual)')]
            test_class['setupTearDownMethods'] = [method('setUp', '{\n    fail("no set-up");\n}', ['@Before']),
                                                  method('tearDown', '{\n    x = null;\n}', ['@After']),
                                                  method('init', None, ['@BeforeEach'])]
        self.assertEqual(5, self.class_line(change)['classRecordBodyWithAssertion'])

    # The coordinator's ruling on Task 23: the search reads the code of the body only, after the signature (from the
    # first `{`), without comments, string literals, text blocks and character literals, as the module decides that a
    # method holds an assertion (TestClassScope.holdsAssertion)
    CODE_ONLY = {  # case -> (kind, record, counted)
        'an assertion in a line comment only': ('auxiliaryMethods', '{\n    // assertEquals(1, x);\n    x = 1;\n}', 0),
        'an assertion in a block comment only': ('auxiliaryMethods', '{\n    /* assertTrue(x);\n       assert x > 0; */\n    x = 1;\n}', 0),
        'an assertion in a string literal only': ('auxiliaryMethods', '{\n    log("assertEquals(1, x); assert x > 0;");\n}', 0),
        'an assertion in a text block only': ('auxiliaryMethods', '{\n    log("""\n        assertTrue(x);\n        """);\n}', 0),
        'the word assert in a comment': ('auxiliaryMethods', '{\n    // Most of these tests assert on the request\n    x = 1;\n}', 0),
        'a call after a line comment': ('auxiliaryMethods', '{\n    // assertEquals(1, x);\n    assertEquals(2, x);\n}', 1),
        'a call after a block comment': ('auxiliaryMethods', '{\n    /* fail( */ fail("x");\n}', 1),
        'a call after a string that holds //': ('auxiliaryMethods', '{\n    log("// x"); assertTrue(x);\n}', 1),
        'a call after a string that holds an escaped quote': ('auxiliaryMethods', '{\n    log("\\" //"); assertTrue(x);\n}', 1),
        'a call after a character literal of a quote': ('auxiliaryMethods', "{\n    char c = '\"'; assertTrue(c == x);\n}", 1),
        'an assert statement': ('auxiliaryMethods', '{\n    assert x > 0;\n}', 1),
        'a qualified call': ('auxiliaryMethods', '{\n    Assert.assertEquals(1, x);\n}', 1),
        'a longer name': ('auxiliaryMethods', '{\n    xassertEquals(1, x);\n}', 0),
        'assert after a dot': ('auxiliaryMethods', '{\n    x.assert y;\n}', 0),
        # Review of Task 23, minor 1: `assert` is a reserved word, a statement whatever follows it but an identifier
        # character
        'an assert statement with a parenthesis': ('auxiliaryMethods', '{\n    assert(x != null);\n}', 1),
        'an assert statement with a negation': ('auxiliaryMethods', '{\n    assert!flag;\n}', 1),
        'an assert statement of a name': ('auxiliaryMethods', '{\n    assert x;\n}', 1),
        'a name that starts with assert': ('auxiliaryMethods', '{\n    assertion = 1;\n}', 0),
        'a call of a name that ends with assert': ('auxiliaryMethods', '{\n    myassert(x);\n}', 0),
        # Review of Task 23, minor 5: the edges of the code-only pass
        'a call after a character literal of an escaped quote': (
            'auxiliaryMethods', "{\n    char c = '\\''; assertTrue(c == x);\n}", 1),
        'an assertion in an unterminated block comment': ('auxiliaryMethods', '{\n    x = 1; /* assertTrue(x);\n}', 0),
        'an assertion after an escaped triple quote inside a text block': (
            'auxiliaryMethods', '{\n    log("""\n        a \\""" assertTrue(x);\n        """); x = 1;\n}', 0),
        'a call after a text block with an escaped triple quote': (
            'auxiliaryMethods', '{\n    log("""\n        a \\""" b\n        """); assertTrue(x);\n}', 1),
        'a call directly after an empty string': ('auxiliaryMethods', '{\n    String s = "";assertTrue(s.isEmpty());\n}', 1),
        'a set-up method with a call': ('setupTearDownMethods', '{\n    /* setUp */ fail("no set-up");\n}', 1),
        'a test case whose body holds only a comment': ('testCases', '{\n    // assertTrue(x);\n}', 1),
    }

    def class_lines(self, records):
        """The class lines of CandidateLists.java, by case, for one ATest-like class record per case of `records` (case
        -> (kind, record)), the record its only method record."""
        classes, files = [], {}
        for n, (case, (kind, record)) in enumerate(records.items()):
            entry = class_record(f'C{n}Test', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))], [])
            entry['testClass'][kind] = [record]
            classes.append(entry)
            files[entry['testClass']['filePath']] = case
        folder = self.dataset('cases', classes)
        with cc.candidate_lines(os.path.join(folder, 'oracles-datapoints-1-0.json'), self.jar) as lines:
            parsed = [json.loads(text) for text in lines if text.strip()]
        return {files[r['class']]: r['classRecordBodyWithAssertion'] for r in parsed if 'class' in r}

    def test_the_search_reads_the_code_of_the_body_only(self):
        self.maxDiff = None
        records = {case: (kind, self.method('check', block)) for case, (kind, block, _) in self.CODE_ONLY.items()}
        self.assertEqual({case: counted for case, (_, _, counted) in self.CODE_ONLY.items()}, self.class_lines(records))

    def test_the_search_starts_after_the_signature(self):
        self.maxDiff = None
        records = {
            # a helper named like an assertion (vavr): its own signature does not count
            'its own name in the signature only': ('auxiliaryMethods', self.method(
                'assertThat', '{\n    return new BooleanAssert(actual) {\n    };\n}',
                signature='protected BooleanAssert assertThat(Boolean actual)')),
            # a body that does not start with its signature (`Assert.` removed from the body): from its first `{`
            'a body that does not start with its signature': ('auxiliaryMethods', dict(
                self.method('assertTrue', None, signature='public void assertTrue(Assert.Kind k)'),
                body='public void assertTrue(Kind k){\n    k = null;\n}')),
            'a call in such a body': ('auxiliaryMethods', dict(
                self.method('assertTrue', None, signature='public void assertTrue(Assert.Kind k)'),
                body='public void assertTrue(Kind k){\n    fail("k");\n}')),
            'an abstract method named like an assertion': ('auxiliaryMethods', dict(
                self.method('fail', None, signature='public abstract void fail(String message)'),
                body='public abstract void fail(String message);')),
            # Review of Task 23, minor 2: no `{`, no code, also in a body that does not start with its signature
            'such a body without a block': ('auxiliaryMethods', dict(
                self.method('fail', None, signature='public abstract void fail(Assert.Kind k)'),
                body='public abstract void fail(Kind k);'))}
        self.assertEqual({'its own name in the signature only': 0, 'a body that does not start with its signature': 0,
                          'a call in such a body': 1, 'an abstract method named like an assertion': 0,
                          'such a body without a block': 0},
                         self.class_lines(records))

    def test_the_names_of_the_assertions_are_those_of_the_module_and_every_one_is_found(self):
        # the names of the module (JUnitAssertionType): CandidateLists.java keeps a copy of them, which must be the same
        # set both ways (a name missing would hide a body, a stale name would raise a false alarm)
        with open(os.path.join(MODULE, 'src', 'main', 'java', 'star', 'tracto', 'data', 'enums', 'JUnitAssertionType.java'),
                  encoding='utf-8') as f:
            names = re.findall(r'^\s*[A-Z_]+\("(\w+)"\)', f.read(), re.MULTILINE)
        self.assertIn('assertEquals', names)
        self.assertIn('fail', names)
        with open(cc.SOURCE, encoding='utf-8') as f:
            copy_ = re.search(r'JUNIT_ASSERTIONS\s*=\s*List\.of\((.*?)\);', f.read(), re.DOTALL)
        self.assertIsNotNone(copy_, 'no JUNIT_ASSERTIONS = List.of(...) in CandidateLists.java')
        copied = re.findall(r'"(\w+)"', copy_.group(1))
        self.assertEqual(len(copied), len(set(copied)), copied)
        self.assertEqual(set(names), set(copied))

        def change(test_class):
            test_class['testCases'] = []
            test_class['auxiliaryMethods'] = [self.method(f'helper{n}', f'{{\n    {name}(x);\n}}')
                                              for n, name in enumerate(names)]
        self.assertEqual(len(names), self.class_line(change)['classRecordBodyWithAssertion'])

    # Final review of the round, Important 1: a datapoint shows no body of a method of its own test class that the class
    # record has without body, in `testPrefix.invokedMethods` and in the contextual information of its token steps
    # (`ownHiddenBodyShown`; `ownHiddenBodyShownOverride`, the part of a list without class whose method of the test
    # class is annotated with Override, so that the record may be of an ancestor)

    HIDDEN_CHECK = case_record('check', [], [('int', 'index')])  # an asserting helper of the class: no body
    CHECK_SHOWN = dict(HIDDEN_CHECK, body='public void check(int index){\n    assertTrue(index > 0);\n}')
    CHECK_OTHER = dict(case_record('check', [], [('long', 'index')]), body='public void check(long index){\n    x = index;\n}')
    HIDDEN_TO_STRING = case_record('toString', ['@Override'], returns='String')
    TO_STRING_SHOWN = dict(HIDDEN_TO_STRING, body='public String toString(){\n    assertNotNull(name);\n    return name;\n}')
    # A method the split leaves whole whose name holds `test` (a test class that implements Predicate<String>): a record
    # of testCases, so without body in the class record; a helper for the token steps, described with its body when it
    # holds no assertion (the coordinator's ruling on the "declined 6" case)
    HIDDEN_PREDICATE = case_record('test', ['@Override'], [('String', 's')], 'boolean')
    PREDICATE_SHOWN = dict(HIDDEN_PREDICATE, body='public boolean test(String s){\n    return s.isEmpty();\n}')
    PREDICATE_SHOWN_ASSERTING = dict(HIDDEN_PREDICATE, body='public boolean test(String s){\n    assertNotNull(s);\n    '
                                                            'return s.isEmpty();\n}')

    @staticmethod
    def context_class(identifier, methods=(), fields=()):
        return {'identifier': identifier, 'packageIdentifier': 'p', 'superclasses': [], 'interfaces': [], 'filePath': '',
                'fields': list(fields), 'constructors': [], 'methods': list(methods)}

    @staticmethod
    def field(identifier, declarator, clazz=None):
        record = {'identifier': identifier, 'fullSignature': f'private Object {declarator};', 'declarator': declarator,
                  'modifiers': ['private'], 'type': {'identifier': 'Object', 'isVoid': False, 'arrayLevel': 0, 'clazzes': []}}
        if clazz is not None:
            record['clazz'] = clazz
        return record

    def marked_datapoints(self, places, prefix_records=None, test_cases=(T_SPLIT,)):
        """The datapoint lines of CandidateLists.java, by identifier, for ATest (the class record with HIDDEN_CHECK and
        HIDDEN_TO_STRING in `auxiliaryMethods`) with one datapoint per entry of `places` (identifier -> the changes of
        the context object of its second step) and, with `prefix_records`, one datapoint `prefix_split_0` whose test
        prefix invokes those records."""
        datapoints = []
        for identifier, change in places.items():
            steps = [step('', []), step('assertTrue(', ['Apple'])]
            steps[1]['contextualInfos'][0].update(change)
            datapoints.append(tokens_datapoint(identifier, steps, signature=f'public void {identifier}()'))
        if prefix_records is not None:
            dp = tokens_datapoint('prefix_split_0', [step('', []), step('assertTrue(', ['Apple'])],
                                  signature='public void prefix_split_0()')
            dp['testPrefix']['invokedMethods'] = prefix_records
            datapoints.append(dp)
        record = class_record('ATest', datapoints, list(test_cases))
        record['testClass']['auxiliaryMethods'] = [self.HIDDEN_CHECK, self.HIDDEN_TO_STRING,
                                                   self.method('limit', '{\n    return 3;\n}')]
        folder = self.dataset('marks', [record])
        with cc.candidate_lines(os.path.join(folder, 'oracles-datapoints-1-0.json'), self.jar) as lines:
            parsed = [json.loads(text) for text in lines if text.strip()]
        return {r['identifier']: r for r in parsed if 'class' not in r}

    def test_a_body_of_the_own_test_class_that_the_class_record_hides_is_counted_in_every_place(self):
        shown, form, other = self.CHECK_SHOWN, self.context_class, self.context_class
        places = {
            'invoked_split_0': {'invokedMethods': [shown]},
            'constructor_split_0': {'invokedConstructors': [shown]},
            'current_split_0': {'currentClasses': [form('ATest_SplitTest', [shown])]},
            'return_split_0': {'returnClasses': [form('ATest', [shown])]},
            'field_split_0': {'fields': [self.field('self', 'self', form('ATest_SplitTest', [shown]))]},
            # a form of the test class reached through a field of another class record
            'nested_split_0': {'currentClasses': [other('Helper', fields=[self.field('owner', 'owner',
                                                                                    form('ATest_SplitTestPrefix', [shown]))])]},
            'two_split_0': {'invokedMethods': [shown], 'currentClasses': [form('ATest', [shown])]},
            # the same records without body, a record of another signature, a record of the methods of another class
            'hidden_split_0': {'invokedMethods': [self.HIDDEN_CHECK], 'currentClasses': [form('ATest', [self.HIDDEN_CHECK])]},
            'other_signature_split_0': {'invokedMethods': [self.CHECK_OTHER], 'currentClasses': [form('ATest', [self.CHECK_OTHER])]},
            'other_class_split_0': {'currentClasses': [other('BaseTest', [shown])],
                                    'fields': [self.field('base', 'base', other('BaseTest', [shown]))]},
            # a method of the test class annotated with Override: in a list without class the record may be an ancestor's
            'override_split_0': {'invokedMethods': [self.TO_STRING_SHOWN]},
            'override_in_form_split_0': {'currentClasses': [form('ATest', [self.TO_STRING_SHOWN])]},
        }
        marks = self.marked_datapoints(places, prefix_records=[shown, self.HIDDEN_CHECK, self.CHECK_OTHER])
        self.assertEqual({'invoked_split_0': (1, 0), 'constructor_split_0': (1, 0), 'current_split_0': (1, 0),
                          'return_split_0': (1, 0), 'field_split_0': (1, 0), 'nested_split_0': (1, 0), 'two_split_0': (2, 0),
                          'hidden_split_0': (0, 0), 'other_signature_split_0': (0, 0), 'other_class_split_0': (0, 0),
                          'override_split_0': (1, 1), 'override_in_form_split_0': (1, 0), 'prefix_split_0': (1, 0)},
                         {identifier: (r['ownHiddenBodyShown'], r['ownHiddenBodyShownOverride'])
                          for identifier, r in marks.items()})

    def leak_dataset(self, name, records):
        """ATest with one datapoint t_split_0 whose second step invokes `records`."""
        steps = [step('', []), step('assertTrue(', ['Apple'])]
        steps[1]['contextualInfos'][0]['invokedMethods'] = records
        record = class_record('ATest', [tokens_datapoint('t_split_0', steps, signature=T_SPLIT['signature'])], [T_SPLIT])
        record['testClass']['auxiliaryMethods'] = [self.HIDDEN_CHECK]
        return self.dataset(name, [record])

    def test_a_datapoint_that_shows_such_a_body_is_a_problem_also_against_itself(self):
        folder = self.leak_dataset('one', [self.CHECK_SHOWN])
        status, out = self.run_tool(folder, folder)
        self.assertEqual(1, status, out)
        self.assertIn('compared 1, identical 1', out)
        self.assertEqual(['problem: /src/test/java/p/ATest_SplitTest.java#t_split_0: shows 1 bodies with an assertion of '
                          'methods of its own test class that its class record has without body, in the new folder (0 of '
                          'them in a list without class, of a method annotated with Override)'],
                         [text for text in out.splitlines() if text.startswith('problem: ')])
        self.assertIn('bodies of the own test class shown: 1 in 1 datapoints of the new folder', out)

    def test_a_method_left_whole_without_assertion_is_described_with_its_body(self):
        marks = self.marked_datapoints(
            {'plain_split_0': {'invokedMethods': [self.PREDICATE_SHOWN]},
             'plain_in_form_split_0': {'currentClasses': [self.context_class('ATest', [self.PREDICATE_SHOWN])]},
             'asserting_split_0': {'invokedMethods': [self.PREDICATE_SHOWN_ASSERTING]},
             'asserting_in_form_split_0': {'currentClasses': [self.context_class('ATest', [self.PREDICATE_SHOWN_ASSERTING])]}},
            prefix_records=[self.PREDICATE_SHOWN], test_cases=(T_SPLIT, self.HIDDEN_PREDICATE))
        self.assertEqual({'plain_split_0': (0, 0, 0), 'plain_in_form_split_0': (0, 0, 0), 'prefix_split_0': (0, 0, 0),
                          'asserting_split_0': (1, 1, 0), 'asserting_in_form_split_0': (1, 0, 0)},
                         {identifier: (r['ownHiddenBodyShown'], r['ownHiddenBodyShownOverride'], r['ownTestMethodRecords'])
                          for identifier, r in marks.items()})

    def test_a_folder_with_a_method_left_whole_described_with_its_body_passes(self):
        steps = [step('', []), step('assertTrue(', ['Apple'])]
        steps[1]['contextualInfos'][0]['invokedMethods'] = [self.PREDICATE_SHOWN]
        record = class_record('ATest', [tokens_datapoint('t_split_0', steps, signature=T_SPLIT['signature'])],
                              [T_SPLIT, self.HIDDEN_PREDICATE])
        folder = self.dataset('one', [record])
        status, out = self.run_tool(folder, folder)
        self.assertEqual(0, status, out)
        self.assertIn('bodies of the own test class shown: 0 in 0 datapoints of the new folder', out)
        self.assertNotIn('problem: ', out)

    def test_a_datapoint_without_such_a_body_against_itself(self):
        folder = self.leak_dataset('one', [self.HIDDEN_CHECK, self.CHECK_OTHER])
        status, out = self.run_tool(folder, folder)
        self.assertEqual(0, status, out)
        self.assertIn('bodies of the own test class shown: 0 in 0 datapoints of the new folder', out)

    def test_such_a_body_in_the_old_folder_only_is_not_this_problem(self):
        status, out = self.run_tool(self.leak_dataset('old', [self.CHECK_SHOWN]), self.leak_dataset('new', [self.HIDDEN_CHECK]))
        self.assertEqual(1, status, out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)
        self.assertNotIn('problem: ', out)

    # Final review of the round, Minor 1: the field declarators that hold an assertion are counted, not judged

    def test_the_field_declarators_with_an_assertion_of_the_class_record(self):
        def change(test_class):
            test_class['fields'] = [self.field('check', 'check = () -> assertEquals(200, status)'),
                                    self.field('name', 'name = "assertEquals(1, x)"'),  # a literal
                                    self.field('x', 'x'),
                                    self.field('y', 'y = fail("no")'),
                                    self.field('z', 'z = new Thread(() -> {\n    assert ready;\n})'),
                                    self.field('w', 'w = 1 // assertTrue(x)')]  # a comment
        self.assertEqual(3, self.class_line(change)['fieldDeclaratorWithAssertion'])

    def test_the_field_declarators_with_an_assertion_of_the_contextual_information(self):
        asserting = self.field('check', 'check = () -> assertEquals(200, status)')
        places = {
            # a field of the context without class: counted (its class cannot be told)
            'fields_split_0': {'fields': [asserting, self.field('x', 'x')]},
            'form_split_0': {'currentClasses': [self.context_class('ATest_SplitTest', fields=[asserting])]},
            'other_split_0': {'currentClasses': [self.context_class('BaseTest', fields=[asserting])],
                              'fields': [self.field('base', 'base', self.context_class('BaseTest', fields=[asserting]))]},
            'nested_split_0': {'returnClasses': [self.context_class('Helper', fields=[
                self.field('owner', 'owner', self.context_class('ATest', fields=[asserting]))])]},
        }
        marks = self.marked_datapoints(places)
        self.assertEqual({'fields_split_0': 1, 'form_split_0': 1, 'other_split_0': 0, 'nested_split_0': 1},
                         {identifier: r['fieldDeclaratorWithAssertion'] for identifier, r in marks.items()})

    def test_the_field_declarators_with_an_assertion_are_a_note(self):
        steps = [step('', []), step('assertTrue(', ['Apple'])]
        steps[1]['contextualInfos'][0]['fields'] = [self.field('check', 'check = () -> fail("x")')]
        record = class_record('ATest', [tokens_datapoint('t_split_0', steps)])
        record['testClass']['fields'] = [self.field('check', 'check = () -> fail("x")'), self.field('y', 'y = fail("y")')]
        folder = self.dataset('one', [record])
        status, out = self.run_tool(folder, folder)
        self.assertEqual(0, status, out)
        self.assertIn('note: field declarators with an assertion (counted, not judged), in the new folder: 2 in the class '
                      'records, 1 in the datapoints', out)

    def test_a_class_record_of_the_new_code_counts_none(self):
        def change(test_class):
            test_class['testCases'] = [case_record('t_split_0')]
            test_class['auxiliaryMethods'] = [HIDDEN_STUB, self.method('limit', '{\n    return 3;\n}')]
            test_class['setupTearDownMethods'] = [self.method('setUp', None, ['@Before'])]
        self.assertEqual(0, self.class_line(change)['classRecordBodyWithAssertion'])

    def test_a_new_class_record_with_a_body_in_test_cases_is_a_problem(self):
        folders = []
        for name in ('old', 'new'):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))],
                                  [self.method('t_split_0', '{\n    int x = 1;\n}', ['@Test'])])
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders)
        self.assertEqual(1, status, out)
        self.assertIn('compared 1, identical 1', out)
        self.assertEqual([f'problem: oracles-datapoints-1-0.json: the testClass record of {self.SPLIT_FILE} shows 1 bodies '
                          f'of a test case or with an assertion in the new folder (testCases, auxiliaryMethods, '
                          f'setupTearDownMethods)'], [text for text in out.splitlines() if text.startswith('problem: ')])

    def test_the_bodies_of_the_test_cases_in_the_old_folder_only_are_not_a_problem(self):
        # the old folder of the code before design item 25: the bodies of its test cases are not judged (nor hashed)
        folders = []
        for name, block in (('old', '{\n    assertTrue(x);\n}'), ('new', None)):
            record = class_record('ATest', [tokens_datapoint('t_split_0', copy.deepcopy(self.NEW_STEPS))],
                                  [self.method('t_split_0', block, ['@Test'])])
            folders.append(self.dataset(name, [record]))
        status, out = self.run_tool(*folders)
        self.assertEqual(0, status, out)
        self.assertIn('compared 1, identical 1', out)
        self.assertNotIn('problem: ', out)


@contextlib.contextmanager
def stderr_of_children():
    """Redirects the file descriptor 2 (the standard error of the child processes, zstd) to a buffer for the block."""
    saved = os.dup(2)
    buffer = io.BytesIO()
    with tempfile.TemporaryFile() as f:
        os.dup2(f.fileno(), 2)
        try:
            yield buffer
        finally:
            os.dup2(saved, 2)
            os.close(saved)
            f.seek(0)
            buffer.write(f.read())


if __name__ == '__main__':
    unittest.main()
