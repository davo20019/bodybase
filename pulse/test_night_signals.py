import csv,gzip,json,math,tempfile,unittest,uuid
from pathlib import Path
from archive import store
from night_signals import motion_rate,interval_stats
from phone_receiver import save
from pulse_data import export
from morning import analyze

class NightSignalTests(unittest.TestCase):
    def test_periodicity(self):
        rows=[(i*100,.05*math.cos(2*math.pi*13*i/600),.01,9.8) for i in range(600)]
        self.assertEqual(motion_rate(rows),13)
        self.assertIsNone(motion_rate(rows[:20]+rows[40:]))
        self.assertIsNone(motion_rate([(0,0.,0.,0.)]*600))
        rows[60]=(6000,2.,0.,8.)
        self.assertIsNone(motion_rate(rows))

    def test_interval_quality_and_gaps(self):
        rows=[(i*1000,1,[(1000+10*(i%2),0)]) for i in range(31)]
        self.assertEqual(interval_stats(rows),[31,1000,10])
        self.assertIsNone(interval_stats(rows[:30])[2])
        self.assertEqual(interval_stats(rows+[(39000,1,[(600,0),(900,-1),(1000,0)]),(40000,-3,[(1200,0)])]),[33,1000,10])
        self.assertEqual(interval_stats([(0,1,[(960,0),(970,-1)])]),[1,960,None])

    def test_long_batch_does_not_create_timed_beats(self):
        with tempfile.TemporaryDirectory() as tmp:
            home=Path(tmp);sid=str(uuid.uuid4());t=1800000000000
            meta=dict(session=sid,mode='night',format=1,part=0,epoch_ms=t,final=True,
                sensors=[dict(name='Heart',type='samsung.sdk.heart',id=91000)])
            pairs=' 980 0 1020 0'*60
            text=f'1000000000 -4 0 120000\n1000000000 0 1 60 120{pairs}\n126000000000 -2 0 1\n'
            store(home,gzip.compress((json.dumps(meta)+'\n'+text).encode()))
            r=analyze(home,home/'sessions'/sid,{})
            self.assertNotIn('ibi',r['extras'])
            self.assertEqual(r['extras']['beatBatches'],[[1000,120001,1000,120,120,40,False]])
            data=export(home)
            self.assertEqual(sum(m['ibi_count'] for m in data[0]['minutes']),0)
            with (home/'exports/beat_intervals.csv').open() as f:
                rows=list(csv.DictReader(f))
            self.assertEqual(len(rows),120)
            self.assertTrue(rows[0]['batch_last_report_utc'])
            self.assertIsNone(interval_stats([(0,1,[(985,0)]*50+[(860,-1)]*50)])[2])

    def test_join_and_export(self):
        with tempfile.TemporaryDirectory() as tmp:
            home=Path(tmp)
            t=1800000000000
            sid=str(uuid.uuid4())
            meta=dict(session=sid,mode='night',format=1,part=0,epoch_ms=t,final=True,
                sensors=[dict(name='Heart',type='samsung.sdk.heart',id=91000)])
            text='0 0 1 60 2 970 0 1050 -1\n1000000000 0 1 60 1 990 0\n60000000000 -2 0 1\n'
            store(home,gzip.compress((json.dumps(meta)+'\n'+text).encode()))
            doc=dict(kind='skin-series-v1',start=t-1000,end=t+120000,records=[[t-500,t+45000,34.5,33.8,34.9]])
            for bad in [[t,t,34,33,35],[t,t+1000,90,90,90],[t,t+1000,34,35,None]]:
                with self.assertRaises(ValueError):save(home,dict(doc,records=[bad]))
            save(home,doc);save(home,doc)
            save(home,dict(kind='respiration',start=t,end=t+120000,records=[[t+12000,13.5]]))
            save(home,dict(kind='respiration-check',start=t,end=t+120000,count=1))
            r=analyze(home,home/'sessions'/sid,{})
            self.assertEqual(r['extras']['breathChecks'],[[120000,1]])
            self.assertEqual(r['extras']['skin'],[[-500,45000,34.5,33.8,34.9]])
            self.assertEqual(r['extras']['respiration'],[[12000,13.5]])
            self.assertEqual(r['extras']['ibi'],[[0,980,2,None]])
            self.assertEqual(r['extras']['beatReports'][0][0],[0,1,[(970,0),(1050,-1)]])
            self.assertFalse(r['series'])
            export(home)
            with (home/'exports/beat_intervals.csv').open() as f:
                rows=list(csv.DictReader(f))
            self.assertEqual(len(rows),3)
            self.assertEqual(rows[0]['report_utc'],rows[1]['report_utc'])
            self.assertEqual(rows[1]['interval_status'],'-1')
            self.assertNotEqual(rows[2]['report_utc'],rows[1]['report_utc'])

class TemperatureTests(unittest.TestCase):
    def test_direct_skin_quality_export(self):
        with tempfile.TemporaryDirectory() as tmp:
            home=Path(tmp);sid=str(uuid.uuid4());t=1800000000000
            meta=dict(session=sid,mode='night',format=1,part=0,epoch_ms=t,final=True,
                      sensors=[dict(name='Skin',type='samsung.sdk.skin',id=91001),
                               dict(name='Contact',type='android.sensor.low_latency_offbody_detect',id=34)])
            text=('0 0 0 32 NaN\n1000000000 0 0 35 22\n2000000000 0 -1 30 22\n'
                  '3000000000 0 0 NaN NaN\n4000000000 1 0 0\n5000000000 0 0 39 22\n'
                  '6000000000 1 0 1\n62000000000 0 0 31 21\n120000000000 -2 0 1\n')
            store(home,gzip.compress((json.dumps(meta)+'\n'+text).encode()))
            save(home,dict(kind='stage',start=t,end=t+120000,records=[[t+60000,'awake',t+120000]]))
            d=analyze(home,home/'sessions'/sid,{})
            self.assertEqual(d['extras']['skinQuality'],[2,6])
            self.assertEqual(d['extras']['watchSkin'],[[0,33.5]])
            json.dumps(d,allow_nan=False)
            export(home,True)
            with (home/'exports/watch_skin.csv').open() as f:
                rows=list(csv.DictReader(f))
            self.assertEqual(len(rows),6)
            self.assertEqual(rows[2]['status'],'-1')
            self.assertEqual(rows[3]['skin_c'],'')
