"""Experimental offline green PPG analysis. All times relative to the watch session, in ms."""
from bisect import bisect_left
from math import isfinite,gcd,hypot,cos,sin,pi,exp
from statistics import median


MINUTE=60000
CAPACITY_UAH=286000  # This watch's reported usable capacity. Not a model-wide constant.


def _quiet_runs(axes):
    """Screen one-second motion blocks and leave 500 ms for the optical signal to settle."""
    bins=[[] for _ in range(60)]
    for t,x,y,z in axes:
        if 0<=t<MINUTE:bins[t//1000].append((x,y,z))
    intervals=[]
    for i,rows in enumerate(bins):
        if len(rows)<6 or any(max(axis)-min(axis)>.55 for axis in zip(*rows)):continue
        if intervals and intervals[-1][1]==i*1000:
            intervals[-1][1]+=1000
        else:intervals.append([i*1000,i*1000+1000])
    runs=[(a+500 if a else a,b-500 if b<MINUTE else b) for a,b in intervals]
    return [(a,b) for a,b in runs if b-a>=6000]


def _smooth(values,width):
    """Symmetric Gaussian smoothing in native 25 Hz samples, confined to one run."""
    radius=round(3*width)
    weights=[exp(-.5*(k/width)**2) for k in range(-radius,radius+1)]
    padded=[values[0]]*radius+values+[values[-1]]*radius
    n=len(weights)
    total=sum(weights)
    return [sum(map(float.__mul__,weights,padded[j:j+n]))/total for j in range(len(values))]


def _cycles(samples,bpm):
    # Detect on the band-limited component, so slow shifts can't hide pulse peaks.
    t=[row[0] for row in samples]
    x=[row[1] for row in samples]
    if len(t)<100:return []
    fast=_smooth(x,1.2)
    slow=_smooth(x,7)
    y=[a-b for a,b in zip(fast,slow)]
    period=60000/bpm
    peaks=[]
    for i in range(1,len(y)-1):
        if y[i-1]<y[i]>=y[i+1]:
            if not peaks or t[i]-t[peaks[-1]]>.63*period:peaks.append(i)
            elif y[i]>y[peaks[-1]]:peaks[-1]=i
    pulses=[]
    for i in peaks:
        a,b,c=y[i-1:i+2]
        d=.5*(a-c)/(a-2*b+c)
        pulses.append((t[i]+d*(t[i+1]-t[i-1])/2,b-.25*(a-c)*d))
    rows=[]
    for i,(p,q) in enumerate(zip(peaks,peaks[1:])):
        dt=pulses[i+1][0]-pulses[i][0]
        if not .63*period<dt<1.55*period:continue
        low=min(y[p:q])
        high=(pulses[i][1]+pulses[i+1][1])/2
        # The optical DC component is the average over a complete cardiac cycle.
        rows.append(((pulses[i][0]+pulses[i+1][0])/2,high-low,sum(x[p:q])/(q-p),dt))
    return rows


def _residual(series,segments):
    # Subtract each run's own offset and slope. Apply to both observations and basis.
    result=[]
    k=0
    for times in segments:
        values=series[k:k+len(times)]
        k+=len(times)
        center=sum(values)/len(values)
        slope=sum(t*v for t,v in zip(times,values))/sum(t*t for t in times)
        result.extend(v-center-t*slope for t,v in zip(times,values))
    return result


def rhythm_fit(runs,column,*,clip=True):
    """Fraction of residual variation explained by a sinusoid at each rate.
    Use actual beat times, never splice across an artifact or fill in a missed pulse."""
    times=[row[0] for run in runs for row in run]
    segments=[]
    for run in runs:
        center=sum(r[0] for r in run)/len(run)
        segments.append([r[0]-center for r in run])
    if not times:return {}
    v=_residual([row[column] for run in runs for row in run],segments)
    if clip:
        mid=median(v)
        bound=4*median(abs(a-mid) for a in v)
        if bound<=1e-7:return {}
        v=_residual([min(mid+bound,max(mid-bound,a)) for a in v],segments)
    energy=sum(a*a for a in v)
    if energy<=1e-9:return {}
    def dot(a,b):return sum(x*y for x,y in zip(a,b))
    result={}
    # Search below the acceptance band as a drift check. The 8–30 gate
    # remains in effect for all estimates, including half-minute checks.
    for step in range(4,73):
        rate=step/2
        w=2*pi*rate/MINUTE
        c=_residual([cos(w*t) for t in times],segments)
        s=_residual([sin(w*t) for t in times],segments)
        cc,ss,cs=dot(c,c),dot(s,s),dot(c,s)
        det=cc*ss-cs*cs
        if det<1e-6:continue
        vc,vs=dot(v,c),dot(v,s)
        a,b=(ss*vc-cs*vs)/det,(cc*vs-cs*vc)/det
        result[rate]=((a*vc+b*vs)/energy,2*hypot(a,b))
    return result


def _features(clean,runs,bpm):
    parts=[_cycles(_slice(clean,a,b),bpm) for a,b in runs]
    amps=[r[1] for part in parts for r in part]
    if not amps:return [],0
    scale=median(amps)
    valid=[[row for row in part if .3*scale<row[1]<2.5*scale] for part in parts]
    return [rows for rows in valid if len(rows)>=4],scale


def estimate(samples,axes,hr,quality=None):
    """One estimate per clock minute, or an explicit reason for withholding it."""
    if quality is None:quality={}
    quality.update(confidence='insufficient',quietSeconds=0,cycles=0)
    clean=[(t,v) for t,q,v in samples if q==0 and v is not None and isfinite(v)]
    if (not 1425<=len(clean)<=1575 or clean[0][0]>160 or clean[-1][0]<59840
        or any(not 0<b[0]-a[0]<=160 for a,b in zip(clean,clean[1:]))):
        return None,'optical gaps or flags'
    if len(axes)<500 or len({r[0]//500 for r in axes})<120:return None,'motion coverage'
    if len(hr)<20 or not 40<=median(hr)<=135:return None,'pulse coverage'
    runs=_quiet_runs(axes)
    quiet=sum(b-a for a,b in runs)/1000
    quality['quietSeconds']=quiet
    if quiet<36:return None,'wrist movement'
    bpm=median(hr)
    parts,amp=_features(clean,runs,bpm)
    beats=[row for part in parts for row in part]
    quality['cycles']=len(beats)
    expected=quiet*bpm/60
    if len(beats)<24 or not .65*expected<=len(beats)<=1.15*expected:
        return None,'pulse mismatch'
    if any(sum(r[3] for r in beats if lo<=r[0]<lo+30000)<10000 for lo in (0,30000)):
        return None,'insufficient clean beats in one half'
    return _agreement(parts,bpm,amp,quality)


def _signals(parts,bpm,amp):
    # Apply the sampling limit BEFORE finding peaks. A mirrored high-frequency
    # peak can otherwise win over the same rhythm below the beat Nyquist limit.
    spectra={}
    for column,name,minimum in ((1,'amplitude',.04*amp),(2,'baseline',.04*amp),(3,'timing',16)):
        fit={k:v for k,v in rhythm_fit(parts,column).items() if 2*k+4<bpm}
        if not fit:continue
        floor=median(power for power,size in fit.values())
        spectra[name]={k:power for k,(power,size) in fit.items()
                       if size>=minimum and power>=5*floor}
    return spectra


def _agreement(parts,bpm,amp,quality):
    spectra=_signals(parts,bpm,amp)
    peaks={name:max(values,key=values.get) for name,values in spectra.items()
           if values and max(values.values())>=.20}
    quality['featurePeaks']=peaks
    # Keep the joint rhythm for inspection even if individual maxima disagree.
    # This score is descriptive, not a calibrated probability or a respiratory rate.
    support={}
    for name,values in spectra.items():
        for freq,power in values.items():
            if power>=.20:support.setdefault(freq,[]).append((power,name))
    joint={}
    for freq,evidence in support.items():
        if len(evidence)<2:continue
        first,second=sorted(evidence,reverse=True)[:2]
        joint[freq]=(first[0]*second[0])**.5
    if not joint:return None,'no shared optical rhythm'
    # Store local maxima separately from accepted estimates. Show competing
    # rhythms instead of silently choosing a rate from a broad or ambiguous peak.
    quality['rhythms']=[k for k in sorted(joint)
        if joint[k]>joint.get(k-.5,0) and joint[k]>=joint.get(k+.5,0)]
    candidate=max(joint,key=joint.get)
    if not 2<candidate<36:return None,'peak at search boundary'
    if any(abs(k-candidate)>1 and v>=.85*joint[candidate] for k,v in joint.items()):
        return None,'competing optical rhythms'
    quality.update(candidate=candidate,confidence='insufficient',
                   support=[name for _,name in support[candidate]])
    if not 8<=candidate<=30:return None,'outside 8–30 analysis range'
    aligned=[name for name,rate in peaks.items() if abs(rate-candidate)<=1 and 8<=rate<=30]
    if len(aligned)<2 or max(peaks[k] for k in aligned)-min(peaks[k] for k in aligned)>1:
        return None,'pulse features disagree'
    # Require the SAME two features to support the rhythm in both halves.
    stable=set(aligned)
    for begin in (0,30000):
        halves=[[r for r in part if begin<=r[0]<begin+30000] for part in parts]
        half=_signals([p for p in halves if len(p)>=4],bpm,amp)
        stable.intersection_update({name for name in aligned
            if any(abs(k-candidate)<=1 and power>=.12 for k,power in half.get(name,{}).items())})
        if len(stable)<2:
            return None,'inconsistent across halves'
    quality['support']=sorted(stable)
    quality['confidence']='stronger' if len(stable)==3 and quality['quietSeconds']>=48 else 'limited'
    return candidate,' + '.join(name for name in aligned if name in stable)


def _slice(rows,start,end):
    left=bisect_left(rows,(start,))
    right=bisect_left(rows,(end,),lo=left)
    return rows[left:right]


def analyze_optical(detail,excluded,span,complete):
    """Produce test evidence, energy comparison and full-minute estimates for the timeline."""
    green=sorted(detail.get('green',[]),key=lambda x:x[0])
    motion=sorted(detail.get('opticalMotion',[]))
    pulse=sorted(detail['pulse'])
    windows=detail.get('trialWindows',[])
    energy=[]
    checks=sorted(detail.get('trialTicks',[]))
    for end,phase,duration,before,after,ticks in windows:
        start=end-duration
        observed=_slice(green,start,end)
        n=sum(q==0 and v is not None for t,q,v in observed)
        # Counter resolution, pulse presence and continuous sensor coverage matter for a short trial.
        issues=[]
        if not complete or start<0 or end>span+10:issues.append('incomplete recording')
        if not 300000<=duration<305000 or not 0<after<before:issues.append('charge counter or duration')
        if ticks<240:issues.append('low pulse coverage')
        screen=_slice(checks,start,end)
        if len(screen)<280 or any(state!=1 for t,state in screen):issues.append('screen or tick coverage')
        if any(a<=end and a>=start and (charging or wifi) for a,_,_,charging,wifi in detail.get('battery',[])):
            issues.append('charging or radio requested')
        if any(s<end and e>start for s,e in detail.get('offWrist',[])):issues.append('off wrist')
        if phase==0 and observed:issues.append('PPG in baseline')
        if phase==1 and n<duration*.025*.95:issues.append('low PPG coverage')
        if phase==1 and observed:
            times=[start]+[t for t,q,v in observed if q==0 and v is not None]+[end]
            if any(b-a>1000 for a,b in zip(times,times[1:])):issues.append('PPG dropout')
        used=before-after if before>after>0 else None
        rate=used*360000000/(duration*CAPACITY_UAH) if used and duration>0 else None
        energy.append(dict(phase=phase,start=start,end=end,good=n,total=len(observed),
            usedUah=used,perHour=round(rate,2) if rate and not issues else None,issues=issues))
    active=[w for w in energy if w['phase']==1]
    first=max(0,active[0]['start']) if active else (green[0][0] if green else span)
    last=min(span,active[0]['end']) if active else span
    # Screen wakes reset battery timing only. Also score complete optical minutes
    # before the final measurement, anchored to that measurement's boundary.
    if active and green:
        first-=max(0,(first-green[0][0])//MINUTE)*MINUTE
    validation=detail.get('breathStartMs')==10000
    if validation:
        # Always use the same boundaries as the watch, even if the first callback was delayed.
        first=detail['breathStartMs']
        last=first+2*MINUTE
    estimates=[];quality=[]
    for start in range(first,last-MINUTE+1,MINUTE):
        evidence=dict(confidence="insufficient")
        end=start+MINUTE
        if not complete or end>span:value,reason=None,'incomplete recording'
        elif any(a<end and b>start for a,b in excluded):value,reason=None,'awake or off wrist'
        else:
            value,reason=estimate([(t-start,q,v) for t,q,v in _slice(green,start,end)],
                [(t-start,*xyz) for t,*xyz in _slice(motion,start,end)],
                [v for t,v in _slice(pulse,start,end)],evidence)
        quality.append(evidence)
        estimates.append([start,end,value,reason])
    comparable=(len(energy)==2 and [w['phase'] for w in energy]==[0,1] and
                energy[0]['end']<=energy[1]['start'] and all(w['perHour'] is not None for w in energy))
    charges=[r[2] for r in detail.get('battery',[]) if r[2]>0]
    steps=[abs(a-b) for a,b in zip(charges,charges[1:]) if a!=b]
    # A repeated smallest observed step is a resolution warning, not a confidence interval.
    step=min(steps) if steps and steps.count(min(steps))>=3 and gcd(*steps)==min(steps) else None
    return dict(analysisVersion=3,quality=quality,validation=validation,windows=energy,comparable=comparable,estimates=estimates,samples=len(green),stepUah=step,
                good=sum(q==0 and v is not None for t,q,v in green),capacityUah=CAPACITY_UAH)
