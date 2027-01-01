#!/usr/bin/env python3
"""Puts a recorded run into the page: one file that plays anywhere, without a server.

    demo/build.py RECORDING.json OUTPUT.html
"""
import json
import os
import sys

with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "page.html"), encoding="utf-8") as f:
    page = f.read()
with open(sys.argv[1], encoding="utf-8") as f:
    recording = json.load(f)
if recording["events"][-1]["type"] != "end":
    sys.exit("This recording is not complete")
# The first recordings called a leak "unclear", because the demo had its name wrong. They must not be shown.
if any("verdict" not in t for e in recording["events"] if e["type"] == "attack" for t in e["tries"]):
    sys.exit("This recording is too old: it doesn't say what each attack found. Record it again")
place = '<script type="application/json" id="recording">null</script>'
if page.count(place) != 1:
    sys.exit("page.html has no place for the recording")
# "<" could end the script block early
data = json.dumps(recording, ensure_ascii=False, separators=(",", ":")).replace("<", "\\u003c")
with open(sys.argv[2], "w", encoding="utf-8") as f:
    f.write(page.replace(place, place.replace("null", data)))
print(f"{sys.argv[2]}: {os.path.getsize(sys.argv[2]) // 1024} KB")
