"""Synthetic, private temporary receiver and tracker for authenticated sync."""
import asyncio
import base64
from contextlib import closing
import json
import os
from pathlib import Path
import socket
import ssl
import tempfile
import unittest
from unittest.mock import patch
import uuid

import device_bridge
import host
import phone_receiver
from bodyreadout import config, live, web, queries
from bodyreadout.service import Service
from bodyreadout.store import Store


def workout():
    return {"kind":"portable-workout-v1","id":str(uuid.uuid4()),"machine":"bike",
            "samples":[[1700000000000+1000*i,1200,100,75,7,None,95,None,None,None] for i in range(30)]}


class ImportTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home=Path(temp.name)
        self.path=self.home/'workouts.db'

    def test_idempotent_and_atomic(self):
        data=workout()
        phone_receiver.save(self.home,data)
        phone_receiver.save(self.home,data)
        data["samples"][0][3]=99
        with self.assertRaises(ValueError):
            phone_receiver.save(self.home,data)
        with closing(live.connect(self.path)) as db:
            [w]=live.history(db)
            self.assertEqual((w["moving_s"],w["avg_speed_kmh"],w["avg_cadence_rpm"]),(30,12,50))
            self.assertEqual(db.execute("SELECT count(*) FROM samples").fetchone()[0],30)
            self.assertIsNone(live.current(db,1700000029))
            self.assertNotIn("heart_rate_sources",live.detail(db,w["id"]))

    def test_source_changes_in_history_and_export(self):
        data=workout()
        samples=data["samples"]
        samples[8][6]=None
        samples[-1][1:3]=[0,0]  # recovery after the last movement
        events=[[samples[i][0],kind] for i,kind in
                [(0,"polar_h10"),(8,"none"),(9,"watch"),(17,"machine"),(29,"bluetooth")]]
        data["heart_rate_sources"]=events
        for _ in range(2):
            phone_receiver.save(self.home,data)
        expected=[dict(timestamp_ms=stamp,source=source) for stamp,source in events]
        with closing(live.connect(self.path)) as db:
            [w]=live.history(db)
            self.assertEqual(live.detail(db,w["id"])["heart_rate_sources"],expected)
        with patch.object(config,"data_dir",return_value=self.home), patch.object(queries,"_days",return_value=0):
            self.assertEqual(queries.list_workouts()[0]["heart_rate_sources"],expected)

    def test_invalid_sources_are_rejected_before_import(self):
        data=workout()
        start=data["samples"][0][0]
        first=[start,"machine"]
        for bad in ([],None,[[start,"Polar H10 SIMULATED"]],[[start,"none"]],[[start+1000,"watch"]],
                    [first,[start+1,"watch"]],[first,[start+1000,"machine"]],[first,[start,"watch"]],
                    [first,[start+50000,"watch"]],[first,[start+1000,"watch","extra"]]):
            with self.assertRaises(ValueError):
                phone_receiver.save(self.home,data|{"heart_rate_sources":bad})
        self.assertFalse(self.path.exists())

    def test_reject_corrupt_or_untrusted_input(self):
        for i,v in [(0,1),(1,False),(2,-3),(3,1.2),(5,float('nan')),(9,40)]:
            data=workout()
            data["samples"][-1][i]=v
            with self.assertRaises(ValueError):phone_receiver.save(self.home,data)
        for changes in ({"machine":"other"},{"id":"../"},{"samples":[]},{"name":"unneeded"}):
            with self.assertRaises(ValueError):phone_receiver.save(self.home,workout()|changes)
        self.assertFalse(self.path.exists())

    def test_simultaneous_home_recording(self):
        data=workout()
        store=Store(self.path)
        with closing(store.db):
            key=store.start(config.Machine("bike","Home"),1700000000)
            with self.assertRaises(ValueError):phone_receiver.save(self.home,data)
            store.finish(key,1700000029,{"moving_s":30,"distance_m":100,"avg_speed_kmh":12})
            phone_receiver.save(self.home,data)
            self.assertEqual(len(live.history(store.db)),1)
            different=workout()
            for row in different["samples"]:row[1]=1800
            phone_receiver.save(self.home,different)
            self.assertEqual(len(live.history(store.db)),2)

    def test_bridge_only_controls_devices(self):
        with patch.object(device_bridge.http.client,"HTTPConnection") as client:
            for name in ("../health","handoff","/state","scan?x","http://example.org"):
                self.assertIn("error",device_bridge.request({"devices":name,"body":{}}))
            self.assertFalse(client.called)


class DeviceLinkTests(unittest.IsolatedAsyncioTestCase):
    async def test_paired_management_and_retried_upload(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ,{"BODYREADOUT_HOME":temp}):
            home=Path(temp)
            _,cert,_=host.prepare(home,"10.0.0.5")
            (home/"address").write_text("127.0.0.1")
            (home/"phone.token").write_bytes(b"synthetic")
            ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
            with socket.socket() as sock:
                sock.bind(("127.0.0.1",0))
                port=sock.getsockname()[1]
            svc=Service(config.Config([config.Machine("bike","Test")]),home/"workouts.db")
            svc.loop=asyncio.get_running_loop()
            server=web.start(svc.db_path,config.Config(web_port=0),svc.device_request)
            (home/"config.toml").write_text(f"web_port={server.server_port}\n")
            receiver=asyncio.create_task(phone_receiver.run(home,port))
            async def exchange(doc,token=b"synthetic"):
                r,w=await asyncio.open_connection("127.0.0.1",port,ssl=ctx,server_hostname="pulse.local")
                try:
                    w.write(token+b"\n")
                    if not await r.read(1):return None
                    w.write(json.dumps(doc).encode()+b"\n")
                    if "devices" in doc:return json.loads(await r.readline())
                    return await r.read(1)
                finally:
                    w.close()
                    await w.wait_closed()
            try:
                await asyncio.sleep(.2)
                get={"devices":"state","body":{}}
                self.assertIsNone(await exchange(get,b"wrong"))
                state=await exchange(get)
                [device]=state["devices"]
                await exchange({"devices":"rename","body":{"id":device["id"],"name":"Home bike"}})
                self.assertEqual(svc.monitors[0].label,"Home bike")
                await svc.manager.request("handoff",{"kind":"meter"})
                phone={"devices":"phone","body":{"accessories":{"scale":"enabled"}}}
                self.assertEqual((await exchange(phone))["setup"],"meter")
                phone["body"]["accepted"]="meter"
                self.assertIsNone((await exchange(phone))["setup"])
                self.assertEqual(svc.manager.state()["phone"],{"scale":"enabled"})
                data=workout()
                for _ in range(2):self.assertEqual(await exchange(data),b'\x02')
                with closing(live.connect(svc.db_path)) as db:self.assertEqual(len(live.history(db)),1)
            finally:
                receiver.cancel()
                await asyncio.gather(receiver,return_exceptions=True)
                await asyncio.to_thread(server.shutdown)
                server.server_close()
