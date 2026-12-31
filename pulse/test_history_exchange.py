"""Every branch is generated inside the temporary profile."""
import io
import json
import secrets
import shutil
import sqlite3
import time
import uuid
from contextlib import closing

import pytest

import history_exchange as exchange
import phone_archive as archive
import phone_receiver
from bodyreadout import config, phone_use
from bodyreadout.store import Store


def empty(root):
    (root/"health").mkdir(parents=True)
    (root/"tracker").mkdir()
    Store(exchange.db_path(root)).db.close()
    return root


def snapshot(root):
    stream = io.BytesIO()
    password = secrets.token_hex(16)
    archive.export(root/"health",exchange.db_path(root),stream,password)
    stream.seek(0)
    return stream,password


def workout(root, start):
    store=Store(exchange.db_path(root))
    with closing(store.db):
        wid=store.start(config.Machine("bike","synthetic"),start)
        store.add(wid,start,{"speed_kmh":12})
        store.finish(wid,start+60,{"moving_s":60})
        with store.db:
            store.db.execute("INSERT INTO recovery VALUES (?,?,?,?)",(wid,120,110,100))
            store.db.execute("INSERT INTO workout_pulse_sources VALUES (?,?,?)",(wid,start*1000,"watch"))


def test_shared_ancestor_copy_corrections_and_rollback(tmp_path):
    common=empty(tmp_path/"common")
    now=int(time.time())
    workout(common,now-400)
    (common/"tracker/config.toml").write_text('units="km"\navoid=["wrist"]\nheart_rate="never-export"\n')
    glucose=dict(kind="glucose-v2",id=str(uuid.uuid4()),revision=0,source="manual",
                 at=now*1000,mg_dl=90+6,when=None)
    phone_receiver.save(common/"health",glucose)
    before=exchange.fingerprint(common)
    left=shutil.copytree(common,tmp_path/"phone")
    right=shutil.copytree(common,tmp_path/"computer")
    phone_receiver.save(left/"health",glucose|dict(revision=1,when="fasting"))
    workout(left,now-280)
    workout(right,now-120)
    (right/"tracker/morning-notes.csv").write_text("generated")
    out=io.BytesIO()
    key=secrets.token_urlsafe(24)
    branches=(common,left,right)
    exchange.reconcile([snapshot(r) for r in branches],out,key,tmp_path)
    assert exchange.fingerprint(common)==before
    merged=tmp_path/"merged"
    archive.restore(io.BytesIO(out.getvalue()),key,merged)
    assert set(json.loads((merged/"tracker/parents.json").read_bytes()))=={exchange.fingerprint(r) for r in (left,right)}
    assert config.load(merged/"tracker/config.toml").avoid==("wrist",)
    assert "never-export" not in (merged/"tracker/config.toml").read_text()
    assert (merged/"tracker/morning-notes.csv").read_text()=="generated"
    row=json.loads(next((merged/"health/glucose").glob("*.json")).read_bytes())
    assert row["when"]=="fasting"
    with closing(sqlite3.connect(exchange.db_path(merged))) as db:
        assert db.execute("SELECT count(*) FROM workouts w JOIN workout_pulse_sources p ON p.workout_id=w.id "
                          "WHERE p.timestamp_ms=w.started_at*1000 AND p.source='watch'").fetchone()==(3,)
        assert db.execute("SELECT count(*) FROM workouts JOIN samples ON workouts.id=samples.workout_id "
                          "JOIN recovery ON recovery.workout_id=workouts.id").fetchone()==(3,)
    # Reconcile again in the opposite direction, with fresh changes on both sides.
    desktop=shutil.copytree(merged,tmp_path/"new-desktop")
    phone=shutil.copytree(merged,tmp_path/"new-phone")
    phone_receiver.save(phone/"health",glucose|dict(revision=2,when="bedtime"))
    workout(desktop,now+10)
    out=io.BytesIO()
    exchange.reconcile([snapshot(r) for r in (merged,desktop,phone)],out,key,tmp_path)
    out.seek(0)
    archive.restore(out,key,tmp_path/"rollback")
    with closing(exchange.connect(tmp_path/"rollback")) as db:
        assert db.execute("SELECT count(*) FROM workouts").fetchone()==(4,)
    assert json.loads(next((tmp_path/"rollback/health/glucose").glob("*.json")).read_bytes())["revision"]==2


def test_conflict_never_publishes_partial_result(tmp_path):
    roots=[empty(tmp_path/r) for r in ("a","b","c")]
    for i,r in enumerate(roots):
        (r/"health/nights.csv").write_text("generated-"+str(i))
    out=io.BytesIO()
    with pytest.raises(exchange.Conflict):
        exchange.reconcile([snapshot(r) for r in roots],out,secrets.token_hex(16),tmp_path)
    assert not out.getvalue()


def test_stale_copy_cannot_reveal_deleted_activity(tmp_path):
    left,right=(empty(tmp_path/r) for r in ("phone","desktop"))
    now=int(time.time())*1000
    packet=dict(kind=phone_use.KIND,day="2025-01-01",start=now-86400000,end=now,until=now,
                apps=[["example.private","Synthetic"]],uses=[[0,now-90000,now]],unlocks=1)
    phone_use.save(right/"health",packet)
    phone_use.save(left/"health",dict(kind=phone_use.FORGET,packages=None))
    exchange.merge_files(empty(tmp_path/"base"),left,right)
    assert not list((left/"health/phone-use").glob("*.json"))


def test_change_mid_export_leaves_no_restorable_archive(tmp_path):
    source=empty(tmp_path/"source")
    file=source/"health/nights.csv"
    file.write_text("initial")
    key=secrets.token_hex(16)

    class Changing(io.BytesIO):
        def write(self,data):
            if self.tell()==0:
                file.write_text("updated while exporting")
            return super().write(data)

    output=Changing()
    with pytest.raises(ValueError,match="changed during export"):
        archive.export(source/"health",exchange.db_path(source),output,key)
    output.seek(0)
    with pytest.raises(ValueError):
        archive.restore(output,key,tmp_path/"unpublished")
    assert not (tmp_path/"unpublished").exists()
    assert file.read_text()=="updated while exporting"
