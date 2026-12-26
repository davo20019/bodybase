"""Exploratory two-minute checks. The watch sets both window boundaries."""
from statistics import median
import json, os, re, tempfile
from pathlib import Path
from night_signals import motion_rate
from optical_rate import rhythm_fit


def store_check(home, doc):
    if (set(doc) != {'kind','id','base','camera','mic'} or doc['kind']!='breathing-v1'
            or not isinstance(doc['id'],str) or not re.fullmatch('[a-f0-9]{32}',doc['id'])
            or type(doc['base']) is not int or not 1500000000000 < doc['base'] < 4000000000000):
        raise ValueError
    for name,lo,hi in [('camera',-24000,24000),('mic',-1200,0)]:
        rows=doc[name]
        if name=='mic' and rows is None:continue
        if not isinstance(rows,list) or len(rows)>2400:raise ValueError
        prev=-60
        for row in rows:
            if (not isinstance(row,list) or len(row)!=2 or any(type(x)!=int for x in row)
                    or not prev+60<=row[0]<143000 or not lo<=row[1]<=hi):raise ValueError
            prev=row[0]
    folder=home/'breath-checks'
    folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    path=folder/(doc['id']+'.json')
    data=json.dumps(doc,separators=(',',':'),sort_keys=True).encode()
    with tempfile.NamedTemporaryFile(dir=folder,delete=False) as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    try:
        try:os.link(f.name,path)
        except FileExistsError:
            if path.read_bytes()!=data:raise ValueError
        fd=os.open(folder,os.O_RDONLY)
        try:os.fsync(fd)
        finally:os.close(fd)
    finally:Path(f.name).unlink(missing_ok=True)


def result(rate=None,reason='Insufficient signal',trace=None):
    return dict(rate=rate,quality=reason,trace=trace or [])


def _coverage(trace):
    """Check gaps at fixed times. Never compress missing time or infer a zero."""
    longest=run=0
    for x in trace:
        run=run+1 if x is None else 0
        longest=max(longest,run)
    return dict(occupied=240-trace.count(None),longestGapMs=longest*250,
                weakestQuarter=min(60-trace[i:i+60].count(None) for i in range(0,240,60)))


def _peak(rows):
    # Robust generalized least squares on actual observation times. Include slow
    # variations and out-of-band peaks to avoid selecting a false harmonic.
    fit=rhythm_fit([rows],1)
    if not fit:return None
    rate=max(fit,key=lambda k:fit[k][0])
    score=fit[rate][0]
    rival=max(v[0] for k,v in fit.items() if abs(k-rate)>1.5)
    floor=median(v[0] for v in fit.values())
    return rate,score,rival,score/max(1e-9,floor),fit


def pixel_rate(rows,start,mic=False):
    if rows is None:return result(None,'Off')
    bins=[[] for _ in range(240)]
    for t,value in rows:
        if start<=t<start+60000:bins[(t-start)//250].append((t-start,value))
    # One vote per occupied bin even when the sampling rate changes. Use the
    # median measurement time, since audio blocks may not center on the bin.
    observations=[(median(t for t,v in b),median(v for t,v in b)) if b else None for b in bins]
    trace=[point[1] if point else None for point in observations]
    info=_coverage(trace)
    def finish(reason,rate=None):
        return dict(**result(rate,reason,trace),evidence=info)
    if info['occupied']<168 or info['weakestQuarter']<30 or info['longestGapMs']>2500:
        return finish('Too many gaps')
    data=[point for point in observations if point]
    mid=median(v for t,v in data)
    deviations=sorted(abs(v-mid) for t,v in data)
    amp=deviations[int(.9*len(data))]
    if amp<(15 if mic else 45) or (mic and mid<-900):
        return finish('Too quiet or flat' if mic else 'Little chest motion')
    if sum(x>5*amp for x in deviations)>.025*len(data):
        return finish('Large disturbances')
    peak=_peak(data)
    if peak is None:return finish('No clear rhythm')
    rate,score,rival,prominence,fit=peak
    info.update(peak=rate,explained=round(score,4))
    if score<.20 or prominence<10:return finish('Weak or diffuse rhythm')
    if not 8<=rate<=30:return finish('Outside analysis range')
    if rival>=.70*score:return finish('Competing rhythms')
    if mic and rate>=16:
        # A louder inhale plus quieter exhale can create a misleading second peak.
        sub=max(power for freq,(power,_) in fit.items() if abs(freq-rate/2)<=.5)
        if sub>.09*score:return finish('Possible double count')
    if info['occupied']<228:
        # Periodic rejection can itself introduce a spectral line.
        mask=[(i*250+125,int(x is not None)) for i,x in enumerate(trace)]
        missing_fit=rhythm_fit([mask],1,clip=False)
        if any(p>.12 for k,(p,_) in missing_fit.items() if abs(k-rate)<=1):
            return finish('Gaps repeat at this rhythm')
    for start_ms in (0,30000):
        half=_peak([(t,v) for t,v in data if start_ms<=t<start_ms+30000])
        if not half or abs(half[0]-rate)>1.5 or half[1]<.15 or half[3]<5:
            return finish('Rhythm changed')
    return finish('Strong rhythm' if score>.50 and prominence>20 else 'Moderate rhythm',rate)


def wrist_trace(rows):
    """Display the most variable axis. motion_rate uses all three axes."""
    if not rows:return []
    axis=max(range(1,4),key=lambda i:max(r[i] for r in rows)-min(r[i] for r in rows))
    bins=[[] for _ in range(240)]
    for row in rows:bins[row[0]//250].append(row[axis])
    return [round(median(b),5) if b else None for b in bins]


def compare(home,detail,base,optical,complete):
    key=detail.get('breathId')
    if not isinstance(key,str) or not re.fullmatch('[a-f0-9]{32}',key):return None
    path=home/'breath-checks'/(key+'.json')
    if not path.exists():return {'status':'Waiting for Pixel signals. Reopen this recording after sync.'}
    doc=json.loads(path.read_bytes())
    delay=base-doc['base']
    if key!=doc['id'] or not -2000<=delay<=13000:
        return {'status':'Timing mismatch. Check automatic time on the watch and phone.'}
    minutes=[]
    for i,(a,b,ppg,reason) in enumerate(optical['estimates']):
        camera=pixel_rate(doc['camera'],delay+a)
        mic=pixel_rate(doc['mic'],delay+a,True)
        axes=[(t-a,*xyz) for t,*xyz in detail.get('opticalMotion',[]) if a<=t<b]
        on_wrist=not any(x<b and y>a for x,y in detail.get('offWrist',[]))
        wrist=motion_rate(axes) if complete and on_wrist else None
        motion=result(wrist,'Stable rhythm' if wrist else 'No reliable wrist rhythm',wrist_trace(axes))
        pulse=result(ppg,reason if ppg is None else optical['quality'][i]['confidence'].capitalize()+' evidence')
        rates=[camera['rate'],mic['rate'],ppg]
        available=[v for v in rates if v is not None]
        spread=max(available)-min(available) if len(available)>1 else None
        minutes.append(dict(start=a,end=b,camera=camera,mic=mic,ppg=pulse,motion=motion,
                            spread=spread,accepted=len(available)))
    return dict(status='matched',analysisVersion=2,delay=delay,minutes=minutes)
