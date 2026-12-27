"""Offline fixtures for the two Mac launchers and dashboard."""
import gzip
import json
import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch

import archive
import dashboard
import morning


class DashboardTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)

    def night(self, offset):
        sid = str(uuid.uuid4())
        for n in range(11):
            meta = dict(format=1, session=sid, mode='night', part=n, final=n==10,
                        epoch_ms=1800000000000-offset*86400000,
                        sensors=[dict(id=21, name='HR', type='hr')])
            body = f'{n*60*10**9} 0 3 65\n'
            if n==10:
                body += '660000000000 -2 0 1\n'
            archive.store(self.home, gzip.compress((json.dumps(meta)+'\n'+body).encode()))
        return sid

    def test_no_files(self):
        html = dashboard.page(self.home)
        self.assertIn(b'const night=null',html)
        self.assertIn(b'const nights=[]',html)
        self.assertNotIn(b'@@',html)
        with patch('subprocess.run') as run:
            state = dashboard.receiver_status(self.home)
            run.assert_not_called()
        self.assertTrue(all(v is None for v in state.values()))

    def test_late_cpap_aligned_to_cached_night(self):
        import cpap
        self.night(0)
        base = 1800000000000
        def data():
            page = dashboard.page(self.home).decode()
            return json.JSONDecoder().raw_decode(page.split('const night=',1)[1])[0]['cpap']
        self.assertFalse(data())
        t = base + 61000
        cpap.store(self.home, dict(kind='cpap-v1', at=t, test=False, blocks=[
            dict(received_ms=t, device_ms=t+432000, interval_ms=200, _RR2=[19]*5)]))
        self.assertEqual(data(), {'_RR2': [[60000,120000,19]]})

    def test_previous_night(self):
        older = self.night(2)
        latest = self.night(0)
        page = dashboard.page(self.home)
        self.assertIn(('const night={"watchSummary":null,"id":"'+latest+'"').encode(),page)
        index = json.loads((self.home/'reports/.dashboard.json').read_bytes())
        self.assertEqual([r['id'] for r in index], [older,latest])
        self.assertNotIn('minutes',index[0])
        self.assertIsNone(index[0]['oxygen'])
        night = dashboard.page(self.home,index[0]['date']).decode()
        chosen = json.JSONDecoder().raw_decode(night.split('const night=',1)[1])[0]
        self.assertEqual(chosen['id'],older)
        self.assertIn('id="player"',night)
        self.assertIn('id="entry"',night)
        self.assertNotIn('/*desktop-init*/',night)
        with self.assertRaises(StopIteration):
            dashboard.page(self.home,'2020-01-01')

    def test_template_escaping(self):
        self.assertNotIn('<',dashboard.safe_json({'x':'</script><script>'}))

    def test_baseline_is_read_only(self):
        data = dict(date='2026-02-04',hr=61,coverage=100,rate=None,battery=None)
        history = [dict(data,date=f'2026-02-0{n}',baselineEligible=True,hr=60+n)
                   for n in range(1,6)]
        result = morning.with_baseline(data,history)
        self.assertEqual(result['prior'],3)
        self.assertEqual(result['reference'],62)
        self.assertNotIn('prior',data)
