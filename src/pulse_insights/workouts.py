"""Read-only recovery estimates from Bodybase samples. The endpoint is last movement."""
from collections import defaultdict
from contextlib import closing
from datetime import datetime
import os
from pathlib import Path
import sqlite3
from statistics import median


def default_db(home):
    from .platform_io import data_path
    if home == data_path('pulse') or os.environ.get('WORKOUT_TRACKER_HOME'):
        return data_path('tracker')/'workouts.db'
    return home.parent/'Workout Tracker'/'workouts.db'


def pulse_drop(samples,end):
    # Give each second equal weight and require several seconds around each target.
    bins = defaultdict(list)
    for t,bpm in samples:
        if bpm is not None and 20<=bpm<=250:
            bins[round(t-end)].append(bpm)
    def estimate(left,right):
        points = [(s,median(bins[s])) for s in range(left,right+1) if s in bins]
        if len(points)<4 or points[-1][0]-points[0][0]<4:
            return None
        if right==0 and points[-1][0]<-2:
            return None
        if right>0 and not points[0][0] <= right-5 <= points[-1][0]:
            return None
        return round(median(p for s,p in points),1)
    start=estimate(-9,0)
    out=dict(end_bpm=start)
    for seconds in (60,120):
        after=estimate(seconds-5,seconds+5)
        out[f'bpm_{seconds}s']=after
        out[f'drop_{seconds}s']=round(start-after,1) if start is not None and after is not None else None
    return out


def workouts(path,limit=30):
    if not path.is_file():
        return dict(status='No Bodybase workout database', sessions=[])
    try:
        with closing(sqlite3.connect(path.absolute().as_uri()+'?mode=ro',uri=True,timeout=1)) as db:
            db.execute('PRAGMA query_only=ON')
            rows = db.execute("""SELECT w.id,w.kind,w.ended_at,
                (SELECT min(started_at) FROM workouts x WHERE x.id!=w.id AND x.started_at>w.ended_at)
                FROM workouts w WHERE w.ended_at IS NOT NULL ORDER BY w.ended_at DESC LIMIT ?""",
                (max(1,min(100,limit)),)).fetchall()
            followup=db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='recovery'").fetchone()
            sessions=[]
            for wid,kind,end,nex in rows:
                samples=db.execute("""SELECT t,heart_rate FROM samples
                    WHERE workout_id=? AND t BETWEEN ? AND ? ORDER BY t""",(wid,end-9,end+125))
                values=pulse_drop([(t,p) for t,p in samples if nex is None or t<nex],end)
                source='workout samples'
                saved=followup and db.execute("SELECT end_bpm,bpm_60s,bpm_120s FROM recovery WHERE workout_id=?", (wid,)).fetchone()
                if saved:
                    source='live pulse'
                    values=dict(end_bpm=saved[0])
                    for seconds,after in zip((60,120),saved[1:]):
                        if nex is not None and nex<=end+seconds+5:
                            after=None
                        values[f'bpm_{seconds}s']=after
                        values[f'drop_{seconds}s']=round(saved[0]-after,1) if after is not None else None
                sessions.append(dict(workout_id=wid,kind=kind,source=source,
                                     ended=datetime.fromtimestamp(end).astimezone().isoformat(timespec='seconds'),
                                     **values))
            return dict(status='ok',sessions=sessions)
    except (sqlite3.Error,OSError,ValueError,OverflowError):
        return dict(status='Workout history unavailable',sessions=[])
