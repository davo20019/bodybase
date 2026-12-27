import os
import json
import tempfile
from pathlib import Path
from unittest import TestCase
from unittest.mock import patch
from phone_receiver import save
import scale_data as scale


def frame(s):
    data=bytes.fromhex(s)
    return (data+bytes([sum(data)%256])).hex()


class BodyTests(TestCase):
    def setUp(self):
        folder=tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root=Path(folder.name)
        self.sample=dict(at=1780000000000,kind='scale-v1',source=scale.SOURCE,kg=80.55,
            frame=frame('100efffe021f7701f901f70000'),encoded=False,battery_pct=86,firmware='V1.0')
        self.profile=dict(age=36,height_cm=180,sex='male',athlete=False)

    def test_raw_to_estimates(self):
        save(self.root,self.sample)
        save(self.root,self.sample)
        self.assertEqual(json.loads(next((self.root/'scale').glob('*.json')).read_bytes()),self.sample)
        self.assertEqual(json.loads(next((self.root/'weight').glob('*.json')).read_bytes()),
            dict(at=self.sample['at'],kind='weight-v1',kg=80.55,source=scale.SOURCE))
        r,=scale.history(self.root)['rows']
        self.assertEqual((r['resistance_1'],r['resistance_2']),(505,503))
        self.assertNotIn('fat_pct',r)
        scale.save_profile(self.root,self.profile)
        if os.name != "nt":
            self.assertEqual((self.root/scale.PROFILE).stat().st_mode & 0o777,0o600)
        row,=scale.history(self.root)['rows']
        self.assertEqual(row['bmi'],24.9)
        self.assertAlmostEqual(row['fat_pct'],18.6,delta=0.2)
        self.assertAlmostEqual(row['fat_kg']+row['lean_kg'],80.55,delta=.01)
        self.assertTrue(all(row[k]>0 for k in ['protein_pct','water_pct','bone_kg','muscle_kg','skeletal_pct','bmr']))
        scale.save_profile(self.root,None)
        self.assertEqual(scale.history(self.root)['rows'],[r])

    def test_unavailable(self):
        scale.save_profile(self.root,self.profile)
        save(self.root,dict(self.sample,frame=frame('100bff1f770100000000')))
        save(self.root,dict(self.sample,at=self.sample['at']+1,encoded=True))
        save(self.root,dict(kind='weight-v1',at=self.sample['at']+2,kg=80.55,source=scale.SOURCE))
        rows=scale.history(self.root)['rows']
        self.assertEqual(len(rows),3)
        for row in rows:
            self.assertIn('bmi',row)
            self.assertNotIn('fat_pct',row)
            self.assertIsNone(row.get('resistance_1'))

    def test_retry_after_interrupted_second_file(self):
        original=scale.store_reading
        def interrupted(folder,data):
            if folder.name=='scale':raise OSError
            original(folder,data)
        with patch('scale_data.store_reading',interrupted),self.assertRaises(OSError):
            save(self.root,self.sample)
        save(self.root,self.sample)
        row,=scale.history(self.root)['rows']
        self.assertEqual(row['resistance_1'],505)

    def test_rejected(self):
        for f in [dict(frame=frame('100bff1f771101fa01f8')),dict(frame='00'*11),dict(frame='00'),
                  dict(kg=82),dict(at=True),dict(age=25),dict(encoded='false'),dict(firmware='<b>'),dict(battery_pct=101)]:
            with self.assertRaises(ValueError):save(self.root,dict(self.sample,**f))
        for change in [dict(age=0),dict(sex='unknown'),dict(height_cm=float('nan')),dict(athlete=1),dict(name='x')]:
            with self.assertRaises(ValueError):scale.save_profile(self.root,dict(self.profile,**change))
        self.assertEqual(list(self.root.iterdir()),[])
