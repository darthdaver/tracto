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
        # a cleanup, not tearDown: the permissions a test takes away are given back first (cleanups run last in, first out)
        self.addCleanup(shutil.rmtree, self.dir)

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

    def test_every_folder_given_is_read(self):
        first = self.write('one/test-split/A_SplitTest.java', CLEAN_JAVA)
        second = self.write('two/d.json', b'["\\r"]')
        code, out = self.run_check(os.path.dirname(os.path.dirname(first)), os.path.dirname(second))
        self.assertEqual(1, code, out)
        self.assertIn('read 2 files', out)
        self.assertIn('CR %s: 0 bytes 0x0D, 1 escaped' % second, out)

    def test_a_missing_folder_is_an_error_before_anything_is_read(self):
        self.clean_output()
        missing = os.path.join(self.dir, 'test-splt')  # a typo next to a clean folder
        code, out = self.run_check(self.dir, missing)
        self.assertEqual(2, code, out)
        self.assertIn('%s: not a folder' % missing, out)
        self.assertIn('ERROR', out)
        self.assertNotIn('read ', out)
        self.assertNotIn('PASS', out)

    def test_only_missing_folders_are_an_error(self):
        missing = os.path.join(self.dir, 'missing')
        code, out = self.run_check(missing)
        self.assertEqual(2, code, out)
        self.assertIn('%s: not a folder' % missing, out)
        self.assertNotIn('PASS', out)

    def test_a_symlinked_folder_is_followed(self):
        self.clean_output()
        target = self.write('elsewhere/ds/d.json', b'["bad\\r"]')
        os.symlink(os.path.dirname(target), os.path.join(self.dir, 'out-linked'))
        code, out = self.run_check(os.path.join(self.dir, 'test-split'), os.path.join(self.dir, 'datasets'),
                                   os.path.join(self.dir, 'out-linked'))
        self.assertEqual(1, code, out)
        self.assertIn('CR %s: 0 bytes 0x0D, 1 escaped' % os.path.join(self.dir, 'out-linked', 'd.json'), out)

    def test_a_symlinked_subfolder_is_followed(self):
        self.clean_output()
        target = self.write('elsewhere/ds/d.json', b'["bad\\r"]')
        os.makedirs(os.path.join(self.dir, 'out'))
        self.write('out/datasets/clean.json', CLEAN_DATASET)
        os.symlink(os.path.dirname(target), os.path.join(self.dir, 'out', 'linked'))
        code, out = self.run_check(os.path.join(self.dir, 'out'))
        self.assertEqual(1, code, out)
        self.assertIn('CR %s: 0 bytes 0x0D, 1 escaped' % os.path.join(self.dir, 'out', 'linked', 'd.json'), out)
        self.assertIn('links: 1 symlinked folders followed, 0 folders not walked again', out)

    def test_a_loop_of_links_ends_and_reads_every_file_once(self):
        self.clean_output()
        os.symlink(self.dir, os.path.join(self.dir, 'datasets', 'p', 'up'))  # a link to an ancestor
        os.symlink(os.path.join(self.dir, 'test-split'), os.path.join(self.dir, 'again'))  # a second path
        code, out = self.run_check()
        self.assertEqual(0, code, out)
        # `again` comes first (sorted) and is followed; `up` (the root) and `test-split` (read through `again`) are not
        # walked again; the Java file read through `again` is still a generated file (its real path)
        self.assertIn('read 2 files (1 Java files under test-normalize or test-split, 1 dataset files)', out)
        self.assertIn('links: 1 symlinked folders followed, 2 folders not walked again', out)

    def test_a_folder_given_twice_or_inside_another_is_read_once(self):
        self.clean_output()
        code, out = self.run_check(os.path.join(self.dir, 'datasets'), self.dir, self.dir)
        self.assertEqual(0, code, out)
        self.assertIn('read 2 files', out)
        self.assertIn('%s: already walked' % self.dir, out)

    def test_a_file_that_cannot_be_read_is_said_and_never_passes(self):
        self.clean_output()
        broken = os.path.join(self.dir, 'datasets', 'p', 'broken.json')
        os.symlink(os.path.join(self.dir, 'nowhere.json'), broken)  # a stand-in for a file that cannot be read
        code, out = self.run_check()
        self.assertEqual(2, code, out)
        self.assertIn('UNREADABLE %s' % broken, out)
        self.assertIn('INCOMPLETE', out)
        self.assertNotIn('PASS', out)

    @unittest.skipIf(hasattr(os, 'geteuid') and os.geteuid() == 0, 'root reads a file without read permission')
    def test_a_file_without_read_permission_is_said_and_never_passes(self):
        self.clean_output()
        path = self.write('datasets/p/locked.json', CLEAN_DATASET)
        os.chmod(path, 0)
        self.addCleanup(os.chmod, path, 0o644)
        code, out = self.run_check()
        self.assertEqual(2, code, out)
        self.assertIn('UNREADABLE %s' % path, out)
        self.assertNotIn('PASS', out)

    @unittest.skipIf(hasattr(os, 'geteuid') and os.geteuid() == 0, 'root lists a folder without read permission')
    def test_a_folder_that_cannot_be_listed_is_said_and_never_passes(self):
        self.clean_output()
        locked = os.path.join(self.dir, 'test-split', 'locked')
        self.write('test-split/locked/B_SplitTest.java', CLEAN_JAVA.replace(b'class', b'class\r', 1))
        os.chmod(locked, 0)
        self.addCleanup(os.chmod, locked, 0o755)
        code, out = self.run_check()
        self.assertEqual(2, code, out)
        self.assertIn('UNREADABLE %s' % locked, out)
        self.assertNotIn('PASS', out)

    def test_a_carriage_return_found_fails_even_with_a_file_that_cannot_be_read(self):
        path = self.write('datasets/p/d.json', b'["a\\rb"]')
        broken = os.path.join(self.dir, 'datasets', 'p', 'broken.json')
        os.symlink(os.path.join(self.dir, 'nowhere.json'), broken)
        code, out = self.run_check()
        self.assertEqual(1, code, out)
        self.assertIn('CR %s' % path, out)
        self.assertIn('UNREADABLE %s' % broken, out)

    def test_no_folder_is_a_usage_error(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = cc.main([])
        self.assertEqual(2, code)


if __name__ == '__main__':
    unittest.main()
