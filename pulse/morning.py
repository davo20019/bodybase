"""Offline morning reports. All joins use epoch milliseconds. No interpolated samples."""
from pathlib import Path
from datetime import datetime
from bisect import bisect_left
import os, json, tempfile, statistics, subprocess, sys, hashlib, time
from pulse_insights.platform_io import lock as acquire_lock
import pulse_insights
from pulse_insights import air_summary
import cpap
from pulse_data import summarize, median, HOME
from archive import decode
from oxygen_data import merge_oxygen
from wrist_timing import clean_segments, timing_quality

TEMPLATE=Path(__file__).with_name('morning.html')
def save(path,content):
    path.parent.mkdir(parents=True,exist_ok=True,mode=0o700)
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as f:
        f.write(content.encode())
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name,path)

def sound_frames(home):
    frames={}
    for path in sorted((home/'sound').glob('*/*.json')):
        for f in json.loads(path.read_bytes())['frames']:
            frames[f[0]]=f[1:]
    return frames

def gaps(times,duration,ms=5000):
    return [[a,b] for a,b in zip([0]+times,times+[duration]) if b-a>ms]

def battery(samples):
    if len(samples)<2:return None
    t,a,_,_,_=samples[0]
    u,b,_,_,_=samples[-1]
    if not(0<=b<=a<=100 and u-t>=1800000) or any(x[3] for x in samples):return None
    return [a,b,round((a-b)*3600000/(u-t),2)]

def screen_off_power(detail,contact):
    """Longest uninterrupted screen-off span bounded by real charge-counter samples."""
    from optical_rate import CAPACITY_UAH
    ticks=detail.get('trialTicks',[])
    samples=detail['battery']
    if len(samples)<2 or not ticks:return None
    index=0
    best=None
    start=None
    last=None
    for sample in samples:
        t,level,charge,charging,radio=sample
        ok=True
        while index<len(ticks) and ticks[index][0]<=t:
            stamp,state=ticks[index]
            if state!=1 or (index and stamp-ticks[index-1][0]>2500):ok=False
            index+=1
        if charging or radio or not 0<charge<=CAPACITY_UAH*1.1 or not index or t-ticks[index-1][0]>2500 or ticks[index-1][1]!=1:
            start=last=None
            continue
        if last and (t-last[0]>65000 or charge>last[2] or t<=last[0]
                     or any(x<t and y>last[0] for x,y in contact)):
            ok=False
        if not ok or start is None:start=sample
        last=sample
        duration=t-start[0]
        used=start[2]-charge
        if duration>=300000 and used>0 and (not best or duration>best['ms']):
            best=dict(start=start[0],end=t,ms=duration,usedUah=used,
                      perHour=round(used*360000000/(duration*CAPACITY_UAH),2))
    return best


def episodes(matches,pulse,oxygen,breaks,series=()):
    # Group nearby detections. Include isolated windows, but never count spaces as sound.
    groups=[]
    for t in matches:
        if not groups or t-groups[-1][-1]>10000 or any(groups[-1][-1]<y and t>x for x,y in breaks):
            groups.append([])
        groups[-1].append(t)
    pts=[t for t,_ in pulse]
    starts=[row[0] for row in series]
    def values(a,b):
        return [v for t,v in pulse[bisect_left(pts,a):bisect_left(pts,b)]]
    out=[]
    for group in groups:
        a,b=group[0],group[-1]+975
        before=values(a-30000,a)
        during=values(a,b)
        after=values(b,b+30000)
        ox=[v for t,v in oxygen if a<=t<b]
        j=bisect_left(starts,a)
        overlap=[v for x,y,v,_,_ in series[max(0,j-1):bisect_left(starts,b)] if y>a]
        if overlap:ox=overlap
        out.append(dict(start=a,end=b,seconds=round(.975*len(group),2),
            pre=median(before) if len(before)>=15 else None,mid=median(during),
            post=median(after) if len(after)>=15 else None,oxygen=median(ox),n=len(group)))
    return out

def set_awake(home, payload):
    from uuid import UUID
    sid=payload['id']
    if not isinstance(sid,str) or str(UUID(sid))!=sid:raise ValueError
    r=summarize(home/'sessions'/sid)
    if not r or not r['has_stop'] or r['mode']!='night':raise ValueError
    span=round(r['duration_s']*1000)
    rows=payload['awake']
    if not isinstance(rows,list) or len(rows)>100:raise ValueError
    for pair in rows:
        if not isinstance(pair,list) or len(pair)!=2 or any(type(n)!=int for n in pair) or not 0<=pair[0]<pair[1]<=span:raise ValueError
    save(home/'awake'/(sid+'.json'),json.dumps(sorted(rows)))

def analyze(home,folder,frames,phone=None):
    detail={'battery':[],'contact':[],'pulse':[],'motionRequested':True,'timingRequested':True}
    r=phone if phone is not None else summarize(folder,details=detail)
    base=round(datetime.fromisoformat(r['start_utc']).timestamp()*1000)
    span=round(r['duration_s']*1000)
    stop=base+span
    merge_oxygen(home,[r])
    oxy=[[t-base,v] for t,v in r['oxygen']]
    series=[[a-base,b-base,v,low,high] for a,b,v,low,high in r['oxygen_series']]
    rows=r['minutes']
    labels=home/'awake'/(r['session']+'.json')
    awake=json.loads(labels.read_bytes()) if labels.exists() else []
    contact=[]
    lost=None
    for t,state in sorted(detail['contact']):
        if state==0 and lost is None:lost=max(0,t)
        elif state==1 and lost is not None:
            if t>lost:contact.append([lost,t])
            lost=None
    if lost is not None:contact.append([lost,span])
    extras={};check=None
    for p in sorted((home/'health').glob('*.json')):
        d=json.loads(p.read_bytes())
        if d['start']>=stop or d['end']<=base:continue
        k=d['kind']
        if k=='oxygen-series-v1':continue
        if k=='skin-series-v1':
            for a,b,v,low,high in d['records']:
                if a<stop and b>base:extras.setdefault('skin',[]).append([a-base,b-base,v,low,high])
            continue
        if k=='respiration-check':
            extras.setdefault('breathChecks',[]).append([d['end']-base,d['count']])
            continue
        if k=='oxygen-check':
            checked=int(p.stat().st_mtime*1000)
            if check is None or checked>check['checked']:
                check=dict(count=d['count'],checked=checked,start=d['start'],end=d['end'])
            continue
        for rec in d['records']:
            t,v=rec[:2]
            if k=='stage':
                a,b=max(base,t),min(stop,rec[2])
                if a>=b:continue
                extras.setdefault(k,[]).append([a-base,v,b-base])
                if v=='awake':awake.append([a-base,b-base])
            elif base<=t<stop:extras.setdefault(k,[]).append([t-base,v])
    for key in extras:extras[key].sort()
    excluded=awake+contact
    if r.get('benchmark'):
        from optical_rate import analyze_optical
        # Trials are deliberately performed while awake. Wrist contact is still required.
        detail['offWrist']=contact
        extras['optical']=analyze_optical(detail,contact,span,r['has_stop'] and not r['missing_parts'])
        if detail.get('rawComparison'):
            extras['optical']['rawComparison']=detail['rawComparison']
        if extras['optical']['validation']:
            from breath_compare import compare
            comparison=compare(home,detail,base,extras['optical'],r['has_stop'] and not r['missing_parts'] and span>=130000)
            if comparison:extras['optical']['comparison']=comparison
            path=home/'benchmarks'/(r['session']+'.breaths.json')
            extras['optical']['counts']=json.loads(path.read_bytes()) if path.exists() else [None,None]
        extras['opticalTrace']=[(t,v if q==0 else None) for t,q,v in sorted(detail.get('green',[]),key=lambda row:row[0])]
    # Only the chart is reduced to minute medians. Keep original times and flags in watch_skin.csv.
    if any(s['id']==91001 for s in r['streams']):
        samples=detail.get('skinSamples',[])
        minutes={}
        for t,status,wrist,ambient in samples:
            if status==0 and wrist is not None and 0<wrist<=60 and 0<=t<span and not any(a<=t<b for a,b in excluded):
                minutes.setdefault(t//60000,[]).append(wrist)
        extras['skinQuality']=[sum(map(len,minutes.values())),len(samples)]
        extras['watchSkin']=[[m*60000,round(statistics.median(values),2)] for m,values in sorted(minutes.items())]
    def clear_minute(t):
        return t+60000<=span and not any(a<t+60000 and b>t for a,b in excluded)
    for key in ('movementSeconds','waveform'):
        if detail.get(key):extras[key]=[r for r in detail[key] if clear_minute(r[0])]
    candidates=[(t,v) for t,v in detail.get('motionRate',[]) if clear_minute(t)]
    if candidates:extras['motionRate']=candidates
    complete=r['has_stop'] and not r['missing_parts']
    beats=[]
    for r_min in rows:
        t=r_min['minute']*60000
        if r_min.get('ibi_count') and not any(a<t+60000 and b>t for a,b in contact):
            beats.append([t,r_min['ibi_ms'],r_min['ibi_count'],r_min['rmssd_ms'] if complete and clear_minute(t) else None])
    if beats:extras['ibi']=beats
    # A batch timestamp is shared by every interval in the SDK report.
    from night_signals import interval_stats
    reports={}
    for t,status,pairs in sorted(detail.get('ibi',[])):
        if pairs:reports.setdefault(t//60000,[]).append([t,status,pairs])
    if reports:extras['beatReports']=reports
    nonempty=[r for r in sorted(detail.get('ibi',[])) if r[2]]
    batches=[]
    fragments=[]
    for i,(a,status,pairs) in enumerate(nonempty):
        last=detail['batchEnds'].get(a)
        if last is None and len(pairs)<=4:continue
        # Older builds lack the last timestamp. The next report only bounds the batch.
        bound=nonempty[i+1][0] if i+1<len(nonempty) else span
        b=min(span,bound,last+1 if last is not None else bound)
        if b<=a:continue
        n,v,rms=interval_stats([(a,status,pairs)])
        if not complete or any(x<b and y>a for x,y in excluded):
            rms=None
        elif rms is None and status==1:
            # A valid run inside a mixed batch has order, but no individual times.
            # Keep it out of the timeline and the full-window HRV count.
            for fragment in clean_segments(pairs):
                if fragment[2]<=b-a+2500:
                    fragments.append([a,b,*fragment,last is None])
        if any(x<b and y>a for x,y in contact):v=None;n=0
        batches.append([a,b,v,n,len(pairs),rms,last is None])
    if batches:extras['beatBatches']=batches
    if fragments:extras['beatRuns']=fragments
    if phone is None:
        extras['timingQuality'],prv=timing_quality(detail,r,excluded)
        if prv:extras['opticalPrv']=prv
        if complete and not r.get('benchmark'):
            power=screen_off_power(detail,contact)
            if power:extras['screenOffPower']=power
            charge=detail['battery']
            if (len(charge)>=2 and charge[-1][0]>charge[0][0] and charge[0][2]>charge[-1][2]
                    and all(s[2]>0 and not s[3] for s in charge)
                    and all(b[2]<=a[2] for a,b in zip(charge,charge[1:]))):
                extras['recordingUah']=charge[0][2]-charge[-1][2]
    def asleep(t):
        return not any(a<=t<b for a,b in awake)
    def usable(t):
        return asleep(t) and not any(a<=t<b for a,b in contact)
    source='Watch recorder'
    fallback=home/'benchmarks'/(r['session']+'.levels.json')
    if not detail['battery'] and fallback.exists():
        archive=json.loads(fallback.read_bytes())
        source=archive['source']
        detail['battery']=[[t,v,0,0,0] for t,v in archive['samples']]
    pulse=detail['pulse']
    keep=[(t,v) for t,v in pulse if usable(t)]
    sounds=sorted((t-base,f) for t,f in frames.items() if base<=t<stop and len(f)==3)
    mic=[t for t,f in sounds]
    hits=[t for t,f in sounds if f[0]>=5000 and asleep(t)]
    soundgaps=gaps(mic,span)
    eps=episodes(hits,keep,oxy,awake+soundgaps,series)
    # Compare on the actual interval boundaries. Never infer when a minimum occurred.
    interval_stats=[]
    pulse_times=[t for t,_ in keep]
    eligible=[t for t in mic if asleep(t)]
    def count(times,a,b):
        return bisect_left(times,b)-bisect_left(times,a)
    for a,b,*_ in series:
        usable_pulse=keep[bisect_left(pulse_times,a):bisect_left(pulse_times,b)]
        windows=count(eligible,a,b)
        interval_stats.append([median([v for _,v in usable_pulse]),
            round(.975*count(hits,a,b),2) if windows else None,round(.975*windows,2)])
    motion=[];snore=[];cough=[];stage=[]
    for i,m in enumerate(rows):
        a,b=i*60000,(i+1)*60000
        chunk=sounds[bisect_left(mic,a):bisect_left(mic,b)]
        ok=[f for t,f in chunk if asleep(t)]
        motion.append(m['movement_sd'])
        for field,index in ((snore,0),(cough,1)):
            field.append(round(.975*sum(f[index]>=5000 for f in ok),2) if ok else None)
        stage.append(next((v for x,v,y in extras.get('stage',[]) if x<=a+30000<y),None))
    mins=[[m['pulse_bpm'],snore[i],m['spo2_pct'],motion[i],cough[i],stage[i]] for i,m in enumerate(rows)]
    matched=round(len(hits)*.975,2)
    secs=sum(asleep(t) for t in mic)*.975
    gaps_hr=gaps([t for t,v in pulse],span)
    observation=home/'observations'/(r['session']+'.json')
    return dict(watchSummary=json.loads(observation.read_bytes()) if observation.exists() else None,id=r['session'],base=base,span=span,cpap=cpap.timeline(home,base,stop),parts=r['missing_parts'],final=r['has_stop'],
        date=datetime.fromtimestamp(stop/1000).date().isoformat(),minutes=mins,awake=awake,manual=json.loads(labels.read_bytes()) if labels.exists() else [],contact=contact,
        batterySource=source,batteryLevels=[[t,v] for t,v,*_ in detail['battery'] if 0<=v<=100],battery=battery(detail['battery']),mic=len(mic),micSecs=secs,rate=round(matched*3600/secs,1) if secs else None,
        snore=matched if secs else None,episodes=eps,oxygen=oxy,series=series,intervalStats=interval_stats,oxygenMarkers=[[t-base,v] for t,v in r['oxygen_markers']],check=check,extras=extras,hr=median([v for t,v in keep]),
        pulseGaps=gaps_hr,micGaps=soundgaps,accelEmpty=sum(not m['accel_samples'] for m in rows),
        baselineEligible=not r.get('benchmark') and span>=7200000 and not r['missing_parts'] and r['has_stop'] and len(keep)>=span/2000,
        coverage=round(100*(1-sum(b-a for a,b in gaps_hr)/max(1,span)),1))

def with_baseline(data,history):
    data=dict(data)
    earlier=[v for v in history if v['date']<data['date'] and v['baselineEligible']][-14:]
    values=[r['hr'] for r in earlier if r['hr'] is not None]
    # Robust, individual reference without assuming a population distribution.
    data['reference']=median(values) if len(values)>=3 else None
    data['prior']=len(values)
    data['trends']=[{k:r[k] for k in ('date','hr','rate','coverage','battery')} for r in earlier+[data]]
    return data

def report(data,history):
    payload=json.dumps(with_baseline(data,history),allow_nan=False,separators=(',',':')).replace('<','\\u003c')
    return TEMPLATE.read_text().replace('/*NIGHT_DATA*/null',payload)

def cached(home,folder,base,frames,force,check_id=None):
    # Reuse past nights. A late phone batch invalidates only overlapping sessions.
    end=base+13*3600000
    digest=hashlib.sha256()
    for p in (Path(__file__),Path(cpap.__file__),Path(__file__).with_name('night_signals.py'),Path(__file__).with_name('wrist_timing.py'),Path(__file__).with_name('optical_rate.py'),Path(__file__).with_name('breath_compare.py'),Path(__file__).with_name('pulse_data.py'),Path(__file__).with_name('oxygen_data.py'),folder,home/'benchmarks'/(folder.name+'.breaths.json'),home/'awake'/(folder.name+'.json'),home/'benchmarks'/(folder.name+'.levels.json'),home/'observations'/(folder.name+'.json')):
        if p.exists():digest.update(str(p.stat().st_mtime_ns).encode())
    if isinstance(check_id,str) and len(check_id)==32 and all(c in '0123456789abcdef' for c in check_id):
        check=home/'breath-checks'/(check_id+'.json')
        if check.exists():digest.update(str(check.stat().st_mtime_ns).encode())
    for p in cpap.files(home,base,end):
        digest.update(f'{p.name}/{p.stat().st_mtime_ns}'.encode())
    for group in ['health','oxygen']:
        for p in sorted((home/group).glob('*.json')):
            if base-72000000<=int(p.name.split('-')[0].split('.')[0])<end:digest.update(str(p.stat().st_mtime_ns).encode())
    for t,f in frames.items():
        if base<=t<end:digest.update(str((t,f)).encode())
    key=digest.hexdigest()
    path=home/'reports'/'.cache'/(folder.name+'.json')
    if not force and path.exists():
        doc=json.loads(path.read_bytes())
        if doc['key']==key:return doc['data']
    d=analyze(home,folder,frames)
    save(path,json.dumps(dict(key=key,data=d),allow_nan=False))
    return d

def generate(home=HOME,notify=False,force=False):
    out=home/'reports'
    out.mkdir(exist_ok=True,parents=True,mode=0o700)
    with (out/'.morning.lock').open('a') as lock:
        acquire_lock(lock)
        paths=[home/'cpap-summaries',Path(air_summary.__file__),home/'cpap',Path(cpap.__file__),Path(pulse_insights.__file__),Path(__file__),Path(__file__).with_name("night_signals.py"),Path(__file__).with_name("wrist_timing.py"),Path(__file__).with_name("optical_rate.py"),Path(__file__).with_name("breath_compare.py"),home/'breath-checks',Path(__file__).with_name("pulse_data.py"),Path(__file__).with_name("oxygen_data.py"),TEMPLATE,home/'observations',home/'benchmarks',home/'sessions',home/'health',home/'oxygen',home/'awake',
            *(home/'sessions').glob('*'),*(home/'sound').glob('*')]
        stamp=hashlib.sha256(str([(p.name,p.stat().st_mtime_ns) for p in paths if p.exists()]).encode()).hexdigest()
        state=out/'.revision'
        index=out/'.dashboard.json'
        if not force and index.exists() and state.exists() and state.read_text()==stamp and (out/'latest.html').exists():return
        sessions=[]
        waiting=False
        for folder in (home/'sessions').glob('*'):
            files=sorted(folder.glob('*.gz'))
            if not files:continue
            last,body=decode(files[-1].read_bytes())
            if last['mode']!='night':continue
            if last.get('benchmark')=='green-ppg-v1':
                if last['final']:
                    doc=cached(home,folder,last['epoch_ms'],{},force,last.get('breathId'))
                    target=home/'benchmarks'/(folder.name+'.optical.json')
                    content=json.dumps(dict(session=folder.name,base=doc['base'],final=doc['final'],
                        missingParts=doc['parts'],**doc['extras']['optical']),allow_nan=False,indent=2)
                    if not target.exists() or target.read_text()!=content:save(target,content)
                else:waiting=True
                continue
            if not last['final'] and time.time()-files[-1].stat().st_mtime<3900:
                waiting=True
                continue
            if last['part']<10:continue
            sessions.append((last['epoch_ms'],folder))
        history=[]
        if sessions:
            frames=sound_frames(home)
            nights={}
            for base,folder in sorted(sessions):
                d=cached(home,folder,base,frames,force)
                if d['span']<600000:continue
                curr=nights.get(d['date'])
                if not curr or curr['span']<d['span']:nights[d['date']]=d
            air_days=air_summary.recent(home,limit=None)
            for day,d in sorted(nights.items()):
                page=report(air_summary.for_night(d,air_days),history)
                dst=out/day/'morning.html'
                new=not dst.exists()
                if new or dst.read_text()!=page:save(dst,page)
                history.append(d)
                if day==max(nights):
                    latest=out/'latest.html'
                    if not latest.exists() or latest.read_text()!=page:save(latest,page)
                    if new and notify and d['final'] and sys.platform=='darwin':
                        subprocess.run(['/usr/bin/osascript','-e','display notification "Your morning review is ready." with title "Workout Pulse"'],check=False)
        # Only aggregate fields are needed to navigate between reports.
        summary=[]
        for night in history:
            item={k:night[k] for k in ('date','id','span','hr','rate','coverage','battery','baselineEligible','final','parts')}
            watch=night.get('watchSummary') or {}
            item.update(oxygen=watch.get('oxygenAveragePct'),sleep=watch.get('minutes'))
            item['metrics']=pulse_insights.nightly(night)
            item['recovery']=pulse_insights.recovery(item,summary)
            summary.append(item)
        save(index,json.dumps(summary,allow_nan=False))
        if not waiting:save(state,stamp)
if __name__=='__main__':
    os.umask(0o077)
    generate(notify='--notify' in sys.argv,force='--force' in sys.argv)
