"""Read existing aggregate reports only. No refresh, training, file or network writes."""
from datetime import date
import json
from . import trends, air_summary

NOTES = {
    'cpap': 'Air11 therapy days end at noon. AHI is machine events per therapy hour. Leak percentiles in L/min are not mask-seal scores. Early totals can change. Missing fields are unknown.',
    'timing': 'RMSSD in ms. Keep SDK minutes, timed SDK batches, shared HRV and experimental optical PRV separate. No ECG inference.',
    'fragmentation': 'Awake intervals between adjacent sleep stages. Gaps, unclassified time and final waking are excluded.',
    'movement': 'Percent of well sampled unmarked minutes with at least five moving seconds. Movement alone does not imply waking.',
    'respiration': 'SD across at least five rates, breaths/min. Wrist motion estimates and shared measurements stay separate.',
    'waveform': 'Experimental optical swing in device counts and cycle duration in ms. Compare only with the same device and settings.',
    'oxygen': ('oxygen is the watch sleep average. oxygen_summary separates individual readings and Samsung intervals. '
               'Coverage includes awakenings within the staged window. Statistics use whole intervals, weighted by duration for the mean. '
               'Minima and maxima are reported only where supplied. Brief dips can be hidden. '
               'oxygen_pairs counts adjacent eligible averages and oxygen_change_min counts only the second interval of each pair. '
               'Falls are decreases of at least 3 percentage points. They cannot count apnea events.'),
    'recovery': 'Experimental average of within-person percentile ranks of lower pulse, less movement and higher same-source variability. Requires 7 comparable prior nights in 30 days. Not a clinical or training recommendation.',
}


def read_index(home):
    try:
        rows = json.loads((home/'reports'/'.dashboard.json').read_bytes())
        if not isinstance(rows,list) or not all(isinstance(r,dict) and date.fromisoformat(r['date']) for r in rows):
            raise ValueError
        return rows
    except (KeyError,TypeError,ValueError,OSError):
        return []


def insights(home,limit=14):
    rows = read_index(home)
    recent = rows[-max(1,min(90,limit)):]
    keys = ('date','coverage','final','interrupted','parts','baselineEligible','hr','oxygen','oxygen_summary','metrics','recovery')
    return dict(cpap_summaries=air_summary.recent(home,max(1,min(90,limit))),
                nights=[{k:r.get(k) for k in keys} for r in recent],
                last_report=rows[-1]['date'] if rows else None,
                notes=NOTES, status='ok' if any('metrics' in r for r in recent) else 'Refresh BodyReadout Dashboard on the Mac')


def history(home):
    rows=read_index(home)
    end=rows[-1]['date'] if rows else None
    return dict(through=end, calendar_days=trends(rows,end) if end else {},
                method='Medians and contributing night counts through the latest report. Windows overlap. Null means unavailable.',
                notes=NOTES)
