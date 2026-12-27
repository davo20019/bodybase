"""Temporarily serve the signed APK to the chosen Pixel on home Wi-Fi."""
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from urllib.parse import urlsplit
import ipaddress, sys, secrets, time, shutil, os
from phone_receiver import HOME,Path
from host import prepare,show_code
apk=Path(__file__).with_name('BodyReadoutPhone.apk')
host=(HOME/'address').read_text().strip()
client=ipaddress.ip_address(sys.argv[1])
assert client.is_private and apk.is_file()
path=os.environ.get("INSTALL_PATH") or '/'+secrets.token_urlsafe(17)+'/BodyReadoutPhone.apk'
landing=b"""<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<title>BodyReadout</title><style>body{font:17px/1.5 system-ui;background:#0d151e;color:#b9cdd9;margin:13vh auto;padding:0 24px;max-width:460px}h1{color:#fff;font-size:38px;margin:15px 0}small{color:#8cf2ce;letter-spacing:.15em}a{display:block;text-align:center;color:#072120;background:#86f4ca;padding:16px 8px;border-radius:20px;text-decoration:none;font-weight:650;margin:30px 0}</style>
<small>BODYREADOUT</small><h1>BodyReadout</h1>Android<br>Preview the blood oxygen readings Samsung Health shared with Health Connect.
<a href="/BodyReadoutPhone.apk" download>Download BodyReadout</a>
Open the downloaded file to install it. In the app, choose <b>Preview blood oxygen</b>. No microphone permission or Mac pairing is needed for the preview.
<p>If this browser blocks downloads, open this page in Chrome.</p>"""
class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args):pass
    def do_GET(self,head=False):
        addr=ipaddress.ip_address(self.client_address[0])
        target=urlsplit(self.path).path
        if addr!=client and addr!=ipaddress.ip_address(host):
            self.send_error(403,"Use the paired phone on home Wi-Fi")
            return
        if target=='/':
            self.send_response(200)
            self.send_header('Content-Type','text/html;charset=utf-8')
            self.send_header('Content-Length',str(len(landing)))
            self.send_header('Cache-Control','no-store')
            self.end_headers()
            if not head:self.wfile.write(landing)
            return
        if target not in (path,'/BodyReadoutPhone.apk'):
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header('Content-Type','application/vnd.android.package-archive')
        self.send_header('Content-Disposition','attachment; filename="BodyReadoutPhone.apk"')
        self.send_header('Content-Length',str(apk.stat().st_size))
        self.send_header('Cache-Control','no-store')
        self.end_headers()
        if not head:
            with apk.open('rb') as f:shutil.copyfileobj(f,self.wfile)
            print('Download sent' if addr==client else 'Local check')
    def do_HEAD(self):self.do_GET(True)
with ThreadingHTTPServer((host,18774),Handler) as srv:
    print('http://'+host+':18774/')
    if not os.environ.get('INSTALL_PATH'):show_code(HOME,host,prepare(HOME,host)[1])
    srv.timeout=1
    end=(HOME/'join').stat().st_mtime+1200
    while time.time()<end and (HOME/'join').exists():srv.handle_request()
