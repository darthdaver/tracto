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
FILE = '/src/test/java/p/ATestSTARSplitTest.java'


def datapoint(candidates, identifier='t_split_0', md5='m', fields=None, steps=None):
    """A parsed datapoint line of CandidateLists.java: one step per list of candidates."""
    return {'file': FILE, 'identifier': identifier, 'md5': md5,
            'fields': fields if fields is not None else {'testPrefix': 'p', 'target': 'g'},
            'steps': steps if steps is not None else [{'partialSnippet': 's%d' % i, 'target': 't%d' % i}
                                                       for i in range(len(candidates))],
            'candidates': candidates}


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
        old = ['Zebra', 'ATestSTARSplitTest', 'Apple', 'ATestSTARSplitTestPrefix', 'ATestSTARNormalizedTest', 'com', 'x']
        self.assertEqual(3, cc.allowed_change(old, ['Apple', 'Zebra', 'com', 'x']))

    def test_a_list_of_class_names_only(self):
        self.assertEqual(1, cc.allowed_change(['B', 'ATestSTARSplitTest', 'A', 'C'], ['A', 'B', 'C']))

    def test_a_name_removed_that_is_not_generated(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'com'], ['A', 'com']))

    def test_a_name_added(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'com'], ['A', 'B', 'C', 'com']))

    def test_a_generated_name_in_the_new_list(self):
        self.assertIsNone(cc.allowed_change(['B', 'ATestSTARSplitTest', 'com'], ['ATestSTARSplitTest', 'B', 'com']))

    def test_a_candidate_after_the_class_names_moved(self):
        self.assertIsNone(cc.allowed_change(['B', 'A', 'com', 'x', 'y'], ['A', 'B', 'com', 'y', 'x']))

    def test_the_class_names_in_another_order_than_sorted(self):
        self.assertIsNone(cc.allowed_change(['A', 'B', 'C', 'com'], ['B', 'A', 'C', 'com']))


class OwnTestClassTest(unittest.TestCase):
    """The rule of Step 56 on the candidates and on the strings of a datapoint."""

    def test_the_forms_of_the_own_test_class(self):
        self.assertEqual({'ATest', 'ATestSTARSplitTest', 'ATestSTARSplitTestPrefix', 'ATestSTARNormalizedTest'},
                         cc.own_forms('ATest'))
        self.assertEqual(set(), cc.own_forms(None))

    def test_the_own_test_class_removed(self):
        self.assertEqual(0, cc.allowed_change(['ATest', 'Apple', 'BTest', 'com'], ['Apple', 'BTest', 'com'], 'ATest'))

    def test_the_own_test_class_and_its_generated_classes_removed_and_the_names_sorted(self):
        old = ['Zebra', 'ATestSTARSplitTest', 'ATest', 'Apple', 'ATestSTARSplitTestPrefix', 'com']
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
        self.assertEqual(('allowed', 2, 0, [], 2, False), cc.compare_datapoints(old, new))

    def test_a_new_list_that_holds_a_form_of_the_own_test_class(self):
        for form in ('ATest', 'ATestSTARSplitTest', 'ATestSTARSplitTestPrefix', 'ATestSTARNormalizedTest'):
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
        self.assertEqual(('allowed', 0, 0, [], 0, True), cc.compare_datapoints(old, new))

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


class CompareDatapointsTest(unittest.TestCase):
    def test_identical(self):
        old = datapoint([[], ['A', 'B', 'com']])
        result = cc.compare_datapoints(old, copy.deepcopy(old))
        self.assertEqual(('identical', 0, 0, [], 0, False), result)

    def test_changed_as_allowed(self):
        old = datapoint([[], ['B', 'ATestSTARSplitTest', 'A', 'com'], ['C', 'A', 'x']])
        new = datapoint([[], ['A', 'B', 'com'], ['A', 'C', 'x']])
        self.assertEqual(('allowed', 2, 1, [], 0, False), cc.compare_datapoints(old, new))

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
        self.assertEqual((2, 2, 1), (counts.compared, counts.identical, counts.other))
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
            result.append(line({'class': file, 'testClass': 'tc', 'focalClass': 'fc'}))
        return result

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
        new[-1] = line({'class': '/a.java', 'testClass': 'tc', 'focalClass': 'other'})
        counts = cc.Counts()
        cc.compare_streams('f.json', iter(self.lines(('/a.java', [dp]))), iter(new), counts)
        self.assertEqual(1, len(counts.problems))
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


def class_record(name, datapoints):
    return {'junitVersion': '5',
            'testClass': {'identifier': name + 'STARSplitTest', 'packageIdentifier': 'p',
                          'filePath': f'/src/test/java/p/{name}STARSplitTest.java',
                          'prefixFilePath': f'/src/test/java/p/{name}STARSplitTestPrefix.java', 'testCases': [{'identifier': 'x'}]},
            'focalClass': {'identifier': name[:-4], 'filePath': f'/src/main/java/p/{name[:-4]}.java'},
            'datapoints': datapoints}


def tokens_datapoint(identifier, steps, target='assertTrue(x);'):
    return {'testPrefix': {'identifier': identifier, 'body': '{ }'}, 'target': target, 'tokenSteps': steps}


class WholeToolTest(unittest.TestCase):
    """The tool with CandidateLists.java on two dataset folders."""

    # The generated classes of another test class of the package: a new list that holds a form of the own test class of
    # its datapoint (ATest, BTest) fails, also when it equals the old one (Step 56)
    OLD_STEPS = [step('', []),
                 step('assertTrue(', ['Zebra', 'ZooTestSTARSplitTest', 'Apple', 'ZooTestSTARNormalizedTest', 'com', 'x'])]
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
                      'other differences 0, only in the old folder 0, only in the new folder 0', out)

    def test_class_names_sorted_and_generated_names_removed(self):
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(self.NEW_STEPS)))
        self.assertEqual(0, status, out)
        self.assertIn('compared 3, identical 0, changed as allowed 3 (3 steps changed, 6 generated names removed), '
                      'other differences 0', out)

    def test_another_field_of_a_step(self):
        changed = copy.deepcopy(self.NEW_STEPS)
        changed[1]['contextualInfos'][0]['infoType'] = 'METHOD_CALL'
        old = self.dataset('old', self.two_datapoints(self.OLD_STEPS))
        status, out = self.run_tool(old, self.dataset('new', self.two_datapoints(changed)))
        self.assertEqual(1, status, out)
        self.assertIn('changed as allowed 0 (0 steps changed, 0 generated names removed), other differences 3', out)
        self.assertIn('/src/test/java/p/ATestSTARSplitTest.java#t_split_0 step 1 field contextualInfos', out)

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

    OLD_OWN = ['ATest', 'ATestSTARSplitTest', 'Apple', 'BTest', 'Zebra', 'com', 'x']
    NEW_OWN = ['Apple', 'BTest', 'Zebra', 'com', 'x']
    OLD_BODY = '{ return ATestSTARSplitTestPrefix.LIMIT + ATestSTARSplitTestPrefix.LIMIT; }'
    NEW_BODY = '{ return ATestSTARSplitTest.LIMIT + ATestSTARSplitTest.LIMIT; }'

    def own_class_dataset(self, name, candidates, body):
        return self.dataset(name, [class_record('ATest', [tokens_datapoint('t_split_0', self.own_class_steps(candidates, body)),
                                                          tokens_datapoint('u_split_0', self.own_class_steps(candidates, 'x'))])])

    def test_the_own_test_class_removed_and_the_prefix_class_renamed(self):
        old = self.own_class_dataset('old', self.OLD_OWN, self.OLD_BODY)
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, self.NEW_BODY))
        self.assertEqual(0, status, out)
        self.assertIn('compared 2, identical 0, changed as allowed 2 (2 steps changed, 2 generated names removed), '
                      'other differences 0', out)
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
        old = self.own_class_dataset('old', self.NEW_OWN, '{ return BTestSTARSplitTestPrefix.LIMIT; }')
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, '{ return BTestSTARSplitTest.LIMIT; }'))
        self.assertEqual(1, status, out)
        self.assertIn('#t_split_0 step 1 field contextualInfos', out)

    def test_a_longer_name_that_starts_with_the_prefix_class_is_not_renamed(self):
        old = self.own_class_dataset('old', self.NEW_OWN, '{ return ATestSTARSplitTestPrefixes.LIMIT; }')
        status, out = self.run_tool(old, self.own_class_dataset('new', self.NEW_OWN, '{ return ATestSTARSplitTestes.LIMIT; }'))
        self.assertEqual(1, status, out)

    def test_a_prefix_file_path_in_a_datapoint_is_not_renamed(self):
        classes = []
        for _ in range(2):
            datapoint_ = tokens_datapoint('t_split_0', self.own_class_steps(self.NEW_OWN, self.NEW_BODY))
            datapoint_['testPrefix']['prefixFilePath'] = '/src/test/java/p/ATestSTARSplitTestPrefix.java'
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
        self.assertEqual([f'other datapoint: /src/test/java/p/ATestSTARSplitTest.java#{name} (1 differences, the first: step 1 '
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
        self.assertIn('other difference: /src/test/java/p/ATestSTARSplitTest.java step - field the order of the datapoints', out)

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
