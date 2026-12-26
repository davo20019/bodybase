"""Time a real, unplugged battery interval. Never read heart rates."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import subprocess
import time
from wifi_receiver import HOME


def inspect(target):
    def shell(*cmd):
        return subprocess.run(['adb','-s',target,'shell',*cmd],check=True,stdout=subprocess.PIPE,
                              timeout=15,text=True).stdout

    if not shell("getprop","ro.product.model").strip().startswith('SM-L'):
        raise ValueError('Select your physical Watch8.')
    info=shell('dumpsys','battery')
    if re.search(r'powered:\s*true',info,re.I):
        raise ValueError('Remove the watch from the charger before the trial.')
    def number(key):
        field=re.search(r'(?im)^\s*'+key+r':\s*(\d+)',info)
        return int(field[1]) if field else None
    state=shell('dumpsys','activity','service','dev.loor.pulse')
    if 'cpuHeld=true' not in state or 'sharing=true' not in state:
        raise ValueError("Start the requested Wi-Fi session before measuring.")
    return dict(at=datetime.now().astimezone().isoformat(timespec='seconds'),level=number('level'),
                charge_uah=number('charge counter'),temperature_tenths_c=number('temperature'),
                deliveries=int(re.search(r'deliveries=(\d+)',state)[1]),
                screen_off='mScreenState=OFF' in shell('dumpsys','display'))


def compare(start,end,elapsed):
    if end['deliveries']<=start['deliveries']:
        raise ValueError("The same session must stay active.")
    points=start['level']-end['level']
    result=dict(start=start,end=end,seconds=round(elapsed,1),percentage_points_used=points)
    if start.get('charge_uah') and end.get('charge_uah'):
        mah=(start['charge_uah']-end['charge_uah'])/1000
        result.update(used_mah=round(mah,3),mean_ma=round(mah*3600/elapsed,1))
    return result


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('target')
    p.add_argument('mode',choices=['pulse','day','night'])
    p.add_argument('--seconds',type=int,default=600)
    args=p.parse_args()
    when=time.monotonic()
    start=inspect(args.target)
    print('Start',start,flush=True)
    time.sleep(max(0,args.seconds+when-time.monotonic()))
    end=inspect(args.target)
    result=compare(start,end,time.monotonic()-when)
    result['selected_mode']=args.mode
    folder=HOME/'benchmarks'
    folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    dst=folder/(datetime.now().strftime('%Y%m%d-%H%M%S')+'-'+args.mode+'.json')
    dst.write_text(json.dumps(result,indent=2)+'\n')
    print(result)
    print('Saved at',dst)
