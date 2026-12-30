"""python3 -B demo/test_demo.py"""
import json
import os
import re
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))


def build(recording):
    with tempfile.TemporaryDirectory() as d:
        source, target = os.path.join(d, "r.json"), os.path.join(d, "o.html")
        with open(source, "w", encoding="utf-8") as f:
            json.dump(recording, f)
        done = subprocess.run([sys.executable, os.path.join(HERE, "build.py"), source, target], capture_output=True, text=True)
        page = open(target, encoding="utf-8").read() if done.returncode == 0 else None
        return done.returncode, page


class DemoTest(unittest.TestCase):
    def setUp(self):
        with open(os.path.join(HERE, "page.html"), encoding="utf-8") as f:
            self.page = f.read()

    def test_the_page_loads_nothing_from_anywhere(self):
        text = self.page.replace("http://www.w3.org/2000/svg", "")
        self.assertIsNone(re.search(r"https?://|<link(?! rel=\"icon\" href=\"data:,\")|@import|<img|<iframe", text))
        self.assertIn("default-src 'none'", text)

    def test_what_the_machine_reports_is_never_treated_as_html(self):
        self.assertIsNone(re.search(r"innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval\(", self.page))

    def test_a_recording_can_not_break_out_of_its_place(self):
        nasty = {"events": [{"t": 0, "type": "answer", "text": "</script><script>alert(1)</script><!--"}, {"t": 1, "type": "end"}]}
        code, page = build(nasty)
        self.assertEqual(0, code)
        self.assertNotIn("alert(1)</script>", page)
        inside = re.search(r'id="recording">(.*?)</script>', page, re.S)[1]
        self.assertEqual(nasty, json.loads(inside))

    def test_a_broken_off_recording_is_refused(self):
        self.assertNotEqual(0, build({"events": [{"t": 0, "type": "failed", "why": "x"}]})[0])


if __name__ == "__main__":
    unittest.main()
