from pathlib import Path
import gzip,json,tempfile,unittest,uuid
from archive import store
from phone_receiver import save
from oxygen_data import SOURCE
from morning import analyze,generate,battery,episodes,set_awake,sound_frames

class MorningTests(unittest.TestCase):
    def setUp(self):
        root=tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.home=Path(root.name)
        self.t=1800000000000
        self.sid=str(uuid.uuid4())
        self.folder=self.home/'sessions'/self.sid
        for n in range(11):
            meta=dict(format=1,session=self.sid,mode='night',part=n,final=n==10,epoch_ms=self.t,
                 sensors=[dict(id=21,name='HR',type='hr'),dict(id=34,name='Wrist',type='contact')])
            text=''.join(f'{(n*60+j)*10**9} 0 3 65\n' for j in range(60))
            if not n:text+='0 -3 0 90 150000 0 0\n2000000000 1 3 0\n10000000000 1 3 1\n'
            if n==10:text+='660000000000 -3 0 88 145000 0 0\n660000000000 -2 0 1\n'
            store(self.home,gzip.compress((json.dumps(meta)+'\n'+text).encode()))
        save(self.home,dict(id=str(uuid.uuid4()),part=0,frames=[[self.t+i,9600,0,0] for i in [50000,50975,120000]]))
    def checkdoc(self,**changes):
        return dict(dict(kind='oxygen-check',start=self.t,end=self.t+720000,count=0),**changes)
    def test_coverage(self):
        save(self.home,self.checkdoc())
        set_awake(self.home,dict(id=self.sid,awake=[[119000,125000]]))
        d=analyze(self.home,self.folder,sound_frames(self.home))
        self.assertEqual(d['contact'],[[2000,10000]])
        self.assertEqual(d['snore'],1.95)
        self.assertEqual(d['check']['count'],0)
        self.assertEqual([d['check'][k] for k in ('start','end')],[self.t,self.t+720000])
        self.assertEqual(d['oxygen'],[])
        self.assertEqual(d['episodes'][0]['mid'],65)
        self.assertIsNone(d['battery'])
        with self.assertRaises(ValueError):set_awake(self.home,dict(id=self.sid,awake=[[-1,201]]))
    def test_interrupted_night_closes_without_extending_or_scoring_it(self):
        from archive import decode
        from pulse_insights.reports import insights
        from bodyreadout.watch import _summarize
        # Make this long and dense enough to qualify for the baseline if complete.
        path=self.folder/'0000010.gz'
        meta,_=decode(path.read_bytes())
        meta['final']=False
        end=7500*10**9
        text=''.join(f'{j*10**9} 0 3 72\n' for j in range(600,7501))
        path.write_bytes(gzip.compress((json.dumps(meta)+'\n'+text).encode()))
        self.assertFalse(_summarize(self.folder)['finished'])
        meta.update(part=11,final=True,interrupted=True)
        marker=gzip.compress((json.dumps(meta)+f'\n{end} -2 0 1\n').encode())
        store(self.home,marker)
        store(self.home,marker)  # receipt lost
        session=_summarize(self.folder)
        self.assertTrue(session['finished'] and session['interrupted'])
        self.assertEqual(session['missing_parts'],0)
        for phone in (True,False):
            generate(self.home,index_only=phone)
            index=json.loads((self.home/'reports/.dashboard.json').read_text())[0]
            self.assertEqual(index['span'],7500000)
            night=insights(self.home)['nights'][0]
            self.assertTrue(night['final'] and night['interrupted'])
            self.assertFalse(night['baselineEligible'])
            self.assertEqual(night['metrics'],{})
            self.assertIsNone(night['recovery']['score'])
        meta.pop('interrupted')
        (self.folder/'0000011.gz').write_bytes(gzip.compress((json.dumps(meta)+f'\n{end} -2 0 1\n').encode()))
        clean=analyze(self.home,self.folder,sound_frames(self.home))
        self.assertTrue(clean['baselineEligible'])
        self.assertFalse(clean['interrupted'])

    def test_late_data(self):
        generate(self.home)
        path=self.home/'reports/latest.html'
        old=path.read_text()
        save(self.home,dict(kind='oxygen-v1',start=self.t,end=self.t+720000,source=SOURCE,records=[[self.t+50500,96],[self.t+699000,97]]))
        save(self.home,dict(kind='hrv',start=self.t,end=self.t+720000,records=[[self.t+800,36]]))
        save(self.home,dict(kind='stage',start=self.t,end=self.t+720000,records=[[self.t+800,'deep',self.t+25000]]))
        generate(self.home)
        self.assertNotEqual(old,path.read_text())
        d=json.JSONDecoder().raw_decode(path.read_text().split('const d=',1)[1])[0]
        self.assertEqual(d['oxygen'],[[50500,96]])
        self.assertEqual(d['episodes'][0]['oxygen'],96)
        self.assertEqual(d['extras']['hrv'],[[800,36]])
        self.assertEqual(d['extras']['stage'],[[800,'deep',25000]])
    def test_sleep_average_never_fills_a_gap(self):
        from pulse_data import collect
        folder=self.home/'observations'
        folder.mkdir()
        doc=dict(oxygenAveragePct=96,minutes=11,intervals=[[0,660000]])
        (folder/(self.sid+'.json')).write_text(json.dumps(doc))
        generate(self.home)
        page=self.home/'reports/latest.html'
        def read():
            return json.JSONDecoder().raw_decode(page.read_text().split('const d=',1)[1])[0]
        d=read()
        self.assertEqual(d['watchSummary'],doc)
        self.assertEqual(collect(self.home)[0]['watchSummary'],doc)
        self.assertFalse(d['oxygen'])
        self.assertTrue(all(row[2] is None for row in d['minutes']))
        self.assertTrue(all(e['oxygen'] is None for e in d['episodes']))
        save(self.home,dict(kind='oxygen-v1',start=self.t,end=self.t+720000,
            source=SOURCE,records=[[self.t+50500,97]]))
        generate(self.home)
        d=read()
        self.assertEqual(d['watchSummary'],doc)
        self.assertEqual(d['oxygen'],[[50500,97]])
        self.assertEqual(d['episodes'][0]['oxygen'],97)
        self.assertIsNone(d['episodes'][1]['oxygen'])
    def test_reject_bad_status(self):
        for changes in [dict(count=-10),dict(count=True),dict(kind='audio'),dict(audio='x'),dict(end=0)]:
            with self.assertRaises(ValueError):save(self.home,self.checkdoc(**changes))
    def test_battery(self):
        self.assertEqual(battery([[0,80,0,0,0],[7200000,66,0,0,1]]),[80,66,7.0])
        self.assertIsNone(battery([[0,80,0,0,0],[7200000,66,0,1,0]]))
    def test_interval_overlap_and_gaps(self):
        # A missing span starts at the final frame timestamp. Keep adjacent hits together.
        doc=dict(kind="oxygen-series-v1",start=self.t,end=self.t+720000,
                 records=[[self.t+40000,self.t+50000,80,None,None],
                          [self.t+50000,self.t+51000,95,91,97],
                          [self.t+51000,self.t+52000,97,None,None]])
        save(self.home,doc)
        d=analyze(self.home,self.folder,sound_frames(self.home))
        self.assertEqual([e["n"] for e in d["episodes"]],[2,1])
        self.assertEqual([e["oxygen"] for e in d["episodes"]],[96,None])
        self.assertEqual(d["series"][1],[50000,51000,95,91,97])
    def test_interval_overlap_and_gaps(self):
        # A missing span starts at the final frame timestamp. Keep adjacent hits together.
        doc=dict(kind="oxygen-series-v1",start=self.t,end=self.t+720000,
                 records=[[self.t+40000,self.t+50000,80,None,None],
                          [self.t+50000,self.t+51000,95,91,97],
                          [self.t+51000,self.t+52000,97,None,None]])
        save(self.home,doc)
        d=analyze(self.home,self.folder,sound_frames(self.home))
        self.assertEqual([e["n"] for e in d["episodes"]],[2,1])
        self.assertEqual([e["oxygen"] for e in d["episodes"]],[96,None])
        self.assertEqual(d["series"][1],[50000,51000,95,91,97])
    def test_episode_breaks(self):
        e=episodes([0,975,5000,20000],[],[],[[1000,3000]])
        self.assertEqual(len(e),3)
        self.assertIsNone(e[0]['mid'])
