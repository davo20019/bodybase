"""Private QN acquisition and on-demand calculations. Never rewrite measured data."""
from datetime import date, datetime
import json
import os
from pathlib import Path
import re
import tempfile

from reading_store import store_reading
from third_party.renpho.body_metrics import BodyMetrics, Sex, calculate_body_fat

SOURCE = 'RENPHO ES-CS20M'
PROFILE = 'body-profile.json'
MODEL = 'QN 0x04 · local v1'


def validate_weight(data):
    if (not isinstance(data,dict) or set(data) != {'kind','at','kg','source'}
            or data['kind'] != 'weight-v1' or data['source'] != SOURCE
            or type(data['at']) is not int or not 0 < data['at'] <= 253402300799999
            or type(data['kg']) not in (int,float) or not 0.01 <= data['kg'] <= 180
            or round(data['kg'],2) != data['kg']):
        raise ValueError


def decode(data):
    """Decode only checksummed final QN frames. Keep the original bytes for later models."""
    if (not isinstance(data,dict) or set(data) != {'kind','at','kg','source','encoded','frame','battery_pct','firmware'}
            or data['kind']!='scale-v1' or type(data['encoded']) is not bool
            or not isinstance(data['frame'],str) or not re.fullmatch('[0-9a-f]{22,30}',data['frame'])
            or len(data['frame'])%2):
        raise ValueError
    weight=dict(kind='weight-v1',at=data['at'],kg=data['kg'],source=data['source'])
    validate_weight(weight)
    battery,firmware=data['battery_pct'],data['firmware']
    if battery is not None and (type(battery) is not int or not 0<=battery<=100):
        raise ValueError
    if firmware is not None and (not isinstance(firmware,str) or not re.fullmatch(r'[a-zA-Z0-9._ +()/-]{1,40}',firmware)):
        raise ValueError
    b=bytes.fromhex(data['frame'])
    if b[:3]!=bytes((16,len(b),255)) or sum(b[:-1])%256!=b[-1]:
        raise ValueError
    basic=len(b)==11 and b[5]==1
    if not basic and not (len(b) in (14,15) and b[4]==2):
        raise ValueError
    def field(i):
        return int.from_bytes(b[i:i+2],'big')
    if field(3 if basic else 5)/100 != weight['kg']:
        raise ValueError
    offset=6 if basic else 7
    values=[field(offset),field(offset+2)]
    values=[None if data['encoded'] or v in (0,65535) else v for v in values]
    # No user profile is ever sent to the device. Never attribute a returned
    # body-fat field (possibly from a different profile) to the current user.
    return weight,dict(protocol='basic' if basic else 'extended',resistance_1=values[0],
        resistance_2=values[1],encoded=data['encoded'],battery_pct=battery,firmware=firmware)


def store_scale(root,data):
    weight,_=decode(data)
    # Each file is private and atomic. A retry after either publish is idempotent.
    # Send the receiver ACK only after BOTH file and directory syncs complete.
    store_reading(root/'weight',weight)
    store_reading(root/'scale',data)


def age_on(birth,day):
    # A February 29 birthday advances on March 1 in non-leap years.
    return day.year-birth.year-((day.month,day.day)<(birth.month,birth.day))


def profile_date(value):
    if not isinstance(value,str):
        raise ValueError
    day=date.fromisoformat(value)
    if value!=day.isoformat():
        raise ValueError
    return day


def check_profile(p,*,legacy=False):
    fields={'height_cm','sex','athlete'} | ({'age','as_of'} if legacy else {'date_of_birth'})
    if (not isinstance(p,dict) or set(p)!=fields
            or type(p['height_cm']) not in (int,float) or not 100<=p['height_cm']<=250
            or p['sex'] not in ('female','male') or type(p['athlete']) is not bool):
        raise ValueError
    if legacy:
        profile_date(p['as_of'])
        if type(p['age']) is not int or not 18<=p['age']<=120:
            raise ValueError
    elif not 18<=age_on(profile_date(p['date_of_birth']),date.today())<=120:
        raise ValueError
    return p


def save_profile(home,p):
    target=home/PROFILE
    if p is None:
        target.unlink(missing_ok=True)
        return
    check_profile(p)
    with tempfile.NamedTemporaryFile(dir=home,suffix='.tmp',delete=False) as f:
        tmp=Path(f.name)
        try:
            f.write(json.dumps(p,allow_nan=False).encode())
            f.flush()
            os.fsync(f.fileno())
            f.close()
            os.replace(tmp,target)
        finally:
            tmp.unlink(missing_ok=True)


def load_profile(home):
    target=home/PROFILE
    if target.is_symlink() or not target.exists():
        return None
    try:
        p=json.loads(target.read_bytes())
        return check_profile(p,legacy=isinstance(p,dict) and 'age' in p)
    except (ValueError,KeyError,TypeError,OSError):
        return None


def estimates(row,p):
    if not p:return {}
    kg=row['kg']
    h=p['height_cm']/100
    result={'bmi':round(kg/(h*h),1)}
    resistance=row.get('resistance_1') or row.get('resistance_2')
    if not resistance:return result
    day=datetime.fromtimestamp(row['at']/1000).date()
    if 'date_of_birth' in p:
        age=age_on(date.fromisoformat(p['date_of_birth']),day)
    else:
        # Retain previous estimates until the owner supplies a real birth date.
        base=date.fromisoformat(p['as_of'])
        age=p['age']+int((day-base).days/365.2425)
    if not 18<=age<=120:return result
    sex=Sex.Male if p['sex']=='male' else Sex.Female
    fat=calculate_body_fat(kg,h,age,sex,resistance,algorithm=4,athlete=p['athlete'])
    if not 0<fat<100:return result
    m=BodyMetrics(kg,h,age,sex,fat)
    if not 0<m.muscle_mass<m.fat_free_mass<kg:return result
    result.update(fat_pct=fat,fat_kg=round(kg*fat/100,2),lean_kg=m.fat_free_mass,
        water_pct=m.body_water_percentage,skeletal_pct=m.skeletal_muscle_percentage,
        muscle_kg=m.muscle_mass,bone_kg=m.bone_mass,protein_pct=m.protein_percentage,
        bmr=m.basal_metabolic_rate)
    return result


def history(home):
    p=load_profile(home)
    rows=[]
    issues=0
    for file in (home/'weight').glob('*.json'):
        try:
            if file.is_symlink():raise ValueError
            weight=json.loads(file.read_bytes())
            validate_weight(weight)
            if file.stem!=str(weight['at']):raise ValueError
        except (OSError,ValueError,TypeError):
            issues+=1
            continue
        row={'at':weight['at'],'kg':weight['kg']}
        raw=home/'scale'/file.name
        if raw.is_file():
            try:
                if raw.is_symlink():raise ValueError
                linked,fields=decode(json.loads(raw.read_bytes()))
                if linked!=weight:raise ValueError
                row.update(fields)
            except (OSError,TypeError,ValueError):
                row['invalid']=True
                issues+=1
        row.update(estimates(row,p))
        rows.append(row)
    return dict(rows=sorted(rows,key=lambda r:r['at']),profile=p,model=MODEL,issues=issues)
