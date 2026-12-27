"""Compose the private desktop view from the same template as offline reports."""
import json
from pathlib import Path
import re
import subprocess
import sys
from uuid import UUID

from morning import generate, with_baseline, TEMPLATE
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


def page(home, day=None, playback=None):
    generate(home)
    out = home / 'reports'
    index = out / '.dashboard.json'
    history = json.loads(index.read_bytes()) if index.exists() else []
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
        doc=air_summary.for_night(doc,air_summary.recent(home,limit=None))
    # The offline report and app share the timeline, replay and awake editor.
    body, script = TEMPLATE.read_text().split('<!--night-start-->', 1)[1].split('<!--night-end-->', 1)
    script = script.split('/*desktop-init*/', 1)[1].rsplit('</script>', 1)[0]
    ecg=HERE/'ecg-research'
    end = history[-1]['date'] if history else None
    metrics = dict(end=end, windows=trends(history,end) if end else None,
                   training=workouts(default_db(home) if home==HOME else home/'workouts.db'))
    assets = {'METRICS': safe_json(metrics),'DATA': safe_json(with_baseline(doc, history) if doc else None),
              'STYLE': (HERE/'dashboard.css').read_text()+(HERE/'body.css').read_text()+(HERE/'meal_view.css').read_text()+(ecg/'viewer.css').read_text(),
              'APP': '\n;\n'.join(f.read_text() for f in (ecg/'analysis.js',ecg/'viewer.js',HERE/'body.js',HERE/'meal_view.js',HERE/'phone_use.js',HERE/'dashboard.js')),
              'HISTORY': safe_json(history), 'NIGHT': body, 'REPORT': script}
    template = (HERE/'review.html').read_text()
    return re.sub(r'@@([A-Z]+)@@', lambda match: assets[match[1]], template).encode()
