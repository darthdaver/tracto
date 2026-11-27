#!/usr/bin/env python3
"""The test methods of a Java file, with their oracles counted as the Java symbolic module does.

Tests: ../../.venv/bin/python -m unittest tools/gen/test_walk_java.py

Names declared inside a method (parameters, local variables, for, catch and lambda parameters, resources, pattern
variables) are renamed v1, v2, ... in order of first appearance, parameters first. Every identifier token equal to such
a name is renamed, also a method name or a field access like this.x that happens to share it (kept simple on purpose).
"""
import re
import sys
from dataclasses import dataclass

import tree_sitter_java
from tree_sitter import Language, Parser

sys.dont_write_bytecode = True

# As TestClassScope.TEST_ANNOTATIONS and JUnitAssertionType of the Java module.
TEST_ANNOTATIONS = frozenset({'Test', 'ParameterizedTest', 'RepeatedTest', 'TestFactory', 'TestTemplate', 'Theory'})
ASSERTION_NAMES = frozenset({
    'assertAll', 'assertArrayEquals', 'assertDoesNotThrow', 'assertEquals', 'assertFalse', 'assertInstanceOf',
    'assertIterableEquals', 'assertLinesMatch', 'assertNotEquals', 'assertNotNull', 'assertNotSame', 'assertNull',
    'assertSame', 'assertThat', 'assertThrows', 'assertThrowsExactly', 'assertTimeout', 'assertTimeoutPreemptively',
    'assertTrue', 'fail'})

_PARSER = Parser(Language(tree_sitter_java.language()))
_TYPE_DECLARATIONS = {'class_declaration', 'interface_declaration', 'enum_declaration', 'record_declaration',
                      'annotation_type_declaration'}
_COMMENTS = {'line_comment', 'block_comment'}
_ATOMIC = {'string_literal', 'character_literal'}  # one token, whatever their children


@dataclass(frozen=True)
class TestMethod:
    __test__ = False  # not a test class for pytest or unittest loaders

    cls: str
    name: str
    body: str
    oracles: int
    start_line: int
    end_line: int
    oracle_keys: tuple
    oracle_texts: tuple
    tokens: tuple


def _text(node):
    return node.text.decode('utf-8', errors='replace')


def _leaves(node, out):
    """Append (start_byte, end_byte, node) of the leaf tokens of node, comments left out."""
    if node.type in _COMMENTS:
        return
    if node.child_count == 0 or node.type in _ATOMIC:
        if node.end_byte > node.start_byte:
            out.append((node.start_byte, node.end_byte, node))
        return
    for child in node.children:
        _leaves(child, out)


def _walk(node):
    yield node
    for child in node.children:
        yield from _walk(child)


def _declared_names(method):
    """Names declared in the method: parameters (in order) first, then the others in source order."""
    params = []
    params_node = method.child_by_field_name('parameters')
    if params_node is not None:
        for p in params_node.children:
            name = p.child_by_field_name('name')
            if name is not None and name.type == 'identifier':
                params.append(_text(name))
    declared = set(params)
    body = method.child_by_field_name('body')
    if body is not None:
        for n in _walk(body):
            name = None
            if n.type in ('variable_declarator', 'formal_parameter', 'catch_formal_parameter', 'spread_parameter',
                          'resource'):
                name = n.child_by_field_name('name')
                if name is None and n.type in ('catch_formal_parameter', 'spread_parameter'):
                    name = next((c for c in n.children if c.type in ('identifier', 'variable_declarator')), None)
                    if name is not None and name.type == 'variable_declarator':
                        name = name.child_by_field_name('name')
            elif n.type == 'enhanced_for_statement':
                name = n.child_by_field_name('name')
            elif n.type == 'lambda_expression':
                p = n.child_by_field_name('parameters')
                if p is not None and p.type == 'identifier':
                    declared.add(_text(p))
                elif p is not None and p.type == 'inferred_parameters':
                    declared.update(_text(c) for c in p.children if c.type == 'identifier')
            elif n.type in ('type_pattern', 'record_pattern'):
                ids = [c for c in n.children if c.type == 'identifier']
                if n.type == 'type_pattern' and ids:
                    name = ids[-1]
            if name is not None and name.type == 'identifier':
                declared.add(_text(name))
    return params, declared


def _is_assertion_call(node):
    if node is None or node.type != 'method_invocation':
        return False
    name = node.child_by_field_name('name')
    return name is not None and _text(name) in ASSERTION_NAMES


def _oracle_nodes(body):
    """Assertion statements of a body in source order, none inside a lambda."""
    found = []

    def visit(n):
        if n.type == 'lambda_expression':
            return
        if n.type == 'assert_statement':
            found.append(n)
            return
        if n.type == 'expression_statement':
            named = [c for c in n.children if c.is_named and c.type not in _COMMENTS]
            if len(named) == 1 and _is_assertion_call(named[0]):
                found.append(n)
                return
        if n.type == 'local_variable_declaration':
            decls = [c for c in n.children if c.type == 'variable_declarator']
            if len(decls) == 1 and _is_assertion_call(decls[0].child_by_field_name('value')):
                found.append(n)
                return
        for c in n.children:
            visit(c)

    visit(body)
    return found


def _is_test(method):
    for child in method.children:
        if child.type != 'modifiers':
            continue
        for ann in child.children:
            if ann.type in ('marker_annotation', 'annotation'):
                name = ann.child_by_field_name('name')
                if name is not None and _text(name).split('.')[-1] in TEST_ANNOTATIONS:
                    return True
    return False


def _build(cls, method):
    body = method.child_by_field_name('body')
    if body is None:
        return None
    leaves = []
    _leaves(body, leaves)
    params, declared = _declared_names(method)
    mapping = {}
    for name in params:
        mapping.setdefault(name, 'v%d' % (len(mapping) + 1))
    texts = []
    for _, _, node in leaves:
        t = _text(node)
        if node.type == 'identifier' and t in declared:
            if t not in mapping:
                mapping[t] = 'v%d' % (len(mapping) + 1)
            t = mapping[t]
        texts.append(t)
    keys, oracle_texts = [], []
    for o in _oracle_nodes(body):
        keys.append(' '.join(t for (s, e, _), t in zip(leaves, texts) if e <= o.end_byte))
        oracle_texts.append(' '.join(t for (s, e, _), t in zip(leaves, texts) if s >= o.start_byte and e <= o.end_byte))
    return TestMethod(
        cls=cls, name=_text(method.child_by_field_name('name')), body=' '.join(texts), oracles=len(keys),
        start_line=method.start_point[0] + 1, end_line=method.end_point[0] + 1,
        oracle_keys=tuple(keys), oracle_texts=tuple(oracle_texts), tokens=tuple(texts))


def test_methods(source):
    """The test methods of a Java source (bytes) in source order. Never raises on syntax it cannot parse."""
    root = _PARSER.parse(source).root_node
    package = ''
    for child in root.children:
        if child.type == 'package_declaration':
            ids = [c for c in child.children if c.type in ('scoped_identifier', 'identifier')]
            if ids:
                package = _text(ids[0])
            break
    methods = []

    def visit(node, stack):
        if node.type in _TYPE_DECLARATIONS:
            name = node.child_by_field_name('name')
            if name is not None:
                stack = stack + [_text(name)]
        elif node.type == 'method_declaration':
            if stack and _is_test(node) and node.child_by_field_name('name') is not None:
                cls = '$'.join(stack)
                built = _build((package + '.' + cls) if package else cls, node)
                if built is not None:
                    methods.append(built)
            return
        for child in node.children:
            visit(child, stack)

    try:
        visit(root, [])
    except Exception:  # defensive: an odd tree must not stop the walk
        pass
    return methods


_IMPORT = re.compile(rb'^\s*import\s+(?:static\s+)?([\w.]+(?:\.\*)?)\s*;', re.MULTILINE)


def junit_flavour(source):
    """'jupiter', 'junit4' or 'unknown' from the imports of a Java source (bytes)."""
    imports = [m.group(1).decode() for m in _IMPORT.finditer(source)]
    if 'org.junit.jupiter.api.Test' in imports or 'org.junit.jupiter.api.*' in imports:
        return 'jupiter'
    if 'org.junit.Test' in imports or 'org.junit.*' in imports:
        return 'junit4'
    if any(i.startswith('org.junit.jupiter') for i in imports):
        return 'jupiter'
    if any(i.startswith('org.junit.') for i in imports):
        return 'junit4'
    return 'unknown'
