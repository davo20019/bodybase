from datetime import datetime
import unittest, tempfile, uuid
from pathlib import Path
from phone_receiver import save
from night_bridge import ticket
from sound_data import merge
from review import save_note
from pulse_data import nights

class NightTests(unittest.TestCase):
    def test_morning_hint(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            (root/'watch.token').write_text('a'*64)
            action='wake/'+'e'*32
            signed=ticket(root,action,1800000000000)
            self.assertTrue(signed.startswith(f'workoutpulse://night-v1/{action}/1800000000000/'.encode()))
            self.assertNotEqual(signed,ticket(root,action,1800000000001))
            for invalid in ('wake',action+'/extra',action+'\n','wake/short','other/'+'e'*32):
                with self.assertRaises(ValueError):ticket(root,invalid)

    def test_overlap_midnight_retry_and_missing(self):
        when='2026-12-25T23:59:29-05:00'
        t=int(datetime.fromisoformat(when).timestamp()*1000)
        doc=dict(id=str(uuid.uuid4()),part=0,frames=[
            [t-1000,9000,0,0],[t,6000,0,0],[t+975,0,10000,0],
            [t+60000],[t+120000,0,0,0],[t+180000,10000,0,0]])
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            save(root,doc)
            save(root,doc)
            with self.assertRaises(ValueError):save(root,{**doc,'frames':[[t+500]]})
            r=dict(mode='night',start_utc=when,duration_s=180,minutes=[dict(minute=i)for i in range(3)])
            rows=merge(root,[r])[0]['minutes']
            self.assertEqual([x['sound_windows'] for x in rows],[2,0,1])
            self.assertEqual([x['sound_unavailable'] for x in rows],[0,1,0])
            for k in ['snore_s','cough_s']:
                self.assertEqual([x[k] for x in rows],[.97,None,0])
    def test_reject_audio_or_invalid_scores(self):
        with tempfile.TemporaryDirectory() as folder:
            doc=dict(id=str(uuid.uuid4()),part=0,frames=[[1800000000000,1,0,0]])
            for bad in [dict(audio='junk'),dict(frames=[[1800000000000,10001,0,0]]),dict(id='../test')]:
                with self.assertRaises(ValueError):save(Path(folder),{**doc,**bad})
    def test_blank_note(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder)
            save_note(root,dict(wake_date='2026-12-26',cpap='Unknown'))
            self.assertEqual(nights(root)[0]['machine_ahi'],'')
