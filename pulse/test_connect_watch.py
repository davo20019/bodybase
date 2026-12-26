import asyncio
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from types import SimpleNamespace as NS
import connect_watch as app


class TestSetup(unittest.IsolatedAsyncioTestCase):
    def test_config(self):
        raw = b'# settings\nunits = "km"\n[[machines]]\nname = "Bike"\nkind = "bike"\n'
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'config.toml'
            path.write_bytes(raw)
            name = 'Watch "8" # 1'
            backup = app.save(path, raw, name)
            self.assertEqual(Path(backup).read_bytes(), raw)
            self.assertEqual(app.config.load(path).heart_rate, name)
            self.assertTrue(path.read_bytes().endswith(raw))
            with self.assertRaises(ValueError):
                app.save(path, raw, 'conflict')
            with self.assertRaises(ValueError):
                app.save(path, path.read_bytes(), 'overwrite')

    def test_candidates(self):
        dev = NS(name='Watch')
        adv = NS(service_uuids=[app.HR_SERVICE], local_name='Watch8')
        other = NS(service_uuids=[], local_name='Bike')
        self.assertEqual(app.options({1:(dev,adv), 2:(dev,other)}), [(dev,'Watch8')])

    async def test_signal(self):
        class MockClient:
            async def __aenter__(self):
                return self
            async def __aexit__(self, *args):
                self.closed = True
            async def start_notify(self, uuid, cb):
                for sample in self.samples:
                    cb(uuid, sample)
        c = MockClient()
        c.services = NS(get_characteristic=lambda uuid: True)
        c.samples = [b'', bytes([4,70]), bytes([0,0]), bytes([0,72]), bytes([1,73,0])]
        with patch.object(app.ble, "BleakClient", return_value=c):
            with self.assertRaises(asyncio.TimeoutError):
                await app.test_signal(None, .02)
            self.assertTrue(c.closed)
            c.closed = False
            c.samples.append(bytes([6,74]))
            await app.test_signal(None, .1)
            self.assertTrue(c.closed)
