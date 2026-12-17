#!/usr/bin/env python3
"""Tests of cr_check.py (offline): python3 -m unittest test_cr_check (from tools/gen)"""
import contextlib
import io
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import cr_check as cc  # noqa: E402

CLEAN_JAVA = b'package p;\n\nclass A_SplitTest {\n    void m() {\n        String s = "a\\r";\n    }\n}\n'
CLEAN_DATASET = b'[{"body":"void m() {\\n    s = \\"a\\\\r\\";\\n}","javadoc":"    /**\\n     * Doc.\\n     */"}]\n'


class CrCheckTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()

    def tearDown(self):
        shutil.rmtree(self.dir)

    def write(self, relative, content):
        path = os.path.join(self.dir, *relative.split('/'))
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'wb') as f:
            f.write(content)
        return path

    def run_check(self, *folders):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = cc.main(list(folders) or [self.dir])
        return code, out.getvalue()

    def clean_output(self):
        self.write('test-split/p/regular/src/test/java/p/A_SplitTest.java', CLEAN_JAVA)
        self.write('datasets/p/oracles-datapoints-p-0.json', CLEAN_DATASET)

    def test_a_clean_folder_passes(self):
        self.clean_output()
        code, out = self.run_check()
        self.assertEqual(0, code, out)
        self.assertIn('read 2 files (1 Java files under test-normalize or test-split, 1 dataset files)', out)
        self.assertIn('PASS', out)
        self.assertNotIn('CR ', out)

    def test_a_carriage_return_in_a_generated_java_file_fails_and_names_the_file(self):
        self.clean_output()
        path = self.write('test-normalize/p/normalized/src/test/java/p/A_NormalizedTest.java',
                          CLEAN_JAVA.replace(b'class', b'class\r', 1))
        code, out = self.run_check()
        self.assertEqual(1, code, out)
        self.assertIn('CR %s: 1 bytes 0x0D' % path, out)
        self.assertIn('FAIL', out)

    def test_an_escaped_carriage_return_in_a_dataset_fails(self):
        path = self.write('datasets/p/d.json', b'["a\\rb"]')  # one backslash and r: an escaped CR
        code, out = self.run_check()
        self.assertEqual(1, code, out)
        self.assertIn('CR %s: 0 bytes 0x0D, 1 escaped' % path, out)

    def test_an_escaped_backslash_before_the_letter_r_is_not_a_carriage_return(self):
        self.write('datasets/p/d.json', b'["a\\\\rb"]')  # two backslashes and r: an escaped backslash, then r
        code, out = self.run_check()
        self.assertEqual(0, code, out)
        self.assertIn('PASS', out)

    def test_an_empty_folder_reads_nothing(self):
        code, out = self.run_check()
        self.assertEqual(2, code, out)
        self.assertIn('NOTHING READ', out)
        self.assertNotIn('PASS', out)

    def test_the_escaped_forms_of_a_carriage_return_are_counted(self):
        # \u000d, \u000D, an escaped backslash then an escaped CR (three backslashes); not \u000a, not \\u000d
        path = self.write('datasets/p/d.jsonl', b'{"a":"x\\u000dy"}\n{"b":"\\u000D"}\n{"c":"\\\\\\r"}\n'
                                                b'{"d":"\\u000a\\\\u000d\\"r"}\n')
        code, out = self.run_check()
        self.assertEqual(1, code, out)
        self.assertIn('CR %s: 0 bytes 0x0D, 3 escaped' % path, out)

    def test_a_carriage_return_byte_in_a_dataset_is_counted(self):
        path = self.write('datasets/p/d.json', b'[\r\n"a"\r\n]\r\n')
        code, out = self.run_check()
        self.assertEqual(1, code, out)
        self.assertIn('CR %s: 3 bytes 0x0D, 0 escaped' % path, out)

    def test_an_escape_cut_by_a_block_boundary_is_counted_once(self):
        content = (b'["\\r", "\\\\r", "\\\\\\r", "\\u000d", "\\u000D", "\\\\u000d", "\\u000a", "\\"\\r", '
                   b'"\\\\\\\\", "r\\\\", "\\u0041\\r"]')
        path = self.write('datasets/p/d.json', content)
        expected = cc.count_file(path, True, block=len(content) + 1)
        self.assertEqual((0, 6), expected)
        for block in range(1, len(content) + 1):
            self.assertEqual(expected, cc.count_file(path, True, block=block), 'block of %d bytes' % block)

    def test_a_java_file_outside_the_generated_folders_is_not_read(self):
        self.clean_output()
        self.write('repo/src/test/java/p/A.java', b'class A {}\r\n')
        code, out = self.run_check()
        self.assertEqual(0, code, out)
        self.assertIn('not read: 1 files, .java outside test-normalize and test-split 1', out)

    def test_a_compressed_dataset_is_not_read_and_is_said(self):
        self.write('datasets/p/oracles-datapoints-p-0.json.zst', b'\x28\xb5\x2f\xfd\r')
        code, out = self.run_check()
        self.assertEqual(2, code, out)
        self.assertIn('not read: 1 files, .json.zst 1', out)
        self.assertIn('NOTHING READ', out)

    def test_a_compressed_dataset_next_to_a_clean_one_is_said(self):
        self.clean_output()
        self.write('datasets/p/oracles-datapoints-p-1.json.zst', b'\x28\xb5\x2f\xfd')
        self.write('logs/run.log', b'x\r\n')
        code, out = self.run_check()
        self.assertEqual(0, code, out)
        self.assertIn('not read: 2 files, .json.zst 1, .log 1', out)

    def test_every_folder_given_is_read_and_a_missing_one_is_said(self):
        first = self.write('one/test-split/A_SplitTest.java', CLEAN_JAVA)
        second = self.write('two/d.json', b'["\\r"]')
        missing = os.path.join(self.dir, 'missing')
        code, out = self.run_check(os.path.dirname(os.path.dirname(first)), os.path.dirname(second), missing)
        self.assertEqual(1, code, out)
        self.assertIn('read 2 files', out)
        self.assertIn('%s: not a folder' % missing, out)

    def test_only_missing_folders_read_nothing(self):
        code, out = self.run_check(os.path.join(self.dir, 'missing'))
        self.assertEqual(2, code, out)
        self.assertIn('NOTHING READ', out)

    def test_no_folder_is_a_usage_error(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = cc.main([])
        self.assertEqual(2, code)


if __name__ == '__main__':
    unittest.main()
