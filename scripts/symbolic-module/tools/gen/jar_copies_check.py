#!/usr/bin/env python3
"""Checks that the assembled jar holds the module's corrected copies of JavaParser classes, not JavaParser's own.

Usage: jar_copies_check.py <jar> [--classes target/classes] [--sources src/main/java/com/github/javaparser]
                           [--m2 ~/.m2/repository/com/github/javaparser]
                           [--pom pom.xml] [--javaparser-version <version>]

For every `.java` file under `--sources` (the path after `/java/` is the class name, e.g. com/github/javaparser/...),
the entries `<name>.class` and `<name>$*.class` of the jar must be present once each and have the bytes of the file
of the same path under `--classes` (a copy that was not compiled, an entry the jar lacks, an entry twice, an entry
with other bytes, an entry the build did not produce: FAIL). Every entry of that family in a jar under `--m2` (the
JavaParser jars of the Maven repository, only the version of the `--pom` dependency, or `--javaparser-version`; when
the folder or the jars of that version are absent a line says so and that check is skipped, not failed) that the build does not produce is named too: it is a class file of the
original that would be loaded next to the copy. A `.class` file under `--classes` in the folder of the copies (the
folder of `--sources`, e.g. target/classes/com/github/javaparser) whose source file is not under `--sources` is a FAIL
that names it: a stale class (of a copy removed since the last clean build) would be packaged and shadow the
original. Paths are relative to the current folder (run it from the module).
Prints one PASS or FAIL line per copied class (and one FAIL line per stale class file) and exits 0 only when all
pass; exit 2 on a usage error or when it checked nothing.
"""
import argparse
import collections
import os
import sys
import warnings
import xml.etree.ElementTree as ET
import zipfile


def family(names, base):
    """The entries of the class `base` (`base.class`, `base$....class`) among `names`."""
    return [n for n in names if n == base + '.class' or (n.startswith(base + '$') and n.endswith('.class'))]


def pom_javaparser_version(pom):
    """The version of the first com.github.javaparser dependency of the pom (a ${property} is resolved), or None."""
    try:
        root = ET.parse(pom).getroot()
    except (OSError, ET.ParseError):
        return None
    ns = root.tag[:root.tag.index('}') + 1] if root.tag.startswith('{') else ''
    props = {c.tag.replace(ns, ''): (c.text or '').strip() for c in root.findall(ns + 'properties/*')}
    for d in root.iter(ns + 'dependency'):
        if (d.findtext(ns + 'groupId') or '').strip() == 'com.github.javaparser':
            v = (d.findtext(ns + 'version') or '').strip()
            if v.startswith('${') and v.endswith('}'):
                v = props.get(v[2:-1])
            return v or None
    return None


def original_jars(m2, version):
    """The jars of the JavaParser artifacts of that version under the Maven repository folder (no sources, no javadoc)."""
    found = []
    for folder, _, files in os.walk(m2):
        if os.path.basename(folder) != version:
            continue
        for f in sorted(files):
            if f.endswith('.jar') and not f.endswith(('-sources.jar', '-javadoc.jar', '-tests.jar')):
                found.append(os.path.join(folder, f))
    return found


def source_classes(sources):
    marker = os.sep + 'java' + os.sep
    root = os.path.abspath(sources)
    cut = root.rfind(marker)
    if cut < 0:
        return None, []
    java_root = root[:cut + len(marker) - 1]
    bases = []
    for folder, _, files in os.walk(root):
        for f in sorted(files):
            if f.endswith('.java'):
                bases.append(os.path.relpath(os.path.join(folder, f[:-5]), java_root).replace(os.sep, '/'))
    return java_root, sorted(bases)


def stale_classes(classes, java_root, sources, bases):
    """The `.class` files under the folder of the copies in `classes` whose class has no source among `bases`."""
    copies_folder = os.path.relpath(os.path.abspath(sources), java_root)
    folder = os.path.join(classes, copies_folder)
    known = set(bases)
    stale = []
    for current, _, files in os.walk(folder):
        for f in files:
            if not f.endswith('.class'):
                continue
            name = os.path.relpath(os.path.join(current, f), classes).replace(os.sep, '/')
            top_level = f[:-len('.class')].split('$', 1)[0]
            base = os.path.relpath(os.path.join(current, top_level), classes).replace(os.sep, '/')
            if base not in known:
                stale.append(name)
    return sorted(stale)


def read(path):
    with open(path, 'rb') as f:
        return f.read()


def built_entries(classes, base):
    folder = os.path.join(classes, os.path.dirname(base))
    if not os.path.isdir(folder):
        return {}
    names = [os.path.join(os.path.dirname(base), n).replace(os.sep, '/') for n in os.listdir(folder)]
    return {n: read(os.path.join(classes, n)) for n in family(names, base)}


def main(argv):
    p = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    p.add_argument('jar')
    p.add_argument('--classes', default='target/classes')
    p.add_argument('--sources', default='src/main/java/com/github/javaparser')
    p.add_argument('--m2', default=os.path.expanduser('~/.m2/repository/com/github/javaparser'))
    p.add_argument('--pom', default='pom.xml')
    p.add_argument('--javaparser-version', default=None)
    try:
        a = p.parse_args(argv)
    except SystemExit:
        return 2
    if not os.path.isfile(a.jar):
        print('%s: not a file' % a.jar, file=sys.stderr)
        return 2
    if not os.path.isdir(a.sources):
        print('%s: not a folder' % a.sources, file=sys.stderr)
        return 2
    java_root, bases = source_classes(a.sources)
    if java_root is None:
        print('%s: no /java/ in the path, cannot tell the class names' % a.sources, file=sys.stderr)
        return 2
    if not bases:
        print('%s: no .java file, nothing to check' % a.sources, file=sys.stderr)
        return 2
    with warnings.catch_warnings():
        warnings.simplefilter('ignore')  # a name twice in a jar is what is checked, not warned about
        with zipfile.ZipFile(a.jar) as z:
            jar_names = collections.Counter(i.filename for i in z.infolist())
            contents = {}
            for n in jar_names:
                contents[n] = z.read(n)  # the last of equal names; twice is a FAIL anyway
    originals = []  # (jar name, entries of the original)
    version = a.javaparser_version or pom_javaparser_version(a.pom)
    paths = original_jars(a.m2, version) if version and os.path.isdir(a.m2) else []
    for path in paths:
        with zipfile.ZipFile(path) as z:
            originals.append((os.path.basename(path), z.namelist()))
    if not originals:
        print('the originals of %s not found (JavaParser version %s): that check is skipped' % (a.m2, version))
    failed = False
    for base in bases:
        built = built_entries(a.classes, base)
        problems = []
        if not built:
            problems.append('not compiled: no %s.class under %s' % (base, a.classes))
        for name, content in sorted(built.items()):
            count = jar_names.get(name, 0)
            if count == 0:
                problems.append('missing from the jar: %s' % name)
            elif count > 1:
                problems.append('%s is %d times in the jar (twice or more)' % (name, count))
            elif contents[name] != content:
                problems.append('%s has not the bytes of the compiled copy' % name)
        for name in family(jar_names, base):
            if name not in built:
                problems.append('%s is in the jar but the build does not produce it' % name)
        for jar_name, names in originals:
            for name in family(names, base):
                if name not in built:
                    problems.append('%s of %s has no counterpart in the build' % (name, jar_name))
        if problems:
            failed = True
            print('FAIL %s: %s' % (base, '; '.join(problems)))
        else:
            print('PASS %s (%d entries)' % (base, len(built)))
    for name in stale_classes(a.classes, java_root, a.sources, bases):
        failed = True
        print('FAIL %s: compiled under %s but no source under %s (a stale class: it would be packaged and shadow '
              'the original; build with mvn clean package)' % (name, a.classes, a.sources))
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
