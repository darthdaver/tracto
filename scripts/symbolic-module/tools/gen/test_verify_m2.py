#!/usr/bin/env python3
"""Tests of verify_m2.py (offline): ../../.venv/bin/python -m unittest tools/gen/test_verify_m2.py"""
import hashlib
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.dont_write_bytecode = True
import verify_m2 as vm  # noqa: E402


def write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'wb') as f:
        f.write(data)


class InventoryTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.m2 = os.path.join(self.dir.name, 'repository')

    def test_every_file_sorted_with_size_and_sha1(self):
        write(self.m2 + '/junit/junit/4.13.2/junit-4.13.2.pom', b'<project/>')
        write(self.m2 + '/junit/junit/4.13.2/junit-4.13.2.pom.sha1', b'abc')
        write(self.m2 + '/a/b/1/b-1.jar', b'')
        os.symlink(self.m2 + '/a/b/1/b-1.jar', self.m2 + '/a/b/1/link.jar')
        rows = list(vm.inventory(self.m2))
        self.assertEqual([('a/b/1/b-1.jar', 0, hashlib.sha1(b'').hexdigest()),
                          ('a/b/1/link.jar', -1, 'symlink'),  # recorded, not followed
                          ('junit/junit/4.13.2/junit-4.13.2.pom', 10, hashlib.sha1(b'<project/>').hexdigest()),
                          ('junit/junit/4.13.2/junit-4.13.2.pom.sha1', 3, hashlib.sha1(b'abc').hexdigest())], rows)

    def test_written_with_a_header_and_read_back(self):
        write(self.m2 + '/a/b/1/b-1.pom', b'x')
        out = os.path.join(self.dir.name, 'before.tsv')
        self.assertEqual(1, vm.write_inventory(self.m2, out))
        with open(out) as f:
            self.assertEqual('path\tsize\tsha1\n', f.readline())
        self.assertEqual({'a/b/1/b-1.pom': (1, hashlib.sha1(b'x').hexdigest())}, vm.read_inventory(out))

    def test_an_existing_inventory_is_never_replaced(self):
        out = os.path.join(self.dir.name, 'before.tsv')
        write(out, b'path\tsize\tsha1\n')
        os.makedirs(self.m2)
        with self.assertRaises(FileExistsError):
            vm.write_inventory(self.m2, out)


if __name__ == '__main__':
    unittest.main()
