#!/usr/bin/env python3
"""Tests of walk_java.py (offline): ../../.venv/bin/python -m unittest tools/gen/test_walk_java.py"""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import walk_java as wj  # noqa: E402

SOURCE = b'''package com.x;
class FooTest {
    @Test void m1() { assertEquals(1, 1); }
    @org.junit.jupiter.params.ParameterizedTest void m2() { }
    void m3() { }
}
'''

NESTED = b'''package com.x;
class FooTest {
    @Nested class Inner {
        @Test void a() { }
    }
}
'''


def method(body, params='', annotations='@Test'):
    return ('package p;\nclass T {\n%s void m(%s) {%s}\n}\n' % (annotations, params, body)).encode()


ORACLES = b'''package p;
class T {
    @Test void m() {
        assertEquals(1, x);
        Assertions.assertTrue(y);
        assertThat(x, is(y));
        assert x > 0;
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> f());
        fail("no");
        assertThat(x).isEqualTo(y);
        values.forEach(v -> assertTrue(v > 0));
        helper.check(x);
    }
}
'''

LINES = b'''package p;
class T {
    @Test
    void m() {
        f();
    }
}
'''

JAVA25 = b'''import module java.base;
package p;
class T {
    @Test void m() { int _ = f(); assertEquals(1, 1); }
}
'''


class TestMethodsTest(unittest.TestCase):
    def test_annotated_methods_only(self):
        self.assertEqual(['m1', 'm2'], [m.name for m in wj.test_methods(SOURCE)])

    def test_binary_class_name_with_nested_classes(self):
        self.assertEqual('com.x.FooTest$Inner', wj.test_methods(NESTED)[0].cls)

    def test_body_ignores_whitespace_and_comments(self):
        a = wj.test_methods(method(' assertEquals(1, x); '))[0]
        b = wj.test_methods(method('\n  // c\n assertEquals( 1 ,x ) ; /* d */\n'))[0]
        self.assertEqual(a.body, b.body)
        self.assertEqual(a.tokens, b.tokens)

    def test_body_differs_on_a_literal(self):
        a = wj.test_methods(method('assertEquals(1, x);'))[0]
        b = wj.test_methods(method('assertEquals(2, x);'))[0]
        self.assertNotEqual(a.body, b.body)

    def test_string_literal_is_one_token(self):
        m = wj.test_methods(method('f("a b  c");'))[0]
        self.assertIn('"a b  c"', m.tokens)

    def test_local_names_normalized(self):
        a = wj.test_methods(method('int a = f(); assertEquals(1, a);'))[0]
        b = wj.test_methods(method('int b = f(); assertEquals(1, b);'))[0]
        self.assertEqual(a.body, b.body)
        self.assertIn('v1', a.tokens)
        self.assertNotIn('a', a.tokens)
        # fields, methods and types are not renamed
        for other in ('int a = g(); assertEquals(1, a);', 'int a = f(); assertEquals(1, a);'.replace('f()', 'f2()'),
                      'long a = f(); assertEquals(1, a);', 'int a = f(); assertEquals(1, a.x);'):
            self.assertNotEqual(a.body, wj.test_methods(method(other))[0].body)
        c = wj.test_methods(method('int a = f(); assertEquals(1, fld);'))[0]
        d = wj.test_methods(method('int a = f(); assertEquals(1, fld2);'))[0]
        self.assertNotEqual(c.body, d.body)

    def test_parameters_catch_for_and_lambda_names_normalized(self):
        a = wj.test_methods(method('for (int i : l) { try { g(i, p); } catch (Exception e) { h(e); } } '
                                   'l.forEach(x -> k(x));', params='int p'))[0]
        b = wj.test_methods(method('for (int j : l) { try { g(j, q); } catch (Exception f) { h(f); } } '
                                   'l.forEach(y -> k(y));', params='int q'))[0]
        self.assertEqual(a.body, b.body)
        self.assertIn('v1', a.tokens)
        self.assertNotIn('p', a.tokens)

    def test_one_key_per_oracle(self):
        m = wj.test_methods(method('assertEquals(1, a); assertTrue(b);'))[0]
        self.assertEqual(2, len(m.oracle_keys))
        self.assertEqual(2, len(m.oracle_texts))
        self.assertTrue(m.oracle_keys[1].startswith(m.oracle_keys[0]))
        self.assertNotEqual(m.oracle_keys[0], m.oracle_keys[1])
        self.assertEqual('assertEquals ( 1 , a ) ;', m.oracle_texts[0])
        self.assertEqual('{ assertEquals ( 1 , a ) ;', m.oracle_keys[0][:len('{ assertEquals ( 1 , a ) ;')])

    def test_oracle_key_uses_method_mapping(self):
        m = wj.test_methods(method('int a = f(); assertEquals(1, a);'))[0]
        self.assertEqual('assertEquals ( 1 , v1 ) ;', m.oracle_texts[0])
        self.assertTrue(m.oracle_keys[0].endswith('assertEquals ( 1 , v1 ) ;'))

    def test_oracles_as_the_module(self):
        m = wj.test_methods(ORACLES)[0]
        self.assertEqual(6, m.oracles)
        self.assertEqual(6, len(m.oracle_keys))

    def test_lines_cover_the_annotations(self):
        m = wj.test_methods(LINES)[0]
        self.assertEqual((3, 6), (m.start_line, m.end_line))

    def test_junit_flavour(self):
        f = wj.junit_flavour
        self.assertEqual('jupiter', f(b'import org.junit.jupiter.api.Test;\nclass A {}'))
        self.assertEqual('junit4', f(b'import org.junit.Test;\nclass A {}'))
        self.assertEqual('jupiter', f(b'import org.junit.Assert;\nimport org.junit.jupiter.api.Test;\nclass A {}'))
        self.assertEqual('jupiter', f(b'import org.junit.Test;\nimport org.junit.jupiter.api.Test;\nclass A {}'))
        self.assertEqual('junit4', f(b'import static org.junit.Assert.*;\nclass A {}'))
        self.assertEqual('jupiter', f(b'import org.junit.jupiter.api.*;\nclass A {}'))
        self.assertEqual('junit4', f(b'import org.junit.*;\nclass A {}'))
        self.assertEqual('unknown', f(b'import java.util.List;\nclass A {}'))

    def test_newer_syntax_does_not_raise(self):
        self.assertEqual(['m'], [m.name for m in wj.test_methods(JAVA25)])

    def test_field_before_same_named_lambda_parameter_is_not_renamed(self):
        a = wj.test_methods(method('assertEquals(1, x); l.forEach(x -> f(x));'))[0]
        b = wj.test_methods(method('assertEquals(1, y); l.forEach(y -> f(y));'))[0]
        self.assertNotEqual(a.body, b.body)
        self.assertIn('x', a.tokens)  # the field read stays
        self.assertEqual(1, a.tokens.count('x'))

    def test_field_read_before_a_local_is_declared_is_not_renamed(self):
        a = wj.test_methods(method('f(x); int x = 1; g(x);'))[0]
        b = wj.test_methods(method('f(y); int y = 1; g(y);'))[0]
        self.assertNotEqual(a.body, b.body)
        self.assertEqual('{ f ( x ) ; int v1 = 1 ; g ( v1 ) ; }', a.body)

    def test_member_names_are_not_renamed(self):
        m = wj.test_methods(method('int x = 1; this.x = x; o.x(x);'))[0]
        self.assertEqual('{ int v1 = 1 ; this . x = v1 ; o . x ( v1 ) ; }', m.body)

    def test_deep_expression_does_not_drop_methods(self):
        expr = ' + '.join(['"a"'] * 5000)
        src = ('package p;\nclass T {\n@Test void a() { f(%s); }\n@Test void b() { assertTrue(x); }\n}\n'
               % expr).encode()
        ms = wj.test_methods(src)
        self.assertEqual(['a', 'b'], [m.name for m in ms])
        self.assertEqual(1, ms[1].oracles)

    def test_garbage_does_not_raise(self):
        self.assertIsInstance(wj.test_methods(b'class { @Test void ( {{ ))'), list)


if __name__ == '__main__':
    unittest.main()
