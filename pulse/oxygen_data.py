"""Samsung Health oxygen points. Preserve exact event times, never fill gaps."""
from pathlib import Path
from bisect import bisect_left
from datetime import datetime,timezone
import json
import math
import os
import statistics
import tempfile

SOURCE='com.sec.android.app.shealth'
DIRECT='watch.samsung.sensor.spo2'

def store_spot(root,body):
    # Called only on the watch's authenticated channel. Keep phone imports separate.
    d=json.loads(body)
    if not isinstance(d,dict) or set(d)!={'at','pct','status'}:raise ValueError('Invalid spot')
    t,v=d['at'],d['pct']
    if type(t)!=int or not 1500000000000<t<4000000000000 or type(v)!=int or not 0<v<=100 or d['status']!='complete':
        raise ValueError('Invalid spot')
    doc=dict(kind='watch-spot-v1',source=DIRECT,start=t,end=t+1,records=[[t,v]])
    folder=root/'oxygen'
    folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    dst=folder/f'{t}-spot.json'
    with tempfile.NamedTemporaryFile('w',dir=folder,delete=False) as f:
        json.dump(doc,f)
        f.flush()
        os.fsync(f.fileno())
    try:
        try:os.link(f.name,dst)
        except FileExistsError:
            if json.loads(dst.read_bytes())!=doc:raise ValueError('Conflicting reading')
        fd=os.open(folder,os.O_RDONLY)
        try:os.fsync(fd)
        finally:os.close(fd)
    finally:Path(f.name).unlink(missing_ok=True)


def validate(doc):
    if not isinstance(doc,dict) or set(doc)!={'kind','start','end','source','records'}:
        raise ValueError('Unknown oxygen envelope')
    a,b=doc['start'],doc['end']
    if (doc['source']!=SOURCE or doc['kind']!='oxygen-v1' or type(a)!=int or type(b)!=int
            or not 1500000000000<=a<b<=4000000000000 or b-a>20*3600000):
        raise ValueError('Invalid oxygen window')
    rows=doc['records']
    if not isinstance(rows,list) or not 0<len(rows)<=150000:
        raise ValueError('Missing or excessive oxygen points')
    last=a
    for r in rows:
        if (not isinstance(r,list) or len(r)!=2 or type(r[0])!=int or not last<=r[0]<b
                or type(r[1]) not in (float,int) or not 0<=r[1]<=100 or not math.isfinite(r[1])):
            raise ValueError('Invalid time or oxygen percentage')
        last=r[0]

def store_oxygen(root,doc):
    validate(doc)
    folder=root/'oxygen'
    folder.mkdir(parents=True,exist_ok=True,mode=0o700)
    # A full preview replaces that same window atomically. A retry is idempotent.
    dst=folder/(str(doc['start'])+'.json')
    with tempfile.NamedTemporaryFile('w',dir=folder,delete=False) as f:
        json.dump(doc,f,separators=(',',':'),allow_nan=False)
        f.flush()
        os.fsync(f.fileno())
    try:
        if dst.exists() and json.loads(dst.read_bytes())['end']>doc['end']:
            raise ValueError('Older preview')
        os.replace(f.name,dst)
        fd=os.open(folder,os.O_RDONLY)
        try:os.fsync(fd)
        finally:os.close(fd)
    finally:
        if os.path.exists(f.name):os.unlink(f.name)

def snapshots(home):
    for p in sorted((home/'oxygen').glob('*.json'),reverse=True):
        item=json.loads(p.read_bytes())
        if p.name.endswith('-spot.json'):
            if item.get('source')!=DIRECT or item.get('kind')!='watch-spot-v1':raise ValueError('Unknown source')
            validate(dict(item,kind='oxygen-v1',source=SOURCE))
        else:validate(item)
        yield item

def point_rows(home):
    # If two selected time zones overlap, preserve equal timestamps within a
    # single source while avoiding double-counting the same imported points.
    from collections import Counter
    merged=Counter()
    for doc in snapshots(home):
        merged |= Counter(map(tuple,doc['records']))
    return sorted(merged.elements())

def possible_summaries(home,points):
    """Flag lone Health Connect values stamped at the very start of a sleep block.
    Never infer a value between timestamps or reclassify a direct watch check.
    """
    direct={t for doc in snapshots(home) if doc['source']==DIRECT for t,v in doc['records']}
    times=[t for t,v in points if t not in direct]
    stages=sorted((a,b) for f in (home/'health').glob('*-stage.json')
                  for a,_,b in json.loads(f.read_bytes())['records'])
    blocks=[]
    for a,b in stages:
        if not blocks or a>blocks[-1][1]:
            blocks.append([a,b])
        else:blocks[-1][1]=max(b,blocks[-1][1])
    flags=set()
    for a,b in blocks:
        i=bisect_left(times,a)
        if b-a>=600000 and i<len(times) and times[i]==a and bisect_left(times,b)==i+1:
            flags.add(a)
    return flags

def merge_oxygen(home,sessions):
    series=series_rows(home)
    all_points=point_rows(home)
    flags=possible_summaries(home,all_points)
    points=[p for p in all_points if p[0] not in flags]
    markers=[p for p in all_points if p[0] in flags]
    times=[p[0] for p in points]
    for session in sessions:
        if session['mode']!='night':continue
        start=round(datetime.fromisoformat(session['start_utc']).timestamp()*1000)
        end=start+round(session['duration_s']*1000)
        intervals=[p for p in series if start<=p[0]<end]
        itimes=[p[0] for p in intervals]
        session['oxygen_series']=intervals
        session['oxygen_markers']=[p for p in markers if start<=p[0]<end]
        session['oxygen']=points[bisect_left(times,start):bisect_left(times,end)]
        for m in session['minutes']:
            t=start+60000*m['minute']
            data=points[bisect_left(times,t):bisect_left(times,min(end,t+60000))]
            chunk=intervals[bisect_left(itimes,t):bisect_left(itimes,min(end,t+60000))]
            vals=[r[2] for r in chunk] if chunk else [p[1] for p in data]
            m.update(oxygen_count=len(vals),spo2_pct=statistics.median(vals) if vals else None)
    return sessions

def store_series(home,d):
    """Read-only Samsung intervals [start, end, level, min, max] in % or °C."""
    skin=d.get("kind")=="skin-series-v1"
    from night_bridge import snapshot
    if set(d)!={'kind','start','end','records'} or d['kind'] not in ('oxygen-series-v1','skin-series-v1'):raise ValueError
    a,b=d['start'],d['end']
    if type(a)!=int or type(b)!=int or not 1500000000000<a<b<4000000000000 or b-a>72000000:raise ValueError
    if not isinstance(d['records'],list) or not 0<len(d['records'])<=100000:raise ValueError
    previous=a-1
    for row in d['records']:
        if not isinstance(row,list) or len(row)!=5:raise ValueError
        x,y,v,low,high=row
        if type(x)!=int or type(y)!=int or not previous<x<y<=b:raise ValueError
        if v is None or any(type(k) not in (int,float) or not 0<k<=(60 if skin else 100) for k in (v,low,high) if k is not None):raise ValueError
        if low is not None and low>v or high is not None and high<v:raise ValueError
        previous=x
    suffix='skin-series' if skin else 'oxygen-series'
    snapshot(home,f'{a}-{suffix}.json',d)

def series_rows(home):
    rows={}
    for path in sorted((home/'health').glob('*-oxygen-series.json')):
        doc=json.loads(path.read_bytes())
        for row in doc['records']:rows[row[0]]=row
    return sorted(rows.values())
