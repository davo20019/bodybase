"""Offline exploratory motion spectrum and quality-aware Samsung IBI summaries."""
from math import cos,sin,pi,sqrt
from functools import lru_cache
from statistics import median

@lru_cache(maxsize=2)
def kernels(n):
    out=[]
    for rate in range(5,37):
        w=2*pi*rate/240
        out.append(([cos(w*i) for i in range(n)],[sin(w*i) for i in range(n)]))
    return out

def spectrum(rows):
    # Detrend each axis before combining spectral power, not vector magnitude.
    n=len(rows)
    window=[.5-.5*cos(2*pi*i/(n-1)) for i in range(n)]
    times=[i-(n-1)/2 for i in range(n)]
    norm=sum(t*t for t in times)
    power=[0.]*32
    for axis in zip(*rows):
        mean=sum(axis)/n
        slope=sum(x*t for x,t in zip(axis,times))/norm
        tapered=[(x-mean-t*slope)*w for x,t,w in zip(axis,times,window)]
        for i,(c,s) in enumerate(kernels(n)):
            re=sum(map(float.__mul__,tapered,c))
            im=sum(map(float.__mul__,tapered,s))
            power[i]+=re*re+im*im
    idx=max(range(len(power)),key=power.__getitem__)
    return idx+5,power[idx]/max(1e-12,median(power)),power[idx]/max(1e-12,sum(power))

def motion_rate(rows):
    """One candidate per full, quiet minute. Never interpret absence as zero."""
    if not 500<=len(rows)<=750:return None
    bins=[[] for _ in range(240)]
    for ms,x,y,z in rows:
        bins[(ms%60000)//250].append((x,y,z))
    if any(not b or len(b)>5 for b in bins):return None
    for axis in zip(*(r[1:] for r in rows)):
        if max(axis)-min(axis)>.55:return None
    data=[tuple(sum(axis)/len(b) for axis in zip(*b)) for b in bins]
    rate,prom,frac=spectrum(data)
    if not 8<=rate<=30 or prom<12 or frac<.20:return None
    for part in (data[:120],data[120:]):
        check,p,f=spectrum(part)
        if abs(check-rate)>1 or p<5 or f<.12:return None
    return rate

def interval_stats(rows):
    """Rows are timestamped reports, not individual beat times."""
    values=[];squares=[];last=None;prev=None
    for t,status,pairs in rows:
        if last is None or t-last>2500 or t<=last:prev=None
        last=t
        if status!=1:prev=None;continue
        for ms,q in pairs:
            if q!=0 or ms<=0:
                prev=None
                continue
            values.append(ms)
            if prev is not None:squares.append((ms-prev)**2)
            prev=ms
    total=sum(len(pairs) for _,_,pairs in rows)
    return [len(values),median(values) if values else None,
            round(sqrt(sum(squares)/len(squares)),1) if len(squares)>=30 and len(values)>=.8*total else None]
