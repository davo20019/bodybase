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
    apk=Path(__file__).with_name('PulseNight.apk')
    host=(HOME/'address').read_text().strip()
    prefix='/'+key
    landing=b"""<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Pulse Night 1.16</title><style>
body{font:16px/1.5 system-ui;background:#09121e;color:#b5c7db;margin:6vh auto;padding:0 22px;max-width:440px}
h1,b{color:#f0f6fa}h1{font-size:34px;letter-spacing:-.04em;margin:8px 0}small{color:#91edd5;letter-spacing:.14em}
a{display:block;text-align:center;color:#09121e;background:#91edd5;padding:16px;border-radius:18px;text-decoration:none;font-weight:650;margin:24px 0 12px}
section{border-radius:22px;background:#142233;padding:4px 20px;margin-top:28px}
</style>
<small>WORKOUT PULSE &nbsp; / &nbsp; PIXEL</small><h1>Pulse Night 1.16</h1>
<p>Stop listening before installing. An update would interrupt a recording.</p>
<a href="PulseNight.apk" download>Download update</a>
<p>Open the download and choose <b>Update</b>. Your Mac pairing and sync choices carry over.</p>
<section><p><b>Smart Night</b></p>
<p>Open Pulse Night once after the update. Check <b>Settings &rarr; Smart Night &rarr; Morning phone use</b>. It starts enabled.</p>
<p>From 6 to 9 AM, six continuous minutes with the Pixel awake and unlocked can help end Night if your watch also detects movement. Keep your Mac online and Pixel on home Wi-Fi.</p>
<p>No screen contents or app names are collected. You can leave Watch recording off on the Tonight tab. Smart Night runs on the watch and listening stays manual.</p></section>"""
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args):pass
        def do_GET(self,head=False):
            path=urlsplit(self.path).path
            if not ipaddress.ip_address(self.client_address[0]).is_private or time.time()>=float(expiry) or path not in (prefix+'/',prefix+'/PulseNight.apk'):
                self.send_error(404)
                return
            page=path.endswith('/')
            self.send_response(200)
            self.send_header('Content-Type','text/html;charset=utf-8' if page else 'application/vnd.android.package-archive')
            if not page:self.send_header('Content-Disposition','attachment; filename="PulseNight.apk"')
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
        subprocess.run(['/bin/launchctl','remove','dev.loor.pulse.update'])

if __name__=='__main__':
    if '--issue' in sys.argv:
        os.umask(0o077)
        key=secrets.token_urlsafe(22)
        (HOME/'update').write_text(key+' '+str(time.time()+86400))
        print('http://'+(HOME/'address').read_text().strip()+':18774/'+key+'/')
    else:serve()
