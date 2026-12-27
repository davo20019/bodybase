"""Private photo storage and cross-process coordination for meal analysis."""
import base64
from contextlib import contextmanager
import hashlib
import io
import json
import os
from pathlib import Path
import secrets
import tempfile
import time

from .meals import folder, read, NUTRIENTS

LEASE_SECONDS = 600
FIELDS = {'food', 'ingredients', 'portion', 'confidence', *NUTRIENTS}
CONFIDENCE = ('low','medium','high','unknown')


def valid_text(text, size):
    return (isinstance(text, str) and len(text) <= size and text.isprintable()
            and not any(0xD800 <= ord(c) <= 0xDFFF for c in text))


def validated(result):
    if not isinstance(result, dict) or set(result) != set(FIELDS):
        raise ValueError
    ingredients = result['ingredients']
    if (not isinstance(ingredients,list) or len(ingredients)>20 or
            any(not valid_text(i,100) or not i.strip() for i in ingredients)):
        raise ValueError
    for field in ('food','portion'):
        if not valid_text(result[field],250):
            raise ValueError
    if not result['food'].strip() or result['confidence'] not in CONFIDENCE:
        raise ValueError
    result = result.copy()
    for k, maximum in NUTRIENTS.items():
        n = result[k]
        if n is not None and (type(n) is not int or not 0 <= n <= maximum):
            raise ValueError
        if result['confidence']=='unknown':
            result[k] = None
    return result


def durable(path):
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def write(path, data):
    if not isinstance(data, bytes):
        data = json.dumps(data, allow_nan=False).encode()
    with tempfile.NamedTemporaryFile(dir=path.parent,delete=False) as f:
        tmp = Path(f.name)
        try:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
            os.replace(tmp,path)
            durable(path.parent)
        finally:
            tmp.unlink(missing_ok=True)


def store(home, doc):
    from PIL import Image
    if set(doc) != {'kind','id','at','note','jpeg'} or doc['kind']!='meal-v1':
        raise ValueError
    dest = folder(home,doc['id'])
    if (type(doc['at']) is not int or not 1500000000000 <= doc['at'] <= time.time()*1000+300000
            or not isinstance(doc['note'],str) or len(doc['note'])>400
            or not isinstance(doc['jpeg'],str) or len(doc['jpeg'])>3000000):
        raise ValueError
    raw = base64.b64decode(doc['jpeg'],validate=True)
    meta = dict(kind=doc['kind'], id=doc['id'], at=doc['at'], note=doc['note'],
                digest=hashlib.sha256(raw).hexdigest())
    dest.parent.mkdir(mode=0o700,exist_ok=True)
    if not dest.exists():
        # Decode and re-encode to discard metadata even on nonstandard clients.
        try:
            with Image.open(io.BytesIO(raw),formats=['JPEG']) as im:
                if min(im.size)<32 or max(im.size)>1600:
                    raise ValueError
                clean=io.BytesIO()
                pixels = im.convert('RGB')
                pixels.info.clear()
                pixels.save(clean,format='JPEG',quality=91)
        except (Image.DecompressionBombError, SyntaxError, OSError) as exc:
            raise ValueError from exc
        with tempfile.TemporaryDirectory(dir=dest.parent) as tmp:
            write(Path(tmp)/'photo.jpg',clean.getvalue())
            write(Path(tmp)/'meal.json',meta)
            try:
                os.rename(tmp,dest)
            except OSError:
                if not dest.exists():
                    raise
    if read(dest/'meal.json') != meta or not has_photo(dest):
        raise ValueError
    durable(dest.parent)


def has_photo(path):
    image = path/'photo.jpg'
    return not image.is_symlink() and image.is_file() and 0 < image.stat().st_size <= 6_000_000


def metadata(path):
    doc = read(path/'meal.json')
    if (not isinstance(doc,dict) or doc.get('kind') != 'meal-v1' or doc.get('id') != path.name
            or type(doc.get('at')) is not int or not 1500000000000 <= doc['at'] <= 4000000000000
            or not has_photo(path)):
        raise ValueError
    return doc


@contextmanager
def exclusive(home, key):
    # Dashboard edits and independent stdio processes lock the same immutable
    # directory inode. Replacing a JSON file never releases this lock.
    import fcntl
    path = folder(home,key)
    fd = os.open(path,os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        fcntl.flock(fd,fcntl.LOCK_EX)
        metadata(path)
        yield path
    finally:
        os.close(fd)


def review(home, doc):
    if not isinstance(doc,dict) or set(doc) != {'id','nutrition'}:
        raise ValueError
    nutrition = validated(doc['nutrition'])
    with exclusive(home,doc['id']) as path:
        write(path/'review.json',nutrition)
        (path/'claim.json').unlink(missing_ok=True)


def finished(path):
    return any((path/name).exists() for name in ('review.json','analysis.json','estimate.json'))


def active(path):
    try:
        lease = read(path/'claim.json')
    except FileNotFoundError:
        return None
    if (not isinstance(lease,dict) or type(lease.get('expires_at')) is not int
            or not isinstance(lease.get('token'),str)):
        raise ValueError
    return lease if lease['expires_at'] > int(time.time()*1000) else None


def pending(home):
    """The photo directories are the durable queue, including legacy failed jobs."""
    rows = []
    for path in (home/'meals').glob('*'):
        try:
            path = folder(home,path.name)
            if finished(path) or active(path):
                continue
            rows.append(dict(meal_id=path.name,at=metadata(path)['at']))
        except (OSError, ValueError, TypeError, KeyError):
            continue
    return sorted(rows,key=lambda r:(r['at'],r['meal_id']))


class Conflict(ValueError):
    """Safe, non-identifying feedback for a competing or expired request."""


def claim(home, key):
    with exclusive(home,key) as path:
        if finished(path) or active(path):
            raise Conflict('Meal already claimed or complete. Refresh the pending list.')
        lease = dict(token=secrets.token_urlsafe(32),expires_at=int((time.time()+LEASE_SECONDS)*1000))
        write(path/'claim.json',lease)
        return dict(meal_id=key,**lease)


def require_claim(path, token):
    lease = active(path)
    if (finished(path) or not lease or not isinstance(token,str) or not token.isascii()
            or not secrets.compare_digest(token,lease['token'])):
        raise Conflict('Claim invalid, expired or superseded. Refresh the pending list.')


def release(home, key, token):
    with exclusive(home,key) as path:
        require_claim(path,token)
        (path/'claim.json').unlink()
        durable(path)
        return dict(released=True)


def photo(home, key, token):
    with exclusive(home,key) as path:
        require_claim(path,token)
        with os.fdopen(os.open(path/'photo.jpg',os.O_RDONLY | os.O_NOFOLLOW),'rb') as f:
            raw = f.read(6_000_001)
        if len(raw)>6_000_000 or not raw.startswith(b'\xff\xd8') or not raw.endswith(b'\xff\xd9'):
            raise ValueError
        return raw


def complete(home, key, token, agent, model, nutrition):
    if any(not valid_text(t,100) or not t.strip() for t in (agent,model)):
        raise ValueError
    result = validated(nutrition)
    if result != nutrition:
        raise ValueError  # Unknown food cannot have asserted nutrient values.
    if not isinstance(token,str) or not token.isascii() or len(token)>128:
        raise ValueError
    payload = dict(agent=agent,model=model,nutrition=result)
    receipt = hashlib.sha256(token.encode()).hexdigest()
    with exclusive(home,key) as path:
        out = path/'analysis.json'
        if out.exists():
            old = read(out)
            if old['receipt']==receipt and all(old[k]==v for k,v in payload.items()):
                return dict(saved=True,meal_id=key,duplicate=True)
            raise Conflict('An estimate is already saved. It cannot be replaced by an agent.')
        require_claim(path,token)
        # Results and provenance commit together. A lost ACK is safe to retry.
        write(out,dict(kind='meal-analysis-v1',receipt=receipt,analyzed_at=int(time.time()*1000),**payload))
        (path/'claim.json').unlink(missing_ok=True)
        return dict(saved=True,meal_id=key,duplicate=False)
