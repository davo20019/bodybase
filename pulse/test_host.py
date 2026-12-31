import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch

import host


class HostTests(unittest.TestCase):
    def test_private_address_only(self):
        for value in ('127.0.0.1','0.0.0.0','example.org','172.32.0.1','192.0.2.1','10.0.0.5\nextra'):
            with self.assertRaises(ValueError):
                host.address(value)

    def test_qr_has_no_secret_or_pin_and_setup_is_idempotent(self):
        with tempfile.TemporaryDirectory() as temp:
            home = Path(temp)/'host'
            ip = '10.0.0.5'
            pem, cert, token = host.prepare(home, ip)
            self.assertEqual(host.prepare(home, ip), (pem,cert,token))
            with self.assertRaises(ValueError):
                host.prepare(home, '10.0.0.6')
            qr = host.descriptor(ip,cert)
            self.assertEqual(qr.splitlines(), ['bodybase-pair-v1',ip,cert])
            self.assertNotIn(token, qr)
            with patch('builtins.print'):
                host.show_code(home,ip,cert)
            self.assertEqual(len((home/'join').read_text()), 8)
            self.assertTrue((home/'pair-phone.png').read_bytes().startswith(b'\x89PNG'))


class PairingTests(unittest.IsolatedAsyncioTestCase):
    async def test_pinned_connection_expiry_and_single_use(self):
        import asyncio
        import base64
        import os
        import socket
        import ssl
        import time
        import phone_receiver

        with tempfile.TemporaryDirectory() as temp:
            home = Path(temp)
            _, cert, _ = host.prepare(home,'10.0.0.5')
            (home/'address').write_text('127.0.0.1')
            (home/'phone.token').write_bytes(b'synthetic')
            context = ssl.create_default_context(cadata=base64.b64decode(cert))
            with socket.socket() as sock:
                sock.bind(('127.0.0.1',0))
                port = sock.getsockname()[1]

            async def pair(code):
                reader, writer = await asyncio.open_connection('127.0.0.1',port,ssl=context,server_hostname='pulse.local')
                try:
                    writer.write(f'PAIR {code}\n'.encode())
                    return await asyncio.wait_for(reader.readline(),2)
                finally:
                    writer.close()
                    await writer.wait_closed()

            async def request_move(token):
                reader, writer = await asyncio.open_connection(
                    '127.0.0.1', port, ssl=context, server_hostname='pulse.local')
                try:
                    writer.write(token + b'\n{"setup":"move-history"}\n')
                    return await asyncio.wait_for(reader.read(), 2)
                finally:
                    writer.close()
                    await writer.wait_closed()

            server = asyncio.create_task(phone_receiver.run(home,port))
            try:
                await asyncio.sleep(.15)
                code = phone_receiver.issue(home)
                os.utime(home/'join',(time.time()-1300,)*2)
                self.assertEqual(await pair(code),b'')
                code = phone_receiver.issue(home)
                for _ in range(6):
                    self.assertEqual(await pair('wrong'),b'')
                self.assertEqual(await pair(code),b'')
                code = phone_receiver.issue(home)
                self.assertCountEqual(await asyncio.gather(pair(code),pair(code)),[b'synthetic\n',b''])
                self.assertFalse((home/'join').exists())
                with patch.object(phone_receiver, 'open_transfer_window', return_value=True) as show:
                    self.assertEqual(await request_move(b'invalid'), b'')
                    show.assert_not_called()
                    self.assertEqual(await request_move(b'synthetic'), b'\x01\x02')
                    self.assertEqual(await request_move(b'synthetic'), b'\x01\x02')
                    show.assert_called_once_with()
            finally:
                server.cancel()
                await asyncio.gather(server,return_exceptions=True)
