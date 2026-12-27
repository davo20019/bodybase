import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from phone_receiver import save


class ScaleTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.data = dict(kind='weight-v1', at=1700000000000, kg=80.55, source='RENPHO ES-CS20M')
        self.target = self.root/'weight'/'1700000000000.json'

    def test_atomic_and_idempotent(self):
        with patch('reading_store.os.replace', wraps=os.replace) as publish:
            save(self.root,self.data)
            save(self.root,self.data)
            publish.assert_called_once()
            tmp,dst = publish.call_args.args
            self.assertEqual(tmp.suffix,'.tmp')
            self.assertEqual(tmp.parent,dst.parent)
            self.assertEqual(dst,self.target)
        if os.name != "nt":
            self.assertEqual(self.target.stat().st_mode & 0o777,0o600)
        with self.assertRaises(ValueError):
            save(self.root,dict(self.data, kg=81))
        self.assertEqual(list(self.target.parent.iterdir()),[self.target])
        self.assertEqual(json.loads(self.target.read_bytes()),self.data)

    def test_reject_extra_or_invalid(self):
        for changes in [dict(fat=0),dict(source='other'),dict(at=True),dict(at=-1),dict(at='1'),
                        *[dict(kg=v) for v in (None, True, 0, 180.01, 42.123, float('nan'),float('inf'),'12')]]:
            with self.assertRaises(ValueError):
                save(self.root,dict(self.data, **changes))
        self.assertFalse(self.target.exists())

    def test_failed_publish(self):
        with patch('reading_store.os.replace',side_effect=OSError):
            with self.assertRaises(OSError):
                save(self.root,self.data)
        self.assertFalse(list(self.target.parent.iterdir()))
