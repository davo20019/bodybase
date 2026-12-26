import asyncio
import datetime
import gzip
import json
import pathlib
import ssl
import tempfile
import unittest
import uuid
from unittest.mock import patch

import archive
import wifi_receiver as wr
from install_watch import address
from tracker_wifi import TrackerWithPulse
from workout_tracker import config, ble
from workout_tracker.store import Store
from workout_tracker.sessions import Session


class Tests(unittest.IsolatedAsyncioTestCase):
    def test_installer_addresses(self):
        self.assertEqual(address("44123","192.168.1.7"),"192.168.1.7:44123")
        for bad in ("10.2.4.2:0","127.0.0.1:2222","192.168.2.2:foobar","8.8.8.8:5555"):
            with self.assertRaises(ValueError):
                address(bad)

    def test_synthetic_workouts(self):
        for kind in ['bike','treadmill']:
            db=Store(":memory:")
            machine=config.Machine(kind,"simulator")
            receiver=TrackerWithPulse(config.Config(machines=[machine]),db_path=pathlib.Path(':memory:'))
            s=Session(machine,db,1)
            receiver.sessions[machine.name]=s
            parser=ble.Parser(config.Machine('heart_rate','test'))
            receiver.accept(100)
            self.assertIsNone(receiver.pulse[1])
            for i in range(1,38):
                with patch('tracker_wifi.time.time',return_value=i):
                    if i<31:
                        receiver.accept(parser.feed(ble.HEART_RATE,bytes([0,108]))['heart_rate'])
                    receiver._reading(machine,i,dict(cadence_rpm=50,speed_kmh=8.0,heart_rate=80))
            s.close()
            row=db.db.execute('SELECT * FROM workouts').fetchone()
            self.assertEqual(row['max_heart_rate'],108)
            self.assertEqual(db.samples(row["id"])[-1]['heart_rate'],80)
            self.assertEqual(db.samples(row["id"])[5]['heart_rate'],108)
            db.db.close()

    def test_gap_reset(self):
        c=wr.Check()
        with patch('builtins.print'):
            for i in range(600):
                c.update(i,1,i,76)
            self.assertFalse(c.passed)
            c.update(605,1,601,77)
            self.assertEqual(c.started,605)
            c.update(606,2,602,77)
            self.assertIsNone(c.started)
            for i in range(610,1211):
                c.update(i,1,i,75)
            self.assertTrue(c.passed)

    async def test_receiver(self):
        with tempfile.TemporaryDirectory() as td:
            home=pathlib.Path(td)
            pem,cer,token=wr.credentials(home)
            context=ssl.create_default_context(cadata=__import__('base64').b64decode(cer))
            seen=[]
            import socket
            with socket.socket() as sock:
                sock.bind(('127.0.0.1',0))
                port=sock.getsockname()[1]
            task=asyncio.create_task(wr.serve('127.0.0.1',pem,token,seen.append,home=home,port=port))
            try:
                await asyncio.sleep(.1)
                for password in ('wrong',token):
                    r,w=await asyncio.open_connection('127.0.0.1',port,ssl=context,server_hostname="pulse.local")
                    w.write((password+'\n').encode())
                    if password!=token:
                        self.assertEqual(await r.read(1),b'')
                        w.close()
                        continue
                    self.assertEqual(await r.read(1),b'\x01')
                    w.write(b'450 1 4 94\n')
                    self.assertEqual(await r.read(1),b'\x01')
                    self.assertEqual(seen,[94])
                    self.assertFalse((home/'sessions').exists())
                    item=json.dumps(dict(at=1800000000123,pct=97,status='complete')).encode()
                    for _ in range(2):
                        w.write(f'O {len(item)}\n'.encode()+item)
                        self.assertEqual(await r.read(1),b'\x02')
                    from oxygen_data import point_rows
                    self.assertEqual(point_rows(home),[(1800000000123,97)])
                    self.assertEqual(seen,[94])
                    ident=str(uuid.uuid4())
                    meta=dict(format=1,session=ident,part=0,mode='night',epoch_ms=1273468,sensors=[],final=True)
                    raw=gzip.compress((json.dumps(meta)+'\n100 -2 0 1\n').encode())
                    for _ in range(2):
                        w.write(f'B {len(raw)}\n'.encode()+raw)
                        self.assertEqual(await r.read(1),b'\x02')
                    self.assertEqual(len(list(archive.parts(home/'sessions'/ident))),1)
                    w.close()
                    await w.wait_closed()
            finally:
                task.cancel()
                await asyncio.gather(task,return_exceptions=True)
