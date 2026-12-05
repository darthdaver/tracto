#!/usr/bin/env python3
"""The test methods of a Java file, with their oracles counted as the Java symbolic module does.

Tests: ../../.venv/bin/python -m unittest tools/gen/test_walk_java.py

Names declared inside a method (parameters, local variables, for, catch and lambda parameters, resources, pattern
variables) are renamed v1, v2, ... in order of first appearance, parameters first. A name is renamed only inside the
scope of its declaration (from the declaration on); the name of a method call and the field of a field access
(this.x, obj.x) are never renamed. Each declaration gets its own vN.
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
    """Append (start_byte, end_byte, node) of the leaf tokens of node, comments left out (iterative)."""
    stack = [node]
    while stack:
        n = stack.pop()
        if n.type in _COMMENTS:
            continue
        if n.child_count == 0 or n.type in _ATOMIC:
            if n.end_byte > n.start_byte:
                out.append((n.start_byte, n.end_byte, n))
            continue
        stack.extend(reversed(n.children))


def _walk(node):
    """Pre-order traversal without recursion."""
    stack = [node]
    while stack:
        n = stack.pop()
        yield n
        stack.extend(reversed(n.children))


def _enclosing(node, types):
    p = node.parent
    while p is not None and p.type not in types:
        p = p.parent
    return p


_BLOCKS = {'block', 'switch_block', 'switch_block_statement_group', 'switch_rule', 'constructor_body',
           'for_statement', 'lambda_expression', 'method_declaration'}


def _declarations(method):
    """Scoped local declarations of a method: (name, scope_start, scope_end, node), parameters first in order.

    A name is renamed only from its declaration to the end of its scope: method parameters in the whole body, a local
    to the end of its enclosing block, for/catch/lambda parameters and resources inside their construct.
    """
    entries = []
    body = method.child_by_field_name('body')
    params_node = method.child_by_field_name('parameters')
    if body is None:
        return entries
    if params_node is not None:
        for p in params_node.children:
            name = p.child_by_field_name('name')
            if name is not None and name.type == 'identifier':
                entries.append((_text(name), body.start_byte, body.end_byte, name))

    def add(name, scope):
        if name is not None and name.type == 'identifier' and scope is not None:
            entries.append((_text(name), name.start_byte, scope.end_byte, name))

    for n in _walk(body):
        t = n.type
        if t == 'variable_declarator' and n.parent is not None and n.parent.type in (
                'local_variable_declaration', 'resource'):
            if n.parent.type == 'resource':
                add(n.child_by_field_name('name'), n.parent.parent.parent if n.parent.parent else None)
            else:
                add(n.child_by_field_name('name'), _enclosing(n, _BLOCKS))
        elif t == 'resource':
            add(n.child_by_field_name('name'), _enclosing(n, {'try_with_resources_statement', 'try_statement'}))
        elif t == 'enhanced_for_statement':
            add(n.child_by_field_name('name'), n)
        elif t == 'catch_formal_parameter':
            name = n.child_by_field_name('name')
            if name is None:
                name = next((c for c in n.children if c.type == 'identifier'), None)
            add(name, _enclosing(n, {'catch_clause'}))
        elif t == 'lambda_expression':
            p = n.child_by_field_name('parameters')
            if p is not None and p.type == 'identifier':
                add(p, n)
            elif p is not None and p.type == 'inferred_parameters':
                for c in p.children:
                    if c.type == 'identifier':
                        add(c, n)
            elif p is not None and p.type == 'formal_parameters':
                for c in p.children:
                    add(c.child_by_field_name('name'), n)
        elif t == 'formal_parameter' and n.parent is not None and n.parent.parent is not None \
                and n.parent.parent.type == 'method_declaration':
            add(n.child_by_field_name('name'), n.parent.parent)  # anonymous class method
        elif t == 'type_pattern':
            ids = [c for c in n.children if c.type == 'identifier']
            if ids:
                add(ids[-1], _enclosing(n, _BLOCKS))
    return entries


def _is_member_name(node):
    """True for the name of a method call and the field of a field access: never a local."""
    p = node.parent
    if p is None:
        return False
    if p.type == 'method_invocation':
        name = p.child_by_field_name('name')
        return name is not None and name.id == node.id
    if p.type == 'field_access':
        field = p.child_by_field_name('field')
        return field is not None and field.id == node.id
    return False


def _is_assertion_call(node):
    if node is None or node.type != 'method_invocation':
        return False
    name = node.child_by_field_name('name')
    return name is not None and _text(name) in ASSERTION_NAMES


def _oracle_nodes(body):
    """Assertion statements of a body in source order, none inside a lambda."""
    found = []
    stack = [body]
    while stack:
        n = stack.pop()
        if n.type == 'lambda_expression':
            continue
        if n.type == 'assert_statement':
            found.append(n)
            continue
        if n.type == 'expression_statement':
            named = [c for c in n.children if c.is_named and c.type not in _COMMENTS]
            if len(named) == 1 and _is_assertion_call(named[0]):
                found.append(n)
                continue
        if n.type == 'local_variable_declaration':
            decls = [c for c in n.children if c.type == 'variable_declarator']
            if len(decls) == 1 and _is_assertion_call(decls[0].child_by_field_name('value')):
                found.append(n)
                continue
        stack.extend(reversed(n.children))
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
    by_name = {}
    ids = {}  # declaration entry -> vN, parameters numbered first
    for entry in _declarations(method):
        by_name.setdefault(entry[0], []).append(entry)
        decl_parent = entry[3].parent
        if decl_parent is not None and decl_parent.type in ('formal_parameter', 'spread_parameter') \
                and decl_parent.parent.parent.id == method.id:
            ids[entry[3].id] = 'v%d' % (len(ids) + 1)
    texts = []
    for start, _, node in leaves:
        t = _text(node)
        if node.type == 'identifier' and t in by_name and not _is_member_name(node):
            # the innermost declaration of this name whose scope holds the token
            scope = [e for e in by_name[t] if e[1] <= start < e[2]]
            if scope:
                decl = max(scope, key=lambda e: e[1])[3]
                if decl.id not in ids:
                    ids[decl.id] = 'v%d' % (len(ids) + 1)
                t = ids[decl.id]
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
    """The test methods of a Java source (bytes) in source order. Syntax it cannot parse yields the methods found."""
    root = _PARSER.parse(source).root_node
    package = ''
    for child in root.children:
        if child.type == 'package_declaration':
            ids = [c for c in child.children if c.type in ('scoped_identifier', 'identifier')]
            if ids:
                package = _text(ids[0])
            break
    methods = []
    stack = [(root, [])]
    while stack:
        node, classes = stack.pop()
        if node.type in _TYPE_DECLARATIONS:
            name = node.child_by_field_name('name')
            if name is not None:
                classes = classes + [_text(name)]
        elif node.type == 'method_declaration':
            if classes and _is_test(node) and node.child_by_field_name('name') is not None:
                cls = '$'.join(classes)
                built = _build((package + '.' + cls) if package else cls, node)
                if built is not None:
                    methods.append(built)
            continue
        stack.extend((c, classes) for c in reversed(node.children))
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
