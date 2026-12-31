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
<title>BodyReadout 1.94</title><style>
body{font:16px/1.5 system-ui;background:#09121e;color:#b5c7db;margin:6vh auto;padding:0 22px;max-width:440px}
h1,b{color:#f0f6fa}h1{font-size:34px;letter-spacing:-.04em;margin:8px 0}small{color:#91edd5;letter-spacing:.14em}
a{display:block;text-align:center;color:#09121e;background:#91edd5;padding:16px;border-radius:18px;text-decoration:none;font-weight:650;margin:24px 0 12px}
section{border-radius:22px;background:#142233;padding:4px 20px;margin-top:28px}
</style>
<small>BODYREADOUT &nbsp; / &nbsp; PIXEL</small><h1>BodyReadout 1.94</h1>
<p>Finish any recordings before installing. An update would interrupt a recording.</p>
<a href="BodyReadoutPhone.apk" download>Download update</a>
<p>Open the download and choose <b>Update</b>. Your saved history and settings stay in place.</p>
<section><p><b>What is new</b></p>
<p>Watch 2.8.15 can sync recordings without Wi-Fi. Allow Nearby devices on both devices and turn on Receive watch data under Phone server &gt; Watch.</p>
<p>Ring coverage lets a trusted assistant check gap times and recovery counts without sharing oxygen or pulse values. Choose it under Edit permissions.</p>
<p>Review watch interval variation and ECG contact through optional, read-only assistant reports. These reports do not diagnose heart conditions.</p>
<p>Share live oxygen and pulse with a trusted assistant under Phone server &gt; Sharing &gt; Edit permissions &gt; Live oximeter. Existing permissions stay unchanged.</p>
<p>Open Today &gt; All-day heart rate for the last 24 hours of BodyReadout watch samples, gaps and optional sync reminders. This feature does not detect irregular rhythms.</p>
<p>Optional event reports are available under Settings &gt; Connected assistants &gt; Add event reports. Existing sharing permissions stay unchanged until you confirm.</p></section>"""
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

def show_update():
    """Display the current private installer in memory, without writing a URL or QR image to disk."""
    import io
    import qrcode
    from AppKit import (NSApplication, NSAlert, NSImage, NSImageView, NSApplicationActivationPolicyAccessory,
                        NSImageScaleProportionallyUpOrDown)
    from Foundation import NSData, NSMakeRect
    from host import address

    key, expiry = (HOME / "update").read_text().split()
    if time.time() >= float(expiry):
        raise SystemExit("The local update has expired.")
    ip = address((HOME / "address").read_text().strip())
    buffer = io.BytesIO()
    qrcode.make(f"http://{ip}:18774/{key}/").save(buffer, format="PNG")
    data = NSData.dataWithBytes_length_(buffer.getvalue(), buffer.tell())
    app = NSApplication.sharedApplication()
    app.setActivationPolicy_(NSApplicationActivationPolicyAccessory)
    alert = NSAlert.alloc().init()
    alert.setMessageText_("Update BodyReadout to 1.94")
    alert.setInformativeText_(
        "Finish recordings first. On the same private Wi-Fi, use your phone’s regular Camera app "
        "to scan this update code. Choose Download update, then Update.\n\n"
        "Open Today → All-day heart rate for coverage and optional sync reminders. "
        "Use watch version 2.8.15 for automatic Bluetooth sync."
    )
    view = NSImageView.alloc().initWithFrame_(NSMakeRect(0, 0, 320, 320))
    view.setImageScaling_(NSImageScaleProportionallyUpOrDown)
    view.setImage_(NSImage.alloc().initWithData_(data))
    alert.setAccessoryView_(view)
    alert.addButtonWithTitle_("Close update code")
    app.activateIgnoringOtherApps_(True)
    alert.runModal()


if __name__=='__main__':
    if '--show' in sys.argv:
        show_update()
    elif '--issue' in sys.argv:
        os.umask(0o077)
        key=secrets.token_urlsafe(22)
        (HOME/'update').write_text(key+' '+str(time.time()+86400))
        print('http://'+(HOME/'address').read_text().strip()+':18774/'+key+'/')
    else:serve()
