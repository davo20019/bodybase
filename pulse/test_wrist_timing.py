"""Offline regression checks. Synthetic clips contain no personal samples."""
import csv
import gzip
import json
import math
import struct
import tempfile
import unittest
from pathlib import Path
from uuid import uuid4

from archive import store
from morning import analyze,screen_off_power
from pulse_data import export
from night_signals import interval_stats
from wrist_timing import raw_green, optical_minute, clean_segments, timing_quality, compare_green

SENSOR=dict(id=69682,type='com.samsung.sensor.hr_raw',name='Samsung HR Raw Sensor')
def packed(n):
    return struct.unpack('<f',struct.pack('<I',n))[0]

def clip(delta=20):
    # A smooth descending optical front with known alternating periods.
    times=[-500]
    while times[-1]<62000:
        times.append(times[-1]+1000+(delta if len(times)%2 else -delta))
    def wave(t):
        centre=min(times,key=lambda c:abs(t-c))
        return -round(10000*math.tanh((t-centre)/76)-(t-centre)*20)
    return ([(t,wave(t)) for t in range(0,60000,40)],
            [(t,0,0,9.81) for t in range(0,60000,100)],
            [(t,60) for t in range(0,60000,1000)])

class TimingTests(unittest.TestCase):
    def test_packed_local_layout_only(self):
        fields=[packed(2)]+[0]*15
        fields[5]=packed(2**21-345)
        self.assertEqual(raw_green(SENSOR,3,fields),-345)
        self.assertIsNone(raw_green(dict(SENSOR,id=42),3,fields))
        self.assertIsNone(raw_green(SENSOR,0,fields))
        self.assertIsNone(raw_green(SENSOR,3,fields[:-1]))
        fields[0]=packed(1)
        self.assertIsNone(raw_green(SENSOR,3,fields))
        fields[0]=packed(2)
        fields[5]=math.nan
        self.assertIsNone(raw_green(SENSOR,3,fields))

    def test_optical_timing(self):
        for delta in (0,12,20,32):
            estimate,reason=optical_minute(*clip(delta))
            self.assertIsNone(reason)
            self.assertAlmostEqual(estimate[0],delta*2,delta=5)
            self.assertAlmostEqual(estimate[2],delta*2,delta=5)
            self.assertGreaterEqual(estimate[1],56)

    def test_declines(self):
        x,a,p=clip()
        for variants in [(x[:500]+x[501:],a,p), (x,a[:100]+a[112:],p),
                         (x,a,p[:35]+p[40:]), (x,a,[(t,85) for t,_ in p]),
                         ([(t,0) for t,v in x],a,p), (x[:300]+[(12000,None)]+x[301:],a,p),
                         (x,a[:100]+[(10000,1,2,9.81)]+a[101:],p)]:
            self.assertIsNone(optical_minute(*variants)[0])

    def test_runs_never_bridge_or_promote(self):
        ok=[(1000,0)]*32
        invalid=[(950,-1)]*25
        pairs=invalid+ok+[(995,-999)]+ok+invalid
        self.assertEqual(list(clean_segments(pairs)),[[26,32,32000,0],[59,32,32000,0]])
        self.assertIsNone(interval_stats([(0,1,pairs)])[2])
        self.assertEqual(list(clean_segments(ok[:30]+invalid+ok[:30])),[])
        self.assertEqual(list(clean_segments([(700,0)]*40)),[])
        self.assertEqual(list(clean_segments(ok[:20]+[(0,0)]+ok[:20])),[])

    def test_explicit_quality_and_exclusions(self):
        d={'ibi':[(0,1,[(1000,0),(990,-1),(999,-999)]),(1,0,[(850,0)])],
           'opticalTiming':[[0,[25,59,25],None],[60000,[23,60,21],None]]}
        r={'streams':[{'id':91000}],'has_stop':True,'missing_parts':0}
        q,rows=timing_quality(d,r,[(60000,61000)])
        self.assertEqual(rows,[[0,25,59,25]])
        self.assertEqual([q[k] for k in ['total','valid','rejectedFlag','missingFlag','other']],[4,1,1,1,1])
        self.assertFalse(timing_quality(d,dict(r,missing_parts=1),[])[1])
        self.assertFalse(timing_quality(d,dict(r,has_stop=False),[])[1])

    def test_batch_is_not_a_minute(self):
        with tempfile.TemporaryDirectory() as td:
            home=Path(td)
            sid=str(uuid4())
            m=dict(format=1,session=sid,epoch_ms=1800000000000,mode='night',part=0,final=True,
                   sensors=[dict(id=91000,type='samsung.sdk.heart',name='Intervals')])
            pairs=' 980 0 1020 0'*18+' 1000 -1'*24
            text='0 -4 0 59999\n0 0 1 60 60'+pairs+'\n60000000000 -2 0 1\n'
            store(home,gzip.compress((json.dumps(m)+'\n'+text).encode()))
            extras=analyze(home,home/'sessions'/sid,{})['extras']
            self.assertEqual(extras['beatRuns'],[[0,60000,1,36,36000,40,False]])
            self.assertIsNone(extras['beatBatches'][0][5])
            self.assertNotIn('ibi',extras)
            export(home)
            with (home/'exports/wrist_variability.csv').open() as f:
                rows=list(csv.DictReader(f))
            self.assertEqual(len(rows),1)
            self.assertEqual(rows[0]['source'],'sdk_run_within_batch')
            self.assertEqual(rows[0]['first_ordinal_in_batch'],'1')
            self.assertEqual(rows[0]['run_duration_ms'],'36000')
            (home/'awake').mkdir()
            (home/'awake'/(sid+'.json')).write_text('[[12000,13000]]')
            self.assertNotIn('beatRuns',analyze(home,home/'sessions'/sid,{})['extras'])


    def test_power_requires_dark_uninterrupted_window(self):
        samples=[[i*60000,70,200000-i*300,0,0] for i in range(10)]
        ticks=[[i*1000,1] for i in range(541)]
        d=dict(trialTicks=ticks,battery=samples)
        self.assertEqual(screen_off_power(d,[])['ms'],540000)
        self.assertEqual(screen_off_power(d,[])['perHour'],6.29)
        self.assertIsNone(screen_off_power(d,[(220000,302000)]))
        ticks[255][1]=2
        self.assertIsNone(screen_off_power(d,[]))
        ticks[255][1]=1
        for index in (3,4):
            samples[4][index]=1
            self.assertIsNone(screen_off_power(d,[]))
            samples[4][index]=0
        del ticks[248:251]
        self.assertIsNone(screen_off_power(d,[]))

    def test_optical_minute_integration_and_export(self):
        with tempfile.TemporaryDirectory() as td:
            home=Path(td)
            sid=str(uuid4())
            sensors=[SENSOR,dict(id=1,type='accel',name='Accel'),dict(id=21,type='hr',name='Heart')]
            meta=dict(format=1,session=sid,part=0,epoch_ms=1800000000000,mode='night',final=True,sensors=sensors)
            x,a,p=clip()
            rows=[f'{t*1000000} 0 3 {packed(2)} 0 0 0 0 {packed(v+2**21)}'+' 0'*10 for t,v in x]
            rows+=[f'{t*1000000} 1 3 0 0 9.81' for t,*_ in a]
            rows+=[f'{t*1000000} 2 3 60' for t,_ in p]
            rows+=['60000000000 -2 0 1']
            store(home,gzip.compress((json.dumps(meta)+'\n'+'\n'.join(rows)+'\n').encode()))
            extra=analyze(home,home/'sessions'/sid,{})['extras']
            self.assertFalse(extra['timingQuality']['sdk'])
            self.assertNotIn('ibi',extra)
            self.assertAlmostEqual(extra['opticalPrv'][0][1],40,delta=5)
            export(home)
            with (home/'exports/wrist_variability.csv').open() as f:
                self.assertEqual(next(csv.DictReader(f))['source'],'experimental_prv')


    def test_signal_compare_checks_order_delay_and_no_reuse(self):
        raw=[(40*i,i) for i in range(1600)]
        sdk=[(t+60,0,v) for t,v in raw]
        self.assertEqual(compare_green(raw,sdk),dict(matches=1600,total=1600,medianOffsetMs=-60))
        self.assertEqual(compare_green(raw,sdk+sdk)['matches'],1600)
        self.assertEqual(compare_green(raw,[(t+150,0,v) for t,v in raw])['matches'],0)
        self.assertIsNone(compare_green(raw,sdk[:1200]))
        self.assertIsNone(compare_green(raw,[(t,0,42) for t,v in raw]))
