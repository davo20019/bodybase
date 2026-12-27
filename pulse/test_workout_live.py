import os
import asyncio
import base64
import hashlib
import hmac
import json
from pathlib import Path
import socket
import ssl
import tempfile
import time
import unittest
from unittest.mock import patch

import workout_live as wl
import wifi_receiver as wr


class WorkoutTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        folder=tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.home=Path(folder.name)
        self.live=self.home/'live-pulse.json'
        self.control=wl.Workout(self.home,'a'*64)

    def test_state_read_only(self):
        with patch('workout_live.http.client.HTTPConnection') as client:
            conn=client.return_value
            r=conn.getresponse.return_value
            r.status=200
            for value in [None, {}, {'kind':'bike'}, 0]:
                r.read.return_value=json.dumps({'live':value}).encode()
                self.assertEqual(wl.live(),value is not None)
            client.assert_called_with('127.0.0.1',8770,timeout=2)
            self.assertTrue(all(c.args==('GET','/state') for c in conn.request.call_args_list))
            r.status=302
            with self.assertRaises(ValueError):wl.live()

    def test_edges_and_grace(self):
        c=self.control
        c.update(False,0)
        self.assertFalse(c.pending)
        c.update(True,1)
        key=c.key
        c.sent=1
        c.received=True
        c.update(False,5)
        c.update(None,120)
        self.assertTrue(c.active)
        c.update(True,121)
        self.assertEqual(c.pending,[('start',key)])
        c.update(False,240)
        self.assertTrue(c.active)
        c.update(False,241)
        self.assertFalse(c.active)
        self.assertEqual(c.pending,[('stop',key)])
        c.update(True,250)
        self.assertNotEqual(c.key,key)
        self.assertEqual(c.pending,[('stop',key),('start',c.key)])

    def test_no_late_start(self):
        c=self.control
        c.update(True,0)
        c.update(False,3)
        self.assertFalse(c.pending)
        self.assertFalse(c.active)

    def test_one_notice(self):
        c=self.control
        c.update(True,1)
        c.sent=5
        for now in range(6,601):
            c.update(True,now)
        self.assertEqual(c.pending,[('notice',c.key),('stop',c.key)])
        c.pending.clear()
        c.update(True,602)
        self.assertFalse(c.pending)

    async def test_storage_and_rejection(self):
        c=self.control
        c.update(True,1)
        now=1800000000000
        async def send(at,bpm):
            return await c.sample(f'W {c.key} {at} {bpm}\n'.encode(),now)
        self.assertEqual(await send(now,82),b'\x04')
        c.sent=1
        await send(0,0)
        self.assertFalse(self.live.exists())
        for at,bpm in [(0,88),(now,0),(now,-10),(now,301),(now-5001,66),(now+2001,66)]:
            with self.assertRaises(ValueError):await send(at,bpm)
        await send(now-500,82)
        inode=self.live.stat().st_ino
        await send(now-150,76)
        self.assertNotEqual(self.live.stat().st_ino,inode)
        await send(now-500,82)
        if os.name != "nt":
            self.assertEqual(self.live.stat().st_mode&0o777,0o600)
        self.assertEqual(json.loads(self.live.read_bytes()),dict(kind='live-pulse-v1',at=now-150,bpm=76))
        self.assertEqual(list(self.home.iterdir()),[self.live])

    async def test_two_clients(self):
        pem,cert,token=wr.credentials(self.home)
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        phone='c'*64
        (self.home/'phone.token').write_text(phone)
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0))
            port=sock.getsockname()[1]
        c=self.control
        c.token=token
        async def login(value):
            r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname="pulse.local")
            self.addCleanup(w.close)
            w.write((value+'\n').encode())
            return r,w
        with patch.object(wr,'Workout',return_value=c),patch.object(wl,'live',return_value=True):
            task=asyncio.create_task(wr.serve('127.0.0.1',pem,token,home=self.home,port=port))
            try:
                await asyncio.sleep(.2)
                for bad in ['RELAY '+token,phone]:
                    r,_=await login(bad)
                    self.assertEqual(await r.read(1),b'')
                r,w=await login('RELAY '+phone)
                self.assertEqual(await r.read(1),b'\x01')
                start=(await asyncio.wait_for(r.readline(),2)).decode().strip()
                body,mac=start.removeprefix('workoutpulse://').rsplit('/',1)
                self.assertTrue(body.startswith(f'workout-v1/start/{c.key}/'))
                self.assertEqual(hmac.new(token.encode(),body.encode(),hashlib.sha256).hexdigest(),mac)
                w.write(b'ok\n')
                watch,tx=await login(token)
                self.assertEqual(await watch.read(1),b'\x01')
                at=time.time_ns()//1000000-50
                tx.write(f'W {c.key} {at} 86\n'.encode())
                self.assertEqual(await watch.read(1),b'\x01')
                self.assertEqual(json.loads(self.live.read_bytes())['at'],at)
                c.update(False,c.last_live+121)
                self.assertIn(f'workout-v1/stop/{c.key}/'.encode(),await asyncio.wait_for(r.readline(),2))
                w.write(b'ok\n')
                tx.write(f'W {c.key} 0 0\n'.encode())
                self.assertEqual(await watch.read(1),b'\x04')
                w.close()
                tx.close()
            finally:
                task.cancel()
                await asyncio.gather(task,return_exceptions=True)
