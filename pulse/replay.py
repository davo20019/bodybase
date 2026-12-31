"""Encrypted, expiring 16 kHz mono recordings. No plaintext audio files."""
from pulse_insights.platform_io import publish_new, sync_dir, private_file
from pathlib import Path
import base64
import io
import os
import re
import secrets
import shutil
import tempfile
import time
import uuid
import wave
import sys
if hasattr(sys, "getandroidapilevel"):
    from mobile_io import AESGCM, InvalidTag
else:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    from cryptography.exceptions import InvalidTag

DAY=86400000
NAME=re.compile(r'(\d{13})-(\d{1,5})-(1|7|30)\.enc')
def now():
    return time.time_ns()//1000000

def identifier(s):
    if not isinstance(s,str) or str(uuid.UUID(s))!=s:raise ValueError('Invalid session')
    return s

def commit(path,data):
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as f:
        try:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        except BaseException:
            os.unlink(f.name)
            raise
    try:
        try:publish_new(f.name,path)
        except FileExistsError:return False
        sync_dir(path.parent)
        return True
    finally:Path(f.name).unlink(missing_ok=True)

def cipher(home,create=False):
    key=home/'private'/'replay.key'
    if create and not key.exists():
        key.parent.mkdir(mode=0o700,exist_ok=True)
        if next((home/'audio').glob('*/*.enc'),None) is not None and not key.exists():
            raise ValueError('Missing audio key')
        commit(key,AESGCM.generate_key(bit_length=256))
    if not private_file(key):raise ValueError('Unsafe audio key')
    return AESGCM(key.read_bytes())

def decrypt(aes,path):
    data=path.read_bytes()
    if len(data)>468028:raise ValueError('Bad block size')
    try:return aes.decrypt(data[:12],data[12:],(path.parent.name+'/'+path.name).encode())
    except InvalidTag as e:raise ValueError('Recording authentication failed') from e

def store(home,doc):
    if set(doc)!={'kind','id','days','at','pcm'} or doc['kind']!='audio-v1':raise ValueError
    sid=identifier(doc['id'])
    t,days,body=doc['at'],doc['days'],doc['pcm']
    current=now()
    if (type(days)!=int or days not in (1,7,30) or type(t)!=int or not current-3600000<=t<=current+120000
        or not isinstance(body,str) or not 0<len(body)<=624000):raise ValueError('Invalid audio block')
    pcm=base64.b64decode(body,validate=True)
    if not pcm or len(pcm)%31200:raise ValueError('Incomplete frame')
    if shutil.disk_usage(home).free<512*1024*1024:raise OSError('Low disk space')
    folder=home/'audio'/sid
    folder.parent.mkdir(mode=0o700,exist_ok=True)
    folder.mkdir(mode=0o700,exist_ok=True)
    dest=folder/f'{t}-{len(pcm)//32}-{days}.enc'
    aes=cipher(home,True)
    nonce=secrets.token_bytes(12)
    enc=nonce+aes.encrypt(nonce,pcm,(sid+'/'+dest.name).encode())
    if not commit(dest,enc) and decrypt(aes,dest)!=pcm:raise ValueError('Conflicting audio')

def blocks(home,sid=None,purge=False):
    root=home/'audio'
    paths=root.glob('*/*.enc') if sid is None else (root/identifier(sid)).glob('*.enc')
    current=now()
    for path in sorted(paths):
        m=NAME.fullmatch(path.name)
        if not m:continue
        t,ms,days=map(int,m.groups())
        if t+ms+days*DAY<=current:
            if purge:path.unlink(missing_ok=True)
            continue
        yield path,t,t+ms,days

def clean(home):
    for _ in blocks(home,purge=True):pass

def spans(home):
    # Coalesce adjacent batches only. No padding through missing microphone time.
    rows=[]
    for f,a,b,days in blocks(home):
        sid=identifier(f.parent.name)
        if rows and rows[-1][0]==sid and rows[-1][2]==a and rows[-1][3]==days:
            rows[-1][2]=b
        else:rows.append([sid,a,b,days])
    return sorted(rows,key=lambda r:r[1])

def render(home,req):
    if set(req)!={'id','start','end'}:raise ValueError
    sid=identifier(req['id'])
    a,b=req['start'],req['end']
    if type(a)!=int or type(b)!=int or not 0<b-a<=120000:raise ValueError
    aes=cipher(home)
    buf=io.BytesIO()
    with wave.open(buf,'wb') as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(16000)
        for path,x,y,_ in blocks(home,sid):
            if y<=a:continue
            if x>a:break
            pcm=decrypt(aes,path)
            if len(pcm)!=32*(y-x):raise ValueError
            w.writeframesraw(pcm[(a-x)*32:(min(b,y)-x)*32])
            a=min(b,y)
            if a==b:break
    if a!=b:raise ValueError('Recording gap or expired audio')
    return buf.getvalue()
