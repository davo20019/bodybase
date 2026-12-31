"""Authenticated phone requests. Store summaries locally, never raw audio."""
from pulse_insights.platform_io import sync_dir
import hashlib, hmac, json, math, os, re, tempfile, time
from pathlib import Path

def ticket(home, command, now=None):
    if not isinstance(command,str) or not re.fullmatch(r'(start|stop|check|wake)/[a-f0-9]{32}',command):
        raise ValueError
    stamp=int(time.time()*1000) if now is None else now
    body=f'night-v1/{command}/{stamp}'
    tag=hmac.new((home/'watch.token').read_bytes().strip(),body.encode(),hashlib.sha256).hexdigest()
    return f'workoutpulse://{body}/{tag}\n'.encode()

def snapshot(home, name, doc):
    folder=home/'health'
    folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    dst=folder/name
    if dst.exists():
        old=json.loads(dst.read_bytes())
        if old['end']>doc['end']:raise ValueError('Stale snapshot')
        # Preserve the receipt time of status checks, but avoid republishing data.
        if 'records' in doc and old==doc:return
    publish_snapshot(dst, doc)

def publish_snapshot(dst, doc):
    """Atomically replace a validated history snapshot and flush it before acknowledging."""
    folder=dst.parent
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
        f.write(json.dumps(doc,allow_nan=False,separators=(',',':')).encode())
        f.flush()
        os.fsync(f.fileno())
    try:
        os.replace(f.name,dst)
        sync_dir(folder)
    finally: Path(f.name).unlink(missing_ok=True)

def save_health(home,d):
    a,b=d['start'],d['end']
    if not (type(a)==type(b)==int and 1500000000000<a<b<4000000000000 and b-a<=72000000):raise ValueError
    k=d['kind']
    if k in ('oxygen-check','respiration-check'):
        if set(d)!={'start','end','kind','count'} or type(d['count'])!=int or not -1<=d['count']<=150000:raise ValueError
    else:
        if k not in ('hrv','respiration','temperature','stage') or set(d)!={'kind','start','end','records'}:raise ValueError
        if not isinstance(d['records'],list) or not 0<len(d['records'])<=150000:raise ValueError
        for row in d['records']:
            if not isinstance(row,list) or len(row)!=(3 if k=='stage' else 2):raise ValueError
            t,v=row[:2]
            if type(t)!=int or not a<=t<b:raise ValueError
            if k=='stage':
                if v not in ('awake','sleep','light','deep','REM','unknown') or type(row[2])!=int or not t<row[2]<=b:raise ValueError
            elif type(v) not in (int,float) or not math.isfinite(v) or (k=='respiration' and v<=0):raise ValueError
    snapshot(home,f'{a}-{k}.json',d)
