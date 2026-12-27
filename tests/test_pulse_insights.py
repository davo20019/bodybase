"""Deterministic synthetic signals. No live sensors or writing to the user's files."""
import json
import sqlite3
from datetime import date, timedelta

from conftest import BIKE, T0, replay
from pulse_insights import fragmentation, nightly, oxygen, recovery, trends
from pulse_insights.workouts import pulse_drop, workouts
from pulse_insights.reports import insights
from bodyreadout.config import Config
from bodyreadout.sessions import Session
from bodyreadout.service import Service
from bodyreadout.store import Store


def test_contiguous_only():
    rows = [[0,'awake',60000],[60000,'REM',120000],[120000,'awake',180000],
            [180000,'awake',240000],[240000,'light',300000],[300000,'awake',360000]]
    f=fragmentation(rows,[])
    assert f['awakenings']==1 and f['awake_min']==2 and f['staged_sleep_min']==2
    assert fragmentation(rows,[[130000,160000]])['awakenings']==0
    assert fragmentation([],[])['awakenings'] is None
    assert fragmentation(rows[:2]+rows[3:],[])['awakenings']==0


def test_intervals_and_missingness():
    series=[[n*600000,(n+1)*600000,97 if n!=2 else 93,85,99] for n in range(7)]
    data=oxygen(series,[],4200000)
    assert data['oxygen_pairs']==6 and data['oxygen_falls_per_hour']==1
    assert oxygen(series,[[1300000,1500000]],4200000)['oxygen_falls_per_hour'] is None
    assert oxygen(series[1:2],[],4200000)['oxygen_falls'] is None


def test_sources_not_pooled():
    d=dict(final=True,parts=0,baselineEligible=True,contact=[],awake=[[0,60000]],series=[],span=7200000,
           extras=dict(ibi=[[0,850,62,200],[60000,850,62,22]],
                       beatBatches=[[0,60000,850,55,55,5,False],[120000,180000,850,55,55,6,True]],
                       hrv=[[60000,66]],opticalPrv=[[60000,88,64,90]],
                       motionRate=[[i*60000,i+9] for i in range(6)],respiration=[[100000,14]],
                       waveform=[[60000,125.4,820]],movementSeconds=[[i*60000,5 if i in (1,2,7) else 0] for i in range(31)]))
    m=nightly(d)
    assert m['sdk_rmssd_ms']==22 and m['batch_rmssd_ms'] is None
    assert m['shared_rmssd_ms']==66 and m['optical_prv_ms']==88 and m['wave_swing_counts']==125.4
    assert m['motion_breath_sd']==1.41 and m['shared_breath_sd'] is None
    assert m['moving_pct']==10 and m['movement_bouts']==2
    assert not nightly(dict(d,parts=1))


def test_personal_baseline():
    def row(i):
        return dict(date=(date(2025,1,1)+timedelta(days=i)).isoformat(),hr=62,
                    coverage=99,span=7200000,baselineEligible=True,
                    metrics=dict(moving_pct=10,motion_minutes=100,optical_minutes=50,optical_prv_ms=55))
    history=[row(i) for i in range(7)]
    assert recovery(row(7),history[:-1])['score'] is None
    assert recovery(row(7),history)['score']==50
    assert recovery(row(50),history)['score'] is None
    assert recovery(dict(row(7),coverage=70),history)['score'] is None
    assert trends(history,row(7)['date'])['7']['hr']['nights']==6
    assert trends(history,row(7)['date'])['30']['sdk_rmssd_ms']==dict(nights=0,median=None)


def test_no_measurement_no_file(tmp_path):
    assert not workouts(tmp_path/'none.db')['sessions'] and not list(tmp_path.iterdir())
    assert insights(tmp_path)['nights']==[]
    assert not list(tmp_path.iterdir())
    assert pulse_drop([(-x,85) for x in range(10)],0)['drop_60s'] is None
    assert pulse_drop([(0,90)]*70+[(60,60)]*70,0)['drop_60s'] is None


def test_recovery_after_bike_disconnect_and_pause(tmp_path):
    svc=Service(Config([BIKE],heart_rate='Watch'),tmp_path/'t.db')
    store=Store(svc.db_path)
    session=Session(BIKE,store,T0)
    svc.sessions={BIKE.name:session}
    data=next(r for _,r in replay(BIKE) if r['cadence_rpm'])
    for i in range(40):
        svc._reading(BIKE,T0+i,data)
        svc._heart_rate(None,T0+i,{'heart_rate':130})
    end=T0+39
    for offset in range(1,126):
        session.tick(end+offset)
        svc._heart_rate(None,end+offset,{'heart_rate':105 if offset<90 else 94})
    x=workouts(svc.db_path)['sessions'][0]
    assert x['drop_60s']==25 and x['drop_120s']==36 and x['source']=='live pulse'
    assert not svc.followup.pending(end+126)
    assert not session.active and store.db.execute('SELECT ended_at FROM workouts').fetchone()[0]==end
    svc.pause()
    assert not svc.followup.buffer
    store.db.close()


def test_legacy_db_and_overlapping_sessions(tmp_path):
    path=tmp_path/'old.db'
    db=sqlite3.connect(path)
    db.executescript("""CREATE TABLE workouts(id,kind,started_at,ended_at);
        CREATE TABLE samples(workout_id,t,heart_rate);
        INSERT INTO workouts VALUES(1,'bike',1700000000,1700000100),(2,'bike',1700000199,1700000300);""")
    db.executemany('INSERT INTO samples VALUES (1,?,?)',[(1700000000+t,130 if t<=100 else 110) for t in range(90,226)])
    db.commit()
    db.close()
    before=path.read_bytes()
    one=workouts(path)['sessions'][-1]
    assert one['drop_60s']==20 and one['drop_120s'] is None
    assert path.read_bytes()==before


def test_no_private_notes_in_tools(tmp_path):
    report=tmp_path/'reports'
    report.mkdir()
    (report/'.dashboard.json').write_text(json.dumps([dict(date='2025-01-01',notes='do not share',metrics={})]))
    assert 'do not share' not in json.dumps(insights(tmp_path))
