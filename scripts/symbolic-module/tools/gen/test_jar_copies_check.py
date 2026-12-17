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
        self.m2jars = os.path.join(self.m2, 'javaparser-core', '3.28.2')
        os.makedirs(self.m2jars)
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

    def run_check(self, jar, sources=None, m2=None):
        out = io.StringIO()
        with contextlib.redirect_stdout(out), contextlib.redirect_stderr(out):
            code = jc.main([jar, '--classes', self.classes, '--sources', sources or self.sources,
                            '--m2', m2 or self.m2, '--javaparser-version', '3.28.2'])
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
                 name='javaparser-core-3.28.2.jar', folder=self.m2jars)
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(1, code)
        self.assertIn(BASE + '$Inner.class', out)
        self.assertIn('javaparser-core-3.28.2.jar', out)

    def test_pass_when_the_original_has_only_classes_the_build_has(self):
        self.jar([(BASE + '.class', b'o'), (BASE + '$1.class', b'o')], name='javaparser-core-3.28.2.jar', folder=self.m2jars)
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

    def test_fail_when_a_nested_class_of_the_original_is_left_in_the_jar_without_m2(self):
        code, out = self.run_check(self.jar(self.good() + [(BASE + '$Stale.class', b'original')]),
                                   m2=os.path.join(self.dir, 'no-m2'))
        self.assertEqual(1, code)
        self.assertIn(BASE + '$Stale.class', out)
        self.assertIn('the build does not produce it', out)
        self.assertIn('skipped', out)

    def test_the_originals_of_other_versions_are_not_read(self):
        other = os.path.join(self.m2, 'javaparser-core', '3.1.0')
        os.makedirs(other)
        self.jar([(BASE + '$Old.class', b'o')], name='javaparser-core-3.1.0.jar', folder=other)
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(0, code, out)

    def test_a_line_says_when_the_originals_are_absent_and_it_is_not_a_failure(self):
        code, out = self.run_check(self.jar(self.good()), m2=os.path.join(self.dir, 'no-m2'))
        self.assertEqual(0, code, out)
        self.assertIn('not found', out)
        self.assertIn('skipped', out)

    def test_the_version_comes_from_the_pom(self):
        pom = os.path.join(self.dir, 'pom.xml')
        with open(pom, 'w') as f:
            f.write('<project xmlns="http://maven.apache.org/POM/4.0.0"><properties><jp>3.28.2</jp></properties>'
                    '<dependencies><dependency><groupId>x</groupId><version>1</version></dependency>'
                    '<dependency><groupId>com.github.javaparser</groupId><artifactId>a</artifactId>'
                    '<version>${jp}</version></dependency></dependencies></project>')
        self.assertEqual('3.28.2', jc.pom_javaparser_version(pom))
        self.assertIsNone(jc.pom_javaparser_version(os.path.join(self.dir, 'absent.xml')))

    def test_fail_when_the_main_class_is_missing_from_the_jar(self):
        code, out = self.run_check(self.jar([(BASE + '$1.class', b'inner-copy')]))
        self.assertEqual(1, code)
        self.assertIn('missing from the jar: ' + BASE + '.class', out)

    def test_exit_2_when_the_sources_path_has_no_java_folder(self):
        folder = os.path.join(self.dir, 'plain', 'sources')
        os.makedirs(folder)
        code, out = self.run_check(self.jar(self.good()), sources=folder)
        self.assertEqual(2, code)
        self.assertIn('/java/', out)

    def test_fail_when_a_compiled_class_under_the_copies_has_no_source(self):
        # A copy removed from the sources leaves its class files under target/classes until a clean build: they would
        # be packaged and shadow JavaParser's class.
        self.build('Stale.class', b'stale-outer')
        self.build('Stale$1.class', b'stale-inner')
        other = os.path.join(self.classes, 'com', 'github', 'javaparser', 'resolution', 'logic')
        os.makedirs(other)
        with open(os.path.join(other, 'Gone.class'), 'wb') as f:
            f.write(b'gone')
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(1, code, out)
        self.assertIn('FAIL com/github/javaparser/resolution/types/Stale.class', out)
        self.assertIn('FAIL com/github/javaparser/resolution/types/Stale$1.class', out)
        self.assertIn('FAIL com/github/javaparser/resolution/logic/Gone.class', out)
        self.assertIn('no source', out)
        self.assertIn('PASS ' + BASE, out)

    def test_a_compiled_class_outside_the_folder_of_the_copies_is_not_judged(self):
        outside = os.path.join(self.classes, 'star', 'tracto')
        os.makedirs(outside)
        with open(os.path.join(outside, 'Main.class'), 'wb') as f:
            f.write(b'main')
        code, out = self.run_check(self.jar(self.good()))
        self.assertEqual(0, code, out)
        self.assertNotIn('Main.class', out)

    def test_exit_2_with_no_sources_folder(self):
        code, out = self.run_check(self.jar(self.good()), sources=os.path.join(self.dir, 'nothing'))
        self.assertEqual(2, code)


@contextlib.contextmanager
def warnings_off():
    import warnings
    with warnings.catch_warnings():
        warnings.simplefilter('ignore')
        yield


if __name__ == '__main__':
    unittest.main()
