"""Compose the private desktop view from the same template as offline reports."""
import json
from pathlib import Path
import re
import subprocess
import sys
import threading
from uuid import UUID

from morning import generate, with_baseline, with_checks, TEMPLATE
from pulse_data import HOME
from pulse_insights import air_summary, trends
from pulse_insights.workouts import default_db, workouts

HERE = Path(__file__).parent


def receiver_status(home):
    def running(name):
        if home != HOME or sys.platform != 'darwin':
            return None
        try:
            check = subprocess.run(['/bin/launchctl', 'list', 'io.github.davo20019.bodyreadout.' + name],
                                   timeout=1, capture_output=True, text=True)
            if check.returncode:
                return None
            return bool(re.search(r'"PID"\s*=\s*\d+', check.stdout))
        except (OSError, subprocess.TimeoutExpired):
            return None

    def latest(pattern):
        last = None
        for path in home.glob(pattern):
            try:
                last = max(last or 0, path.stat().st_mtime_ns // 1000000)
            except FileNotFoundError:
                continue
        return last

    return dict(watch=running('overnight'), pixel=running('nightaudio'),
                batch=latest('sessions/*/*.gz'), health=latest('health/*.json'),
                sound=latest('sound/*/*.json'), audio=latest('audio/*/*.enc'))


def safe_json(data):
    return json.dumps(data, allow_nan=False, separators=(',', ':')).replace('<', r'\u003c')


def history_index(home):
    index = home / 'reports' / '.dashboard.json'
    if not index.exists():
        return []
    try:
        rows = json.loads(index.read_bytes())
        if isinstance(rows, list) and all(isinstance(r, dict) and 'id' in r for r in rows):
            return rows
    except ValueError:
        pass
    return []


class PhoneRefresh:
    """One background refresh shared by watch receipts, the viewer and maintenance."""
    def __init__(self, home):
        self.home = home
        self.lock = threading.Lock()
        self.thread = None
        self.pending = False
        self.status = {'state': 'idle'}

    def running(self):
        return self.thread is not None and self.thread.is_alive()

    def start(self, *, changed=False):
        with self.lock:
            if self.running() and self.status['state'] == 'loading':
                # A live pass may already have read the previous last batch.
                self.pending |= changed
            else:
                self.status = {'state': 'loading'}
                self.thread = threading.Thread(target=self.build, daemon=True)
                self.thread.start()
            return self.thread

    def build(self):
        def update(done, total, recent):
            row = recent or saved
            preview = {k: row.get(k) for k in ('date','hr','span','sleep')} if row else None
            self.status = dict(state='loading', done=done, total=total,
                               preview=preview, saved=recent is None)

        while True:
            try:
                previous = history_index(self.home)
                saved = previous[-1] if previous else None
                update(0, 0, None)
                generate(self.home, index_only=True, progress=update)
                state = 'ready'
            except Exception:
                # No file names or exception details in the browser.
                state = 'failed'
            with self.lock:
                if not self.pending:
                    self.status = {'state': state}
                    return
                self.pending = False


def read_night(home, day=None, playback=None):
    history = history_index(home)
    out = home / 'reports'
    if playback is not None:
        doc = playback
    elif history:
        selected = history[-1] if day is None else next(n for n in history if n['date'] == day)
        sid = str(UUID(selected['id']))
        doc = json.loads((out / '.cache' / (sid+'.json')).read_bytes())['data']

    else:
        if day is not None:
            raise ValueError
        doc = None

    if doc and playback is None:
        doc=air_summary.for_night(with_checks(home,doc),air_summary.recent(home,limit=None))
    return history, with_baseline(doc,history) if doc else None


def overview(home):
    """Paint the phone overview from the small index before loading any timelines."""
    history = history_index(home)
    if not history:
        return history, None
    row = history[-1]
    if 'episodeCount' not in row:
        # One-time upgrade from a previous index. Reuse its saved report.
        _, saved = read_night(home)
        row = dict(row, base=saved['base'], snore=saved['snore'], micSecs=saved['micSecs'],
                   episodeCount=len(saved['episodes']))
    doc = dict(row, overviewOnly=True, watchSummary=dict(minutes=row.get('sleep'),
                                                       oxygenAveragePct=row.get('oxygen')))
    return history, with_baseline(doc, history)


def metrics_for(home, history):
    end = history[-1]['date'] if history else None
    return dict(end=end, windows=trends(history,end) if end else None,
                   training=workouts(default_db(home) if home==HOME else home/'workouts.db'))


def page(home, day=None, playback=None, *, phone=False, deferred=False):
    if deferred:
        metrics = None
        try:
            history, doc = overview(home)
        except (OSError,ValueError,KeyError,TypeError):
            history, doc = [], None
    else:
        if not phone:
            generate(home)
        history, doc = read_night(home, day, playback)
        metrics = None if phone else metrics_for(home, history)
    # The offline report and app share the timeline, replay and awake editor.
    body, script = TEMPLATE.read_text().split('<!--night-start-->', 1)[1].split('<!--night-end-->', 1)
    script = script.split('/*desktop-init*/', 1)[1].rsplit('</script>', 1)[0]
    ecg=HERE/'ecg-research'
    assets = {'DEFERRED': safe_json(deferred), 'BINDING': 'let' if deferred else 'const',
              'DEVICE': 'phone' if phone else 'Mac',
              'WATCH': 'your phone is receiving watch data' if phone else 'the Mac receiver is running',
              'MEAL': 'On Today, tap Log meal. Add a photo, confirm the meal time and save.' if phone else
                      'On your phone, open Today and tap Log meal. Add a photo, confirm the meal time and save. It will appear here after Wi-Fi sync.',
              'METRICS': safe_json(metrics),'DATA': safe_json(doc),
              'STYLE': (HERE/'dashboard.css').read_text()+(HERE/'body.css').read_text()+(HERE/'meal_view.css').read_text()+(ecg/'viewer.css').read_text(),
              'APP': '\n;\n'.join(f.read_text() for f in (ecg/'analysis.js',ecg/'viewer.js',HERE/'body.js',HERE/'meal_view.js',HERE/'phone_use.js',HERE/'dashboard.js')),
              'HISTORY': safe_json(history), 'NIGHT': body, 'REPORT': script}
    template = (HERE/'review.html').read_text()
    return re.sub(r'@@([A-Z]+)@@', lambda match: assets[match[1]], template).encode()
