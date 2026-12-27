"""Private receiver, review and time alignment using generated inputs only."""
import os
import base64
import concurrent.futures
import io
import json
import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

from PIL import Image
from pulse_insights import meal_store as queue
from phone_receiver import save
from pulse_insights.meals import history, match, MINUTE


class MealTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home = Path(tmp.name)
        b = io.BytesIO()
        Image.new('RGB',(160,160),'orange').save(b,format='JPEG',comment=b'strip me')
        self.at = 1650000000000
        self.doc = dict(kind='meal-v1',id=str(uuid.uuid4()),at=self.at, note='private test note',
                        jpeg=base64.b64encode(b.getvalue()).decode())
        self.dest = self.home/'meals'/self.doc['id']
        self.food = dict(food='Vegetables',ingredients=['Peas'],portion='one cup',confidence='low',kcal=111,
                         carbs_g=15,fat_g=4,protein_g=3,fiber_g=None)

    def test_atomic_idempotent(self):
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            list(pool.map(lambda _:save(self.home,self.doc),range(10)))
        self.assertEqual(list(self.dest.parent.iterdir()), [self.dest])
        for p in self.dest.iterdir():
            if os.name != "nt":
                self.assertEqual(p.stat().st_mode & 0o777, 0o600)
        self.assertNotIn(b'strip me',(self.dest/'photo.jpg').read_bytes())
        with self.assertRaises(ValueError):
            save(self.home,dict(self.doc,note='changed'))
        self.assertEqual(history(self.home,private=True)['meals'][0]['note'],self.doc['note'])

    def test_reject(self):
        for bad in [dict(at=True),dict(extra='x'),dict(note='x'*401),dict(id='../glucose'),
                    dict(jpeg='AA=='),dict(jpeg='**'),dict(at=4000000000000)]:
            with self.assertRaises(ValueError):
                save(self.home,dict(self.doc,**bad))
        self.assertFalse(self.dest.exists())
        for bad in [dict(kcal=True),dict(food=''),dict(fiber_g=-1),dict(confidence='yes'),dict(code='alert()'),dict(ingredients=[4])]:
            with self.assertRaises(ValueError):
                queue.validated(dict(self.food,**bad))

    def test_failed_legacy_job_can_be_claimed_and_reviewed(self):
        save(self.home,self.doc)
        queue.write(self.dest/'failed.json',{})
        key=self.doc['id']
        self.assertEqual(queue.pending(self.home),[dict(meal_id=key,at=self.at)])
        claim=queue.claim(self.home,key)
        self.assertEqual(queue.pending(self.home),[])
        self.assertEqual(history(self.home)['meals'][0]['status'],'claimed')
        queue.complete(self.home,key,claim['token'],'test agent','test model',self.food)
        self.assertEqual(history(self.home,private=True)['meals'][0]['provenance']['agent'],'test agent')
        queue.review(self.home,dict(id=key,nutrition=dict(self.food,food='Peas')))
        info=history(self.home)
        self.assertEqual(info['meals'][0]['nutrition']['food'],'Peas')
        self.assertEqual(queue.pending(self.home),[])
        for hidden in (self.doc['note'],key,'jpeg','photo.jpg',claim['token']):
            self.assertNotIn(hidden,json.dumps(info))

    def test_racing_claims_recovery_and_override(self):
        save(self.home,self.doc)
        key=self.doc['id']
        def attempt(_):
            try:
                return queue.claim(self.home,key)
            except queue.Conflict:
                return None
        with concurrent.futures.ThreadPoolExecutor(4) as pool:
            winners=list(filter(None,pool.map(attempt,range(10))))
        self.assertEqual(len(winners),1)
        old=winners[0]['token']
        with patch.object(queue.time,'time',return_value=winners[0]['expires_at']/1000+1):
            self.assertEqual(len(queue.pending(self.home)),1)
            token=queue.claim(self.home,key)['token']
        with self.assertRaises(queue.Conflict):
            queue.photo(self.home,key,old)
        queue.review(self.home,dict(id=key,nutrition=self.food))
        with self.assertRaises(queue.Conflict):
            queue.complete(self.home,key,token,'test','model',self.food)
        self.assertFalse((self.dest/'analysis.json').exists())

    def test_media_access_and_legacy_result(self):
        save(self.home,self.doc)
        key=self.doc['id']
        with self.assertRaises(queue.Conflict):
            queue.photo(self.home,key,'no token')
        with self.assertRaises(ValueError):
            queue.claim(self.home,'../glucose')
        token=queue.claim(self.home,key)['token']
        queue.release(self.home,key,token)
        queue.write(self.dest/'estimate.json',self.food)
        self.assertEqual(queue.pending(self.home),[])
        self.assertEqual(history(self.home)['meals'][0]['status'],'estimated')
        with self.assertRaises(queue.Conflict):
            queue.claim(self.home,key)

    def put(self, minutes, when, value):
        save(self.home,dict(kind='glucose-v1',at=self.at+minutes*MINUTE,mg_dl=value,
                            when=when,source='Accu-Chek Guide'))

    def test_late_and_tagged(self):
        save(self.home,self.doc)
        self.put(-2,'fasting',75)
        self.put(-3,None,78)
        self.put(120,'bedtime',90)
        self.put(136,'after_meal',143)
        row=history(self.home)['meals'][0]
        self.assertTrue(row['before']['time_only'])
        self.assertIsNone(row['delta_mg_dl'])
        self.put(-30,'before_meal',88)
        self.put(105,'after_meal',117)
        self.assertEqual(history(self.home)['meals'][0]['delta_mg_dl'],29)
        self.put(119,'after_meal',109)
        self.assertEqual(history(self.home)['meals'][0]['delta_mg_dl'],21)

    def test_intervening_meal(self):
        rows=match([dict(at=self.at),dict(at=self.at+120*MINUTE)],
                   [dict(at=self.at+115*MINUTE,mg_dl=132,when=None)])
        self.assertIsNone(rows[1]['after'])
        self.assertIsNone(rows[0]['before'])
        rows=match([dict(at=self.at),dict(at=self.at+120*MINUTE)],
                   [dict(at=self.at+115*MINUTE,mg_dl=132,when='before_meal')])
        self.assertEqual(rows[0]['before']['minutes'],-5)
        self.assertIsNone(rows[1]['after'])
