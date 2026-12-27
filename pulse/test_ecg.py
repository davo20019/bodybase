"""Offline fixtures for watch ECG capture, ordering, and durable receipts."""
import asyncio
import base64
import gzip
import hashlib
import json
from pathlib import Path
import socket
import ssl
import tempfile
import unittest
import uuid
from unittest.mock import patch

import archive
import review
import wifi_receiver as wr


class ECGTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        self.sid = str(uuid.uuid4())
        meta = dict(session=self.sid, part=0, mode="research", epoch_ms=1700000000123, format=1,
                    final=True, sensors=[dict(type='samsung.sdk.ecg',id=91002,name='ECG')])
        lines = [f"{t} 0 0 0.01 {k if i==0 else -1} {0 if i==0 else -1}"
                 for k,t in enumerate((25000000,23000000)) for i in range(10)]
        self.blob = gzip.compress((json.dumps(meta)+'\n'+'\n'.join(lines)+'\n50000000 -2 0 1\n').encode())
        self.query = f"Q {self.sid} {hashlib.sha256(self.blob).hexdigest()}\n".encode()

    def test_index_and_order(self):
        archive.store(self.home,self.blob)
        self.assertEqual(review.ecg_index(self.home),[dict(id=self.sid,at=1700000000123)])
        samples=review.lab_samples(self.home,self.sid)
        self.assertEqual(len(samples),20)
        self.assertEqual([samples[i][3] for i in (0,10)],[0,1])

    def test_no_receipt_for_bad_request(self):
        with self.assertRaises(ValueError):
            wr.already_stored(self.home,b'Q ../bad '+b'a'*64)
        archive.store(self.home,self.blob)
        with patch('wifi_receiver.sync_dir',side_effect=OSError):
            with self.assertRaises(OSError):
                wr.already_stored(self.home,self.query)

    async def test_retry_on_new_connection(self):
        pem,cert,token=wr.credentials(self.home)
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0))
            port=sock.getsockname()[1]
        task=asyncio.create_task(wr.serve('127.0.0.1',pem,token,home=self.home,port=port))
        async def open_link():
            r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname='pulse.local')
            w.write((token+'\n').encode())
            self.assertEqual(await r.readexactly(1),b'\x01')
            return r,w
        try:
            await asyncio.sleep(.1)
            r,w=await open_link()
            w.write(self.query)
            self.assertEqual(await r.readexactly(1),b'\x03')
            packet=f'B {len(self.blob)}\n'.encode()+self.blob
            w.write(packet)
            self.assertEqual(await r.readexactly(1),b'\x02')
            w.close()
            await w.wait_closed()
            r,w=await open_link()
            for probe,expected in [(self.query,2),(self.query[:39]+b'0'*64+b'\n',3),(packet,2)]:
                w.write(probe)
                self.assertEqual(await r.readexactly(1),bytes([expected]))
            w.close()
            await w.wait_closed()
            self.assertEqual(len(review.ecg_index(self.home)),1)
        finally:
            task.cancel()
            await asyncio.gather(task,return_exceptions=True)
