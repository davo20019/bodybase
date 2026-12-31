"""Paired TLS receiver for scores, optional replay audio and health snapshots."""
from pulse_insights.platform_io import publish_new, private_dir, sync_dir
import replay
import device_bridge
import sqlite3
from bodyreadout import portable, config
from pulse_insights import meal_store
from pulse_insights.workouts import default_db
from bodyreadout import glucose_history, phone_use
from pressure import store_pressure
from reading_store import latest, store_reading
from scale_data import store_scale, validate_weight
from night_bridge import ticket,save_health
from oxygen_data import store_oxygen,store_series
import asyncio
import base64
import re
from pathlib import Path
import os, json, secrets, ssl, tempfile, time, uuid
from wifi_receiver import HOME

PORT=18773

GLUCOSE_CONTEXTS = ('fasting', 'before_meal', 'after_meal', 'bedtime', None)

RING_LIMIT = 1024 * 1024


def store_ring_sample(root, at, oxygen, pulse):
    """Phone-only, called under the same history lock as imports and backups."""
    from bisect import bisect_left
    from bodyreadout import ring
    from night_bridge import publish_snapshot
    if type(at) is not int or not 1500000000000 <= at < 4000000000000 or not ring.valid_pair(oxygen, pulse):
        raise ValueError("Invalid ring reading")
    start = at - at % ring.BLOCK_MS
    rows = ring.phone_block(root, start)
    i = bisect_left(rows, at, key=lambda row: row[0])
    sample = [at, oxygen, pulse]
    if i < len(rows) and rows[i][0] == at:
        if rows[i] != sample:
            raise ValueError("Conflicting reading")
        return
    rows.insert(i, sample)
    folder = private_dir(private_dir(root / "health") / "ring-live")
    publish_snapshot(folder / f"{start}.json",
                     dict(kind="o2ring-live-v1", start=start, end=rows[-1][0]+1, records=rows))


def store_ring(root, name, data):
    """One original, finished recording per local start time. A retry must match byte for byte."""
    from bodyreadout import ring
    if not isinstance(name, str) or not re.fullmatch(r"[0-9]{14}\.bin", name) or len(data) > RING_LIMIT:
        raise ValueError("Invalid ring recording")
    seconds = len(ring.parse(data, name)["rows"])
    path = private_dir(root / "ring") / name
    if path.is_symlink() or (not replay.commit(path, data) and path.read_bytes() != data):
        raise ValueError("Conflicting recording")
    return seconds


def save(root, data, *, desktop_copy=False):
    if isinstance(data, dict) and data.get("kind") == "o2ring-s-v1":
        if (set(data) != {"kind", "name", "binary"} or not isinstance(data["binary"], str)
                or len(data["binary"]) > 4 * ((RING_LIMIT + 2) // 3)):
            raise ValueError("Invalid ring transfer")
        store_ring(root, data["name"], base64.b64decode(data["binary"], validate=True))
        return
    if isinstance(data,dict) and data.get('kind') == portable.KIND:
        db = default_db(root) if root == HOME else root / 'workouts.db'
        if root == HOME:
            private_dir(db.parent)
        settings = db.parent / 'config.toml'
        weight = config.load(settings).weight_kg if settings.is_file() else None
        return portable.receive(db, data, weight, require_copy=desktop_copy)
    if isinstance(data,dict) and data.get('kind')=='cpap-summary-v1':
        from pulse_insights import air_summary
        air_summary.validate(data)
        return store_reading(root/'cpap-summaries',data)
    if isinstance(data,dict) and data.get('kind')=='cpap-v1':
        import cpap
        return cpap.store(root,data)
    if isinstance(data,dict) and data.get('kind') in meal_store.KINDS:
        return meal_store.store(root,data)
    if isinstance(data,dict) and data.get('kind') in (phone_use.KIND,phone_use.FORGET):
        return phone_use.save(root,data)
    if isinstance(data,dict) and data.get('kind')=='breathing-v1':
        from breath_compare import store_check
        return store_check(root,data)
    if isinstance(data,dict) and data.get('kind')=='scale-v1':
        return store_scale(root,data)
    if isinstance(data,dict) and data.get('kind')=='weight-v1':
        validate_weight(data)
        return store_reading(root / 'weight', data)
    if isinstance(data, dict) and data.get('kind') == 'glucose-v2':
        if (set(data) != {'kind','id','revision','at','mg_dl','when','source'}
                or not isinstance(data['id'], str) or str(uuid.UUID(data['id'])) != data['id']
                or type(data['revision']) != int or not 0 <= data['revision'] < 2**31
                or data['source'] != 'manual' or data['when'] not in GLUCOSE_CONTEXTS
                or type(data['at']) != int or not 1500000000000 <= data['at'] <= 4000000000000
                or type(data['mg_dl']) != int or not 10 <= data['mg_dl'] <= 600):
            raise ValueError
        return store_reading(root/'glucose', data, entry=data['id'])
    if isinstance(data,dict) and data.get('kind')=='glucose-v1':
        if (set(data) != {'kind','at','mg_dl','when','source'} or data['source'] not in ('manual', 'Accu-Chek Guide')
                or type(data['at']) is not int or not 0 < data['at'] <= 253402300799999
                or type(data['mg_dl']) is not int or not 10 <= data['mg_dl'] <= 600
                or data['when'] not in GLUCOSE_CONTEXTS):
            raise ValueError
        return store_reading(root / 'glucose', data, allow_mark=data['source']=='Accu-Chek Guide')
    if isinstance(data,dict) and data.get('kind')=='pressure-v1':
        return store_pressure(root,data)
    if isinstance(data,dict) and data.get('kind')=='audio-v1':
        return replay.store(root,data)
    if isinstance(data,dict) and data.get('kind') in ('oxygen-series-v1','skin-series-v1'):
        return store_series(root,data)
    if isinstance(data,dict) and data.get('kind')=='oxygen-v1':
        return store_oxygen(root,data)
    if isinstance(data,dict) and 'kind' in data:
        return save_health(root,data)
    if not isinstance(data,dict) or set(data)!=set(('id','part','frames')):
        raise ValueError
    name,seq,frames=data['id'],data['part'],data['frames']
    if not isinstance(name,str) or str(uuid.UUID(name))!=name or type(seq)!=int or not 0<=seq<100000:
        raise ValueError
    if not isinstance(frames,list) or not 1<=len(frames)<=15:
        raise ValueError
    for x in frames:
        if (not isinstance(x,list) or len(x) not in (1,4) or not all(type(v)==int for v in x)
            or not 1500000000000<x[0]<4000000000000 or not all(0<=v<=10000 for v in x[1:])):
            raise ValueError
    folder=root/'sound'/name
    folder.mkdir(mode=0o700,parents=True,exist_ok=True)
    dst=folder/f'{seq:07d}.json'
    body=json.dumps(data,separators=(',',':'),sort_keys=True).encode()
    with tempfile.NamedTemporaryFile(dir=folder,delete=False) as f:
        f.write(body)
        f.flush()
        os.fsync(f.fileno())
    try:
        try:publish_new(f.name,dst)
        except FileExistsError:
            if dst.read_bytes()!=body:raise ValueError
        sync_dir(folder)
    finally:Path(f.name).unlink(missing_ok=True)

def accept_copy(root, envelope):
    """A receipt means this desktop accepted a copy, never that the entire phone is current."""
    if set(envelope) != {"desktop_copy", "record"} or envelope["desktop_copy"] != "v1":
        raise ValueError("Unsupported copy format")
    record = envelope["record"]
    categories = {"glucose-v1": "glucose", "glucose-v2": "glucose", "pressure-v1": "pressure",
                  "weight-v1": "weight", portable.KIND: "gym"}
    if not isinstance(record, dict) or record.get("kind") not in categories:
        raise ValueError("Unsupported desktop copy")
    folder = private_dir(root / "mirror-receipts")
    save(root, record, desktop_copy=True)
    # Keep only local receipt times. A lost receipt safely retries the same record.
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
        stamp = Path(f.name)
    try:
        os.replace(stamp, folder / categories[record["kind"]])
        sync_dir(folder)
    finally:
        stamp.unlink(missing_ok=True)


def issue(root):
    code=f'{secrets.randbelow(10**8):08d}'
    with tempfile.NamedTemporaryFile(dir=root,delete=False) as f:
        f.write(code.encode('ascii'))
    try:
        os.replace(f.name,root/'join')
    finally:
        Path(f.name).unlink(missing_ok=True)
    return code

async def expire(root):
    while True:
        try:await asyncio.to_thread(replay.clean,root)
        except OSError:print('Audio cleanup failed. Retrying in five minutes.')
        await asyncio.sleep(300)

def open_transfer_window():
    """Only present the local confirmation window. Never use a path supplied by the phone."""
    import subprocess
    import sys
    if sys.platform != 'darwin':
        return False
    for folder in (Path.home() / 'Applications', Path('/Applications')):
        helper = folder / 'BodyReadout.app/Contents/Helpers/BodyReadoutTransfer'
        if helper.is_file():
            break
    else:
        return False
    try:
        subprocess.Popen([str(helper)], stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL, start_new_session=True)
        return True
    except (OSError, subprocess.TimeoutExpired):
        return False

async def run(root=HOME,port=PORT):
    ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version=ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(root/'receiver.pem')
    key=root/'phone.token'
    if not key.exists():
        with os.fdopen(os.open(key,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600),'w') as out:
            out.write(secrets.token_hex(32))
    token=key.read_bytes()
    pin=root/'join'
    fails=0
    issued=None
    last_open = None
    async def receive(reader,writer):
        nonlocal fails,issued,last_open
        try:
            async def read_login():
                data=bytearray()
                while len(data)<=80:
                    ch=await reader.readexactly(1)
                    if ch==b'\n':return bytes(data)
                    data.extend(ch)
                raise ValueError
            login=await asyncio.wait_for(read_login(),6)
            if login.startswith(b'PAIR '):
                stamp=pin.stat()
                if not 0 <= time.time()-stamp.st_mtime < 1200:
                    return
                identity=(stamp.st_ino,stamp.st_mtime_ns)
                if issued!=identity:
                    issued=identity
                    fails=0
                if fails>=6:
                    return
                code=login[5:]
                if len(code)!=8 or not code.isdigit() or not secrets.compare_digest(code,pin.read_bytes()):
                    fails+=1
                    return
                # Consume before yielding to another client or sending any credentials.
                pin.unlink()
                writer.write(token+b'\n')
                await writer.drain()
                print('Paired phone')
                return
            if not secrets.compare_digest(login,token): return
            writer.write(b'\x01')
            await writer.drain()
            while (line:=await asyncio.wait_for(reader.readline(),25)):
                doc=json.loads(line)
                if doc == {'setup':'move-history'}:
                    now = time.monotonic()
                    if last_open is None or now-last_open >= 5:
                        last_open = now
                        if not await asyncio.to_thread(open_transfer_window):
                            last_open = None
                            return
                    writer.write(b'\x02')
                    await writer.drain()
                    return
                if isinstance(doc,dict) and set(doc)=={'watch'}:
                    writer.write(ticket(root,doc['watch']))
                    await writer.drain()
                    return
                if isinstance(doc, dict) and 'devices' in doc:
                    response = await asyncio.to_thread(device_bridge.request, doc)
                    writer.write(json.dumps(response).encode()+b'\n')
                    await writer.drain()
                    return
                if doc=={'latest':True}:
                    writer.write(json.dumps(await asyncio.to_thread(latest,root)).encode()+b'\n')
                    await writer.drain()
                    continue
                if doc=={'history':'glucose'}:
                    db=default_db(root) if root==HOME else root/'workouts.db'
                    writer.write(json.dumps(await asyncio.to_thread(glucose_history.history,root,db)).encode()+b'\n')
                    await writer.drain()
                    continue
                if isinstance(doc, dict) and 'desktop_copy' in doc:
                    await asyncio.to_thread(accept_copy, root, doc)
                else:
                    await asyncio.to_thread(save,root,doc)
                writer.write(b'\x02')
                await writer.drain()
        except (ValueError,OSError,sqlite3.Error,asyncio.TimeoutError,asyncio.IncompleteReadError,asyncio.LimitOverrunError,RecursionError,TypeError): pass
        finally:writer.close()
    server=await asyncio.start_server(receive,(root/'address').read_text().strip(),port,ssl=ctx,ssl_handshake_timeout=5,limit=6000001)
    print('Listening for BodyReadout')
    cleanup=asyncio.create_task(expire(root))
    try:
        async with server:await server.serve_forever()
    finally:
        cleanup.cancel()
        await asyncio.gather(cleanup,return_exceptions=True)

if __name__=='__main__':
    os.umask(0o077)
    asyncio.run(run())
