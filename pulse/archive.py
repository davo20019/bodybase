"""Private, append-only gzip chunks. Ack only after durable storage."""
import gzip
import json
import os
from pathlib import Path
import tempfile
import uuid
import zlib


def decode(blob):
    d = zlib.decompressobj(16 + zlib.MAX_WBITS)
    raw = d.decompress(blob, 1_000_000)
    if not d.eof or d.unused_data or d.unconsumed_tail:
        raise ValueError("Invalid compressed record")
    line, body = raw.split(b'\n',1)
    meta = json.loads(line)
    if (meta.get('format') != 1 or str(uuid.UUID(meta['session'])) != meta['session']
            or type(meta['part']) is not int or not 0 <= meta['part'] <= 9999999
            or meta['mode'] not in ('night','workout','research') or type(meta['epoch_ms']) is not int
            or not isinstance(meta['sensors'],list)):
        raise ValueError('Bad metadata')
    return meta,body


def store(base,blob):
    meta,_ = decode(blob)
    folder = base / 'sessions' / meta['session']
    folder.mkdir(parents=True,exist_ok=True,mode=0o700)
    dst = folder / f"{meta['part']:07d}.gz"
    if dst.exists():
        if dst.read_bytes()!=blob:
            raise ValueError('Conflicting batch')
        return
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
        f.write(blob)
        f.flush()
        os.fsync(f.fileno())
    try:
        os.replace(f.name,dst)
        fd=os.open(folder,os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)
    finally:
        Path(f.name).unlink(missing_ok=True)


def parts(folder):
    for path in sorted(folder.glob('*.gz')):
        yield decode(path.read_bytes())
