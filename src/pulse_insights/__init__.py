"""Local, source-separated BodyReadout metrics. No model, network or device access."""
from datetime import date, timedelta
from statistics import median, pstdev

MINUTE = 60000


def middle(values):
    values = [v for v in values if v is not None]
    return round(median(values), 2) if values else None


def merge(ranges):
    spans = []
    for a, b in sorted(ranges):
        if b <= a:
            continue
        if spans and a <= spans[-1][1]:
            spans[-1][1] = max(spans[-1][1], b)
        else:
            spans.append([a, b])
    return spans


def intersects(intervals, a, b):
    return any(x < b and y > a for x, y in intervals)


def fragmentation(stages, away):
    """Count only known sleep → awake → sleep, never a stage gap or final wake."""
    sleep = merge((a,b) for a,k,b in stages if k in ('light','deep','REM','sleep'))
    wake = merge((a,b) for a,k,b in stages if k == 'awake')
    missing = merge(away + [[a,b] for a,k,b in stages if k == 'unknown'])
    if not sleep:
        return dict(awakenings=None, awake_min=None, staged_sleep_min=None, longest_sleep_min=None)
    # Unknown time and conflicting labels break continuity.
    bounds = sorted({t for pair in sleep+wake+missing for t in pair})
    runs = []
    for a,b in zip(bounds,bounds[1:]):
        s,w = intersects(sleep,a,b), intersects(wake,a,b)
        if s == w or intersects(missing,a,b):
            continue
        if runs and runs[-1][2] == s and runs[-1][1] == a:
            runs[-1][1] = b
        else:
            runs.append([a,b,s])
    asleep = [b-a for a,b,s in runs if s]
    pauses = [b-a for i,(a,b,s) in enumerate(runs)
              if not s and i and i+1<len(runs) and runs[i-1][1]==a and runs[i+1][0]==b]
    return dict(awakenings=len(pauses) if asleep else None,
                awake_min=round(sum(pauses)/MINUTE,1) if asleep else None,
                staged_sleep_min=round(sum(asleep)/MINUTE,1) if asleep else None,
                longest_sleep_min=round(max(asleep)/MINUTE,1) if asleep else None)


def oxygen(series, excluded, span):
    # Compare adjacent reported interval means only. A min/max range has no time order.
    prev = None
    drops = pairs = duration = 0
    for a,b,v,low,high in sorted(set(map(tuple,series))):
        if not (0 <= a < b <= span and v is not None and 0 < v <= 100) or intersects(excluded,a,b):
            prev = None
            continue
        if prev and 0 <= a-prev[0] <= 30000:
            pairs += 1
            drops += prev[1]-v >= 3
            duration += b-a
        prev = (b,v)
    return dict(oxygen_pairs=pairs, oxygen_falls=drops if pairs else None,
                oxygen_change_min=round(duration/MINUTE,1),
                oxygen_falls_per_hour=round(drops*3600000/duration,2) if duration>=3600000 and pairs>=5 else None)


def nightly(d):
    """Reduce a finalized night to values safe to put in the local summary index."""
    if not d['final'] or d['parts'] or not d['baselineEligible']:
        return {}
    e = d['extras']
    away = d['contact']
    blocked = merge(d['awake'] + away)
    span = d['span']
    def usable(t, length=1):
        return 0 <= t <= span-length and not intersects(blocked,t,t+length)
    m = fragmentation(e.get('stage',[]), away)
    m.update(oxygen(d['series'],blocked,span))
    # SDK batches have only one common timestamp. Do not turn them into minute data.
    sdk = [r[3] for r in e.get('ibi',[]) if r[3] is not None and usable(r[0],MINUTE)]
    batches = [r[5] for r in e.get('beatBatches',[]) if r[5] is not None and not r[6]
               and usable(r[0],r[1]-r[0])]
    imported = [v for t,v in e.get('hrv',[]) if v>=0 and usable(t)]
    optical = [r[1] for r in e.get('opticalPrv',[]) if usable(r[0],MINUTE)]
    m.update(sdk_rmssd_ms=middle(sdk), sdk_minutes=len(sdk),
             batch_rmssd_ms=middle(batches), sdk_batches=len(batches),
             shared_rmssd_ms=middle(imported), shared_samples=len(imported),
             optical_prv_ms=middle(optical), optical_minutes=len(optical))
    waves = e.get('waveform',[])
    m.update(wave_swing_counts=middle(v for t,v,_ in waves),
             wave_period_ms=middle(v for t,_,v in waves), wave_minutes=len(waves))
    movement = [(t,n) for t,n in e.get('movementSeconds',[]) if usable(t,MINUTE)]
    active = [t for t,n in movement if n >= 5]
    bouts = sum(i==0 or t-active[i-1] != MINUTE for i,t in enumerate(active))
    m.update(motion_minutes=len(movement), active_minutes=len(active) if movement else None,
             movement_bouts=bouts if movement else None,
             moving_pct=round(100*len(active)/len(movement),2) if len(movement)>=30 else None)
    for source, key in [('motion','motionRate'),('shared','respiration')]:
        rates = [v for t,v in sorted(set(map(tuple,e.get(key,[]))))
                 if v>0 and usable(t,MINUTE if key=='motionRate' else 1)]
        m[source+'_breath_samples'] = len(rates)
        m[source+'_breaths_min'] = middle(rates)
        m[source+'_breath_sd'] = round(pstdev(rates),2) if len(rates)>=5 else None
    m['wrist_c'] = middle(v for t,v in e.get('watchSkin',[]) if usable(t,MINUTE))
    return m


def window(rows, end, days):
    last = date.fromisoformat(end)
    first = (last - timedelta(days=days-1)).isoformat()
    return [r for r in rows if first <= r['date'] <= end and r.get('baselineEligible') and r.get('metrics')]


def recovery(row, earlier):
    """Experimental percentile of three same-source nightly signals, relative to self."""
    m = row.get('metrics',{})
    def vector(r, source):
        x = r.get('metrics',{})
        if (not r.get('baselineEligible') or r.get('hr') is None or r['coverage']<80
                or x.get('moving_pct') is None or x['motion_minutes'] < max(60,r['span']/120000)
                or x.get(source+'_minutes',0)<30):
            return None
        return [-r['hr'], -x['moving_pct'], x['sdk_rmssd_ms' if source=='sdk' else 'optical_prv_ms']]
    prior = window(earlier,row['date'],31)
    best = dict(score=None, prior_nights=0, timing=None)
    for source in ('sdk','optical'):
        now = vector(row,source)
        if now is None:
            continue
        ref = [v for r in prior if r['date'] < row['date'] and (v:=vector(r,source)) is not None]
        if len(ref)>=7:
            ranks = [round(100*sum((p[i]<v)+.5*(p[i]==v) for p in ref)/len(ref),1)
                     for i,v in enumerate(now)]
            return dict(score=round(sum(ranks)/3),prior_nights=len(ref),timing=source,
                        component_percentiles=dict(zip(('lower_pulse','less_motion','higher_variability'),ranks)))
        if best['timing'] is None or len(ref)>best['prior_nights']:
            best.update(prior_nights=len(ref), timing=source)
    return best


def trends(rows, end):
    """Calendar windows ending on a local wake date. Empty observations never become zeros."""
    result = {}
    for days in (7,30,90):
        group = window(rows,end,days)
        summary = {}
        for key in ('hr','sdk_rmssd_ms','batch_rmssd_ms','shared_rmssd_ms','optical_prv_ms',
                    'oxygen','moving_pct','awake_min','motion_breath_sd','shared_breath_sd','wrist_c'):
            vals = [v for r in group if (v:=r.get(key,r['metrics'].get(key))) is not None]
            summary[key] = dict(median=middle(vals), nights=len(vals))
        result[str(days)] = summary
    return result
