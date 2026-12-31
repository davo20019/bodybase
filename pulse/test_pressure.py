"""Synthetic data only. Exercise the paired receiver's storage and acknowledgement boundaries."""
import os
import asyncio
import base64
import concurrent.futures
import json
import socket
import ssl
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

import phone_receiver
import wifi_receiver


class PressureTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.folder = self.root / 'pressure'
        self.item = dict(kind='pressure-v1', at=int(time.time()-3600)*1000,
                         systolic=118, diastolic=76, pulse=64, irregular=False, source='A&D UA-651BLE')

    def test_strict_types(self):
        for bad in [dict(at=True),dict(at=-1),dict(at=int(time.time()+86400)*1000),
                    dict(at='../../x'),dict(systolic=0),dict(diastolic=0),dict(systolic=70),
                    dict(systolic=118.5),dict(diastolic=False),dict(pulse=True),dict(pulse=0),
                    dict(irregular=0),dict(source='unknown'),dict(extra=1)]:
            with self.assertRaises(ValueError):
                phone_receiver.save(self.root, dict(self.item, **bad))
        self.assertFalse(self.folder.exists())

    def test_retry_and_collision(self):
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            list(pool.map(lambda _:phone_receiver.save(self.root,self.item),range(20)))
        with self.assertRaises(ValueError):
            phone_receiver.save(self.root,dict(self.item,pulse=None))
        target=self.folder/f"{self.item['at']}.json"
        self.assertEqual(list(self.folder.iterdir()),[target])
        self.assertEqual(json.loads(target.read_bytes()),self.item)
        if os.name != "nt":
            self.assertEqual(target.stat().st_mode & 0o777,0o600)
        if os.name != "nt":
            self.assertEqual(self.folder.stat().st_mode & 0o777,0o700)

    def test_failed_rename(self):
        with patch('reading_store.os.replace',side_effect=OSError):
            with self.assertRaises(OSError):phone_receiver.save(self.root,self.item)
        self.assertEqual(list(self.folder.iterdir()),[])

    async def test_latest(self):
        self.assertEqual(phone_receiver.latest(self.root),dict(glucose=None,pressure=None,weight=None))
        phone_receiver.save(self.root,self.item)
        phone_receiver.save(self.root,dict(self.item,at=self.item['at']-60000,systolic=self.item['systolic']+1))
        for at,mg in ((1700000000000,101),(1700000060000,102),(4000000000000,103)):
            phone_receiver.save(self.root,dict(kind='glucose-v1',at=at,mg_dl=mg,when=None,source='manual'))
        phone_receiver.save(self.root,dict(kind='weight-v1',at=1700000000000,kg=70.5,source='RENPHO ES-CS20M'))
        (self.root/'glucose/1700000090000.json').write_text('{')
        self.assertEqual(phone_receiver.latest(self.root),dict(glucose=dict(at=1700000060000,mg_dl=102),
            pressure={k:self.item[k] for k in ('at','systolic','diastolic')},weight=dict(at=1700000000000,kg=70.5)))

    async def test_tls_batch(self):
        _,cert,_=wifi_receiver.credentials(self.root)
        (self.root/'address').write_text('127.0.0.1')
        (self.root/'phone.token').write_text('synthetic')
        with socket.socket() as s:
            s.bind(('127.0.0.1',0));port=s.getsockname()[1]
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        task=asyncio.create_task(phone_receiver.run(self.root,port))
        try:
            await asyncio.sleep(.12)
            r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname='pulse.local')
            w.write(b'synthetic\n');await w.drain()
            self.assertEqual(await r.readexactly(1),b'\x01')
            for offset in [*range(30),0]:
                doc=dict(self.item,at=self.item['at']+offset*1000,pulse=None,irregular=None)
                w.write(json.dumps(doc).encode()+b'\n');await w.drain()
                self.assertEqual(await r.readexactly(1),b'\x02')
                self.assertEqual(json.loads((self.folder/f"{doc['at']}.json").read_bytes()),doc)
            self.assertEqual(len(list(self.folder.iterdir())),30)
            w.write(b'{"latest":true}\n');await w.drain()
            answer=json.loads(await r.readline())
            self.assertEqual(answer['pressure']['at'],self.item['at']+29000)
            self.assertIsNone(answer['glucose'])
            w.write(json.dumps(self.item).encode()+b'\n');await w.drain()
            self.assertEqual(await r.read(1),b'')
            w.close();await w.wait_closed()
        finally:
            task.cancel()
            await asyncio.gather(task,return_exceptions=True)


def test_watch_ecg_contact_and_signed_requests(tmp_path):
    import shutil
    import subprocess
    import pytest
    import pressure
    if not shutil.which("javac"):
        pytest.skip("Java compiler required for Wear OS tests")
    here = Path(__file__).resolve().parent
    java = here / "wear/src/main/java/dev/loor/pulse"
    subprocess.run(["javac", "-d", tmp_path, java / "NightCommand.java", java / "EcgContact.java",
                    here / "tests/EcgChecks.java"], check=True)
    now = int(time.time()*1000)
    pressure.store_pressure(tmp_path, dict(kind="pressure-v1", at=now, source="A&D UA-651BLE",
                                          systolic=117, diastolic=74, pulse=77, irregular=True))
    requests = [pressure.ecg_ticket(tmp_path, at, now, "a"*64) for at in (now, 0)]
    subprocess.run(["java", "-ea", "-cp", tmp_path, "dev.loor.pulse.EcgChecks", str(now), *requests], check=True)
