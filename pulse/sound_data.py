"""Join short, local sound scores to watch minutes by UTC time."""
import json
from datetime import datetime
from bisect import bisect_left

def merge(home,records):
    frames={}
    for file in sorted((home/'sound').glob('*/*.json')):
        try:
            doc=json.loads(file.read_bytes())
            for f in doc['frames']:
                frames[f[0]]=f[1:]
        except (ValueError,OSError,KeyError,TypeError,IndexError):
            continue
    times=sorted(frames)
    for r in records:
        if r['mode']!='night':
            continue
        base=round(datetime.fromisoformat(r['start_utc']).timestamp()*1000)
        stop=base+round(r['duration_s']*1000)
        for row in r['minutes']:
            start=base+row['minute']*60000
            selected=[frames[t] for t in times[bisect_left(times,start):bisect_left(times,min(stop,start+60000))]]
            good=[f for f in selected if len(f)==3]
            # Approximate seconds in high-scoring windows. Never infer pauses from missing audio.
            row.update(sound_windows=len(good),sound_unavailable=len(selected)-len(good),
                       snore_s=round(.975*sum(f[0]>=5000 for f in good),2) if good else None,
                       cough_s=round(.975*sum(f[1]>=5000 for f in good),2) if good else None)
    return records

def latest_sound(home):
    """Newest time slice only. No room audio or active-session guesses."""
    folder=home/'sound'
    if not folder.exists():
        return None
    paths=sorted(folder.glob('*/*.json'),key=lambda p:p.stat().st_mtime,reverse=True)
    frames={}
    for path in paths[:6]:
        try:
            for row in json.loads(path.read_bytes())['frames']:
                frames[row[0]]=row[1:]
        except (ValueError,OSError,KeyError,TypeError,IndexError):
            continue
    if not frames:return None
    end=max(frames)
    last=[v for k,v in frames.items() if end-60000<k<=end]
    good=[f for f in last if len(f)==3]
    return dict(end=end,received=len(last),usable=len(good),
                snore_s=round(sum(v[0]>=5000 for v in good)*.975,1) if good else None)
