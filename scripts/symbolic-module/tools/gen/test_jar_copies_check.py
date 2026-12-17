#!/usr/bin/env python3
"""Tests of jar_copies_check.py (offline): python3 -m unittest test_jar_copies_check (from tools/gen)"""
import contextlib
import io
import os
import shutil
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import jar_copies_check as jc  # noqa: E402

BASE = 'com/github/javaparser/resolution/types/Foo'


class JarCopiesCheckTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.sources = os.path.join(self.dir, 'src', 'main', 'java', 'com', 'github', 'javaparser')
        self.classes = os.path.join(self.dir, 'classes')
        self.m2 = os.path.join(self.dir, 'm2')
        os.makedirs(os.path.join(self.sources, 'resolution', 'types'))
        os.makedirs(os.path.join(self.classes, os.path.dirname(BASE)))
        os.makedirs(self.m2)
        self.source('Foo.java')
        self.build('Foo.class', b'outer-copy')
        self.build('Foo$1.class', b'inner-copy')

    def tearDown(self):
        shutil.rmtree(self.dir)

    def source(self, name):
        with open(os.path.join(self.sources, 'resolution', 'types', name), 'w') as f:
            f.write('class X {}')

    def build(self, name, content):
        with open(os.path.join(self.classes, os.path.dirname(BASE), name), 'wb') as f:
            f.write(content)

    def jar(self, entries, name='module.jar', folder=None):
        path = os.path.join(folder or self.dir, name)
        with zipfile.ZipFile(path, 'w') as z:
            for entry, content in entries:
                with warnings_off():
                    z.writestr(entry, content)
        return path

    def run_check(self, jar, sources=None):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = jc.main([jar, '--classes', self.classes, '--sources', sources or self.sources, '--m2', self.m2])
        return code, out.getvalue()

    def good(self):
        return [(BASE + '.class', b'outer-copy'), (BASE + '$1.class', b'inner-copy'), ('other/Y.class', b'y')]

    def test_pass_when_entries_equal_the_compiled_copy(self):
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(0, code, out)
        self.assertIn('PASS', out)
        self.assertNotIn('FAIL', out)

    def test_fail_when_an_entry_has_another_content(self):
        code, out = self.run_check(self.jar([(BASE + '.class', b'javaparser-original'), (BASE + '$1.class', b'inner-copy')]))
        self.assertEqual(1, code)
        self.assertIn('FAIL', out)
        self.assertIn(BASE + '.class', out)

    def test_fail_when_an_inner_entry_has_another_content(self):
        code, out = self.run_check(self.jar([(BASE + '.class', b'outer-copy'), (BASE + '$1.class', b'mix')]))
        self.assertEqual(1, code)
        self.assertIn(BASE + '$1.class', out)

    def test_fail_when_an_entry_is_twice_in_the_jar(self):
        code, out = self.run_check(self.jar(self.good() + [(BASE + '.class', b'outer-copy')]))
        self.assertEqual(1, code)
        self.assertIn('FAIL', out)
        self.assertIn('twice', out)

    def test_fail_when_the_jar_lacks_an_entry_of_the_build(self):
        code, out = self.run_check(self.jar([(BASE + '.class', b'outer-copy')]))
        self.assertEqual(1, code)
        self.assertIn('missing', out)

    def test_fail_when_the_class_was_not_compiled(self):
        os.remove(os.path.join(self.classes, os.path.dirname(BASE), 'Foo.class'))
        os.remove(os.path.join(self.classes, os.path.dirname(BASE), 'Foo$1.class'))
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(1, code)
        self.assertIn('not compiled', out)

    def test_fail_when_an_inner_class_of_the_original_has_no_counterpart_in_the_build(self):
        self.jar([(BASE + '.class', b'o'), (BASE + '$1.class', b'o'), (BASE + '$Inner.class', b'o')],
                 name='javaparser-core-3.28.2.jar', folder=self.m2)
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(1, code)
        self.assertIn(BASE + '$Inner.class', out)
        self.assertIn('javaparser-core-3.28.2.jar', out)

    def test_pass_when_the_original_has_only_classes_the_build_has(self):
        self.jar([(BASE + '.class', b'o'), (BASE + '$1.class', b'o')], name='javaparser-core-3.28.2.jar', folder=self.m2)
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(0, code, out)

    def test_an_entry_of_another_class_with_the_same_prefix_is_not_of_the_copy(self):
        code, out = self.run_check(self.jar(self.good() + [(BASE + 'Bar.class', b'bar')]))
        self.assertEqual(0, code, out)

    def test_exit_2_with_no_source_file(self):
        empty = os.path.join(self.dir, 'src', 'main', 'java', 'com', 'github', 'empty')
        os.makedirs(empty)
        code, out = self.run_check(self.jar(self.good()), sources=empty)
        self.assertEqual(2, code)

    def test_exit_2_with_no_jar(self):
        code, out = self.run_check(os.path.join(self.dir, 'missing.jar'))
        self.assertEqual(2, code)


@contextlib.contextmanager
def warnings_off():
    import warnings
    with warnings.catch_warnings():
        warnings.simplefilter('ignore')
        yield


if __name__ == '__main__':
    unittest.main()
