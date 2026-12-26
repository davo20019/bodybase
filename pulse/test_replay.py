import base64,asyncio,io,json,ssl,tempfile,unittest,uuid,wave,socket
from pathlib import Path
from unittest.mock import patch
import phone_receiver,replay,wifi_receiver
from oxygen_data import merge_oxygen
from datetime import datetime,timezone

class ReplayTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home=Path(temp.name)
        self.t=replay.now()-60000
        self.sid=str(uuid.uuid4())
        self.pcm=b'\x03\x12'*15600
    def doc(self,offset=0):
        return dict(kind='audio-v1',at=self.t+offset,id=self.sid,days=1,pcm=base64.b64encode(self.pcm).decode())
    def test_roundtrip(self):
        for ms in [0,0,975,3000]:phone_receiver.save(self.home,self.doc(ms))
        self.assertEqual(len(replay.spans(self.home)),2)
        req=dict(id=self.sid,start=self.t+125,end=self.t+1375)
        with wave.open(io.BytesIO(replay.render(self.home,req))) as f:
            self.assertEqual(f.getframerate(),16000)
            self.assertEqual(f.readframes(99999),self.pcm+self.pcm[:8800])
        with self.assertRaises(ValueError):replay.render(self.home,dict(req,end=self.t+3650))
        f=next(replay.blocks(self.home))[0]
        self.assertNotIn(self.pcm[:50],f.read_bytes())
        f.write_bytes(f.read_bytes()[:-1])
        with self.assertRaises(ValueError):replay.render(self.home,req)
        with patch('replay.now',return_value=self.t+replay.DAY+6000):
            replay.clean(self.home)
            self.assertFalse(list((self.home/'audio').glob('*/*.enc')))
    def test_bad_data(self):
        for change in [dict(days=True),dict(days=900),dict(at=0),dict(pcm='AA=='),dict(id='../wrong'),dict(pcm='@@')]:
            with self.assertRaises(ValueError):phone_receiver.save(self.home,dict(self.doc(),**change))
    def test_interval(self):
        row=[self.t,self.t+10000,96,93,98]
        doc=dict(kind='oxygen-series-v1',start=self.t,end=self.t+120000,records=[row])
        for r in [[row,row],[[self.t,self.t,96,95,98]],[[self.t,self.t+10000,96,99,98]],[]]:
            with self.assertRaises(ValueError):phone_receiver.save(self.home,dict(doc,records=r))
        phone_receiver.save(self.home,doc)
        phone_receiver.save(self.home,doc)
        session=dict(mode='night',start_utc=datetime.fromtimestamp(self.t/1000,timezone.utc).isoformat(),duration_s=120,minutes=[dict(minute=0),dict(minute=1)])
        merge_oxygen(self.home,[session])
        self.assertEqual(session['oxygen_series'],[row])
        self.assertEqual([m['spo2_pct'] for m in session['minutes']],[96,None])
    async def test_tls(self):
        pem,cert,_=wifi_receiver.credentials(self.home)
        (self.home/'address').write_text('127.0.0.1')
        (self.home/'phone.token').write_text('synthetic')
        with socket.socket() as s:
            s.bind(('127.0.0.1',0)); port=s.getsockname()[1]
        ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
        server=asyncio.create_task(phone_receiver.run(self.home,port))
        try:
            await asyncio.sleep(.1)
            r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname='pulse.local')
            w.write(b'synthetic\n')
            self.assertEqual(await r.read(1),b'\x01')
            for doc in [dict(self.doc(),pcm=self.doc()['pcm']*15),dict(kind='oxygen-series-v1',start=self.t,end=self.t+120000,records=[[self.t,self.t+9000,94,None,None]])]:
                w.write(json.dumps(doc).encode()+b'\n')
                await w.drain()
                self.assertEqual(await r.read(1),b'\x02')
            self.assertEqual(len(replay.spans(self.home)),1)
            w.close();await w.wait_closed()
        finally:
            server.cancel()
            await asyncio.gather(server,return_exceptions=True)
