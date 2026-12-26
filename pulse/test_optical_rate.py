"""Synthetic data only. These tests verify signal processing and storage, not clinical accuracy."""
import csv,gzip,json,math,random,tempfile,unittest,uuid
from pathlib import Path
from archive import store
from morning import analyze,generate,report
from optical_rate import estimate,analyze_optical
from pulse_data import export

def signal(rate=14,bpm=68,mode='all',noise=1,seed=1):
    r=random.Random(seed)
    data=[]
    for t in range(0,60000,40):
        rad=2*math.pi*t/60000
        respiratory=math.sin(rad*rate)
        baseline=70*respiratory if mode in ('all','shape') else 0
        amplitude=500+60*respiratory if mode in ('all','shape','amplitude') else 500
        phase=rad*bpm+(.18*math.cos(rad*rate) if mode in ('all','fm') else 0)
        v=200000+baseline+amplitude*(math.sin(phase)-.20*math.cos(phase*2))
        data.append((t,0,round(v+r.gauss(0,noise))))
    return data

def still():
    return [(t,0.002*math.cos(2*math.pi*12*t/60000),0,9.81) for t in range(0,60000,100)]

class OpticalTests(unittest.TestCase):
    def test_known_tones(self):
        for bpm in (58,68,81):
            for rate in (9,12,16,19,23):
                with self.subTest(bpm=bpm,rate=rate):
                    v,reason=estimate(signal(rate,bpm),still(),[bpm]*60)
                    self.assertIsNotNone(v,reason)
                    self.assertLessEqual(abs(v-rate),1)
    def test_reject(self):
        x=signal()
        for rows in ([],x[100:],x[:200]+x[210:],x+x[:10],[(t,-1,v) for t,q,v in x],
                     [(t,q,None) for t,q,v in x],[(t,q,5) for t,q,v in x],
                     signal(mode='none'),signal(mode='amplitude'),signal(5),signal(33)):
            self.assertIsNone(estimate(rows,still(),[68]*60)[0])
        axes=still();axes[60]=(6000,1.,0.,9.81)
        # A one-second movement no longer discards an otherwise clean minute.
        evidence={}
        self.assertEqual(estimate(x,axes,[68]*60,evidence)[0],14)
        self.assertLess(evidence['quietSeconds'],60)
        self.assertIsNone(estimate(x,[(t,i%2,0,9.81) for i,(t,*_) in enumerate(axes)],[68]*60)[0])
        self.assertIsNone(estimate(x,still(),[])[0])
        self.assertIsNone(estimate(x,still(),[105]*60)[0])
        self.assertIsNone(estimate(x,[],[68]*60)[0])
    def test_battery(self):
        d=dict(green=[(350000+t+i*60000,q,v) for i in range(5) for t,q,v in signal()],
               trialWindows=[(300000,0,300000,234000,232570,300),(650000,1,300000,232000,229140,300)],
               pulse=[(i*1000,68) for i in range(650)],trialTicks=[(i*1000,1) for i in range(650)],
               opticalMotion=[(350000+t+i*60000,x,y,z) for i in range(5) for t,x,y,z in still()])
        r=analyze_optical(d,[[350000,370000]],650000,True)
        self.assertTrue(r['comparable'])
        self.assertEqual([w['perHour'] for w in r['windows']],[6,12])
        self.assertIsNone(r['estimates'][0][2])
        self.assertEqual([e[2] for e in r['estimates'][1:]],[14]*4)
        for extra in [dict(green=[]),dict(trialTicks=[]),dict(offWrist=[[430000,440000]]),
                      dict(battery=[[390000,85,230000,0,1]]),dict(trialWindows=d['trialWindows'][:1]),
                      dict(trialWindows=[d['trialWindows'][0],(650000,1,300000,230000,230000,300)])]:
            self.assertFalse(analyze_optical({**d,**extra},[],650000,True)['comparable'])
        self.assertFalse(analyze_optical(d,[],650000,False)['comparable'])

def fixture(home):
    sid=str(uuid.uuid4())
    meta=dict(benchmark='green-ppg-v1',session=sid,mode='night',format=1,epoch_ms=1800000000000,
        sensors=[dict(name=str(i),type=str(i),id=i) for i in [1,21,34,91004]])
    rows=[(0,'2 0 1'),(345000,'-5 0 300000 234000 232570 300'),(690000,'-5 1 300000 232000 229140 300'),
          (690100,'-2 0 1')]
    for t in range(0,690000,1000):
        rows.extend([(t,'-1 0 1 1'),(t,'1 3 68')])
    for t in range(0,690000,100):rows.append((t,'0 3 0 0 9.81'))
    for m in range(5):
        for t,status,v in signal(12+m):
            rows.append((390000+m*60000+t,f'3 {status} {v}'))
    for i in range(12):
        text=json.dumps(dict(meta,final=i==11,part=i))+'\n'
        text+=''.join(f'{t*1000000} {row}\n' for t,row in sorted(rows) if t//60000==i)
        store(home,gzip.compress(text.encode()))
    return sid

class OpticalStorage(unittest.TestCase):
    def test_benchmark(self):
        with tempfile.TemporaryDirectory() as directory:
            home=Path(directory)
            sid=fixture(home)
            doc=analyze(home,home/'sessions'/sid,{})
            self.assertFalse(doc['baselineEligible'])
            op=doc['extras']['optical']
            self.assertEqual(op['samples'],7500)
            self.assertTrue(op['comparable'])
            self.assertEqual([r[2] for r in op['estimates']],[12,13,14,15,16])
            self.assertIn('PPG battery test',report(doc,[]))
            generate(home)
            self.assertFalse((home/'reports/latest.html').exists())
            self.assertEqual(json.loads((home/'reports/.dashboard.json').read_bytes()),[])
            summary=json.loads((home/'benchmarks'/(sid+'.optical.json')).read_bytes())
            self.assertTrue(summary['comparable'])
            self.assertEqual(summary['samples'],7500)
            data=export(home,True)
            self.assertTrue(data[0]['benchmark'])
            with (home/'exports/optical_breathing.csv').open() as f:
                rows=list(csv.DictReader(f))
            self.assertEqual(len(rows),5)
            self.assertEqual(float(rows[4]['estimated_breaths_per_minute']),16)
            with gzip.open(home/'exports/events.jsonl.gz','rt') as f:
                data=[json.loads(row) for row in f if 'green PPG ADC counts' in row]
            self.assertEqual(len(data),7500)

def breath_fixture(home):
    sid=str(uuid.uuid4())
    meta=dict(benchmark='green-ppg-v1',breathStartMs=10000,session=sid,mode='night',format=1,epoch_ms=1800000000000,
        sensors=[dict(name=str(i),type=str(i),id=i) for i in [1,21,34,91004]])
    rows=[(0,'2 0 1'),(130100,'-2 0 1')]
    for t in range(0,130000,1000):rows.append((t,'1 3 68'))
    for t in range(0,130000,100):rows.append((t,'0 3 0 0 9.81'))
    for m in range(2):
        for t,status,v in signal(12+3*m):
            rows.append((10000+m*60000+t,f'3 {status} {v}'))
    for i in range(3):
        text=json.dumps(dict(meta,final=i==2,part=i))+'\n'
        text+=''.join(f'{t*1000000} {row}\n' for t,row in sorted(rows) if t//60000==i)
        store(home,gzip.compress(text.encode()))
    return sid

class BreathValidationTests(unittest.TestCase):
    def test_comparison(self):
        import review
        with tempfile.TemporaryDirectory() as directory:
            home=Path(directory)
            sid=breath_fixture(home)
            def load():return review.playback_data(home,sid)['extras']['optical']
            optical=load()
            self.assertEqual([row[:3] for row in optical['estimates']],[[10000,70000,12],[70000,130000,15]])
            self.assertTrue(optical['validation'])
            self.assertEqual(optical['counts'],[None,None])
            review.save_breaths(home,dict(id=sid,counts=[11,16]))
            self.assertEqual(load()['counts'],[11,16])
            for counts in [[-1,0],[True,1],[2.1,2],[1],['1',2]]:
                with self.assertRaises(ValueError):review.save_breaths(home,dict(id=sid,counts=counts))
            test_id=fixture(home)
            with self.assertRaises(ValueError):review.save_breaths(home,dict(id=test_id,counts=[11,16]))
            generate(home)
            self.assertEqual(json.loads((home/'reports/.dashboard.json').read_bytes()),[])
    def test_missing_and_partial_minutes(self):
        d=dict(breathStartMs=10000,pulse=[])
        rows=analyze_optical(d,[],78000,True)['estimates']
        self.assertEqual([r[2] for r in rows],[None,None])
        self.assertEqual(rows[1][-1],'incomplete recording')

class LocalMotionTests(unittest.TestCase):
    def test_contaminated_seconds_and_drift(self):
        for rate in [10,15,19,22]:
            x=signal(rate,70,noise=10)
            m=still()
            for j in (10,28,34):
                for i in range(j*10,j*10+15):
                    m[i]=(i*100,i%2,.05,9.81)
            def contaminated(t):
                return 10000*math.cos(t) if any(j<=t/1000<j+1.5 for j in (10,28,34)) else 0
            rows=[(t,q,v+t*.18+contaminated(t)) for t,q,v in x]
            evidence={}
            v,reason=estimate(rows,m,[70]*60,evidence)
            self.assertIsNotNone(v,reason)
            self.assertLessEqual(abs(v-rate),1)
            self.assertGreater(evidence['quietSeconds'],36)
            self.assertLess(evidence['quietSeconds'],60)
    def test_no_respiration_after_mask(self):
        m=still()
        for i in range(200,230):m[i]=(100*i,i%2,.05,9.81)
        x=[(t,q,v+t*.18+(10000 if 20000<=t<23000 else 0))
           for t,q,v in signal(mode='none',noise=8)]
        self.assertIsNone(estimate(x,m,[68]*60)[0])
    def test_gaps_keep_clock(self):
        x=signal(15)
        d=dict(breathStartMs=10000,pulse=[(10000+t*1000,68) for t in range(120)],
               green=[(10000+i*60000+t,q,v) for i in range(2) for t,q,v in x],
               opticalMotion=[(10000+i*60000+t,a,b,c) for i in range(2) for t,a,b,c in still()])
        r=analyze_optical(d,[(30000,31000)],130100,True)
        self.assertIsNone(r['estimates'][0][2])
        self.assertEqual(r['estimates'][1][:3],[70000,130000,15])
        self.assertNotIn('rhythms',r['quality'][0])
        self.assertEqual(r['quality'][1]['rhythms'],[15])
        self.assertTrue(all(row[2] is None for row in analyze_optical(d,[],130100,False)['estimates']))


class DriftChecks(unittest.TestCase):
    def test_slow_modulation_not_forced_into_breathing_band(self):
        for slow in (3.5,4.5,6):
            q={}
            value,_=estimate(signal(slow),still(),[68]*60,q)
            self.assertIsNone(value)
            self.assertEqual(q['featurePeaks']['amplitude'],slow)
