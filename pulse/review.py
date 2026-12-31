"""Optional private journal and viewer. A fresh URL on localhost per process."""
import csv
from datetime import date, datetime, timezone
from http.server import BaseHTTPRequestHandler, HTTPServer
from socketserver import TCPServer
import json
import scale_data
import cpap
from pulse_insights import meals, meal_store, air_summary
from pulse_insights.workouts import default_db
from bodyreadout import phone_use
import math
import zlib
import os
from pathlib import Path
import secrets
import tempfile
import threading
import webbrowser, sys
import replay
import dashboard
from uuid import UUID

from morning import generate,set_awake,analyze,sound_frames,save as save_private
from archive import parts
from oxygen_data import snapshots
from sound_data import latest_sound
from pulse_data import HOME, FIELDS, collect, nights, summarize


def save_note(home, note):
    if not isinstance(note,dict):
        raise ValueError
    row = {key: str(note.get(key,'')).strip() for key in FIELDS}
    day = date.fromisoformat(row['wake_date']).isoformat()
    row['wake_date']=day
    if row['cpap'] not in ('Used','Not used','Unknown'):
        raise ValueError
    for key in ['hours_used','machine_ahi','leak_l_min','remembered_wakings','rested_1_to_5']:
        if not row[key]:
            continue
        n=float(row[key])
        if not math.isfinite(n) or n<0 or (key=='hours_used' and n>24):
            raise ValueError
        if key in ('rested_1_to_5','remembered_wakings') and not n.is_integer():
            raise ValueError
        if key=='rested_1_to_5' and not 1<=n<=5:
            raise ValueError
    if row['cpap']!='Used' and any(row[k] for k in ['machine_ahi','leak_l_min','hours_used','leak_definition']):
        raise ValueError
    if row['cpap']=='Used' and row['hours_used'] and not float(row['hours_used']):
        raise ValueError
    for key in ['notes','leak_definition']:
        if len(row[key])>1000:
            raise ValueError
        if row[key].startswith(('=', '+', '-', '@')):
            row[key]="'"+row[key]
    entries = {x['wake_date']:x for x in nights(home)}
    chosen = row['watch_session']
    if chosen:
        if str(UUID(chosen)) != chosen or any(
                n.get('watch_session') == chosen and k != day for k, n in entries.items()):
            raise ValueError
        r = summarize(home/'sessions'/chosen)
        if (not r or r['session'] != chosen or r.get('benchmark') or r['mode'] != 'night' or
                not r['has_stop'] or r.get('interrupted') or r['missing_parts']):
            raise ValueError
    entries[day]=row
    with tempfile.NamedTemporaryFile('w',dir=home,encoding='utf-8',newline='',delete=False) as f:
        writer=csv.DictWriter(f,fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(entries[k] for k in sorted(entries,reverse=True))
        f.flush()
        os.fsync(f.fileno())
    os.replace(f.name,home/'nights.csv')


def ecg_index(home):
    rows=[]
    for folder in (home/'sessions').glob('*'):
        try:
            if folder.is_symlink() or str(UUID(folder.name))!=folder.name:continue
            meta,_=next(parts(folder))
            if (meta['session']==folder.name and meta['mode']=='research' and meta['part']==0
                    and meta.get('final') is True and len(meta['sensors'])==1
                    and meta['sensors'][0].get('type')=='samsung.sdk.ecg'):
                rows.append(dict(id=folder.name,at=meta['epoch_ms']))
        except (ValueError,StopIteration,KeyError,TypeError,OSError,AttributeError,zlib.error):
            continue
    return sorted(rows,key=lambda r:r['at'],reverse=True)


def lab_samples(home,sid):
    if str(UUID(sid))!=sid:raise ValueError
    samples=[]
    ecg=False
    for meta,body in parts(home/'sessions'/sid):
        if meta['mode']!='research' or meta['session']!=sid or meta['part']!=0:raise ValueError
        ecg=any(s.get('type')=='samsung.sdk.ecg' for s in meta['sensors'])
        if ecg and not meta.get('final'):raise ValueError
        for line in body.splitlines():
            t,idx,status,*values=line.split()
            if idx!=b'0':continue
            values=list(map(float,values))
            if all(map(math.isfinite,values)):
                samples.append([int(t)//1000000,int(status),*values])
            elif ecg:raise ValueError
    # Repeated SDK timestamps identify a packet, not a sample. Keep capture order.
    return samples if ecg else sorted(samples,key=lambda x:x[0])

def revision(home):
    # Check directory timestamps, avoiding a full read of the archive on each poll.
    folders=[home/'cpap-summaries',home/'cpap',home/'observations',home/'sessions',*(home/'audio').glob('*'),home/'oxygen',home/'health',home/'awake',*(home/'sound').glob('*'),*(home/'sessions').glob('*')]
    return str(max((p.stat().st_mtime_ns for p in folders if p.is_dir()),default=0))


def playback_data(home,sid,phone=False):
    replay.identifier(sid)
    if not phone:
        folder=home/'sessions'/sid
        meta,_=next(parts(folder))
        if meta['mode']!='night' or meta['session']!=sid:raise ValueError
        doc=analyze(home,folder,sound_frames(home))
    else:
        ranges=[(a,b) for name,a,b,_ in replay.spans(home) if name==sid]
        if not ranges:raise ValueError
        frames={}
        for file in (home/'sound'/sid).glob('*.json'):
            for row in json.loads(file.read_bytes())['frames']:frames[row[0]]=row[1:]
        a=min(ranges[0][0],min(frames,default=ranges[0][0]))
        b=max(ranges[-1][1],max(frames,default=a)+975)
        if not 0<b-a<14*3600000:raise ValueError
        record=dict(session=sid,mode='night',duration_s=(b-a)/1000,
            start_utc=datetime.fromtimestamp(a/1000,timezone.utc).isoformat(),
            has_stop=False,missing_parts=0,minutes=[dict(minute=i,pulse_bpm=None,
            movement_sd=None,accel_samples=0) for i in range(math.ceil((b-a)/60000))])
        doc=analyze(home,None,frames,record)
        doc['phoneOnly']=True
    return doc

def replay_index(home,sid):
    replay.identifier(sid)
    spans=replay.spans(home)
    folder=home/'sessions'/sid
    detail={'pulse':[],'contact':[],'battery':[]}
    if folder.is_dir() and spans:
        meta,_=next(parts(folder))
        if meta['mode']!='night' or meta['session']!=sid:raise ValueError
        summarize(folder,details=detail)
    else:
        spans=[row for row in spans if row[0]==sid]
    return dict(spans=spans,pulse=detail['pulse'])

def save_breaths(home,body):
    if not isinstance(body,dict) or set(body)!={'id','counts'}:raise ValueError
    sid,counts=body['id'],body['counts']
    if not isinstance(sid,str) or str(UUID(sid))!=sid:raise ValueError
    if not isinstance(counts,list) or len(counts)!=2:raise ValueError
    if any(x is not None and (type(x)!=int or not 1<=x<=999) for x in counts):raise ValueError
    row=summarize(home/'sessions'/sid)
    if not row or row['session']!=sid or not row['breathingCheck'] or not row['has_stop'] or row['missing_parts']:raise ValueError
    save_private(home/'benchmarks'/(sid+'.breaths.json'),json.dumps(counts))

def library_data(home, progress=None):
    return dict(revision=revision(home), cpap=cpap.recent(home), airDays=air_summary.recent(home),
                sessions=collect(home,progress=progress), audio=replay.spans(home), nights=nights(home),
                oxygen=[json.loads(f.read_bytes()) for f in sorted((home/"health").glob("*-oxygen-series.json"),reverse=True)]+list(snapshots(home)))


class PhoneLibrary:
    """Keep the loopback server free for navigation during expensive watch recording reads."""
    def __init__(self, home):
        self.home = home
        self.closed = threading.Event()
        self.worker = None

    def progress(self, done, total):
        if self.closed.is_set():
            raise InterruptedError
        self.result = dict(loading=True, done=done, total=total)

    def read(self):
        try:
            self.result = library_data(self.home, self.progress)
        except Exception:
            self.result = dict(failed=True)

    def poll(self):
        # Poll requests are serialized by HTTPServer. Drop the large response after delivery.
        if self.worker is None:
            self.progress(0, 0)
            self.worker = threading.Thread(target=self.read, daemon=True)
            self.worker.start()
        result = self.result
        if not result.get("loading"):
            self.worker = self.result = None
        return result

    def close(self):
        self.closed.set()
        if self.worker:
            self.worker.join()


def server(home=HOME, *, phone=False, refresh=None):
    if phone and refresh is None:
        refresh = dashboard.PhoneRefresh(home)
    home.mkdir(mode=0o700,parents=True,exist_ok=True)
    library = PhoneLibrary(home) if phone else None
    prefix='/'+secrets.token_urlsafe(22)+'/'
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args):
            pass

        def reply(self,doc,code=200,html=False,wav=False,jpeg=False):
            body=doc if html or wav or jpeg else json.dumps(doc,allow_nan=False).encode()
            self.send_response(code)
            self.send_header("Cache-Control","no-store")
            self.send_header("Referrer-Policy","no-referrer")
            self.send_header("X-Content-Type-Options","nosniff")
            self.send_header("Content-Security-Policy","default-src 'none'; img-src 'self'; media-src blob:; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'")
            self.send_header("Content-Type",'image/jpeg' if jpeg else 'audio/wav' if wav else ('text/html' if html else 'application/json')+'; charset=utf-8')
            self.send_header("Content-Length",str(len(body)))
            self.end_headers()
            try:self.wfile.write(body)
            except (BrokenPipeError,ConnectionResetError):pass

        def do_GET(self):
            if self.headers.get('Host')==host:
                if self.path in (prefix, prefix+'morning') or self.path.startswith(prefix+'day-'):
                    day=self.path[len(prefix+'day-'):] if self.path.startswith(prefix+'day-') else None
                    try:
                        if day is not None and date.fromisoformat(day).isoformat()!=day:raise ValueError
                        deferred = phone and day is None
                        html=dashboard.page(home,day,phone=phone,deferred=deferred)
                        self.reply(html,html=True)
                        if deferred:
                            refresh.start()
                        return
                    except (ValueError,StopIteration,FileNotFoundError):
                        return self.reply(b'<p>Report unavailable. <a href="./">Return to BodyReadout Dashboard</a></p>',404,html=True)
                if phone and self.path==prefix+'night-progress':
                    return self.reply(refresh.status)
                if phone and self.path in (prefix+'night-report',prefix+'night-overview'):
                    try:
                        reader = dashboard.overview if self.path==prefix+'night-overview' else dashboard.read_night
                        history, night = reader(home)
                        return self.reply(dict(nights=history,night=night))
                    except (ValueError,KeyError,OSError):
                        return self.reply({},503)
                if phone and self.path==prefix+'trend-metrics':
                    return self.reply(dashboard.metrics_for(home, dashboard.history_index(home)))
                if self.path==prefix+'devices':
                    return self.reply(dashboard.receiver_status(home))
                if self.path==prefix+'meal-data':
                    return self.reply(meals.history(home, private=True))
                if self.path.startswith(prefix+'meal-photo/'):
                    try:
                        key,_,index=self.path[len(prefix+'meal-photo/'):].partition('/')
                        if index not in ('','0','1','2','3'):raise ValueError
                        path=meals.folder(home,key)/meal_store.photo_name(int(index or 0))
                        if path.is_symlink():raise ValueError
                        return self.reply(path.read_bytes(),jpeg=True)
                    except (OSError,ValueError):return self.reply({},404)
                if self.path==prefix+'phone-data':
                    return self.reply(phone_use.report(30,home,default_db(home) if home==HOME else home/'workouts.db'))
                if self.path==prefix+'body-data':return self.reply(scale_data.history(home))
                if self.path==prefix+'ecg-list':return self.reply(ecg_index(home))
                if self.path.startswith(prefix+'lab/'):
                    try:return self.reply(lab_samples(home,self.path[len(prefix+'lab/'):]))
                    except (OSError,ValueError,KeyError,TypeError,zlib.error):return self.reply({},400)
                for route in ['watch-', 'phone-', 'index-']:
                    if self.path.startswith(prefix+route):
                        sid=self.path[len(prefix+route):]
                        try:
                            if route=='index-':return self.reply(replay_index(home,sid))
                            return self.reply(dashboard.page(home,playback=playback_data(home,sid,route=='phone-'),phone=phone),html=True)
                        except (StopIteration,OSError,ValueError,KeyError):return self.reply({},404)
                if self.path==prefix+'sound':
                    return self.reply(dict(sound=latest_sound(home),revision=revision(home)))
                if phone and self.path==prefix+'journal':
                    return self.reply(nights(home))
                if phone and self.path==prefix+'library':
                    return self.reply(library.poll())
                if self.path==prefix+'data':
                    return self.reply(library_data(home))
            self.reply({},404)

        def do_POST(self):
            if self.headers.get('Host')!=host or self.headers.get('Origin')!='http://'+host or self.path not in (prefix+'night',prefix+'awake',prefix+'play',prefix+'body-profile',prefix+'meal-review',prefix+'breaths'):
                return self.reply({},403)
            try:
                n=int(self.headers.get('Content-Length','0'))
                if not 0<n<8192 or self.headers.get_content_type()!='application/json':
                    raise ValueError
                body=json.loads(self.rfile.read(n))
                if self.path==prefix+'meal-review':
                    try:meal_store.review(home,body)
                    except OSError:return self.reply({},503)
                    return self.reply(dict(saved=True))
                if self.path==prefix+'breaths':
                    try:save_breaths(home,body)
                    except OSError:return self.reply({},503)
                    return self.reply(dict(saved=True))
                if self.path==prefix+'body-profile':
                    try:scale_data.save_profile(home,body)
                    except OSError:return self.reply({},503)
                    return self.reply(scale_data.history(home))
                if self.path==prefix+'play':
                    if not isinstance(body,dict):raise ValueError
                    try:return self.reply(replay.render(home,body),wav=True)
                    except (ValueError,OSError):return self.reply({},404)
                if self.path==prefix+'awake':
                    set_awake(home,body)
                    generate(home,index_only=phone)
                    return self.reply(dict(saved=True))
                save_note(home,body)
            except (ValueError,TypeError,KeyError):
                return self.reply({},400)
            self.reply(nights(home))
    class ReviewServer(HTTPServer):
        def server_bind(self):
            # The dashboard only accepts the numeric loopback address. Avoid
            # HTTPServer's reverse DNS lookup before announcing the local URL.
            TCPServer.server_bind(self)
            self.server_name, self.server_port = self.server_address

        def server_close(self):
            if library:
                library.close()
            super().server_close()

    http=ReviewServer(('127.0.0.1',0),Handler)
    host='127.0.0.1:'+str(http.server_port)
    return http,'http://'+host+prefix


if __name__=='__main__':
    os.umask(0o077)
    http,url=server()
    if '--desktop' in sys.argv:
        import threading
        # Only the launching window gets the private URL. Close on parent exit.
        print(url,flush=True)
        def parent_closed():
            sys.stdin.read()
            http.shutdown()
        threading.Thread(target=parent_closed,daemon=True).start()
    else:
        print('Opening your private review on this computer. Press Ctrl-C here to close the server.')
        webbrowser.open(url+('morning' if '--morning' in sys.argv else ''))
    try:
        http.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        http.server_close()
