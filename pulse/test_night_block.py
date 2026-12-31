"""Synthetic cross-language recording checks. Never open the live outbox."""
import asyncio
import base64
import gzip
from pathlib import Path
import shutil
import socket
import ssl
import struct
import subprocess
import tempfile
import unittest

import archive
import wifi_receiver

ROOT = Path(__file__).resolve().parent


@unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'JDK required for Wear OS codec')
class NightBlockTests(unittest.IsolatedAsyncioTestCase):
    @classmethod
    def setUpClass(cls):
        with tempfile.TemporaryDirectory() as temp:
            src = ROOT / 'wear/src/main/java/dev/loor/pulse'
            sources = [src / (s+'.java') for s in ('NightBlock','UploadWindow','SensorRows')]
            subprocess.run(['javac','-d',temp,*sources,ROOT/'tests/NightBlockChecks.java'],check=True)
            subprocess.run(['java','-ea','-cp',temp,'dev.loor.pulse.NightBlockChecks',temp],check=True)
            cls.blob = (Path(temp)/'wire.brn').read_bytes()
            cls.expected = (Path(temp)/'original.txt').read_bytes().splitlines()[1:]

    def test_round_trip(self):
        meta, body = archive.decode(archive.expand_compact(self.blob))
        self.assertTrue(meta['final'])
        self.assertEqual(len(body.splitlines()),len(self.expected))
        for a,b in zip(self.expected,body.splitlines()):
            left,right=a.split(),b.split()
            if int(left[1])<0:
                self.assertEqual(a,b)
            else:
                self.assertEqual(left[:3],right[:3])
                bits=lambda values: [struct.pack('>f',float(v)) for v in values[3:]]
                self.assertEqual(bits(left),bits(right))
        raw=gzip.decompress(self.blob)
        for bad in (raw[:-1],raw+b'!',raw.replace(b'BRN1',b'BRN2'),raw.replace(b'BRN1',b'BRN1\xff')):
            with self.assertRaises(ValueError):
                archive.expand_compact(gzip.compress(bad))

    def test_upgrade_after_lost_receipt(self):
        with tempfile.TemporaryDirectory() as td:
            home = Path(td)
            header = gzip.decompress(self.blob).split(b'\n',1)[0]
            original = gzip.compress(b'\n'.join([header, *self.expected, b'']))
            archive.store(home, original)
            self.assertIsNone(archive.store_compact(home, self.blob))
            self.assertEqual(next(home.glob('sessions/*/*.gz')).read_bytes(), original)
            self.assertFalse(archive._same_night_rows({'sensors':[{}]}, b'1 0 3 -0.0\n', b'1 0 3 0.0\n'))
            self.assertFalse(archive._same_night_rows({'sensors':[{}]}, b'1 0 3 1.0\n', b'1 0 3 2.0\n'))

    async def test_negotiated_receipt_and_retry(self):
        with tempfile.TemporaryDirectory() as td:
            home=Path(td)
            pem,cert,token=wifi_receiver.credentials(home)
            with socket.socket() as sock:
                sock.bind(('127.0.0.1',0))
                port=sock.getsockname()[1]
            ready=asyncio.Event()
            task=asyncio.create_task(wifi_receiver.serve('127.0.0.1',pem,token,home=home,port=port,
                                                          ready=lambda _:ready.set(),monitor_workouts=False))
            try:
                await asyncio.wait_for(ready.wait(),3)
                for negotiated in (False,True,True):
                    ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
                    if negotiated:ctx.set_alpn_protocols(['bodyreadout-night-v1'])
                    r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname='pulse.local')
                    try:
                        w.write((token+'\n').encode())
                        self.assertEqual(await r.read(1),b'\x01')
                        w.write(f'P {len(self.blob)}\n'.encode()+self.blob)
                        self.assertEqual(await asyncio.wait_for(r.read(1),5),b'\x02' if negotiated else b'')
                        self.assertEqual(len(list(home.glob('sessions/*/*.gz'))),int(negotiated))
                    finally:
                        w.close()
                        await w.wait_closed()
                self.assertEqual(next(home.glob('sessions/*/*.gz')).read_bytes(),archive.expand_compact(self.blob))
            finally:
                task.cancel()
                await asyncio.gather(task,return_exceptions=True)
