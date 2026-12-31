import csv
from datetime import datetime,timezone
from pathlib import Path
import tempfile,unittest
from oxygen_data import merge_oxygen,point_rows,SOURCE
from pulse_data import export
from phone_receiver import save

class OxygenTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home=Path(temp.name)
        self.start=int(datetime.fromisoformat("2026-12-24T23:59:30-05:00").timestamp()*1000)
        self.doc=dict(kind='oxygen-v1',source=SOURCE,start=self.start-1000,end=self.start+181000,
            records=[[self.start-1,90],[self.start,94.5],[self.start+600,97.5],
                     [self.start+120201,93],[self.start+180000,100]])
    def test_midnight_join_and_export(self):
        save(self.home,self.doc)
        save(self.home,self.doc)
        self.assertEqual(len(point_rows(self.home)),5)
        s=dict(mode='night',minutes=[dict(minute=k)for k in range(3)],duration_s=180,
               start_utc=datetime.fromtimestamp(self.start/1000,timezone.utc).isoformat())
        merge_oxygen(self.home,[s])
        self.assertEqual(len(s['oxygen']),3)
        self.assertEqual([m['oxygen_count']for m in s['minutes']],[2,0,1])
        self.assertEqual([m['spo2_pct'] for m in s['minutes']],[96,None,93])
        export(self.home)
        with (self.home/'exports/oxygen.csv').open() as f:
            rows=list(csv.DictReader(f))
            self.assertEqual(len(rows),5)
            self.assertEqual(int(rows[3]['epoch_ms']),self.start+120201)
    def test_updates_and_rejections(self):
        save(self.home,self.doc)
        for change in [dict(records=[]),dict(records=[[self.start,101]]),dict(start=0),
                       dict(records=[[self.start,False]]),dict(records=[[self.start,float('nan')]]),
                       dict(source='other.app'),dict(records=[[self.start-2000,94]]),
                       dict(end=self.start+180500),dict(records=list(reversed(self.doc['records'])))]:
            with self.assertRaises(ValueError):save(self.home,{**self.doc,**change})
        self.assertEqual(len(point_rows(self.home)),5)
        save(self.home,{**self.doc,'records':[[self.start,91],[self.start,92]]})
        self.assertEqual(len(point_rows(self.home)),2)

    def test_direct_oxygen(self):
        import json
        from oxygen_data import store_spot
        def submit(value,status='complete'):
            store_spot(self.home,json.dumps(dict(at=self.start,pct=value,status=status)).encode())
        for value in (0,-1,105,True,None):
            with self.assertRaises(ValueError):submit(value)
        with self.assertRaises(ValueError):submit(97,'incomplete')
        submit(97)
        submit(97)
        with self.assertRaises(ValueError):submit(93)
        save(self.home,self.doc)
        self.assertIn((self.start,97),point_rows(self.home))
        export(self.home)
        with (self.home/'exports/oxygen.csv').open() as f:
            rows=list(csv.DictReader(f))
        self.assertEqual(len([r for r in rows if 'SDK' in r['source']]),1)

    def test_lone_sleep_start_held_out_until_series_arrives(self):
        a=self.start
        save(self.home,dict(kind='stage',start=a,end=a+1800000,records=[
            [a,'light',a+600000],[a+600000,'deep',a+1200000]]))
        doc=dict(self.doc,start=a,end=a+1800000,records=[[a,94]])
        save(self.home,doc)
        s=dict(mode='night',minutes=[dict(minute=0)],duration_s=1200,
               start_utc=datetime.fromtimestamp(a/1000,timezone.utc).isoformat())
        merge_oxygen(self.home,[s])
        self.assertEqual(s['oxygen_markers'],[(a,94)])
        self.assertEqual(s['oxygen'],[])
        self.assertIsNone(s['minutes'][0]['spo2_pct'])
        export(self.home)
        with (self.home/'exports/oxygen.csv').open() as f:
            self.assertEqual(next(csv.DictReader(f))['interpretation'],'possible sleep summary')
        save(self.home,dict(doc,records=[[a,94],[a+20000,96]]))
        merge_oxygen(self.home,[s])
        self.assertEqual(s['oxygen_markers'],[])
        self.assertEqual(s['minutes'][0]['spo2_pct'],95)

class ReportConsistencyTests(unittest.TestCase):
    def test_phone_index_and_night_query_agree(self):
        import gzip
        import json
        import uuid
        from archive import store
        from bodyreadout import night
        from morning import generate
        from pulse_insights.reports import insights
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            t=1800000000000
            sid=str(uuid.uuid4())
            for n in range(11):
                head=dict(format=1,session=sid,mode='night',epoch_ms=t,part=n,final=n==10,
                          sensors=[dict(id=21,name='HR',type='hr')])
                lines=[f"{(60*n+i)*10**9} 0 3 68" for i in range(60)]
                if n==10:lines.append("660000000000 -2 0 1")
                store(root,gzip.compress(('\n'.join([json.dumps(head),*lines])+'\n').encode()))
            save(root,dict(kind='stage',start=t,end=t+660000,records=[[t,'light',t+660000]]))
            save(root,dict(kind='oxygen-v1',start=t,end=t+660000,source=SOURCE,records=[[t,95]]))
            generate(root,index_only=True)
            save(root,dict(kind='oxygen-series-v1',start=t,end=t+660000,records=[[t,t+600000,97,91,99]]))
            generate(root,index_only=True)
            index=insights(root)['nights'][0]
            detail=night._analyze(sid,root/'sessions')
            assert index['oxygen_summary']==detail['oxygen_summary']
            assert index['oxygen'] is None and index['oxygen_summary']['intervals']['covered_min']==10
            assert index['oxygen_summary']['individual']['possible_summary_count']==1
            assert 'oxygen_drops' not in detail
