"""Read-only meal and glucose alignment. The reporting interface never reads image bytes."""
import json
from bisect import bisect_left, bisect_right
from datetime import datetime
from uuid import UUID

MINUTE = 60000
NUTRIENTS = dict(kcal=8000, carbs_g=1200, protein_g=600, fat_g=600, fiber_g=300)


def folder(home, key):
    if not isinstance(key, str) or str(UUID(key)) != key:
        raise ValueError
    path = home / 'meals' / key
    if path.parent.is_symlink() or path.is_symlink():
        raise ValueError
    return path


def read(path):
    if path.is_symlink():
        raise ValueError
    return json.loads(path.read_bytes())


def match(meals, readings):
    """Use measured times only. No reuse, no crossing another logged meal."""
    ordered = sorted(meals, key=lambda row: row['at'])
    readings = sorted(readings, key=lambda row: row['at'])
    times = [row['at'] for row in readings]
    used = set()
    for i, meal in enumerate(ordered):
        start = meal['at']
        previous = ordered[i-1]['at'] if i else 0
        following = ordered[i+1]['at'] if i+1 < len(ordered) else float('inf')
        for role, low, high, target in [('before', -30, 0, 0), ('after', 105, 135, 120)]:
            options = []
            begin = bisect_left(times, start + low*MINUTE)
            end = bisect_right(times, start + high*MINUTE)
            for row in readings[begin:end]:
                at = row['at']
                delta = (at-start)/MINUTE
                tag = row.get('when')
                if at in used or not previous < at < following or not low <= delta <= high:
                    continue
                if tag not in (None, role+'_meal'):
                    continue
                # Overlapping windows have no defensible time-only assignment.
                if tag is None and ((role == 'after' and following-at <= 30*MINUTE)
                                    or (role == 'before' and 105*MINUTE <= at-previous <= 135*MINUTE)):
                    continue
                options.append((tag is None, abs(delta-target), at, row['mg_dl']))
            meal[role] = None
            if options:
                inferred, _, at, value = min(options)
                used.add(at)
                meal[role] = dict(at=at, mg_dl=value, minutes=round((at-start)/MINUTE, 1),
                                  time_only=inferred)
        meal['delta_mg_dl'] = (meal['after']['mg_dl'] - meal['before']['mg_dl']
                               if meal['before'] and meal['after'] else None)
    return ordered[::-1]


def entries(home, *, private=False):
    from .meal_store import active, photo_count
    rows = []
    for path in (home/'meals').glob('*'):
        try:
            path = folder(home, path.name)
            data = read(path/'meal.json')
            at = data['at']
            if type(at) is not int or not 1500000000000 <= at <= 4000000000000:
                continue
            result = provenance = None
            if (path/'review.json').exists():
                status, result = 'reviewed', read(path/'review.json')
            elif (path/'analysis.json').exists():
                record = read(path/'analysis.json')
                status, result = 'estimated', record['nutrition']
                provenance = {k: record[k] for k in ('agent','model','analyzed_at')}
            elif (path/'estimate.json').exists():
                status, result = 'estimated', read(path/'estimate.json')
            else:
                status = 'claimed' if active(path) else 'pending'
            row = dict(at=at, local_time=datetime.fromtimestamp(at/1000).astimezone().isoformat(),
                       status=status, nutrition=result)
            if private:
                row.update(id=path.name, note=data['note'], provenance=provenance, photos=photo_count(data))
            rows.append(row)
        except (OSError, ValueError, TypeError, KeyError):
            continue
    return rows


def history(home, limit=60, *, private=False):
    from bodyreadout.glucose import readings
    rows = entries(home, private=private)
    tests, bad = readings(home/'glucose')
    return dict(meals=match(rows, tests)[:max(1,min(limit,180))], unreadable_glucose=bad,
                method='Measurement times in ms. Before 0–30 min prior, after 105–135 min from first bite. '
                       'Tagged readings preferred. Time-only links are tentative. Missing values stay empty. '
                       'Food and portions are estimates. No inference of cause, insulin dose or diagnosis.')
