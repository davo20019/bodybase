"""Private, offline summaries and optional raw JSONL export. No clinical classifiers."""
import argparse
from array import array
from wrist_timing import raw_green, optical_minute, compare_green, quiet_seconds
import csv
import gzip
import json
import math
import os
import statistics
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path

from archive import parts
from night_signals import interval_stats,motion_rate
from sound_data import merge
from oxygen_data import series_rows,possible_summaries,merge_oxygen,point_rows,snapshots,DIRECT
from wifi_receiver import HOME

UNITS = {
    1:"m/s²",2:"µT",4:"rad/s",5:"lux",6:"hPa",9:"m/s²",10:"m/s²",11:"rotation vector",
    12:"% RH",13:"°C",14:"µT incl. bias",15:"rotation vector",16:"rad/s incl. bias",
    18:"step event",19:"cumulative steps",20:"rotation vector",21:"bpm",26:"wrist tilt",
    31:"beat confidence",34:"0 off / 1 on",35:"m/s² incl. bias",69682:"vendor values, unknown units",
    91000:"bpm, count, interval ms/status pairs",91001:"skin °C, ambient °C",
    91002:"ECG mV, sequence, lead off",91003:"green, red, IR counts, green/red/IR statuses",
    91004:"green PPG ADC counts"
}
FIELDS = ['wake_date','cpap','hours_used','machine_ahi','leak_l_min','leak_definition',
          'remembered_wakings','rested_1_to_5','notes','watch_session']


def stamp(ms):
    return datetime.fromtimestamp(ms/1000, timezone.utc).isoformat(timespec='milliseconds')


def median(values):
    return None if not values else round(statistics.median(values),3)


def summarize(folder, raw=None, details=None):
    first = None
    counts = defaultdict(int)
    mins = defaultdict(lambda:dict(hr=[],motion=[],light=[],off_body=[],screen_off=0,ticks=0))
    all_hr = []
    ibi=defaultdict(list)
    batch_ends={}
    axes=defaultdict(list)
    # Compact per-minute arrays keep a long 25 Hz night out of Python object lists.
    optical=defaultdict(lambda:array('i'))
    pulse_clock=defaultdict(list)
    trial_raw=[]
    timing=details is not None and details.get('timingRequested')
    if details is not None:details['ibi']=[]
    duration_ns = 0
    missing_parts = 0
    next_part = 0
    last_part = False
    for meta, body in parts(folder):
        if first is None:
            first = meta
            if details is not None and meta.get('benchmark')=='green-ppg-v1' and meta.get('breathStartMs')==10000:
                details['breathStartMs']=10000
                details['breathId']=meta.get('breathId')
        if meta['session'] != first['session'] or meta['sensors'] != first['sensors']:
            raise ValueError('Inconsistent recording')
        missing_parts += meta['part'] - next_part
        next_part = meta['part']+1
        last_part = meta['final']
        for line in body.splitlines():
            fields=line.split()
            ns,idx,quality=map(int,fields[:3])
            duration_ns = max(ns, duration_ns)
            bucket = mins[max(ns,0)//60_000_000_000]
            if idx==-5 and details is not None and len(fields)==7 and meta.get('benchmark')=='green-ppg-v1':
                details.setdefault('trialWindows',[]).append((ns//1000000,quality,*map(int,fields[3:])))
            if idx==-4 and len(fields)==4:
                batch_ends[ns//1000000]=int(fields[3])
            if idx==-3 and details is not None and len(fields)==7:
                details['battery'].append([ns//1000000,*map(int,fields[3:])])
            if idx == -1:
                if details is not None and (timing or meta.get('benchmark')=='green-ppg-v1'):
                    details.setdefault('trialTicks',[]).append((ns//1000000,int(fields[3])))
                bucket['ticks'] += 1
                bucket['screen_off'] += int(fields[3]==b'1')
                continue
            if idx < 0:
                continue
            stream=meta['sensors'][idx]
            counts[idx] += 1
            sensor=stream['id']
            if sensor==91000 and ns>=0 and meta['mode']=='night' and len(fields)>=5:
                n=int(fields[4])
                if n>=0 and len(fields)==5+2*n:
                    pairs=list(zip(map(int,fields[5::2]),map(int,fields[6::2])))
                    ibi[ns//60000000000].append((ns//1000000,quality,pairs))
                    if details is not None:
                        details['ibi'].append((ns//1000000,quality,pairs))
            if sensor==91001 and ns>=0 and meta['mode']=='night' and len(fields)==5 and details is not None:
                values=[v if math.isfinite(v) else None for v in map(float,fields[3:])]
                details.setdefault('skinSamples',[]).append((ns//1000000,quality,*values))
            if sensor==91004 and ns>=0 and len(fields)==4 and details is not None:
                v=float(fields[3])
                details.setdefault('green',[]).append((ns//1000000,quality,v if math.isfinite(v) else None))
            if timing and sensor==69682 and ns>=0 and meta['mode']=='night':
                minute,offset=divmod(ns//1000000,60000)
                value=raw_green(stream,quality,fields[3:])
                if value is not None and meta.get('benchmark')=='green-ppg-v1':
                    trial_raw.append((ns//1000000,value))
                optical[minute].extend((offset,value if value is not None else -2147483648))
            if sensor not in (1,5,21,34) and raw is None:
                continue
            values=[float(x) for x in fields[3:]]
            if raw is not None:
                event={'session':meta['session'],'epoch_ns':str(meta['epoch_ms']*1_000_000+ns),
                       'offset_ns':ns,'sensor':stream['type'],'name':stream['name'],
                       'accuracy':quality,'unit':UNITS.get(sensor,'unspecified'),
                       'values':[v if math.isfinite(v) else None for v in values]}
                raw.write(json.dumps(event,allow_nan=False,separators=(',',':'))+'\n')
            if details is not None and sensor==34 and values:
                details['contact'].append((ns//1000000,values[0]))
            if ns<0 or not values or not all(map(math.isfinite,values)):
                continue
            if sensor==21 and quality>0 and values[0]>0:
                bucket['hr'].append(values[0])
                all_hr.append((ns,values[0]))
                if timing:
                    minute,offset=divmod(ns//1000000,60000)
                    pulse_clock[minute].append((offset,values[0]))
            elif sensor==1 and len(values)>=3:
                if details is not None and (details.get('motionRequested') or timing) and meta['mode']=='night':
                    sample=(ns//1000000,*values[:3])
                    axes[ns//60000000000].append(sample)
                    if meta.get('benchmark')=='green-ppg-v1':
                        details.setdefault('opticalMotion',[]).append(sample)
                bucket['motion'].append(math.hypot(*values[:3]))
            elif sensor==5:
                bucket['light'].append(values[0])
            elif sensor==34:
                bucket['off_body'].append(int(values[0]==0))
    if first is None:
        return None
    if trial_raw:
        details['rawComparison']=compare_green(trial_raw,details.get('green',[]))
    if details is not None:details['batchEnds']=batch_ends
    duration = duration_ns / 1e9
    all_hr.sort()
    if details is not None:
        details['pulse']=[(ns//1000000,v) for ns,v in all_hr]
    times=[0]+[t for t,_ in all_hr]+[duration_ns]
    streams=[dict(s,unit=UNITS.get(s['id'],'unspecified'),samples=counts[i])
             for i,s in enumerate(first['sensors'])]
    rows=[]
    for i in range(max(1,math.ceil(duration/60))):
        item = mins[i]
        # Long SDK batches belong to their own time span, not the first minute.
        n,interval,rmssd=interval_stats(sorted(row for row in ibi[i] if len(row[2])<=4 and row[0] not in batch_ends))
        if timing:
            motion=[(t-i*60000,x,y,z) for t,x,y,z in axes[i]]
            detail_seconds=quiet_seconds(motion)[:min(60,int(duration-i*60))]
            details.setdefault('quietSeconds',[]).extend(detail_seconds)
            # Exclude poorly sampled minutes instead of treating gaps as movement.
            counts=[0]*60
            for t,*_ in motion:
                if 0<=t<60000:counts[t//1000]+=1
            if len(detail_seconds)==60 and min(counts)>=7:
                details.setdefault('movementSeconds',[]).append([i*60000,60-sum(detail_seconds)])
        if i in optical and (i+1)*60<=duration:
            readings=iter(optical.pop(i))
            samples=[(t,None if v==-2147483648 else v) for t,v in zip(readings,readings)]
            result,reason=optical_minute(samples,motion,pulse_clock[i])
            details.setdefault('opticalTiming',[]).append([i*60000,result,reason])
            if result is not None:
                from optical_rate import _cycles
                cycles=_cycles(samples,statistics.median(v for _,v in pulse_clock[i]))
                if len(cycles)>=30:
                    details.setdefault('waveform',[]).append([i*60000,
                        round(statistics.median(c[1] for c in cycles),1),
                        round(statistics.median(c[3] for c in cycles),1)])
        if details is not None and details.get('motionRequested'):
            rate=motion_rate(axes.pop(i,[]))
            if rate is not None:details.setdefault('motionRate',[]).append([i*60000,rate])
        rows.append(dict(minute=i,ibi_count=n,ibi_ms=interval,rmssd_ms=rmssd,utc=stamp(first['epoch_ms']+60000*i),
                         pulse_bpm=median(item['hr']),pulse_events=len(item['hr']),
                         movement_sd=round(statistics.pstdev(item['motion']),4) if len(item['motion'])>1 else None,
                         accel_samples=len(item['motion']),light_lux=median(item['light']),
                         screen_off_ticks=item['screen_off'],ticks=item['ticks'],
                         off_body_events=sum(item['off_body'])))
    return dict(session=first['session'],mode=first['mode'],start_utc=stamp(first['epoch_ms']),
                benchmark=first.get('benchmark')=='green-ppg-v1',
                breathingCheck=first.get('benchmark')=='green-ppg-v1' and first.get('breathStartMs')==10000,
                start_local=datetime.fromtimestamp(first['epoch_ms']/1000).astimezone().isoformat(timespec='seconds'),
                duration_s=round(duration,2),has_stop=last_part,missing_parts=missing_parts,
                interrupted=last_part and meta.get('interrupted') is True,
                max_pulse_gap_s=round(max(b-a for a,b in zip(times,times[1:]))/1e9,2),
                typical_pulse_bpm=median([v for _,v in all_hr]),streams=streams,minutes=rows)


def collect(home=HOME,raw=None,*,progress=None):
    sessions=[]
    folders=[folder for folder in (home/'sessions').glob('*') if folder.is_dir()]
    for index,folder in enumerate(folders):
        if progress:progress(index,len(folders))
        row=summarize(folder,raw)
        if row:
            if row['mode']=='night':
                note=home/'observations'/(folder.name+'.json')
                if note.exists():
                    row['watchSummary']=json.loads(note.read_bytes())
            sessions.append(row)
    return sorted(merge_oxygen(home,merge(home,sessions)),key=lambda x:x['start_utc'],reverse=True)


def nights(home=HOME):
    path=home/'nights.csv'
    if not path.exists():
        return []
    with path.open(newline='',encoding='utf-8-sig') as f:
        return list(csv.DictReader(f))


def export(home,include_raw=False):
    out=home/'exports'
    out.mkdir(parents=True,exist_ok=True,mode=0o700)
    if include_raw:
        with gzip.open(out/'events.jsonl.gz','wt',encoding='utf-8') as raw:
            data=collect(home,raw)
    else:
        data=collect(home)
    with (out/'sessions.json').open('w') as f:
        json.dump(data,f,allow_nan=False,ensure_ascii=False)
    with (out/'minutes.csv').open('w',newline='') as f:
        fields=['session','mode','minute','utc','pulse_bpm','pulse_events','ibi_count','ibi_ms','rmssd_ms','movement_sd','accel_samples',
                'light_lux','screen_off_ticks','ticks','off_body_events','sound_windows','sound_unavailable','snore_s','cough_s','oxygen_count','spo2_pct']
        writer=csv.DictWriter(f,fieldnames=fields)
        writer.writeheader()
        for session in data:
            for row in session['minutes']:
                writer.writerow(dict(row,session=session['session'],mode=session['mode']))
    with (out/'beat_intervals.csv').open('w',newline='') as f, (out/'watch_skin.csv').open('w',newline='') as sf:
        skin=csv.writer(sf)
        skin.writerow(['session','report_utc','status','skin_c','ambient_c'])
        w=csv.writer(f)
        w.writerow(['session','report_utc','batch_last_report_utc','ordinal_in_report','interval_ms','interval_status','heart_status'])
        for row in data:
            if row['mode']!='night' or not any(s['id'] in (91000,91001) for s in row['streams']):continue
            ends={}
            for meta,body in parts(home/'sessions'/row['session']):
                skin_indices={str(i).encode() for i,s in enumerate(meta['sensors']) if s['id']==91001}
                indices={str(i).encode() for i,s in enumerate(meta['sensors']) if s['id']==91000}
                for line in body.splitlines():
                    fields=line.split()
                    if fields[1] in skin_indices and len(fields)==5:
                        t=stamp(meta['epoch_ms']+int(fields[0])//1000000)
                        skin.writerow([row['session'],t,int(fields[2]),*[v if math.isfinite(v) else None for v in map(float,fields[3:])]])
                        continue
                    if fields[1]==b'-4':ends[fields[0]]=stamp(meta['epoch_ms']+int(fields[3]))
                    if fields[1] not in indices or len(fields)<5:continue
                    n=int(fields[4])
                    if len(fields)!=5+2*n:continue
                    t=stamp(meta['epoch_ms']+int(fields[0])//1000000)
                    for i in range(n):
                        w.writerow([row['session'],t,ends.get(fields[0],''),i,int(fields[5+2*i]),int(fields[6+2*i]),int(fields[2])])
    with (out/'optical_breathing.csv').open('w',newline='') as f, (out/'wrist_variability.csv').open('w',newline='') as vf:
        writer=csv.writer(f)
        timing=csv.writer(vf)
        timing.writerow(['session','source','window_start_utc','window_end_utc','interval_count','rmssd_ms',
                         'first_ordinal_in_batch','run_duration_ms','end_estimated','optical_crosscheck_ms'])
        writer.writerow(['session','start_utc','end_utc','estimated_breaths_per_minute','evidence_or_exclusion','quiet_seconds','confidence','shared_optical_peaks_cycles_per_minute'])
        for row in data:
            if row['mode']!='night':continue
            from morning import analyze
            doc=analyze(home,home/'sessions'/row['session'],{})
            e=doc['extras']
            def when(t):return stamp(doc['base']+t)
            for a,_,n,v in e.get('ibi',[]):
                if v is not None:timing.writerow([row['session'],'sdk_minute',when(a),when(a+60000),n,v,None,None,False,None])
            for a,b,_,n,_,v,estimated in e.get('beatBatches',[]):
                if v is not None:timing.writerow([row['session'],'sdk_batch',when(a),when(b),n,v,None,None,estimated,None])
            for a,b,ordinal,n,ms,v,estimated in e.get('beatRuns',[]):
                timing.writerow([row['session'],'sdk_run_within_batch',when(a),when(b),n,v,ordinal,ms,estimated,None])
            for a,v,n,check in e.get('opticalPrv',[]):
                timing.writerow([row['session'],'experimental_prv',when(a),when(a+60000),n,v,None,None,False,check])
            if not row.get('benchmark'):continue
            optical=e['optical']
            for (start,end,value,reason),quality in zip(optical['estimates'],optical['quality']):
                writer.writerow([row['session'],stamp(doc['base']+start),stamp(doc['base']+end),value,reason,
                    quality.get('quietSeconds'),quality['confidence'],'|'.join(map(str,quality.get('rhythms',[])))])
    with (out/'skin_intervals.csv').open('w',newline='') as f:
        w=csv.writer(f);w.writerow(['start_utc','end_utc','skin_c','low_c','high_c'])
        for file in sorted((home/'health').glob('*-skin-series.json')):
            for a,b,v,low,high in json.loads(file.read_bytes())['records']:
                w.writerow([stamp(a),stamp(b),v,low,high])
    with (out/'respiratory_rate.csv').open('w',newline='') as f:
        w=csv.writer(f);w.writerow(['utc','breaths_per_minute','source'])
        for file in sorted((home/'health').glob('*-respiration.json')):
            for a,v in json.loads(file.read_bytes())['records']:w.writerow([stamp(a),v,'Samsung Health via Health Connect'])
    with (out/'oxygen_intervals.csv').open('w',newline='') as f:
        writer=csv.writer(f)
        writer.writerow(['start_utc','end_utc','spo2_percent','min_pct','max_pct','source'])
        for a,b,v,low,high in series_rows(home):
            writer.writerow([stamp(a),stamp(b),v,low,high,'Samsung Health Data SDK'])
    with (out/'oxygen.csv').open('w',newline='') as f:
        writer=csv.writer(f)
        writer.writerow(['timestamp_utc','epoch_ms','spo2_percent','source','interpretation'])
        direct={(t,v) for doc in snapshots(home) if doc['source']==DIRECT for t,v in doc['records']}
        points=point_rows(home)
        markers=possible_summaries(home,points)
        for t,value in points:
            source='Galaxy Watch · Samsung Sensor SDK' if (t,value) in direct else 'Samsung Health via Health Connect'
            writer.writerow([stamp(t),t,value,source,'possible sleep summary' if t in markers else 'spot check' if (t,value) in direct else 'timestamped record'])
    return data


if __name__=='__main__':
    os.umask(0o077)
    p=argparse.ArgumentParser()
    p.add_argument('--raw',action='store_true',help="Also export the full sensor event stream")
    args=p.parse_args()
    rows=export(HOME,args.raw)
    print(f"Exported {len(rows)} recordings to {HOME/'exports'}")
