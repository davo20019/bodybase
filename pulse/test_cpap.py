import os
import copy
import json
import tempfile
import unittest
from pathlib import Path
import cpap
from pulse_insights import air_summary
from phone_receiver import save


class AirTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        t = 1730000000000
        self.doc = dict(kind="cpap-v1", at=t, test=True, blocks=[
            dict(received_ms=t, device_ms=t-1000, interval_ms=200, PatientFlow=[0, None, 0.1, -0.1, 0],
                 Leak=[None]*5),
            dict(received_ms=t+1000, device_ms=t, interval_ms=200, MaskPressure=[0.0]*5)])

    def test_summary_updates(self):
        start=1735750800000
        end=start+86400000
        day=dict(start=start,end=end,minutes=375,offset_min=-300,ahi_x100=0)
        doc=dict(kind="cpap-summary-v1",at=end-5*3600000,days=[day])
        save(self.home,doc)
        row,=air_summary.recent(self.home)
        self.assertTrue(row["before_noon"])
        self.assertEqual(row["date"],"2025-01-02")
        self.assertEqual(row["ahi"],0)
        night=dict(date="2025-01-02",base=start+3600000,span=900000)
        self.assertEqual(air_summary.for_night(night,[row])["airDay"],row)
        self.assertNotIn("airDay",air_summary.for_night(dict(night,base=end),[row]))
        self.assertIsNone(row["leak_median_l_min"])
        final=dict(day,ahi_x100=245,leak50_cls=0,leak95_cls=12)
        new=dict(doc,at=end+3600000,days=[final])
        save(self.home,new)
        save(self.home,doc)
        row,=air_summary.recent(self.home)
        self.assertFalse(row["before_noon"])
        self.assertEqual((row["ahi"],row["leak_median_l_min"],row["leak_p95_l_min"]),(2.45,0,7.2))
        files=list((self.home/"cpap-summaries").glob("*.json"))
        self.assertEqual(len(files),2)
        if os.name != "nt":
            self.assertFalse(any(f.stat().st_mode&0o077 for f in files))
        for bad in [[day,day],[dict(day,minutes=False)],[dict(day,leak50_cls=15,leak95_cls=1)],
                    [dict(day,end=end+5)],[dict(day,mask_score=10)],[dict(day,ahi_x100=-1)]]:
            with self.assertRaises(ValueError):
                save(self.home,dict(doc,at=end,days=bad))

    def test_delivery(self):
        save(self.home,self.doc)
        save(self.home,self.doc)
        f, = (self.home/'cpap').glob('*')
        self.assertEqual(json.loads(f.read_bytes()),self.doc)
        if os.name != "nt":
            self.assertEqual(f.stat().st_mode&0o077,0)
        r, = cpap.recent(self.home)
        self.assertEqual(r['signals'],['Flow','Mask pressure'])
        self.assertFalse(r['clock_warning'] or r['gaps'])
        with self.assertRaises(ValueError):
            save(self.home,dict(self.doc,test=False))

    def test_missing_and_clock(self):
        self.doc['blocks'][1]['device_ms'] -= 9000
        save(self.home,self.doc)
        r, = cpap.recent(self.home)
        self.assertTrue(r['clock_warning'])
        self.assertEqual(r['gaps'],1)

    def test_no_extra_fields(self):
        for changes in [dict(pin='0000'), dict(Leak=[1]), dict(PatientFlow=[True]*5),
                        dict(PatientFlow=[float('nan')]*5),dict(interval_ms=0)]:
            d=copy.deepcopy(self.doc)
            d['blocks'][0].update(changes)
            with self.assertRaises(ValueError):
                save(self.home,d)
        self.assertEqual(cpap.recent(self.home),[])


    def batch(self, base, shift, test=False, delay=None, count=10):
        blocks = []
        for i in range(count):
            start = base + 1000*i
            blocks.append(dict(device_ms=start+shift, received_ms=start+1000+(delay or {}).get(i,0),
                               interval_ms=200, _RR2=[18]*5, Leak=[None,0,None,0,0]))
        doc = dict(kind="cpap-v1", at=blocks[0]["received_ms"], test=test, blocks=blocks)
        save(self.home, doc)
        return doc

    def test_session_offset_drift_and_jitter(self):
        base = 1720000000000
        original = self.batch(base, 240000, delay={3:700})
        self.batch(base+10000, 240000, delay={i:8 for i in range(10)})
        latest, first = cpap.recent(self.home)
        self.assertEqual(first["corrected_ms"], base)
        self.assertEqual(first["correction_ms"], -240000)
        self.assertEqual(latest["corrected_ms"], first["corrected_end_ms"])
        self.assertEqual(latest["corrected_end_ms"], base+20008)
        raw = self.home/'cpap'/f'{base+1000}.json'
        self.assertEqual(json.loads(raw.read_bytes()),original)
        samples=list(cpap.samples(self.home,base,base+20008))
        self.assertEqual(len(samples),100)
        self.assertTrue(all(199<=b[0]-a[0]<=201 for a,b in zip(samples,samples[1:])))
        self.assertEqual(samples[0][1]['Leak'],None)
        self.assertEqual(samples[1][1]['Leak'],0)

    def test_missing_minutes_check_exclusion_and_new_clock(self):
        base=1720000000000
        self.batch(base,35000,test=True)
        self.batch(base+60000,-32000)
        self.batch(base+180000,2000)
        series=cpap.timeline(self.home,base,base+240000)
        self.assertEqual(series['_RR2'],[[60000,120000,18],[180000,240000,18]])
        self.assertEqual(len(list(cpap.samples(self.home,base+60200,base+60600))),2)
        self.assertEqual(cpap.recent(self.home)[1]['correction_ms'],32000)

    def test_unstable_phone_clock_excluded(self):
        base=1720000000000
        self.batch(base,95000,delay={i:6500 for i in range(5,10)})
        row,=cpap.recent(self.home)
        self.assertTrue(row["clock_warning"])
        self.assertIsNone(row["corrected_ms"])
        self.assertFalse(cpap.timeline(self.home,base,base+20000))

    def test_partial_packet_and_missing_data(self):
        base=1720000000000
        row=dict(received_ms=base+400,device_ms=base-1300,interval_ms=200,Leak=[0,None])
        save(self.home,dict(kind="cpap-v1",at=base+400,test=False,blocks=[row]))
        self.assertEqual(list(cpap.samples(self.home,base,base+400)),
                         [(base,{"Leak":0}),(base+200,{"Leak":None})])


class AirTransport(unittest.IsolatedAsyncioTestCase):
    async def test_encrypted_ack_and_retry(self):
        import asyncio, base64, socket, ssl
        import phone_receiver, wifi_receiver
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            _,cert,_=wifi_receiver.credentials(root)
            (root/'address').write_text('127.0.0.1')
            (root/'phone.token').write_text('synthetic')
            with socket.socket() as sock:
                sock.bind(('127.0.0.1',0))
                port=sock.getsockname()[1]
            ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
            task=asyncio.create_task(phone_receiver.run(root,port))
            try:
                await asyncio.sleep(.2)
                r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname='pulse.local')
                w.write(b'synthetic\n')
                await w.drain()
                self.assertEqual(await r.readexactly(1),b'\x01')
                t=1730000000000
                doc=dict(kind='cpap-v1',at=t,test=True,blocks=[
                    dict(device_ms=t-1000+i, received_ms=t+i,interval_ms=200,PatientFlow=[0,1,0,-1,None])
                    for i in range(0,60000,1000)])
                for _ in range(2):
                    w.write(json.dumps(doc).encode()+b'\n')
                    await w.drain()
                    self.assertEqual(await r.readexactly(1),b'\x02')
                    self.assertEqual(json.loads((root/'cpap'/f'{t}.json').read_bytes()),doc)
                self.assertEqual(len(cpap.recent(root)),1)
                summary=dict(kind='cpap-summary-v1',at=t,days=[
                    dict(start=t-86400000,end=t,minutes=150,leak95_cls=4)])
                for _ in range(2):
                    w.write(json.dumps(summary).encode()+b'\n')
                    await w.drain()
                    self.assertEqual(await r.readexactly(1),b'\x02')
                daily,=air_summary.recent(root,limit=None)
                self.assertIsNone(daily['ahi'])
                self.assertEqual(daily['leak_p95_l_min'],2.4)
                w.close()
                await w.wait_closed()
            finally:
                task.cancel()
                await asyncio.gather(task,return_exceptions=True)
