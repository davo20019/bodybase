import os
import gzip, json, math, random, tempfile, unittest
from pathlib import Path
from test_optical_rate import breath_fixture
from breath_compare import pixel_rate
from phone_receiver import save
from morning import analyze, generate
from night_bridge import ticket

KEY='3'*32

def trial(home):
    sid=breath_fixture(home)
    for p in (home/'sessions'/sid).glob('*.gz'):
        head,body=gzip.decompress(p.read_bytes()).split(b'\n',1)
        p.write_bytes(gzip.compress(json.dumps(dict(json.loads(head),breathId=KEY)).encode()+b'\n'+body))
    return sid

def signals(offset=2700):
    doc=dict(kind='breathing-v1',id=KEY,base=1800000000000-offset,camera=[],mic=[])
    for t in range(0,143000,100):
        u=t-offset-10000
        r=12 if u<60000 else 15
        doc['camera'].append([t,round(600*math.sin(2*math.pi*r*u/60000))])
        doc['mic'].append([t,round(-501+67*math.cos(2*math.pi*(r+1)*u/60000))])
    return doc

def fixture(home):
    sid=trial(home)
    save(home,signals())
    return sid

class ComparisonTests(unittest.TestCase):
    def test_join(self):
        with tempfile.TemporaryDirectory() as temp:
            home=Path(temp)
            sid=trial(home)
            def load():
                generate(home)
                return json.loads((home/'benchmarks'/(sid+'.optical.json')).read_bytes())['comparison']
            save(home,dict(signals(),id='4'*32))
            self.assertIn('Waiting',load()['status'])
            save(home,signals())
            save(home,signals())
            data=load()
            self.assertEqual(data['delay'],2700)
            for i,m in enumerate(data['minutes']):
                self.assertEqual([m[k]['rate'] for k in ['camera','mic','ppg','motion']],[12+i*3,13+i*3,12+i*3,None])
                self.assertEqual((m['accepted'],m['spread']),(3,1))
            self.assertEqual(data,analyze(home,home/'sessions'/sid,{})['extras']['optical']['comparison'])
            if os.name != "nt":
                self.assertEqual((home/'breath-checks'/(KEY+'.json')).stat().st_mode&0o777,0o600)
            with self.assertRaises(ValueError):save(home,signals(2500))
    def test_validation(self):
        with tempfile.TemporaryDirectory() as temp:
            home=Path(temp)
            (home/'watch.token').write_text('a'*64)
            self.assertIn(b'/check/',ticket(home,'check/'+KEY))
            for bad in [dict(id='../bad'),dict(mic='data'),dict(mic=[[0,20]]),dict(camera=[[60,0],[50,5]]),
                        dict(base=True),dict(video='data'),dict(camera=[[0,1.1]])]:
                with self.assertRaises(ValueError):save(home,dict(signals(),**bad))
            sid=trial(home)
            save(home,signals(16000))
            self.assertIn('mismatch',analyze(home,home/'sessions'/sid,{})['extras']['optical']['comparison']['status'])
    def test_quality(self):
        rows=signals()['camera']
        self.assertIsNone(pixel_rate(rows[:330],0)['rate'])
        self.assertIsNone(pixel_rate(None,0,True)['rate'])
        self.assertIsNone(pixel_rate([[t,0] for t,_ in rows],0)['rate'])
        rng=random.Random(7)
        self.assertIsNone(pixel_rate([[t,rng.randrange(-800,-300)] for t,_ in rows],0,True)['rate'])
        double=[[t,-500+90*math.sin(math.pi*t/1250)+42*math.cos(math.pi*t/2500)] for t,_ in rows]
        self.assertIn('double',pixel_rate(double,0,True)['quality'])
    def test_camera_only(self):
        with tempfile.TemporaryDirectory() as temp:
            home=Path(temp)
            save(home,dict(signals(),mic=None))
            sid=trial(home)
            m=analyze(home,home/'sessions'/sid,{})['extras']['optical']['comparison']['minutes'][0]
            self.assertEqual(m['mic']['quality'],'Off')
            self.assertEqual(m['accepted'],2)
            self.assertEqual(m['spread'],0)


class TransportTests(unittest.IsolatedAsyncioTestCase):
    async def test_tls_retry_and_ack(self):
        import asyncio, base64, socket, ssl
        import phone_receiver, wifi_receiver
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            _,cert,_=wifi_receiver.credentials(root)
            (root/'address').write_text('127.0.0.1')
            (root/'phone.token').write_text('synthetic')
            with socket.socket() as sock:
                sock.bind(('127.0.0.1',0))
                port=sock.getsockname()[1]
            ctx=ssl.create_default_context(cadata=base64.b64decode(cert))
            task=asyncio.create_task(phone_receiver.run(root,port))
            try:
                await asyncio.sleep(.15)
                r,w=await asyncio.open_connection('127.0.0.1',port,ssl=ctx,server_hostname='pulse.local')
                w.write(b'synthetic\n')
                await w.drain()
                self.assertEqual(await r.readexactly(1),b'\x01')
                for _ in range(2):
                    w.write(json.dumps(signals()).encode()+b'\n')
                    await w.drain()
                    self.assertEqual(await r.readexactly(1),b'\x02')
                    self.assertEqual(json.loads((root/'breath-checks'/(KEY+'.json')).read_bytes()),signals())
                self.assertEqual(len(list((root/'breath-checks').glob('*'))),1)
                w.write(json.dumps(dict(signals(),audio='forbidden')).encode()+b'\n')
                await w.drain()
                self.assertEqual(await r.read(1),b'')
                w.close()
                await w.wait_closed()
            finally:
                task.cancel()
                await asyncio.gather(task,return_exceptions=True)


class UnevenSamplingTests(unittest.TestCase):
    def test_dispersed_dropouts_preserve_phase(self):
        rng=random.Random(82)
        for mic in [False,True]:
            for rate in [9,12,16,21,24,28]:
                rows=[]
                for t in range(0,60000,100):
                    if t//250%13 in (2,5,10) or 23000<=t<24750:continue
                    v=math.sin(rate*t*math.pi/30000)+rng.gauss(0,.45)
                    rows.append([t+17,round(-540+70*v if mic else 550*v)])
                out=pixel_rate(rows,0,mic)
                self.assertEqual(out['rate'],rate,out)
                self.assertEqual(out['trace'].count(None),240-out['evidence']['occupied'])
                self.assertGreaterEqual(out['evidence']['longestGapMs'],1750)

    def test_missing_only_in_one_quarter(self):
        x=signals()['camera']
        self.assertIsNone(pixel_rate([r for r in x if r[0]<15000 or r[0]>=30000 or r[0]%2000<250],0)['rate'])

    def test_wide_gap_and_repeating_gaps(self):
        x=[[t,round(1000*math.cos(t*math.pi/2500))] for t in range(0,60000,100)]
        self.assertEqual(pixel_rate([r for r in x if not 6000<=r[0]<9000],0)['quality'],'Too many gaps')
        self.assertEqual(pixel_rate([r for r in x if r[0]%5000>=1000],0)['quality'],'Gaps repeat at this rhythm')

    def test_noise_drift_and_rate_change(self):
        rng=random.Random(17)
        for _ in range(8):
            data=[]
            value=0
            for t in range(0,60000,100):
                value=.8*value+rng.gauss(0,.5)
                data.append([t,round(500*value)])
            self.assertIsNone(pixel_rate(data,0)['rate'])
        for a,b in [(5,5),(11,19),(33,33)]:
            x=[[t,round(400*math.cos(t*math.pi*(a if t<30000 else b)/30000))] for t in range(0,60000,100)]
            self.assertIsNone(pixel_rate(x,0)['rate'])
