"""Synthetic entries only. Never use the live receiver's home."""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from phone_receiver import save


class GlucoseTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.dir = self.root / 'glucose'
        self.entry = dict(kind='glucose-v1', at=1700000000123, mg_dl=106, when='after_meal', source='manual')
        self.target = self.dir / '1700000000123.json'

    def test_schema(self):
        for i, context in enumerate(('fasting', 'before_meal', 'after_meal', 'bedtime', None)):
            row = dict(self.entry, at=self.entry['at'] + i, when=context, mg_dl=10 if i == 0 else 600)
            save(self.root, row)
            file = self.dir / (str(row['at']) + '.json')
            self.assertEqual(json.loads(file.read_bytes()), row)
            if os.name != "nt":
                self.assertEqual(file.stat().st_mode & 0o077, 0)

    def test_reject_invalid(self):
        for change in [dict(mg_dl=v) for v in [9,601,106.0,True,'106',None]] + [
            dict(at=0), dict(at=True), dict(at='abc'), dict(when='Not sure'), dict(when=False),
            dict(source='unknown'), dict(extra=True)
        ]:
            with self.assertRaises(ValueError):
                save(self.root, dict(self.entry, **change))
        with self.assertRaises(ValueError):
            save(self.root, {k:v for k,v in self.entry.items() if k != 'when'})
        self.assertFalse(self.dir.exists())

    def test_publish_and_retry(self):
        replace = os.replace
        def publish(temp, target):
            self.assertEqual(target, self.target)
            self.assertFalse(target.exists())
            self.assertEqual(temp.parent, self.dir)
            self.assertEqual(temp.suffix, '.tmp')
            self.assertEqual(json.loads(temp.read_bytes()), self.entry)
            replace(temp, target)
        with patch('reading_store.os.replace', side_effect=publish) as move:
            save(self.root, self.entry)
            save(self.root, self.entry)
            move.assert_called_once()
        with self.assertRaises(ValueError):
            save(self.root, dict(self.entry, mg_dl=107))
        self.assertEqual(list(self.dir.iterdir()), [self.target])
        self.assertEqual(json.loads(self.target.read_bytes()), self.entry)

    def test_rename_failure(self):
        with patch('reading_store.os.replace', side_effect=OSError), self.assertRaises(OSError):
            save(self.root, self.entry)
        self.assertFalse(list(self.dir.iterdir()))

    def test_guide_amends_only_matching_unmarked_test(self):
        unmarked = dict(self.entry, source='Accu-Chek Guide', when=None)
        marked = dict(unmarked, when='bedtime')
        save(self.root, unmarked)
        with patch('reading_store.os.replace', side_effect=OSError), self.assertRaises(OSError):
            save(self.root, marked)
        self.assertEqual(json.loads(self.target.read_bytes()), unmarked)
        for change in (dict(source='manual'),dict(mg_dl=100),dict(when='unknown')):
            with self.assertRaises(ValueError):
                save(self.root, dict(marked, **change))
        save(self.root, marked)
        save(self.root, unmarked)  # late retry cannot erase the user's choice
        save(self.root, marked)
        with self.assertRaises(ValueError):
            save(self.root, dict(marked, when='fasting'))
        self.assertEqual(json.loads(self.target.read_bytes()), marked)
        self.assertEqual(list(self.dir.iterdir()), [self.target])

    def test_guide_does_not_replace_manual(self):
        manual = dict(self.entry, when=None)
        save(self.root, manual)
        with self.assertRaises(ValueError):
            save(self.root, dict(self.entry, source='Accu-Chek Guide'))
        self.assertEqual(json.loads(self.target.read_bytes()), manual)
