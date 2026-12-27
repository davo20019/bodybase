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
