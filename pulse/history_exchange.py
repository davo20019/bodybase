"""Offline three-way reconciliation. Originals remain encrypted and untouched.

Supply the last common backup and current snapshots from both devices. Compare
whole workouts and strength sessions, including their dependent rows. Publish
a new encrypted archive only after independently restoring and verifying it.
"""
from contextlib import closing, ExitStack
import hashlib
import json
import os
from pathlib import Path
import secrets
import shutil
import sqlite3
import tempfile

from bodyreadout import phone_use
from bodyreadout.store import Store
from pulse_insights.platform_io import private_dir, sync_dir
import phone_archive as archive
import replay

# Table -> stable key and dependent tables. Column order is checked before any copies.
KEYS = {"workouts":("id",), "strength_sessions":("id",), "sleep":("id",), "health":("kind","t"),
        "route_choice":("kind",), "portable_imports":("id",)}
CHILDREN = {"workouts":(("samples","workout_id","t"),("recovery","workout_id","workout_id"),
                        ("workout_pulse_sources","workout_id","timestamp_ms")),
            "strength_sessions":(("strength_sets","session_id","n"),)}
TABLES = set(KEYS) | {t for children in CHILDREN.values() for t, _, _ in children}


class Conflict(ValueError):
    """Category only. No names, data or paths in console output."""


def choose(base, left, right, category):
    if left == right or right == base:
        return 1
    if left == base:
        return 2
    raise Conflict("Both copies changed the same " + category)


def db_path(root):
    return root / "tracker" / "workouts.db"


def connect(root, writable=False):
    mode = "rw" if writable else "ro"
    db = sqlite3.connect(db_path(root).absolute().as_uri()+"?mode="+mode, uri=True)
    db.execute("PRAGMA trusted_schema=OFF")
    db.execute("PRAGMA foreign_keys=ON")
    tables = {name for (name,) in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
    if tables - TABLES - {"sqlite_sequence"} or db.execute(
            "SELECT 1 FROM sqlite_master WHERE type IN ('view','trigger')").fetchone():
        db.close()
        raise ValueError("Unrecognized history schema")
    return db


def digest(data):
    return hashlib.sha256(data).hexdigest()


def entries(root):
    home = root / "health"
    for path in archive.files(home):
        key = path.relative_to(home).as_posix()
        if key.startswith("audio/"):
            if not archive.expired(path):
                yield key, digest(replay.decrypt(replay.cipher(home),path))
        else:
            with path.open("rb") as stream:
                yield key, hashlib.file_digest(stream,"sha256").hexdigest()
    notes = root / "tracker/morning-notes.csv"
    if notes.is_file():
        yield "tracker/morning-notes.csv", digest(notes.read_bytes())
    config = root / "tracker/config.toml"
    yield "tracker/config.toml", digest(archive.settings(config.read_bytes() if config.exists() else b""))


def fingerprint(root):
    """Independent of SQLite page layout, replay keys, cache state and host settings."""
    value = hashlib.sha256()
    for entry in sorted(entries(root)):
        value.update(json.dumps(entry).encode()+b"\n")
    with closing(connect(root)) as db:
        db.execute("BEGIN")
        archive.check(db)
        for name in sorted(TABLES):
            info = db.execute(f"PRAGMA table_info({name})").fetchall()
            if not info:
                continue
            keys = ",".join(str(c[0]+1) for c in sorted(info,key=lambda c:c[5]) if c[5])
            for row in db.execute(f"SELECT * FROM {name} ORDER BY {keys}"):
                value.update(name.encode()+b":"+repr(row).encode()+b"\n")
    return value.hexdigest()


def objects(db, table):
    """Hash entire entities. Keep only their keys and digests in memory."""
    fields = ",".join(KEYS[table])
    result = {}
    if not db.execute(f"PRAGMA table_info({table})").fetchone():
        return result
    for row in db.execute(f"SELECT {fields},* FROM {table}"):
        key = row[:len(KEYS[table])]
        value = hashlib.sha256(repr(row).encode())
        for child, parent, order in CHILDREN.get(table,()):
            for item in db.execute(f"SELECT * FROM {child} WHERE {parent}=? ORDER BY {order}",key):
                value.update(repr(item).encode()+b"\n")
        result[key] = value.digest()
    return result


def merge_tables(base, left, right):
    """left is a disposable restored copy. Nothing edits the installed database."""
    with ExitStack() as stack:
        for root in (base,left,right):
            with closing(Store(db_path(root)).db) as db, db:
                db.execute("CREATE TABLE IF NOT EXISTS portable_imports (id TEXT PRIMARY KEY, digest BLOB NOT NULL)")
        old, dst, src = [stack.enter_context(closing(connect(root,root==left))) for root in (base,left,right)]
        for name in TABLES:
            if len({tuple(d.execute(f"PRAGMA table_info({name})")) for d in (old,dst,src)})!=1:
                raise Conflict("Incompatible database versions")
        with dst:
            dst.execute("BEGIN IMMEDIATE")
            for table, fields in KEYS.items():
                a, b, c = [objects(d,table) for d in (old,dst,src)]
                where = " AND ".join(field+"=?" for field in fields)
                largest = max((k[0] for k in set(a)|set(b)|set(c)),default=0) if table in CHILDREN else 0
                for key in sorted(set(a)|set(b)|set(c)):
                    new_key = key
                    if table in CHILDREN and key not in a and key in b and key in c and b[key]!=c[key]:
                        largest += 1
                        new_key = (largest,)
                    elif choose(a.get(key),b.get(key),c.get(key),table)==1:
                        continue
                    if key in b and new_key==key:
                        dst.execute(f"DELETE FROM {table} WHERE {where}",key)
                    if key not in c:
                        continue
                    row = src.execute(f"SELECT * FROM {table} WHERE {where}",key).fetchone()
                    if table=="workouts":
                        machine, kind, start, end = row[1:5]
                        if machine.startswith("phone-"):
                            same=dst.execute("SELECT id FROM workouts WHERE machine=?",(machine,)).fetchone()
                            if same:
                                # Only a matching receipt identifies this as a retry.
                                query="SELECT digest FROM portable_imports WHERE id=?"
                                known=dst.execute(query,(machine[6:],)).fetchone()
                                if not known or known!=src.execute(query,(machine[6:],)).fetchone():
                                    raise Conflict("Unconfirmed duplicate workout")
                                continue
                        if dst.execute("""SELECT 1 FROM workouts WHERE kind=? AND started_at<=?
                                          AND ended_at>=? LIMIT 1""",(kind,end,start)).fetchone():
                            raise Conflict("Overlapping workout recordings require review")
                    if table in CHILDREN:
                        row = new_key+row[1:]
                    dst.execute(f"INSERT INTO {table} VALUES ({','.join('?'*len(row))})",row)
                    for child, parent, order in CHILDREN.get(table,()):
                        for item in src.execute(f"SELECT * FROM {child} WHERE {parent}=?",key):
                            dst.execute(f"INSERT INTO {child} VALUES ({','.join('?'*len(item))})",new_key+item[1:])
            archive.check(dst)


def merge_files(base, left, right):
    roots = (base,left,right)
    a,b,c = [dict(entries(r)) for r in roots]
    states = [phone_use.removals(r/"health") for r in roots]
    state = {key:max(s.get(key,0) for s in states) for key in set().union(*states)}
    for name in sorted(set(a)|set(b)|set(c)):
        if name == phone_use.PRIVACY:
            continue
        src = right / ("." if name.startswith("tracker/") else "health") / name
        dst = left / ("." if name.startswith("tracker/") else "health") / name
        if name.startswith("phone-use/") and state:
            for data,path in ((a,base/"health"/name),(b,dst),(c,src)):
                if name in data:
                    doc = phone_use._masked(phone_use._check(json.loads(path.read_bytes())),state)
                    if doc is None:
                        data.pop(name)
                    else:
                        data[name]=digest(json.dumps(doc,sort_keys=True).encode())
        if choose(a.get(name),b.get(name),c.get(name),name.split("/")[0] if "/" in name else "journal")==1:
            continue
        if name not in c or not src.exists():
            dst.unlink(missing_ok=True)
            continue
        private_dir(dst.parent)
        if name.startswith("audio/"):
            raw = replay.decrypt(replay.cipher(right/"health"),src)
            nonce = secrets.token_bytes(12)
            encrypted = replay.cipher(left/"health",True).encrypt(nonce,raw,name[6:].encode())
            dst.unlink(missing_ok=True)
            replay.commit(dst,nonce+encrypted)
        else:
            shutil.copyfile(src,dst)
    if state:
        phone_use.apply_removals(left/"health",state)


def reconcile(inputs, output, password, workspace, *, initial=False):
    """inputs are (stream, passphrase) pairs, ordered ancestor, phone, computer."""
    with tempfile.TemporaryDirectory(dir=workspace) as directory:
        tmp = Path(directory)
        base,left,right = (tmp/n for n in ("common","phone","desktop"))
        if initial:
            private_dir(base/"health")
            private_dir(base/"tracker")
            Store(db_path(base)).db.close()
        for root,(stream,secret) in zip((left,right) if initial else (base,left,right),inputs,strict=True):
            archive.restore(stream,secret,root)
        parents = [fingerprint(left),fingerprint(right)]
        merge_tables(base,left,right)
        merge_files(base,left,right)
        expected = fingerprint(left)
        with tempfile.TemporaryFile(dir=tmp) as stream:
            count = archive.export(left/"health",db_path(left),stream,password,parents=parents)
            stream.seek(0)
            archive.restore(stream,password,tmp/"verified")
            if fingerprint(tmp/"verified") != expected:
                raise ValueError("Verification mismatch")
            stream.seek(0)
            shutil.copyfileobj(stream,output)
        return count


def main():
    import argparse
    import getpass
    from pulse_insights.platform_io import data_path
    parser=argparse.ArgumentParser(description=__doc__)
    group=parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--common",type=Path,help="Last verified history shared by both devices")
    group.add_argument("--initial",action="store_true",help="First connection of independent histories only")
    for name in ("phone","desktop","output"):
        parser.add_argument(name,type=Path)
    args=parser.parse_args()
    with ExitStack() as stack:
        inputs=[]
        for name in ("common","phone","desktop"):
            path=getattr(args,name)
            if path:
                inputs.append((stack.enter_context(path.open("rb")),getpass.getpass(f"{name} passphrase: ")))
        secret=getpass.getpass("New archive passphrase: ")
        if secret != getpass.getpass("Confirm new passphrase: "):
            parser.error("Passphrases differ")
        with tempfile.NamedTemporaryFile(dir=args.output.parent,delete=False) as target:
            try:
                count=reconcile(inputs,target,secret,private_dir(data_path("tracker")),initial=args.initial)
                target.flush()
                os.fsync(target.fileno())
                target.close()
                os.link(target.name,args.output)
                sync_dir(args.output.parent)
            finally:
                target.close()
                Path(target.name).unlink(missing_ok=True)
        print(count,"files verified. Both original histories remain unchanged.")


if __name__=="__main__":
    main()
