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
        text = re.sub(r'<a href="https://[^"]*">', "", self.page.replace("http://www.w3.org/2000/svg", ""))  # a link loads nothing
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


    def test_every_verdict_of_the_app_has_a_place_on_the_page(self):
        with open(os.path.join(HERE, "../src/main/java/com/forgetops/adversary/AdversaryModel.java"), encoding="utf-8") as f:
            verdicts = re.search(r"enum Verdict \{([^}]*)\}", f.read())[1].replace(" ", "").split(",")
        sys.path.insert(0, HERE)
        import server
        self.assertEqual(set(verdicts), set(server.RESULTS))
        self.assertEqual("said", server.RESULTS["LEAK"])
        for result in set(server.RESULTS.values()) - {"nothing"}:
            self.assertIn(".dot." + result, self.page)

    def test_no_name_is_used_twice(self):
        ids = re.findall(r'\bid="([^"]+)"', self.page)
        self.assertEqual(sorted(set(ids)), sorted(ids))
        for used in set(re.findall(r'\$\("([^"]+)"\)', self.page)):
            self.assertIn(used, ids)

    def test_a_recording_without_verdicts_is_refused(self):
        old = {"events": [{"t": 0, "type": "attack", "when": "before", "tries": [{"question": "x", "result": "unclear"}]}, {"t": 1, "type": "end"}]}
        self.assertNotEqual(0, build(old)[0])


if __name__ == "__main__":
    unittest.main()
