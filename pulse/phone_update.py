"""Time-limited, LAN-only delivery of a signed companion update. No new pairing."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit
from wifi_receiver import HOME
from pathlib import Path
import ipaddress, shutil, time, secrets, os, subprocess
import sys

def serve():
    private=HOME/'update'
    key,expiry=private.read_text().split()
    apk=Path(__file__).with_name('BodyReadoutPhone.apk')
    host=(HOME/'address').read_text().strip()
    prefix='/'+key
    landing=b"""<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>BodyReadout 1.25</title><style>
body{font:16px/1.5 system-ui;background:#09121e;color:#b5c7db;margin:6vh auto;padding:0 22px;max-width:440px}
h1,b{color:#f0f6fa}h1{font-size:34px;letter-spacing:-.04em;margin:8px 0}small{color:#91edd5;letter-spacing:.14em}
a{display:block;text-align:center;color:#09121e;background:#91edd5;padding:16px;border-radius:18px;text-decoration:none;font-weight:650;margin:24px 0 12px}
section{border-radius:22px;background:#142233;padding:4px 20px;margin-top:28px}
</style>
<small>BODYREADOUT &nbsp; / &nbsp; PIXEL</small><h1>BodyReadout 1.25</h1>
<p>Finish any recordings before installing. An update would interrupt a recording.</p>
<a href="BodyReadoutPhone.apk" download>Download update</a>
<p>Open the download and choose <b>Update</b>. Your Mac pairing and sync choices carry over.</p>
<section><p><b>Automatic workout heart rate</b></p>
<p>Open BodyReadout once. Settings &rarr; Workouts shows Automatic heart rate. Keep the Pixel and watch near home Wi-Fi. The phone maintains a quiet connection notification.</p>
<p>With BodyReadout 2.7.0 or later on the watch, start your workout normally. No BLE sharing or approval tap is needed. Night recording takes priority.</p></section>"""
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args):pass
        def do_GET(self,head=False):
            path=urlsplit(self.path).path
            if not ipaddress.ip_address(self.client_address[0]).is_private or time.time()>=float(expiry) or path not in (prefix+'/',prefix+'/BodyReadoutPhone.apk'):
                self.send_error(404)
                return
            page=path.endswith('/')
            self.send_response(200)
            self.send_header('Content-Type','text/html;charset=utf-8' if page else 'application/vnd.android.package-archive')
            if not page:self.send_header('Content-Disposition','attachment; filename="BodyReadoutPhone.apk"')
            self.send_header('Content-Length',str(len(landing) if page else apk.stat().st_size))
            self.send_header('Cache-Control','no-store')
            self.send_header('Referrer-Policy','no-referrer')
            self.end_headers()
            if not head:
                if page:self.wfile.write(landing)
                else:
                    with apk.open('rb') as f:shutil.copyfileobj(f,self.wfile)
        def do_HEAD(self):self.do_GET(True)
    with ThreadingHTTPServer((host,18774),Handler) as srv:
        srv.timeout=30
        while time.time()<float(expiry):srv.handle_request()
    if private.read_text().split()[0]==key:
        private.unlink()
        if sys.platform=='darwin':subprocess.run(['/bin/launchctl','remove','io.github.davo20019.bodyreadout.update'])

if __name__=='__main__':
    if '--issue' in sys.argv:
        os.umask(0o077)
        key=secrets.token_urlsafe(22)
        (HOME/'update').write_text(key+' '+str(time.time()+86400))
        print('http://'+(HOME/'address').read_text().strip()+':18774/'+key+'/')
    else:serve()
