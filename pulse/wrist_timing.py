"""Offline wrist timing. Never combine Samsung intervals and optical estimates."""
from collections import Counter,defaultdict,deque
from math import sqrt
from statistics import median
from struct import Struct

_FLOAT = Struct('<f')
_UINT = Struct('<I')


def _bits(value):
    return _UINT.unpack(_FLOAT.pack(value))[0]


def raw_green(stream, quality, values):
    """Packed format observed alongside the SDK on this SM-L505U only."""
    if (stream.get('id') != 69682 or stream.get('type') != 'com.samsung.sensor.hr_raw'
            or stream.get('name') != 'Samsung HR Raw Sensor' or quality != 3 or len(values) != 16):
        return None
    # The sixth float slot carries an offset integer in the bits of a subnormal.
    # Unsupported shapes and mode changes invalidate the whole analysis window.
    mode,raw=float(values[0]),float(values[5])
    if not (0 < mode < 1e-44 and 0 < raw < 1e-38):
        return None
    count = _bits(raw)
    if _bits(mode) != 2 or count <= 0 or count >= 2**22 - 1:
        return None
    return count - 2**21


def _rmssd(intervals):
    return sqrt(sum((a-b)**2 for a,b in zip(intervals,intervals[1:]))/(len(intervals)-1))


def clean_segments(pairs):
    """Exploratory fragments only. Never borrow neighbours from another run or report."""
    start=0
    run=[]
    for i,(ms,flag) in enumerate(pairs):
        if flag==0 and 0<ms<=2500:
            if not run:start=i
            run.append(ms)
        else:
            if len(run)>=31 and sum(run)>=30000:
                yield [start+1,len(run),sum(run),round(_rmssd(run),1)]
            run=[]
    if len(run)>=31 and sum(run)>=30000:
        yield [start+1,len(run),sum(run),round(_rmssd(run),1)]


def _covers(times, limit):
    return (bool(times) and times[0]<=limit and times[-1]>=60000-limit
            and all(0<b-a<=limit for a,b in zip(times,times[1:])))


def quiet_seconds(axes):
    bins=[[] for _ in range(60)]
    for t,*xyz in axes:
        if 0<=t<60000:bins[t//1000].append(xyz)
    return [len(block)>=7 and all(max(v)-min(v)<.55 for v in zip(*block)) for block in bins]


def _quiet(axes):
    return all(quiet_seconds(axes)) and _covers([r[0] for r in axes],250)


def optical_minute(samples,axes,pulse):
    """A strict 60 s optical PRV screen, never a substitute for ECG or SDK HRV.

    Inputs use millisecond offsets from minute start. No filled-in samples or
    dropped beats. Reject the whole minute on a timing or quality failure.
    """
    if len(samples)<1450 or len(samples)>1550 or any(v is None for _,v in samples):
        return None,'signal'
    t,x=zip(*samples)
    if not _covers(t,60) or any(b-a<22 for a,b in zip(t,t[1:])):
        return None,'sampling'
    if len(pulse)<45 or not _covers([row[0] for row in pulse],3000):
        return None,'pulse'
    bpm=median(v for _,v in pulse)
    if not 40<=bpm<=120:return None,'pulse'
    if not _quiet(axes):return None,'motion'
    period=60000/bpm
    # Locate the steep falling edge of the reflected signal. Refine its timing
    # with a local parabola, then check against the half-amplitude crossing.
    slope=[0,0]+[x[i-2]+2*x[i-1]-2*x[i+1]-x[i+2] for i in range(2,len(x)-2)]+[0,0]
    peaks=[]
    for i in range(3,len(x)-3):
        if slope[i]>0 and slope[i-1]<slope[i]>=slope[i+1]:
            if not peaks or t[i]-t[peaks[-1]]>.60*period:peaks.append(i)
            elif slope[i]>slope[peaks[-1]]:peaks[-1]=i
    peaks=[i for i in peaks if 400<=t[i]<59600]
    if len(peaks)<32 or t[peaks[0]]>400+1.5*period or t[peaks[-1]]<59600-1.5*period:
        return None,'cycles'
    strength=median(slope[i] for i in peaks)
    edges=[]
    halves=[]
    for i in peaks:
        a,b,c=slope[i-1:i+2]
        if not .35*strength<=b<=2.6*strength:return None,'shape'
        edge=t[i]+.5*(a-c)/(a-2*b+c)*(t[i+1]-t[i-1])/2
        edges.append(edge)
        left=max(range(i-4,i+1),key=x.__getitem__)
        right=min(range(i,i+6),key=x.__getitem__)
        mid=(x[left]+x[right])/2
        crossings=[j for j in range(left,right) if x[j]>=mid>x[j+1]]
        if len(crossings)!=1:return None,'shape'
        j=crossings[0]
        half=t[j]+(mid-x[j])*(t[j+1]-t[j])/(x[j+1]-x[j])
        if abs(half-edge)>65:return None,'shape'
        halves.append(half)
    intervals=[b-a for a,b in zip(edges,edges[1:])]
    reference=[b-a for a,b in zip(halves,halves[1:])]
    if any(not .70*period<=v<=1.30*period for v in intervals+reference):
        return None,'cycles'
    if abs(60000/median(intervals)-bpm)>max(3,bpm*.05):
        return None,'pulse disagreement'
    main,other=_rmssd(intervals),_rmssd(reference)
    if abs(main-other)>max(8,.2*main) or median(abs(a-b) for a,b in zip(intervals,reference))>15:
        return None,'timing disagreement'
    return [round(main,1),len(intervals),round(other,1)],None


def timing_quality(detail,session,excluded):
    counts=Counter()
    longest=0
    for _,status,pairs in detail.get('ibi',[]):
        run=0
        for ms,flag in pairs:
            run=run+1 if flag==0 and status==1 and 0<ms<=2500 else 0
            longest=max(longest,run)
            if flag==-999:counts['missingFlag']+=1
            elif flag!=0:counts['rejectedFlag']+=1
            elif status!=1 or ms<=0:counts['other']+=1
            else:counts['valid']+=1
    total=sum(counts.values())
    quiet=best=0
    for ok in detail.get('quietSeconds',[]):
        quiet=quiet+1 if ok else 0
        best=max(best,quiet)
    accepted=[]
    reasons=Counter()
    incomplete=not session['has_stop'] or session['missing_parts'] or session.get('interrupted',False)
    for t,result,reason in detail.get('opticalTiming',[]):
        if incomplete:reasons['incomplete']+=1
        elif any(x<t+60000 and y>t for x,y in excluded):reasons['awake or off wrist']+=1
        elif result is None:reasons[reason]+=1
        else:accepted.append([t,*result])
    return dict(sdk=any(s['id']==91000 for s in session['streams']),
                total=total,valid=counts['valid'],missingFlag=counts['missingFlag'],
                rejectedFlag=counts['rejectedFlag'],other=counts['other'],
                bestRun=longest,quietSeconds=best,
                excludedPrv=dict(reasons),incomplete=bool(incomplete)),accepted


def compare_green(raw, sdk):
    """Check the local packing hypothesis, not the accuracy of pulse intervals.

    Match exact values once, in order, within 125 ms of Samsung's timestamp.
    Low-entropy inputs and short overlap are not useful for identifying a channel.
    """
    observed=[(t,v) for t,q,v in sdk if q==0 and v is not None]
    if not raw or len(observed)<1500 or len({v for t,v in observed})<500:
        return None
    times=defaultdict(deque)
    for t,v in raw:times[v].append(t)
    offsets=[]
    previous=-1
    for t,v in observed:
        candidates=times[v]
        while candidates and (candidates[0]<t-125 or candidates[0]<=previous):
            candidates.popleft()
        if candidates and candidates[0]<=t+125:
            previous=candidates.popleft()
            offsets.append(previous-t)
    return dict(matches=len(offsets),total=len(observed),
                medianOffsetMs=median(offsets) if offsets else None)
