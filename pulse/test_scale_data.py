import os
import json
import tempfile
from datetime import date, datetime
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
        self.profile=dict(date_of_birth='1990-03-14',height_cm=180,sex='male',athlete=False)

    def test_birthday_at_local_midnight(self):
        scale.save_profile(self.root,self.profile)
        self.assertEqual(scale.load_profile(self.root),self.profile)
        midnight=int(datetime(2026,3,14).timestamp()*1000)
        for at in (midnight-1,midnight):
            save(self.root,dict(self.sample,at=at))
        with patch.object(scale,'calculate_body_fat',wraps=scale.calculate_body_fat) as formula:
            before,after=scale.history(self.root)['rows']
        self.assertCountEqual([call.args[2] for call in formula.call_args_list],[35,36])
        self.assertEqual((before['fat_pct'],after['fat_pct']),(18.5,18.6))
        self.assertEqual(after['bmi'],before['bmi'])

    def test_leap_day(self):
        birth=date(2000,2,29)
        self.assertEqual(scale.age_on(birth,date(2024,2,29)),24)
        self.assertEqual(scale.age_on(birth,date(2025,2,28)),24)
        self.assertEqual(scale.age_on(birth,date(2025,3,1)),25)

    def test_legacy_profile_until_owner_enters_date(self):
        legacy=dict(self.profile,age=36,as_of='2026-05-28')
        del legacy['date_of_birth']
        target=self.root/scale.PROFILE
        target.write_text(json.dumps(legacy))
        save(self.root,self.sample)
        history=scale.history(self.root)
        self.assertEqual(history['profile'],legacy)
        self.assertIn('fat_pct',history['rows'][0])
        with self.assertRaises(ValueError):scale.save_profile(self.root,legacy)
        self.assertEqual(json.loads(target.read_text()),legacy)
        scale.save_profile(self.root,self.profile)
        self.assertEqual(json.loads(target.read_text()),self.profile)

    def test_dates_and_age_limits(self):
        with patch.object(scale,'date',wraps=date) as clock:
            clock.today.return_value=date(2026,4,15)
            for dob in ('1905-04-16','2008-04-15'):
                scale.save_profile(self.root,dict(self.profile,date_of_birth=dob))
            for dob in ('1905-04-15','2008-04-16','2030-01-01','1997-02-29','19970510','',None,42):
                with self.subTest(dob=dob),self.assertRaises(ValueError):
                    scale.save_profile(self.root,dict(self.profile,date_of_birth=dob))
            self.assertEqual(scale.load_profile(self.root)['date_of_birth'],'2008-04-15')
            save(self.root,dict(self.sample,at=int(datetime(2026,4,14).timestamp()*1000)))
            row,=scale.history(self.root)['rows']
            self.assertIn('bmi',row)
            self.assertNotIn('fat_pct',row)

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
