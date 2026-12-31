"""Offline fixtures for the two Mac launchers and dashboard."""
import gzip
import json
import shutil
import subprocess
import tempfile
import unittest
import threading
from urllib.request import urlopen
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

    def test_phone_dashboard_uses_local_instructions(self):
        phone = dashboard.page(self.home, phone=True).decode()
        self.assertIn('data-device="phone"', phone)
        self.assertIn('Save on this phone', phone)
        self.assertIn('your phone is receiving watch data', phone)
        self.assertIn('id="dashboardSection"', phone)
        self.assertNotIn('Save on this Mac', phone)
        mac = dashboard.page(self.home).decode()
        self.assertIn('Save on this Mac', mac)
        self.assertIn('the Mac receiver is running', mac)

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

    def test_index_only_matches_desktop_and_previews_newest_first(self):
        old, new = self.night(6), self.night(0)
        seen = []
        morning.generate(self.home, index_only=True, progress=lambda i, n, row: seen.append((i,n,row and row['id'])))
        self.assertEqual(seen, [(0,2,None), (1,2,new), (2,2,new)])
        self.assertFalse((self.home/'reports/latest.html').exists())
        rows, doc = dashboard.read_night(self.home)
        self.assertEqual([r['id'] for r in rows], [old, new])
        with patch.object(morning,'cached',side_effect=AssertionError("unnecessary rebuild")):
            morning.generate(self.home, index_only=True)
        morning.generate(self.home)
        self.assertEqual((rows,doc),dashboard.read_night(self.home))

    def test_phone_checks_refresh_status_without_reanalysis(self):
        from phone_receiver import save
        sid = self.night(0)
        start = 1800000000000
        def check(kind, count, end):
            save(self.home, dict(kind=kind, start=start, end=start+end, count=count))
        check('oxygen-check', 0, 720000)
        morning.generate(self.home, index_only=True)
        cache = self.home/'reports/.cache'/(sid+'.json')
        before = cache.stat().st_mtime_ns
        with patch.object(morning, 'sound_frames', side_effect=AssertionError('unnecessary scan')):
            for n in (0, 0, 1):
                check('oxygen-check', n, 720000+n)
                check('respiration-check', n, 720000+n)
                morning.generate(self.home, index_only=True)
                _, data = dashboard.read_night(self.home)
                self.assertEqual(data['check']['count'], n)
                self.assertEqual(data['extras']['breathChecks'], [[720000+n, n]])
        self.assertEqual(cache.stat().st_mtime_ns, before)

    def test_only_changed_recording_rebuilt(self):
        from phone_receiver import save
        old, current = self.night(1), self.night(0)
        start = 1800000000000
        morning.generate(self.home, index_only=True)
        def update(records, end=900000):
            save(self.home, dict(kind='hrv', start=start, end=start+end, records=records))
            morning.generate(self.home, index_only=True)
        with patch.object(morning, 'analyze', wraps=morning.analyze) as analyze:
            update([[start, 35]])
            self.assertEqual([c.args[1].name for c in analyze.call_args_list], [current])
            analyze.reset_mock()
            update([[start, 35]])
            update([[start, 35], [start+910000, 44]], 920000)
            analyze.assert_not_called()
            update([[start, 36]], 930000)
            self.assertEqual([c.args[1].name for c in analyze.call_args_list], [current])
            self.assertEqual(dashboard.read_night(self.home)[1]['extras']['hrv'], [[0, 36]])
            analyze.reset_mock()
            morning.set_awake(self.home, dict(id=old, awake=[[0, 1000]]))
            morning.generate(self.home, index_only=True)
            self.assertEqual([c.args[1].name for c in analyze.call_args_list], [old])

    def test_saved_overview_does_not_wait_for_refresh_or_read_timeline(self):
        self.night(0)
        morning.generate(self.home, index_only=True)
        with patch.object(dashboard, 'read_night', side_effect=AssertionError('unexpected timeline read')):
            html = dashboard.page(self.home, phone=True, deferred=True).decode()
            preview = json.JSONDecoder().raw_decode(html.split('let night=',1)[1])[0]
            self.assertTrue(preview['overviewOnly'])
            self.assertIn('base', preview)
            self.assertNotIn('minutes', preview)
            self.assertNotIn('extras', preview)

    def test_dashboard_starts_without_reverse_dns(self):
        import review
        with patch('socket.getfqdn', side_effect=AssertionError('Unexpected reverse lookup')):
            server, url = review.server(self.home)
        with server:
            self.assertEqual(server.server_name, '127.0.0.1')
            self.assertEqual(server.server_port, server.socket.getsockname()[1])
            self.assertTrue(url.startswith(f'http://127.0.0.1:{server.server_port}/'))

    def test_phone_menu_and_other_sections_while_nights_are_busy(self):
        import review
        self.night(0)
        entered, release = threading.Event(), threading.Event()
        def slow(*args, **kwargs):
            entered.set()
            if not release.wait(8):
                raise TimeoutError
            morning.generate(*args, **kwargs)
        job = dashboard.PhoneRefresh(self.home)
        server, url = review.server(self.home, phone=True, refresh=job)
        def get(path):
            with urlopen(url+path,timeout=3) as response:
                return response.read()
        with server, patch.object(dashboard,'generate',side_effect=slow) as build:
            thread = threading.Thread(target=server.serve_forever, args=(.02,), daemon=True)
            thread.start()
            try:
                self.assertIn(b'let preparing=true',get(''))
                self.assertTrue(entered.wait(2))
                self.assertEqual(json.loads(get('night-progress'))['state'],'loading')
                self.assertEqual(json.loads(get('meal-data'))['meals'],[])
                get('')
                self.assertEqual(build.call_count,1)
                release.set()
                job.thread.join(4)
                self.assertEqual(json.loads(get('night-progress'))['state'],'ready')
                self.assertEqual(len(json.loads(get('night-report'))['nights']),1)
                self.assertIn('training',json.loads(get('trend-metrics')))
            finally:
                release.set()
                server.shutdown()
                thread.join()

    def test_final_batch_during_refresh_queues_one_more_pass(self):
        job = dashboard.PhoneRefresh(self.home)
        entered, release = threading.Event(), threading.Event()
        def slow(*args, **kwargs):
            morning.generate(*args, **kwargs)
            entered.set()
            if not release.wait(5):
                raise TimeoutError
        with patch.object(dashboard, 'generate', side_effect=slow) as build:
            thread = job.start()
            try:
                self.assertTrue(entered.wait(2))
                sid = self.night(0)
                for _ in range(2):
                    self.assertIs(job.start(changed=True), thread)
                self.assertIs(job.start(), thread)
                self.assertEqual(build.call_count, 1)
            finally:
                release.set()
                thread.join(5)
            self.assertEqual(job.status, {'state':'ready'})
            self.assertEqual(build.call_count, 2)
            self.assertEqual(dashboard.history_index(self.home)[0]['id'], sid)

    def test_failed_refresh_can_retry(self):
        job = dashboard.PhoneRefresh(self.home)
        with patch.object(dashboard,'generate',side_effect=OSError):
            job.start().join(3)
        self.assertEqual(job.status,{'state':'failed'})
        job.start().join(3)
        self.assertEqual(job.status,{'state':'ready'})

    def test_phone_recordings_do_not_block_journal(self):
        import review
        entered, release = threading.Event(), threading.Event()
        def slow(home, progress):
            progress(1,3)
            entered.set()
            release.wait(5)
            return {'sessions':[]}
        library = review.PhoneLibrary(self.home)
        with patch.object(review,'library_data',side_effect=slow) as read:
            try:
                library.poll()
                self.assertTrue(entered.wait(2))
                self.assertEqual(library.poll(),dict(loading=True,done=1,total=3))
                self.assertEqual(read.call_count,1)
                release.set()
                library.worker.join(3)
                self.assertEqual(library.poll(),dict(sessions=[]))
            finally:
                release.set()
                library.close()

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

    def test_phone_week_keeps_gaps_and_compares_like_durations(self):
        chrome = shutil.which('google-chrome') or shutil.which('chromium') or '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
        if not Path(chrome).is_file():
            self.skipTest('Requires Chrome or Chromium')
        self.night(3)  # Recorded, with no sleep summary.
        self.night(1)
        latest = self.night(0)
        observations = self.home/'observations'
        observations.mkdir(exist_ok=True)
        (observations/(latest+'.json')).write_text(json.dumps(dict(minutes=8, intervals=[])))
        morning.generate(self.home, index_only=True)
        page = self.home/'overview.html'
        page.write_bytes(dashboard.page(self.home, phone=True) + b"""
<script>
const days = document.querySelectorAll('#weekPlot button')
const results = Array.from(days, (day, index) => {
  day.click()
  return [document.getElementById('weekRows').rows[index].cells[1].textContent,
          !document.getElementById('openNight').hidden]
})
document.documentElement.textContent = JSON.stringify(results)
</script>""")
        html = subprocess.check_output([chrome, '--headless', '--no-first-run',
            '--disable-background-networking', '--disable-gpu', '--user-data-dir='+str(self.home/'browser'),
            '--dump-dom', page.as_uri()], timeout=45, text=True, encoding="utf-8")
        result = json.loads(html.split('<html lang="en">',1)[1].split('</html>',1)[0])
        self.assertEqual(len(result), 7)
        self.assertEqual(result[-4:], [['No sleep data', True], ['No recording', False],
                                       ['No sleep data', True], ['8m 0s', False]])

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
