"""Both apps' colors must stay readable: WCAG 2.2 AA, 4.5:1 for words and 3:1 for controls."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parent
PHONE = ROOT / 'night-phone/app/src/main'


def rgb(value):
    return [int(value[i:i+2], 16) for i in (0, 2, 4)]


def ratio(a, b):
    def light(c):
        parts = [v/255/12.92 if v/255 <= .04045 else ((v/255+.055)/1.055)**2.4 for v in c]
        return .2126*parts[0] + .7152*parts[1] + .0722*parts[2]
    hi, lo = sorted((light(a), light(b)), reverse=True)
    return (hi+.05)/(lo+.05)


def faded(front, back, alpha):
    return [f*alpha + b*(1-alpha) for f, b in zip(front, back)]


def xml(path):
    return {k: rgb(v) for k, v in re.findall(r'name="(\w+)">#(\w{6})<', path.read_text())}


class ContrastTests(unittest.TestCase):
    def check(self, colors, pairs, minimum):
        for front, backs in pairs.items():
            for back in backs.split():
                with self.subTest(front=front, back=back):
                    self.assertGreaterEqual(ratio(colors[front], colors[back]), minimum)

    def test_phone(self):
        light = xml(ROOT / 'brand/res/values/colors.xml')
        dark = {**light, **xml(PHONE / 'res/values-night/colors.xml')}
        for name, c in (('light', light), ('dark', dark)):
            with self.subTest(theme=name):
                self.check(c, {'ink': 'page card tint', 'soft': 'page card tint', 'accent': 'page card tint',
                    'warn': 'page card', 'on_accent': 'accent', 'on_stop': 'stop',
                    'segment': 'glass', 'glass_ink': 'glass'}, 4.5)
                self.check(c, {'edge': 'page card', 'accent': 'page card', 'stop': 'page card'}, 3)
                # A locked row still says what was chosen.
                for word in ('ink', 'soft', 'accent'):
                    self.assertGreaterEqual(ratio(faded(c[word], c['page'], .75), faded(c['card'], c['page'], .75)), 3)

    def test_watch(self):
        source = (ROOT / 'wear/src/main/java/dev/loor/pulse/Look.java').read_text()
        c = {k.lower(): rgb(v) for k, v in re.findall(r'(\w+)=0xff(\w{6})', source)}
        c['black'] = [0, 0, 0]
        self.check(c, {'ink': 'black tint', 'soft': 'black', 'warn': 'black', 'glass': 'black',
            'on_accent': 'accent stop warn'}, 4.5)
        self.check(c, {'edge': 'black', 'accent': 'black', 'stop': 'black'}, 3)


if __name__ == '__main__':
    unittest.main()
