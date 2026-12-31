"""Only generated records and isolated storage. Never import the phone runtime in the pytest process."""
import io
import json
from pathlib import Path
import secrets
import sqlite3
import subprocess
import sys
import time
import uuid

import pytest
from cryptography.exceptions import InvalidTag

from bodyreadout import glucose
from bodyreadout.store import Store
import phone_archive
import phone_receiver

HERE = Path(__file__).resolve().parent
ANDROID = HERE / "night-phone/app/src/main/python"
# These subprocesses exercise multiple loopback TLS sessions. Allow for macOS
# runner overhead without changing the bridge's per-request timeouts.
MCP_TEST_TIMEOUT = 180 if sys.platform == "darwin" else 30


def test_roundtrip_and_failures(tmp_path):
    home = tmp_path / "source"
    home.mkdir()
    db = tmp_path / "workouts.db"
    store = Store(db)
    now = time.time_ns() // 1000000
    packet = dict(kind="glucose-v1", at=now, mg_dl=90+3, when="fasting", source="manual")
    for _ in range(2):
        phone_receiver.save(home, packet)
    with pytest.raises(ValueError):
        phone_receiver.save(home, packet | dict(mg_dl=packet["mg_dl"]+1))
    from bodyreadout.config import Machine
    wid = store.start(Machine("bike","generated"), time.time())
    with pytest.raises(ValueError, match="active workouts"):
        phone_archive.export(home, db, io.BytesIO(), secrets.token_urlsafe(24))
    store.finish(wid, time.time(), {})
    (tmp_path/"morning-notes.csv").write_text("generated")
    (home/"ring").mkdir()
    (home/"ring/test.bin").write_bytes(bytes(64))
    (home/"phone.token").write_text(secrets.token_hex(32))
    (home/"receiver.pem").write_text("exclude")
    import replay
    from base64 import b64encode
    phone_receiver.save(home, dict(kind="audio-v1", id=str(uuid.uuid4()), days=1, at=now,
                                   pcm=b64encode(bytes(31200)).decode()))
    destination = tmp_path / "destination"
    stream = io.BytesIO()
    password = secrets.token_urlsafe(24)
    assert phone_archive.export(home, db, stream, password) == 5
    store.db.close()
    raw = stream.getvalue()
    assert b"glucose" not in raw
    before = set(tmp_path.iterdir())
    assert phone_archive.verify(io.BytesIO(raw), password, tmp_path) == 5
    assert set(tmp_path.iterdir()) == before
    for broken, key in [(raw[:-2], password), (raw+b"!",password), (raw, password+"x")]:
        with pytest.raises((ValueError, InvalidTag)):
            phone_archive.restore(io.BytesIO(broken), key, destination)
        assert not destination.exists()
    assert phone_archive.restore(io.BytesIO(raw), password, destination) == 5
    new = destination / "health"
    assert (destination/"tracker/morning-notes.csv").read_text() == "generated"
    assert (new/"ring/test.bin").read_bytes() == bytes(64)
    assert not (new/"receiver.pem").exists() and not (new/"phone.token").exists()
    assert (new/"private/replay.key").read_bytes() != (home/"private/replay.key").read_bytes()
    assert replay.spans(new) == replay.spans(home)
    assert glucose.readings(new/"glucose") == ([packet],0)
    with sqlite3.connect(destination/"tracker/workouts.db") as conn:
        assert conn.execute("SELECT count(*) FROM workouts").fetchone()[0] == 1
    with pytest.raises(FileExistsError):
        phone_archive.restore(io.BytesIO(raw), password, destination)


def test_local_report_picker(tmp_path):
    subprocess.run([sys.executable, "-c", '''
import json, sys, time, uuid
sys.path[:0] = sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
def answer(code, unit="kg"):
    reply = json.loads(host.report_answer(code, unit))
    assert all(reply[key] for key in ("text", "tip", "details"))
    return reply
assert "no readings" in answer("FASTING")["text"]
assert "no blood pressure" in answer("CUFF")["text"]
assert "couldn’t find" in answer("PULSE")["text"]
assert "no completed" in answer("WORKOUTS")["text"]
assert "0 days" in answer("WEIGHT_CHANGE")["text"]
assert "couldn’t match" in answer("BEDTIME")["text"]
try:
    host.report_answer("watch_raw")
except ValueError:
    pass
else:
    raise AssertionError("Unlisted reader")
now = int(time.time() * 1000) - 60000
row = dict(kind="glucose-v2", id=str(uuid.uuid4()), at=now, mg_dl=90+2, source="manual", revision=0, when="fasting")
host.save(json.dumps(row))
host.save(json.dumps(row | dict(when="after_meal", id=str(uuid.uuid4()), mg_dl=100+6)))
assert "one fasting reading" in answer("FASTING")["text"] and "92 mg/dL" in answer("FASTING")["text"]
host.save(json.dumps(row | dict(revision=1, when="after_meal")))
assert "no readings" in answer("FASTING")["text"]
for index in (0,1):
    packet = dict(kind="pressure-v1", at=now+index*1000, systolic=110+index*2, diastolic=70+index*2,
                  pulse=None, irregular=None, source="A&D UA-651BLE")
    host.save(json.dumps(packet))
assert "one sitting" in answer("CUFF")["text"] and "111/71 mmHg" in answer("CUFF")["text"]
folder = host.home / "reports"
folder.mkdir(exist_ok=True)
rows = [dict(date="2026-03-01", hr=60+4, baselineEligible=True, metrics={"awake_min":10}),
        dict(date="2026-03-11", hr=60+8, baselineEligible=False, metrics={"awake_min":20})]
(folder / ".dashboard.json").write_text(json.dumps(rows))
text = answer("PULSE")["details"]
assert "2026-03-11" in text and "7 days · No data · 0 nights" in text and "30 days · 64 bpm · 1 night" in text
samples = [[now-1000*(29-i),1400,100,75,7,None,None,None,None,None] for i in range(30)]
host.save(json.dumps(dict(kind="portable-workout-v1",id=str(uuid.uuid4()),machine="bike",samples=samples)))
assert "ride" in answer("WORKOUTS")["details"] and "1 workout" in answer("WORKOUTS")["text"]
assert "reserve" in answer("WORKOUTS")["tip"]
for days, kg in [(4, 70+2), (1, 70+1)]:
    host.save(json.dumps(dict(kind="weight-v1", at=now-days*86400000, kg=kg, source="RENPHO ES-CS20M")))
assert "1 kg lower" in answer("WEIGHT_CHANGE")["text"]
assert "2.2 lb lower" in answer("WEIGHT_CHANGE","lb")["text"]
assert "RELATE" in host.ask_instructions()
assert host.ask_data("save 7 SLEEP", "kg") == ""
multi = json.loads(host.ask_data("SUMMARY 7 WEIGHT WORKOUT PRESSURE", "lb"))
assert "lb" in multi["text"] and "1 session" in multi["text"] and "111/71 mmHg" in multi["text"]
assert "1 kg" in json.loads(host.ask_data("CHANGE 7 WEIGHT", "kg"))["text"]
from datetime import datetime, timedelta
midnight = datetime.combine(datetime.now().date(), datetime.min.time())
a,b = (int((midnight-timedelta(days=i)).timestamp()*1000) for i in (3,2))
host.save(json.dumps(dict(kind="phone-use-v1", day=(midnight-timedelta(days=3)).date().isoformat(),
    start=a, end=b, until=b, unlocks=1, apps=[["org.example.chat","Generated"]], uses=[[0,b-30*60000,b]])))
(host.home/"health").mkdir(exist_ok=True)
(host.home/"health/1-stage.json").write_text(json.dumps({"records":[[b-10*60000,"light",b+4*3600000]]}))
night = answer("BEDTIME")
assert "20 min" in night["text"] and "10 minutes earlier" in night["tip"] and "Generated" not in str(night)
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=30)


def test_watch_final_refreshes_ai_without_dashboard(tmp_path):
    subprocess.run([sys.executable, "-c", r'''
import base64, gzip, json, os, socket, ssl, sys, time, uuid
from unittest.mock import patch
sys.path[:0] = sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
import archive, local_mcp, wifi_receiver

grant = local_mcp.Grant(["sleep"])
def night():
    reply = grant.rpc(dict(jsonrpc="2.0", id=1, method="tools/call",
                           params=dict(name="pulse_nights", arguments=dict(limit=1))))
    return reply["result"]["structuredContent"]["nights"][0]

sid = str(uuid.uuid4())
def batch(part, final=False):
    meta = dict(format=1, session=sid, mode="night", part=part, final=final,
                epoch_ms=1800000000000, sensors=[dict(id=21, name="HR", type="hr")])
    body = "".join(f"{t*10**9} 0 3 67\n" for t in range(part*600, (part+1)*600))
    if final:
        body += f"{(part+1)*600*10**9} -2 0 1\n"
    return gzip.compress((json.dumps(meta)+"\n"+body).encode())

for part in range(11):
    archive.store(host.home, batch(part))
old = time.time() - 4000
os.utime(host.home/"sessions"/sid/"0000010.gz", (old, old))
host.maintenance()
assert not night()["final"]
previous = host.reports().thread

_, cert, token = wifi_receiver.credentials(host.home)
context = ssl.create_default_context(cadata=base64.b64decode(cert))
with socket.socket() as probe:
    probe.bind(("127.0.0.1", 0))
    port = probe.getsockname()[1]
serve = wifi_receiver.serve
with patch.object(wifi_receiver, "serve", lambda *a, **kw: serve(*a, port=port, **kw)), \
     patch.object(host, "watch_link", return_value="localhost\n"+cert+"\n"+token):
    host.watch_start("127.0.0.1")
try:
    with context.wrap_socket(socket.create_connection(("127.0.0.1", port), timeout=4),
                             server_hostname="pulse.local") as sock:
        sock.sendall((token+"\n").encode())
        assert sock.recv(1) == b"\x01"
        def send(block):
            sock.sendall(f"B {len(block)}\n".encode()+block)
            assert sock.recv(1) == b"\x02"
        send(batch(11))
        assert host.reports().thread is previous
        last = batch(12, True)
        send(last)
        job = host.reports().thread
        job.join(5)
        row = night()
        assert row["final"] and not row["parts"] and not row["interrupted"]
        assert row["baselineEligible"] and row["metrics"]
        send(last)  # A lost acknowledgement must not start another rebuild.
        assert host.reports().thread is job
        assert host.viewer is None
finally:
    host.watch_stop()
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=30)


def test_offline_history_and_pinned_mcp(tmp_path):
    subprocess.run([sys.executable, "-c", '''
from pathlib import Path
import sys, time, secrets, json, threading
sys.path[:0] = sys.argv[1:4]
import phone_host as host
host.start(sys.argv[4])
import local_mcp as m
import phone_mcp as bridge
import wifi_receiver
from bodyreadout import glucose
now = time.time_ns() // 1000000
row = dict(kind="glucose-v1", at=now, mg_dl=100+4, when=None, source="Accu-Chek Guide")
for timing in (None, "fasting", None):
    host.save(json.dumps(row | dict(when=timing)))
assert json.loads(host.history())["readings"][0]["when"]=="fasting"
old = host.watch_link("10.0.0.1").splitlines()
host.revoke_watch()
fresh = host.watch_link("10.0.0.1").splitlines()
assert old[1] != fresh[1] and old[2] != fresh[2]
pem, _, _ = wifi_receiver.credentials(host.root/"session")
grant = m.Grant(["glucose"])
server = m.Server("127.0.0.1",pem,grant)
threading.Thread(target=server.serve_forever,daemon=True).start()
peer=dict(host="127.0.0.1",port=server.server_port,cert=pem.read_text().split("-----END CERTIFICATE-----")[0]+"-----END CERTIFICATE-----\\n")
def post(route,**msg):
    return json.loads(bridge.request(peer,route,json.dumps(msg)))
def rpc(method,**params):
    return post("/mcp",jsonrpc="2.0",id=1,method=method,params=params)
try:
    peer["token"]="denied"
    assert not grant.authorized("Bearer "+peer["token"])
    # The server refuses credentials before consuming the request body. On Linux
    # closing a socket with unread bytes can reset it before the 401 arrives.
    try: rpc("tools/list")
    except (ValueError, ConnectionResetError): pass
    else: raise AssertionError("Unauthenticated tool discovery succeeded")
    assert grant.requests == 0
    peer["token"]=post("/pair",code=grant.code)["token"]
    host.mcp=server
    assert json.loads(host.access_status())["requests"]==0
    assert not grant.pair(grant.code)
    client = bridge.Bridge(peer)
    def subscribe(uri,method="subscribe"):
        return client.handle(dict(id=2,jsonrpc="2.0",method="resources/"+method,params=dict(uri=uri)))
    assert "error" in subscribe("bodyreadout://arrivals")
    assert "error" in subscribe("bodyreadout://latest/blood_sugar")
    assert client.handle(dict(id=3,jsonrpc="2.0",method="initialize"))["result"]["capabilities"]["resources"]["subscribe"]
    assert rpc("initialize")["result"]["serverInfo"]["name"]=="bodyreadout-phone"
    assert [t["name"] for t in rpc("tools/list")["result"]["tools"]]==["blood_sugar"]
    assert json.loads(host.access_status())["requests"] > 0
    assert "error" in rpc("tools/call", name="watch_raw")
    assert "error" in rpc("tools/call", name="blood_sugar", arguments=dict(days=True))
    assert "error" in rpc("resources/read",uri="bodyreadout://latest/weight")
    result=rpc("tools/call",name="blood_sugar",arguments=dict(days=7))["result"]
    assert json.loads(result["content"][0]["text"]) == glucose.report(7,host.home/"glucose")
    all_reports = m.Grant(m.GROUPS).rpc(dict(jsonrpc="2.0",id=3,method="tools/list"))
    assert len(all_reports["result"]["tools"]) == 49
    assert "error" in rpc("tools/call",name="claim_meal",arguments=dict(meal_id="denied"))
    assert "error" in rpc("tools/call",name="show_on_workout_screen")
    assert "error" in rpc("resources/read",uri="bodyreadout://arrivals")
    import uuid
    from bodyreadout import live
    identifier = str(uuid.uuid4())
    samples = [[now-1000*(29-i),1400,100,75,7,None,None,None,None,None] for i in range(30)]
    # Switch the test server to a new explicitly authorized grant.
    server.grant = m.Grant(["live","arrivals"])
    peer["token"] = post("/pair",code=server.grant.code)["token"]
    assert "result" in subscribe("bodyreadout://arrivals")
    assert list(client.updates()) == []
    host.save(json.dumps(row | dict(at=now+1000)))
    assert list(client.updates()) == [dict(jsonrpc="2.0", method="notifications/resources/updated",
                                         params=dict(uri="bodyreadout://arrivals"))]
    assert "result" in subscribe("bodyreadout://arrivals","unsubscribe")
    assert not client.watching
    for sample in samples:
        host.project(identifier, "bike", json.dumps(sample))
    with live.connect(host.db) as db:
        assert live.current(db, time.time())["kind"] == "bike"
    doc = json.dumps(dict(kind="portable-workout-v1",id=identifier,machine="bike",samples=samples))
    host.save(doc)
    host.save(doc)
    with live.connect(host.db) as db:
        assert live.current(db,time.time()) is None
        assert len(live.history(db)) == 1
finally:
    server.revoke()
assert not server.grant.authorized("Bearer "+peer["token"])
''', str(ANDROID), str(HERE), str(HERE.parent/"tools"), str(tmp_path)], check=True, timeout=MCP_TEST_TIMEOUT)


def test_two_manual_entries_same_instant_and_retry(tmp_path):
    at = time.time_ns() // 1000000
    original = dict(kind="glucose-v2", at=at, mg_dl=100+1, source="manual",
                    id=str(uuid.uuid4()), revision=0, when=None)
    other = original | dict(id=str(uuid.uuid4()))
    changed = original | dict(when="before_meal", revision=1)
    for packet in (original, other, changed, original, changed):
        phone_receiver.save(tmp_path, packet)
    rows, bad = glucose.readings(tmp_path/"glucose")
    assert bad == 0 and len(rows) == 2
    assert {r["id"]: r["when"] for r in rows} == {original["id"]: "before_meal", other["id"]: None}
    for change in (dict(when="bedtime"), dict(mg_dl=150), dict(id="../bad"), dict(revision=True)):
        with pytest.raises(ValueError):
            phone_receiver.save(tmp_path, changed | change)


def test_optional_machine_packets_and_recovery(tmp_path):
    from bodyreadout import portable, renpho
    from functools import reduce
    now = time.time_ns() // 1000000
    rows = [[now-1000*(155-i), 1600, 100, 74, 7, None, 150, None, None, None] for i in range(30)]
    frame = bytearray(25)
    frame[1] = 0x50
    frame[6:8] = (876).to_bytes(2,"big")
    frame.extend(renpho._crc(frame).to_bytes(2,"big"))
    packet = frame.replace(b"\xdb",b"\xdb\xdd").replace(b"\xc0",b"\xdb\xdc") + b"\xc0"
    rows[0].append(packet.hex())
    for elapsed in range(1,126):
        rows.append([rows[29][0]+elapsed*1000,0,0,None,None,None,120 if elapsed<75 else 100,None,None,None])
    doc = dict(kind=portable.KIND,id=str(uuid.uuid4()),machine="bike",samples=rows)
    db = tmp_path/"workouts.db"
    for _ in range(2):
        portable.receive(db,doc)
    with sqlite3.connect(db) as conn:
        assert conn.execute("SELECT count(*) FROM samples").fetchone() == (30,)
        assert conn.execute("SELECT power_w,vendor_raw FROM samples ORDER BY t LIMIT 1").fetchone()==(87.6,frame.hex())
        assert conn.execute("SELECT end_bpm,bpm_60s,bpm_120s FROM recovery").fetchall()==[(150,120,100)]
    for row in rows[30:]:
        row[6]=None
    portable.receive(tmp_path/"missing.db",doc)
    with sqlite3.connect(tmp_path/"missing.db") as conn:
        assert conn.execute("SELECT count(*) FROM recovery").fetchone()==(0,)
    status = bytearray(17)
    status[0:3] = bytes([2,0x51,3])
    status[-1] = 3
    status[11:13] = (123).to_bytes(2,"little")
    status[-2] = reduce(lambda a,b:a^b,status[1:-2])
    doc.update(machine="treadmill",samples=[[now,100,None,None,None,1,None,None,None,None,status.hex()]])
    assert portable.decode(doc)[0]["steps"]==123


def test_mcp_contract_all_reports_and_scoped_writes(tmp_path):
    # Import after selecting test roots, including the desktop's module-level data paths.
    subprocess.run([sys.executable, "-c", '''
import sys,time,uuid,io,json,base64,gzip,os
sys.path[:0]=sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
import local_mcp as m
from bodyreadout import ai, queries, watch
from pulse_insights import meal_store
from PIL import Image
import archive
now=time.time_ns()//1000000
key=str(uuid.uuid4())
header=dict(format=1,session=key,part=0,mode="workout",epoch_ms=now-70000,
            sensors=[dict(name="test",type="pulse",id=21)])
body=[json.dumps(header)]
for n in range(60):
    body.extend([f"{n*10**9} -1 0",f"{n*10**9} 0 2 {90+n%3}"])
body.append(f"{60*10**9} -2 0")
record=gzip.compress(chr(10).join(body).encode())
for _ in range(2):archive.store(host.home,record)
samples=[[now-(30-k)*1000,1200,100,75,7,None,None,None,None,None] for k in range(30)]
host.save(json.dumps(dict(kind="portable-workout-v1",id=str(uuid.uuid4()),machine="bike",samples=samples)))
host.save(json.dumps(dict(kind="glucose-v1",source="manual",at=now,mg_dl=90+6,when="fasting")))
grant=m.Grant(m.GROUPS)
def request(method,**params):
    return grant.rpc(dict(jsonrpc="2.0",id=1,method=method,params=params))
def call(name,**arguments):
    result=request("tools/call",name=name,arguments=arguments)
    assert "result" in result,name
    return result["result"]
from bodyreadout import ring
sample=bytearray(10+3+48)
sample[:2]=bytes([1,3])
sample[10:13]=bytes([96,71,0])
sample[-44:-40]=ring.MARK
sample[-36:-34]=bytes([1,0])
import phone_receiver
phone_receiver.store_ring(host.home,"20250301010000.bin",bytes(sample))
window=dict(start="2025-03-01T00:00:00Z",end="2025-03-01T01:00:00Z")
params={"heartbeat_intervals":dict(recording_id=key),"snoring_events":window,"sleep_stages":window,
        "ring_raw":dict(recording_id="20250301010000"),"workout_minutes":dict(workout_id=1),"watch_minutes":dict(recording_id=key),
        "watch_raw":dict(recording_id=key,sensor_number=0,start_second=0)}
checked=0
for name,fn in grant.tools.items():
    if fn.__module__!=queries.__name__:continue
    args=params.get(name,{})
    result=json.loads(call(name,**args)["content"][0]["text"])
    assert result==json.loads(json.dumps(getattr(ai,name)(**args))),name
    checked+=1
assert checked==22
for suffix,fn in (("latest/weight",ai.latest_weight),("latest/blood_pressure",ai.latest_blood_pressure),
                  ("latest/blood_sugar",ai.latest_blood_sugar),("arrivals",ai.arrived),("workout",ai.workout)):
    response=request("resources/read",uri="bodyreadout://"+suffix)
    assert response["result"]["contents"][0]["text"]==fn()
live=call("live_workout")["structuredContent"]
msg=dict(id=live["id"],beat=live["beat"],message="Generated check")
assert "Shown" in call("show_on_workout_screen",**msg)["content"][0]["text"]
assert "error" in request("tools/call",name="show_on_workout_screen",arguments=msg)
photo=io.BytesIO()
Image.new("RGB",(64,64)).save(photo,format="JPEG")
meal=str(uuid.uuid4())
host.save(json.dumps(dict(kind="meal-v2",id=meal,at=now,note="generated",jpegs=[base64.b64encode(photo.getvalue()).decode()])))
assert call("list_pending_meals")["structuredContent"]["total"]==1
def claim():return call("claim_meal",meal_id=meal)["structuredContent"]["token"]
token=claim()
assert "error" in request("tools/call",name="claim_meal",arguments=dict(meal_id=meal))
assert call("get_meal_photo",meal_id=meal,token=token)["content"][0]["type"]=="image"
call("release_meal",meal_id=meal,token=token)
assert "error" in request("tools/call",name="get_meal_photo",arguments=dict(meal_id=meal,token=token))
args=dict(meal_id=meal,token=claim(),agent="generated",model="none",
          nutrition=dict(food="generated",ingredients=[],portion="",confidence="unknown",**dict.fromkeys(meal_store.NUTRIENTS)))
assert call("save_meal_analysis",**args)["structuredContent"]["saved"]
assert call("save_meal_analysis",**args)["structuredContent"]["duplicate"]
assert json.loads(request("resources/read",uri="bodyreadout://meals/pending")["result"]["contents"][0]["text"])["pending"]==0
''', str(ANDROID), str(HERE), str(tmp_path)],check=True,timeout=30)


def test_restart_recovery_and_ring_validation(tmp_path):
    subprocess.run([sys.executable, "-c", '''
import sys,os,uuid,json,struct,time
from pathlib import Path
sys.path[:0]=sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
host.save(json.dumps(dict(kind="glucose-v1",source="manual",at=time.time_ns()//1000000,mg_dl=90+1,when=None)))
previous=host.root.parent/"previous-history"
host.root.rename(previous)
host.resume_transfer(host.root)
assert len(json.loads(host.history())["readings"])==1
from bodyreadout import ring
data=bytearray(10+30+48)
data[:2]=bytes([1,3])
data[-44:-40]=ring.MARK
data[-36:-34]=struct.pack("<H",10)
src=Path(sys.argv[3])/"test"
src.write_bytes(data)
for _ in range(2):
    with src.open("rb") as stream:
        assert host.import_ring(stream.fileno(),"20250204010000.bin")==10
with src.open("rb") as stream:
    try:host.import_ring(stream.fileno(),"../20250204010000.bin")
    except ValueError:pass
    else:raise AssertionError()
assert len(ring.recordings(host.home/"ring")[0])==1
''', str(ANDROID), str(HERE), str(tmp_path)],check=True,timeout=15)


def test_copy_receipts_and_read_only_mirror(tmp_path, monkeypatch):
    import asyncio
    from bodyreadout import ai, cli
    monkeypatch.setenv("BODYREADOUT_HEALTH_HOME", str(tmp_path))
    assert not any(ai.phone_copy_status()["last_receipt_utc"].values())
    record = dict(kind="glucose-v2", id=str(uuid.uuid4()), revision=1, at=time.time_ns()//1000000,
                  mg_dl=80+7, when="fasting", source="manual")
    phone_receiver.save(tmp_path, record)
    assert not any(ai.phone_copy_status()["last_receipt_utc"].values())
    envelope = dict(desktop_copy="v1", record=record)
    for invalid in (dict(desktop_copy="v2"), dict(record={"kind":"audio-v1"}), dict(extra=True),
                    dict(record=record | {"when": None})):
        with pytest.raises(ValueError):
            phone_receiver.accept_copy(tmp_path, envelope | invalid)
    assert not any(ai.phone_copy_status()["last_receipt_utc"].values())
    for _ in range(2):
        phone_receiver.accept_copy(tmp_path, envelope)
    assert (tmp_path/"mirror-receipts/glucose").read_bytes() == b""
    status = ai.phone_copy_status()
    assert not status["complete"] and not status["live"]
    assert {k for k, v in status["last_receipt_utc"].items() if v} == {"glucose"}
    mirror = ai.mirror_server()
    tools = {tool.name for tool in asyncio.run(mirror.list_tools())}
    assert tools == {fn.__name__ for fn in ai.REPORTS} | {"phone_copy_status"}
    assert not tools.intersection({"live_workout", "show_on_workout_screen", "claim_meal"})
    assert hasattr(mirror, "run")
    monkeypatch.setattr(sys, "argv", ["bodyreadout", "mcp", "--phone-mirror", "--meal-analysis"])
    with pytest.raises(SystemExit) as rejected:
        cli.main()
    assert rejected.value.code == 2


def test_copy_does_not_ack_suppressed_workout(tmp_path):
    now = time.time_ns()//1000000
    samples = [[now-1000*(29-i),1400,100,75,7,None,None,None,None,None] for i in range(30)]
    record = dict(kind="portable-workout-v1", id=str(uuid.uuid4()), machine="bike", samples=samples)
    envelope = dict(desktop_copy="v1", record=record)
    for _ in range(2):
        phone_receiver.accept_copy(tmp_path, envelope)
    receipt = tmp_path/"mirror-receipts/gym"
    receipt.unlink()
    other = record | dict(id=str(uuid.uuid4()))
    for _ in range(2):
        with pytest.raises(ValueError):
            phone_receiver.accept_copy(tmp_path, envelope | dict(record=other))
        assert not receipt.exists()
        phone_receiver.save(tmp_path, other)  # legacy companion suppresses the overlap
    with sqlite3.connect(tmp_path/"workouts.db") as db:
        assert db.execute("SELECT count(*) FROM workouts").fetchone() == (1,)


def test_trusted_mac_lifecycle(tmp_path):
    """Real local TLS. Exercise only discovery against a disposable phone."""
    subprocess.run([sys.executable, "-c", r'''
import json, sys, time
from pathlib import Path
from unittest.mock import patch
sys.path[:0] = sys.argv[1:4]
from pulse_insights.platform_io import private_dir, private_file
import phone_host as host
host.start(private_dir(Path(sys.argv[4]) / "app"))
import local_mcp as m
import phone_mcp as bridge
import phone_assistants as desk
import os
os.environ["CLAUDE_CONFIG_DIR"] = str(host.root)
os.environ["CODEX_HOME"] = str(host.root)

# Isolate the HTTPS listener to loopback for this test only.
m.private_ip = lambda ip: "127.0.0.1"
def endpoint(s):
    assert s.startswith("127.0.0.1:")
    return "127.0.0.1", int(s.split(":")[1])
bridge.private_endpoint = endpoint
def rejects(fn):
    try: fn()
    except (ValueError, OSError, desk.SetupError): return
    raise AssertionError("unexpected access")
def mac(action, **fields):
    return desk.setup(dict(action=action, client="custom", **fields), "/app")

for groups in ("coach", "meal_agent", "sleep,coach", ""):
    rejects(lambda: host.open_mcp("127.0.0.1", "trust:"+groups))
try:
    info = json.loads(host.open_mcp("127.0.0.1","trust:"+",".join(sorted(m.TrustedGrant.allowed))))
    rejects(lambda: bridge.connect(info["endpoint"], info["fingerprint"], info["code"]))
    pairing = dict(address=info["endpoint"], fingerprint=info["fingerprint"], code=info["code"])
    result = mac("pair", **pairing)
    assert result["trusted"] and result["tools"] == 42 and result["writes"] == 0 and not result["clients"]
    assert host.access_status() == "trusted"
    host.close_mcp()
    assert not host.mcp and host.trusted
    assert not host.trusted.grant.pair(info["code"])
    rejects(lambda: mac("pair", **pairing))
    rejects(lambda: desk.DesktopBridge("custom"))
    assert mac("connect")["clients"] == ["custom"]
    old = desk.DesktopBridge("custom")
    def activity():
        return json.loads(host.trusted_status())["activity"]
    assert activity()["clients"] == [dict(id="custom",connected=False,last=0)]
    # Setup probes do not count as an active client. A real bridge identifies
    # itself independently of arbitrary clientInfo or _meta supplied by the model.
    old.send(dict(jsonrpc="2.0", id=5, method="initialize",
                  params={"clientInfo":{"name":"chatgpt","version":"1"}}))
    assert activity()["clients"] == [dict(id="custom",connected=True,last=0)]
    assert desk.setup(dict(action="connect",client="claude"),"/app")["status"] == "paired"
    second = desk.DesktopBridge("claude")
    second.send(dict(jsonrpc="2.0", id=6, method="tools/call",
                     params={"name":"blood_pressure","arguments":{},"_meta":{"client":"custom"}}))
    rows = {v["id"]:v for v in activity()["clients"]}
    assert rows["claude"]["connected"] and rows["claude"]["last"] > 0
    assert rows["custom"]["last"] == 0 and "blood_pressure" not in json.dumps(activity())
    with patch.object(time,"monotonic",return_value=time.monotonic()+95):
        assert not any(v["connected"] for v in activity()["clients"])
    stale = second.current_peer()
    assert desk.setup(dict(action="disconnect",client="claude"),"/app")["clients"] == ["custom"]
    desk.presence(stale)
    assert [v["id"] for v in activity()["clients"]] == ["custom"]
    rejects(second.current_peer)
    assert old.peer["token"] not in host.trust_file().read_text()
    assert old.peer["token"] not in json.dumps(result)
    assert not host.trust_file().is_relative_to(host.root)
    assert private_file(host.trust_file())
    msg = dict(jsonrpc="2.0", id=1, method="tools/list")
    with patch.object(time,"time",return_value=time.time()+86400), patch.object(time,"monotonic",return_value=time.monotonic()+86400):
        assert len(old.send(msg)["result"]["tools"])==42
        assert mac("status")["status"]=="paired"
    assert "error" in old.send(dict(msg, method="tools/call", params={"name":"claim_meal"}))
    # A local permissions edit never needs the Mac's token, another QR code,
    # or a running MCP session. It is not exposed as an assistant tool.
    def revision():
        return json.loads(host.trusted_status())["revision"]
    original = revision()
    rejects(lambda: host.update_trusted(original, ""))
    rejects(lambda: host.update_trusted(original, "glucose,glucose"))
    rejects(lambda: host.update_trusted(original, "glucose,unknown"))
    rejects(lambda: host.update_trusted(original, "meal_agent"))
    rejects(lambda: host.update_trusted(original, "meal_agent,coach", "coach"))
    assert revision() == original
    with patch("os.replace", side_effect=OSError):
        rejects(lambda: host.update_trusted(original, "meals"))
    assert revision() == original and len(old.send(msg)["result"]["tools"]) == 42
    # Use a local socket as the transparent LE channel. All TLS, HTTP, grant
    # checks and permission changes run through the real server code.
    import socket
    port = host.resume_radio()
    assert host.radio.grant is host.trusted.grant
    def radio_pipe(_):
        return socket.create_connection(("127.0.0.1",port))
    with patch.object(bridge,"radio_helper",return_value=True), patch.object(bridge,"radio_pipe",radio_pipe):
        assert len(old.send(msg)["result"]["tools"]) == 42 and bridge.last_transport == "Bluetooth"
        host.pause_wifi()
        assert not host.trusted and not json.loads(host.trusted_status())["endpoint"]
        assert len(old.send(msg)["result"]["tools"]) == 42
        host.resume_trusted("127.0.0.1")
        assert host.trusted.grant is host.radio.grant
        assert mac("address",address=info["endpoint"])["transport"] == "Wi-Fi"
    with patch.object(bridge,"radio_helper",return_value=True), patch.object(bridge,"radio_pipe",side_effect=OSError):
        assert len(old.send(msg)["result"]["tools"]) == 42 and bridge.last_transport == "Wi-Fi"
    bridge._radio_retry=0
    original_grant = host.trusted.grant
    host.update_trusted(original, "meals,meal_agent", "meal_agent")
    assert [v["id"] for v in activity()["clients"]] == ["custom"]
    assert host.trusted.grant is host.radio.grant and host.radio.grant is not original_grant
    with patch.object(bridge,"radio_helper",return_value=True), patch.object(bridge,"radio_pipe",radio_pipe):
        assert len(old.send(msg)["result"]["tools"]) == 6 and bridge.last_transport == "Bluetooth"
    assert not original_grant.authorized("Bearer "+old.peer["token"])
    rejects(lambda: host.update_trusted(original, "home"))
    assert old.peer["token"] not in host.trust_file().read_text()
    names = {t["name"] for t in old.send(msg)["result"]["tools"]}
    assert names == {"meal_glucose","list_pending_meals","claim_meal","get_meal_photo",
                     "save_meal_analysis","release_meal"}
    def invoke(name):
        return old.send(dict(msg, method="tools/call", params={"name":name}))
    assert "error" in invoke("update_trusted") and "error" in invoke("blood_sugar")
    assert invoke("list_pending_meals")["result"]["structuredContent"]["total"] == 0
    result = mac("status")
    assert result["writes"] == 3 and result["tools"] == 6 and result["actions"] == ["meal_agent"]
    assert mac("address", address=info["endpoint"])["clients"] == ["custom"]
    host.pause_trusted()
    assert host.radio is None
    rejects(lambda: radio_pipe(None))
    assert len(activity()["clients"]) == 1 and not activity()["clients"][0]["connected"]
    host.resume_trusted("127.0.0.1")
    assert "result" in invoke("list_pending_meals")
    host.update_trusted(revision(), "coach", "coach")
    assert "error" in invoke("list_pending_meals")
    assert "error" in old.send(dict(msg, method="resources/read", params={"uri":"bodyreadout://meals/pending"}))
    assert mac("status")["actions"] == ["coach"]
    assert mac("status")["writes"] == 1
    host.update_trusted(revision(), "live")
    assert "error" in invoke("show_on_workout_screen")
    assert mac("status")["writes"] == 0
    assert "error" in invoke("live_oximeter")
    host.update_trusted(revision(), "live,oximeter")
    assert {t["name"] for t in old.send(msg)["result"]["tools"]} == {"live_workout","live_oximeter"}
    import types
    with patch.dict(sys.modules, mobile_io=types.SimpleNamespace(
            Platform=types.SimpleNamespace(liveOximeter=lambda limit: json.dumps({"connected":False})))):
        with patch.object(m.coach, "briefing", side_effect=lambda: {"active":True}):
            assert invoke("live_workout")["result"]["structuredContent"]["oximeter"] == {"connected":False}
            host.update_trusted(revision(), "live")
            assert "error" in invoke("live_oximeter")
            assert "oximeter" not in invoke("live_workout")["result"]["structuredContent"]
    host.pause_trusted()
    assert mac("status")["status"] == "offline"
    assert host.trust_file().exists()
    host.update_trusted(revision(), ",".join(sorted(m.TrustedGrant.allowed)))
    assert host.trusted is None and not json.loads(host.trusted_status())["endpoint"]
    # A newly added tool in a permitted group must not expand an existing grant.
    m.GROUPS["glucose"] += (m.list_pending_meals,)
    host.update_trusted(revision(), ",".join(sorted(m.TrustedGrant.allowed)))
    host.resume_trusted("127.0.0.1")
    assert len(old.send(msg)["result"]["tools"])==42
    assert mac("address",address=info["endpoint"])["status"]=="paired"
    assert not mac("disconnect")["clients"]
    assert activity()["clients"] == [] and activity()["updated"]
    mac("connect")
    rejects(lambda: old.send(msg))
    active = desk.DesktopBridge("custom")
    assert len(active.send(msg)["result"]["tools"])==42
    server = host.trusted
    host.revoke_trusted()
    assert not host.trusted_status() and not host.trust_file().exists()
    assert not server.grant.authorized("Bearer "+active.peer["token"])
    rejects(lambda: active.send(msg))
    rejects(lambda: host.resume_trusted("127.0.0.1"))
    assert mac("forget")["status"]=="unpaired"
    assert not desk.session_path().exists()
finally:
    host.revoke_trusted()
    host.close_mcp()
''', str(ANDROID), str(HERE), str(HERE.parent/"tools"), str(tmp_path)], check=True, timeout=MCP_TEST_TIMEOUT)


def test_local_event_report_opt_in(tmp_path):
    subprocess.run([sys.executable, "-c", r'''
import json, sys
sys.path[:0] = sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
import local_mcp as m
old = dict(groups=["analysis","home","raw","sleep","coach"], confirmed_actions=["coach"],
           tools=["blood_pressure","watch_raw","show_on_workout_screen","watch_recordings","compare_nights"],
           resources=[], verifier="generated", revision="first")
path = host.trust_file()
path.write_text(json.dumps(old))
assert len(json.loads(host.trusted_status())["event_reports"]) == len(m.EVENT_REPORTS)
try: host.enable_event_reports("wrong")
except ValueError: pass
else: raise AssertionError()
assert json.loads(path.read_text()) == old
host.enable_event_reports("first")
new = json.loads(path.read_text())
assert set(new["tools"]) == set(old["tools"]) | set(m.EVENT_REPORTS)
assert new["resources"] == [] and new["groups"] == old["groups"]
assert new["confirmed_actions"] == ["coach"] and new["revision"] != old["revision"]
assert not json.loads(host.trusted_status())["event_reports"]
assert not host.trusted
assert "ring_raw" not in new["tools"]
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=30)


def test_live_pulse_source(tmp_path):
    subprocess.run([sys.executable, "-c", '''
import sys, time, json, uuid
from unittest.mock import patch
sys.path[:0] = sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
import local_mcp as m
start = time.time_ns() // 1_000_000 - 50000
key = str(uuid.uuid4())
def frame(i, source, age=0, preferred="polar_h10"):
    bpm = None if source == "none" else 123
    row = [start+i*1000, 1350, 126, 75, 7, None, bpm, None, None, None]
    host.project(key, "bike", json.dumps(row), source, preferred, str(age))
def read(ms):
    with patch("time.time", return_value=ms/1000), patch("time.time_ns", return_value=ms*1000000):
        return m.call(m.live_workout, {})["structuredContent"]
for i in range(35):
    frame(i, "polar_h10", 700)
now = start+34000
result = read(now+100)
info = result["heart_rate_source"]
assert info == dict(source="polar_h10", preferred="polar_h10", age_ms=800,
                    timestamp_ms=now-700, preferred_last_used_ms=now-700, fresh=True,
                    fallback_from=None, last_change=None)
assert result["now"]["heart_rate"] == 123 and "oximeter" not in result
assert host.pulse_source("999-0", now, now) is None
assert host.pulse_source(result["id"].split("-")[0]+"-0", now, now) is None
assert host.pulse_source(result["id"], now-2000, now) is None
assert read(now+4300)["heart_rate_source"]["fresh"]
assert not read(now+4301)["heart_rate_source"]["fresh"]
assert read(now+4301)["now"]["heart_rate"] is None
frame(35, "watch", 300)
frame(35, "polar_h10")  # duplicate is ignored
frame(36, "watch", 100)
info = read(now+2200)["heart_rate_source"]
assert info["age_ms"] == 300 and info["fallback_from"] == "polar_h10"
assert info["preferred_last_used_ms"] == now-700
assert info["last_change"] == dict(previous="polar_h10", current="watch", timestamp_ms=now+1000)
frame(37, "machine")
assert read(now+3000)["heart_rate_source"]["fallback_from"] == "polar_h10"
frame(38, "none")
info = read(now+4000)["heart_rate_source"]
assert info["age_ms"] is None and info["fallback_from"] is None and not info["fresh"]
frame(39, "polar_h10")
info = read(now+5000)["heart_rate_source"]
assert info["fresh"] and info["fallback_from"] is None and info["last_change"]["previous"] == "none"
frame(40, "unexpected device label")
assert read(now+6000)["heart_rate_source"] is None
assert "heart_rate_source" not in m.workout_status()
assert "heart_rate_source" not in read(now+180000)
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=30)


def test_live_oximeter_permissions_and_treadmill(tmp_path):
    subprocess.run([sys.executable, "-c", '''
import sys, time, json, uuid, types
sys.path[:0] = sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
import local_mcp as m
now = time.time_ns() // 1000000
calls = []
class Platform:
    @staticmethod
    def liveOximeter(limit):
        calls.append(limit)
        reading = dict(timestamp_ms=now, spo2_pct=97, pulse_bpm=86)
        return json.dumps(dict(**reading, fresh=True, connected=True, bluetooth_status="connected",
                               contact="worn", age_ms=0, recent=[reading] if limit else []))
sys.modules["mobile_io"] = types.SimpleNamespace(Platform=Platform)
def invoke(grant, name, **args):
    return grant.rpc(dict(jsonrpc="2.0", id=1, method="tools/call", params=dict(name=name, arguments=args)))
def read(grant, name, **args):
    result = invoke(grant, name, **args)["result"]
    assert json.loads(result["content"][0]["text"]) == result["structuredContent"]
    return result["structuredContent"]
both = m.Grant(["live", "oximeter"])
assert read(both,"live_workout") == {"active":False} and not calls
key = str(uuid.uuid4())
for k in range(35):
    host.project(key,"treadmill",json.dumps([now-(34-k)*1000, 420, None, None, None, 25, 88, None, None, None]))
for grant in [m.Grant(["live"]), m.Grant(["coach","sleep","raw","analysis"]),
              m.Grant(["live","oximeter"],dict(tools=["live_workout"],resources=[]))]:
    assert "error" in invoke(grant,"live_oximeter")
    assert "oximeter" not in read(grant,"live_workout") and not calls
    assert "error" in invoke(grant,"live_workout",include_oximeter=True)
only = m.Grant(["oximeter"])
assert set(only.tools)=={"live_oximeter"} and not only.resources
assert m.schema(only.tools["live_oximeter"])["annotations"]["readOnlyHint"]
for invalid in (-1,121,True,0.5,"3"):
    assert "error" in invoke(only,"live_oximeter",limit=invalid)
assert not calls
assert read(only,"live_oximeter")["recent"][0]["timestamp_ms"] == now
assert read(only,"live_oximeter",limit=120)["pulse_bpm"] == 86
for group in ("live","coach"):
    result = read(m.Grant([group,"oximeter"]), "live_workout")
    assert result["now"]["heart_rate"]==88 and result["now"]["speed_kmh"]==4.2
    assert result["now"]["incline_pct"]==2.5 and result["now"]["timestamp_ms"]==now
    assert result["oximeter"]["pulse_bpm"]==86 and result["oximeter"]["spo2_pct"]==97
    assert result["oximeter"]["recent"]==[]
assert calls==[30,120,0,0]
assert "oximeter" not in read(m.Grant(["analysis","live","oximeter"]), "workout_status")
assert not (host.home/"ring").exists()
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=30)


def test_cuff_ring_local_and_explicit_access(tmp_path):
    subprocess.run([sys.executable, "-c", r'''
import sys,time,json
sys.path[:0]=sys.argv[1:3]
import phone_host as h
h.start(sys.argv[3])
import local_mcp as m
now = int(time.time()*1000)-200000
def invoke(grant):
    return grant.rpc(dict(jsonrpc="2.0",id=1,method="tools/call",params=dict(name="cuff_ring_comparison")))
assert json.loads(h.cuff_ring_comparison("0"))["total"] == 0
assert "error" in invoke(m.Grant(["home","analysis","sleep","oximeter","raw"]))
assert "error" in invoke(m.Grant(["cuff_ring"],dict(tools=[],resources=[])))
h.save(json.dumps(dict(kind="pressure-v1",at=now,source="A&D UA-651BLE",systolic=116,diastolic=72,
                       pulse=78,irregular=True)))
assert json.loads(h.cuff_ring_comparison("0"))["windows"][0]["pulse_bpm"]["seconds"] == 0
for offset in (-58000,0,60000):
    h.ring_sample(str(now+offset),"99","75")
result = json.loads(h.cuff_ring_comparison("0"))
assert result["total"] == 1 and result["cuff"]["pulse"] == 78
assert all(w["pulse_bpm"]["average"] == 75 for w in result["windows"])
only = m.Grant(["cuff_ring"])
assert set(only.tools)=={"cuff_ring_comparison"} and not only.resources
assert invoke(only)["result"]["structuredContent"] == result
assert m.schema(only.tools["cuff_ring_comparison"])["annotations"]["readOnlyHint"]
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=25)


def test_bluetooth_endpoint_survives_lan_changes(tmp_path):
    subprocess.run([sys.executable, "-c", r'''
import base64, gzip, hashlib, json, socket, ssl, sys, time, uuid
from unittest.mock import patch
sys.path[:0] = sys.argv[1:3]
import phone_host as host
host.start(sys.argv[3])
import wifi_receiver

class Receiver:
    events = []
    def watchEvent(self, event):
        self.events.append(event)
    def sleepEvent(self, verb, session):
        return False
    def livePulse(self, bpm):
        self.live = bpm
    def dayPulse(self, body):
        self.points = body
        return True
    def workoutDisplay(self, key):
        return "display"

receiver = Receiver()
port = host.watch_start("", receiver)
_, cert, token = wifi_receiver.credentials(host.home)
ctx = ssl.create_default_context(cadata=base64.b64decode(cert))
def connect(port=port, password=token):
    s = ctx.wrap_socket(socket.create_connection(("127.0.0.1", port), timeout=4),
                        server_hostname="pulse.local")
    s.sendall((password+"\n").encode())
    return s

try:
    with connect(password="incorrect") as bad:
        assert bad.recv(1) == b""
    assert not receiver.events
    with connect() as stream:
        assert stream.recv(1) == b"\x01"
        stream.sendall(b"1000 1 2 81\n")
        assert stream.recv(1) == b"\x01" and receiver.live == 81
        key = uuid.uuid4().hex
        host.workout_ticket("start", key)
        with patch("local_mcp.private_ip", return_value="127.0.0.1"), patch.object(wifi_receiver, "PORT", 0):
            host.watch_wifi("test")
        lan = host.watch[3].lan.sockets[0].getsockname()[1]
        with connect(lan) as wifi:
            assert wifi.recv(1) == b"\x01"
            host.watch_wifi("")
            assert wifi.recv(1) == b""
        now = time.time_ns()//1000000
        stream.sendall(f"W {key} {now} 88\n".encode())
        assert stream.recv(1) == b"\x01"
        assert host.workout.received
        with connect() as request:
            assert request.recv(1) == b"\x01"
            points = f"{now},72\n".encode()
            request.sendall(f"D {len(points)}\n".encode()+points)
            assert json.loads(request.makefile("rb").readline())["saved"]
            assert receiver.points.encode() == points
        with connect() as request:
            assert request.recv(1) == b"\x01"
            request.sendall(b"R current\n")
            assert json.loads(request.makefile("rb").readline())["status"] == "inactive"
        with connect() as request:
            assert request.recv(1) == b"\x01"
            request.sendall(f"N start {uuid.uuid4()} {now}\n".encode())
            assert request.recv(1) == b"\x06"
        spot = json.dumps(dict(status="complete", at=now, pct=97)).encode()
        for _ in range(2):
            stream.sendall(f"O {len(spot)}\n".encode()+spot)
            assert stream.recv(1) == b"\x02"
        assert len(list((host.home/"oxygen").glob("*-spot.json"))) == 1
        sid = str(uuid.uuid4())
        meta = dict(session=sid, mode="research", part=0, final=True, format=1, epoch_ms=now,
                    sensors=[dict(id=1, name="Generated", type="ecg")])
        block = gzip.compress((json.dumps(meta)+"\n0 0 3 1\n").encode())
        frame = f"B {len(block)}\n".encode()+block
        stream.sendall(frame[:-3])
    with connect() as retry:
        assert retry.recv(1) == b"\x01"
        probe = f"Q {sid} {hashlib.sha256(block).hexdigest()}\n".encode()
        retry.sendall(probe)
        assert retry.recv(1) == b"\x03"
        retry.sendall(frame)
        assert retry.recv(1) == b"\x02"
        retry.sendall(probe)
        assert retry.recv(1) == b"\x02"
        assert (host.home/"sessions"/sid/"0000000.gz").read_bytes() == block
    assert receiver.events.count("bluetooth_synced") == 5
finally:
    host.watch_stop()
assert host.watch is None
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=30)


def test_exact_cuff_ecg_link_and_access(tmp_path):
    subprocess.run([sys.executable, "-c", r'''
import sys,time,json,gzip,uuid
sys.path[:0]=sys.argv[1:3]
import phone_host as h
h.start(sys.argv[3])
import archive,local_mcp as m
(h.home/"watch.token").write_text("a"*64)
now = int(time.time()*1000)-4000
def save(at, flag):
    h.save(json.dumps(dict(kind="pressure-v1",at=at,source="A&D UA-651BLE",
                           systolic=116,diastolic=72,pulse=78,irregular=flag)))
def report(n):
    return json.loads(h.cuff_ring_comparison(str(n)))
def sync(sid, sensor=91002):
    meta=dict(format=1,session=sid,part=0,final=True,mode="research",epoch_ms=now+3500,
              sensors=[dict(id=sensor,type="samsung.sdk.ecg",name="ECG")])
    body="".join(f"{n*20000000} 0 0 0.1 {n%256 if i==0 else -1} {0 if i==0 else -1}\n"
                 for n in range(550) for i in range(10))
    archive.store(h.home,gzip.compress((json.dumps(meta)+"\n"+body+"11000000000 -2 0 1\n").encode()))
assert "/test/" in h.cuff_ticket("0") and not (h.home/"pressure"/"ecg").exists()
for at,flag in [(now-130000,True),(now-2000,None),(now-1000,False)]:
    save(at,flag)
    assert not h.cuff_ticket(str(at))
save(now,True)
ticket=h.cuff_ticket(str(now))
assert "/ecg/" in ticket and not h.cuff_ticket(str(now))
sid=str(uuid.UUID(ticket.split("/")[4]))
save(now+1000,True)
second=str(uuid.UUID(h.cuff_ticket(str(now+1000)).split("/")[4]))
assert sid!=second
sync(str(uuid.uuid4()))
sync(second,91001)
assert "ecg" not in report(0) and "ecg" not in report(1)
sync(sid)
assert "ecg" not in report(0)
assert report(1)["ecg"]==dict(recording_id=sid,at=now+3500)
def rows(access):
    return m.call(m.queries.pressure_readings,{},include_ecg=access)["structuredContent"]["readings"]
assert all("ecg_recording_id" not in r for r in rows(False))
assert [r.get("ecg_recording_id") for r in rows(True)][:2]==[None,sid]
review=json.loads(h.cuff_review("1"))
assert review["ecg"]["linked"]["recording_id"]==sid
assert len(review["ecg"]["nearby_only"])==1
assert not json.loads(h.cuff_review("0"))["ecg"]["linked"]
capture=uuid.uuid4().hex
assert "/prepare/" in h.cuff_command("prepare",capture)
h.cuff_bounds(capture,str(now-33000),str(now-4000),"5000","34000")
context=dict(version=1,features=4,status=0,received=now,intermediate=False,
             cuff="unknown",watch="unknown",ring="unknown",session=capture,start=now-33000)
item=dict(kind="pressure-v1",at=now-5000,source="A&D UA-651BLE",systolic=120,
          diastolic=75,pulse=80,irregular=False,context=context)
h.save(json.dumps(item))
context["received"]+=2000
h.save(json.dumps(item))
review=json.loads(h.cuff_review("4"))
assert review["quality"]["receipt_delay_ms"]==5000 and review["quality"]["movement"]=="unsupported"
assert review["timing"]=="user-marked" and review["reading"]["irregular"] is False
''', str(ANDROID), str(HERE), str(tmp_path)], check=True, timeout=25)


def test_device_adapter_reuses_existing_reports(tmp_path):
    program = r"""
import sys, json, time
sys.path[:0] = sys.argv[1:3]
import phone_host as h
h.start(sys.argv[3])
import local_mcp as m
at = time.time_ns()//1000000 - 5000
def save(name, **values):
    h.save(json.dumps(dict(kind="measurement-v1", profile=name, at=at, values=values)))
def read(group, name):
    reply = m.Grant([group]).rpc(dict(jsonrpc="2.0",id=1,method="tools/call",params=dict(name=name)))
    return reply["result"]["structuredContent"]
for _ in range(2):
    save("weight", kg=81.25)
    save("glucose", mg_dl=93, when="fasting")
    save("pressure", systolic=115, diastolic=75, pulse=69, irregular=None)
assert len(read("home","pressure_readings")["readings"]) == 1
assert "81.25" in str(read("home","body_weight"))
assert "93" in str(read("glucose","blood_sugar"))
assert "blood_sugar" not in m.Grant(["home"]).tools
assert m.schema(m.queries.workout_minutes)["_meta"]["bodyreadout/measurement"] == "workout"
assert m.schema(m.queries.blood_pressure)["_meta"]["bodyreadout/measurement"] == "pressure"
for profile, values in [("../weight",dict(kg=81)), ("weight",dict(kg=True)), ("weight",dict(kg=80,source="device")),
                        ("glucose",dict(mg_dl=7, when=None)), ("cardiac", {}), ("meal_agent", {}),
                        ("pressure",dict(systolic=112,diastolic=72,pulse=None,irregular=1))]:
    try: save(profile, **values)
    except ValueError: pass
    else: raise AssertionError(profile)
"""
    subprocess.run([sys.executable, "-B", "-c", program, str(ANDROID), str(HERE), str(tmp_path)], check=True)
