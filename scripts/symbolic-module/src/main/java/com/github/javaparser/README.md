# Copies of JavaParser classes

The Java files under this folder are copies of classes of JavaParser 3.28.2 (https://github.com/javaparser/javaparser,
tag `javaparser-parent-3.28.2`), changed by the Tracto project. Each file keeps the licence header of JavaParser, says
under it that it is a changed copy, and marks every changed or added line with a block that starts with `// TRACTO:`.

JavaParser can be used under the terms of the GNU Lesser General Public License (version 3 or later) or of the Apache
License, version 2.0. The files `LICENSE`, `LICENSE.APACHE`, `LICENSE.LGPL` and `LICENSE.GPL` of this folder are the
licence files of JavaParser at that tag, unchanged (the headers of the Java files call them `LICENCE.APACHE` and
`LICENCE.LGPL`).

Why the copies exist, what each one changes and how they are checked: `docs/fixes/javaparser-corrections.md`.
A new copy needs its lines in `src/assembly/jar-with-dependencies.xml`; `tools/gen/jar_copies_check.py` checks the jar.
