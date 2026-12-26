#!/usr/bin/env python3
"""Runs the receipt checker's own script (the one inside /verify) without a browser, for tests (Day 15).

  check_in_js.py receipt receipt.json [--key ed25519:...] [--log public-log.json] [--page verify.html]
  check_in_js.py selftest

Uses Node if it's installed, else the JavaScript engine every Mac has (osascript). Prints the findings as JSON.
Exit code 0: nothing wrong was found.
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile

PAGE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../src/main/resources/web/verify.html")


def read(path):
    with open(path, encoding="utf-8") as f:
        return f.read()


def run(page, expression):
    html = read(page)
    script = html.split("<script>", 1)[1].split("</script>", 1)[0]
    # In both engines the program's last value is what we want: node -p prints it, osascript returns it.
    program = script + "\n;JSON.stringify(" + expression + ");\n"
    with tempfile.NamedTemporaryFile("w", suffix=".js", encoding="utf-8") as f:
        f.write(program)
        f.flush()
        if shutil.which("node"):
            command = ["node", "-p", "require('vm').runInThisContext(require('fs').readFileSync(%s,'utf8'))" % json.dumps(f.name)]
        elif shutil.which("osascript"):
            command = ["osascript", "-l", "JavaScript", f.name]
        else:
            sys.exit("Neither node nor osascript found")
        done = subprocess.run(command, capture_output=True, text=True, timeout=120)
    if done.returncode:
        sys.exit("JavaScript failed: " + done.stderr[-2000:])
    return json.loads(done.stdout)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("what", choices=["receipt", "selftest"])
    p.add_argument("file", nargs="?")
    p.add_argument("--key", default="")
    p.add_argument("--log")
    p.add_argument("--page", default=PAGE)
    a = p.parse_args()
    if a.what == "selftest":                    # our hashing against Python's, at every padding edge
        texts = ["x" * n for n in (0, 1, 55, 56, 63, 64, 65, 111, 112, 127, 128, 129, 300)] + ["नमस्ते €"]
        got = run(a.page, "%s.map(function (t) { return [ReceiptCheck.sha256(t), ReceiptCheck.sha512(t)]; })" % json.dumps(texts))
        want = [[hashlib.sha256(t.encode()).hexdigest(), hashlib.sha512(t.encode()).hexdigest()] for t in texts]
        print("hashing agrees with Python" if got == want else "HASHING DIFFERS")
        return 0 if got == want else 1
    mine = "ReceiptCheck.receipt(%s, %s)" % (json.dumps(read(a.file)), json.dumps(a.key))
    log = "ReceiptCheck.log(r, %s)" % json.dumps(json.loads(read(a.log))) if a.log else "null"
    out = run(a.page, "(function () { var r = %s; return { receipt: r, log: r.ok ? %s : null }; })()" % (mine, log))
    print(json.dumps(out, ensure_ascii=False))
    good = out["receipt"]["ok"] and out["receipt"]["signer"] != "other" and (not a.log or (out["log"] or {}).get("ok"))
    return 0 if good else 1


if __name__ == "__main__":
    sys.exit(main())
