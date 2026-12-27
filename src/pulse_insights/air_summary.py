"""Private, read-only projection of Air11 noon-to-noon records."""
from datetime import datetime, timezone, timedelta
import json

DAY = 86400000
LIMITS = {'offset_min': (-840, 840), 'minutes': (1, 1500),
          'start': (1577836800000, 4102444800000), 'end': (1577836800000, 4102444800000),
          'ahi_x100': (0, 36000), 'leak50_cls': (0, 1000), 'leak95_cls': (0, 1000)}


def validate(doc):
    if (not isinstance(doc, dict) or set(doc) != {'kind','at','days'}
            or doc['kind'] != 'cpap-summary-v1' or type(doc['at']) is not int
            or not 1577836800000 <= doc['at'] < 4102444800000
            or not isinstance(doc['days'],list) or not 1 <= len(doc['days']) <= 5):
        raise ValueError
    seen = set()
    for r in doc['days']:
        if (not isinstance(r,dict) or not {'minutes','start','end'} <= r.keys() <= LIMITS.keys()
                or any(type(v) is not int or not LIMITS[k][0] <= v <= LIMITS[k][1] for k,v in r.items())
                or r['end'] - r['start'] != DAY or r['start'] in seen
                or not -3600000 <= doc['at'] - r['start'] <= 5*DAY
                or r.get('leak50_cls',0) > r.get('leak95_cls',1000)):
            raise ValueError
        seen.add(r['start'])


def recent(home,limit=14):
    """Newest snapshot per therapy day. Keep missing metrics distinct from zeros."""
    folder = home/'cpap-summaries'
    latest = {}
    if folder.is_symlink() or (limit is not None and limit < 1):
        return []
    for f in sorted(folder.glob('*.json'),reverse=True):
        if f.is_symlink() or not f.stem.isdecimal():
            continue
        try:
            doc=json.loads(f.read_bytes())
            validate(doc)
            if f.stem != str(doc['at']):
                continue
        except (OSError,ValueError,TypeError):
            continue
        for day in doc['days']:
            end=day['end']
            local=datetime.fromtimestamp(end/1000,timezone.utc)
            if 'offset_min' in day:
                local+=timedelta(minutes=day['offset_min'])
            else:
                local=local.astimezone()
            date=local.date().isoformat()
            if date in latest:
                continue
            # Leak on the wire is hundredths of L/s. myAir mask-seal points
            # are not a field in this record and must never be inferred.
            latest[date]=dict(date=date,period_start=day['start'],period_end=end,
                fetched=doc['at'],before_noon=doc['at']<end, minutes=day['minutes'],
                ahi=day['ahi_x100']/100 if 'ahi_x100' in day else None,
                leak_median_l_min=day['leak50_cls']*60/100 if 'leak50_cls' in day else None,
                leak_p95_l_min=day['leak95_cls']*60/100 if 'leak95_cls' in day else None,
                source='Air11 daily summary')
        if limit is not None and len(latest)>=limit:
            break
    return [latest[k] for k in sorted(latest,reverse=True)[:limit]]


def for_night(night, days):
    """Attach a separate machine day only if the watch night falls within it."""
    for row in days:
        if (row['date']==night.get('date') and 'base' in night and 'span' in night
                and row['period_start']<=night['base']<night['base']+night['span']<=row['period_end']):
            return dict(night,airDay=row)
    return night
