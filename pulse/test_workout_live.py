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

    async def test_display_requires_capability_and_matching_workout(self):
        pem,cert,token=wr.credentials(self.home)
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        calls=[]
        def display(key):
            calls.append(key)
            if len(calls)>1:raise ValueError("view unavailable")
            return "bike|61|Recording|130 W / 75 rpm"
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0))
            port=sock.getsockname()[1]
        ready=asyncio.Event()
        def start(state):
            state.key="a"*32
            state.active=True
            state.sent=1
            ready.set()
        task=asyncio.create_task(wr.serve("127.0.0.1",pem,token,home=self.home,port=port,
            monitor_workouts=False,ready=start,workout_display=display))
        try:
            await asyncio.wait_for(ready.wait(),3)
            for capable in (False,True):
                if capable:ctx.set_alpn_protocols(["bodyreadout-workout-v2"])
                r,w=await asyncio.open_connection("127.0.0.1",port,ssl=ctx,server_hostname="pulse.local")
                w.write((token+"\n").encode())
                self.assertEqual(await r.read(1),b"\x01")
                if capable:
                    stamp=int.from_bytes(await asyncio.wait_for(r.readexactly(8),2),"big")
                    self.assertLess(abs(time.time()*1000-stamp),2000)
                packet=b"W "+b"a"*32+b" 0 0\n"
                w.write(packet*2+b"W "+b"b"*32+b" 0 0\n")
                self.assertEqual(await r.read(1),b"\x01")
                if capable:
                    code,size=await asyncio.wait_for(r.readexactly(2),2)
                    self.assertEqual(code,7)
                    self.assertEqual(await r.readexactly(size),b"bike|61|Recording|130 W / 75 rpm")
                self.assertEqual(await r.readexactly(2),b"\x01\x04")
                w.close()
                await w.wait_closed()
            self.assertEqual(calls,["a"*32]*2)
        finally:
            task.cancel()
            await asyncio.gather(task,return_exceptions=True)

    async def test_strength_over_paired_watch_link(self):
        pem,cert,token=wr.credentials(self.home)
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        calls=[]
        def receive(request):
            calls.append(request)
            return {"status":"ready"}
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0))
            port=sock.getsockname()[1]
        ready=asyncio.Event()
        task=asyncio.create_task(wr.serve('127.0.0.1',pem,token,home=self.home,port=port,
            monitor_workouts=False,ready=lambda _:ready.set(),strength_event=receive))
        try:
            await asyncio.wait_for(ready.wait(),3)
            for key in ('wrong',token):
                r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname="pulse.local")
                w.write((key+'\n').encode())
                if key==token:
                    self.assertEqual(await r.read(1),b'\x01')
                    w.write(b'R current\n')
                    self.assertEqual(json.loads(await asyncio.wait_for(r.readline(),2)),{"status":"ready"})
                else:
                    self.assertEqual(await r.read(1),b'')
                w.close()
                await w.wait_closed()
            self.assertEqual(calls,['current'])
        finally:
            task.cancel()
            await asyncio.gather(task,return_exceptions=True)

    async def test_day_pulse_requires_paired_receiver_and_complete_packet(self):
        pem,cert,token=wr.credentials(self.home)
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        calls=[]
        def receive(packet):
            calls.append(packet)
            return packet.endswith("\n")
        with socket.socket() as sock:
            sock.bind(('127.0.0.1',0))
            port=sock.getsockname()[1]
        ready=asyncio.Event()
        task=asyncio.create_task(wr.serve('127.0.0.1',pem,token,home=self.home,port=port,
            monitor_workouts=False,ready=lambda _:ready.set(),day_pulse=receive))
        try:
            await asyncio.wait_for(ready.wait(),3)
            body="".join(f"{1900000000000+i*60000},76\n" for i in range(250))
            packet=f"D {len(body)}\n{body}".encode()
            for key,data,ok in [('wrong',packet,False),(token,b'D 30000\n',False),
                                (token,b'D 3\nbad',False),(token,packet,True)]:
                r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname="pulse.local")
                w.write((key+'\n').encode())
                if key==token:
                    self.assertEqual(await r.read(1),b'\x01')
                    w.write(data)
                result=await asyncio.wait_for(r.readline(),3)
                self.assertEqual(result,b'{"saved":true}\n' if ok else b'')
                w.close()
                await w.wait_closed()
            self.assertEqual(calls,['bad',body])
        finally:
            task.cancel()
            await asyncio.gather(task,return_exceptions=True)
