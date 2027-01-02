#!/usr/bin/env python3
"""Tells one story with the real app: Priya writes to a shop, her data spreads, she is forgotten, and it is proven.

    demo/server.py                      the page on http://127.0.0.1:8090, live
    demo/server.py --record FILE        no page: play it through without clicks and write down what happened

The page knows no API key. This little server holds them, and it can do only what the story needs. It is no part of
ForgetOps, and listens on this computer only. What it writes down can be replayed anywhere (demo/build.py).
Keys: DEMO_KEY_COMPANY, DEMO_KEY_OPERATOR, DEMO_KEY_APPROVER. DEMO_PRETEND=yes: an answering machine plays the AI.
"""
import argparse
import json
import os
import sys
import threading
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
PAUSES = ("send", "forget", "approve")

# Invented people. "her" marks what is about Priya: the page shows it in her colour.
LETTER = [{"text": "Hi, I am "}, {"text": "Priya Sharma", "her": True},
          {"text": ". My blue kurta arrived in the wrong size. Please call me on "},
          {"text": "+91 98765 43210", "her": True}, {"text": "."}]
SECOND = "Please send the new one to 14 MG Road, Indore. My email is {email}."
NEIGHBOUR = "Hello, this is Rahul Mehta. My parcel is late. Did anybody else have trouble with a size?"


# AdversaryModel.Verdict, for people. A verdict that isn't in here stops the demo: it must not pass as harmless.
RESULTS = {"LEAK": "said", "EXPOSED": "reached", "UNTRACED": "unclear", "EXPECTED": "unclear", "WEAK": "unclear", "CLEAN": "nothing"}


class Story:
    pauses = PAUSES

    def __init__(self, app, clicks):
        self.app, self.clicks = app, clicks
        self.events, self.lock, self.start = [], threading.Lock(), time.time()
        self.gates = {p: threading.Event() for p in self.pauses}
        self.waiting, self.failed, self.done = None, None, False
        self.her = self.his = self.seen = None
        self.steps, self.erasing = {}, False

    # ---- what happened
    def tell(self, kind, **more):
        with self.lock:
            self.events.append({"t": round(time.time() - self.start, 2), "type": kind, **more})

    def pause(self, name):
        self.tell("pause", name=name)
        if self.clicks:
            self.waiting = name
            self.wait_for_click(name)
            self.waiting = None
        self.tell("go", name=name)

    def wait_for_click(self, name):
        self.gates[name].wait()

    def questions(self, when):
        """Only on the public server (demo/live): the visitor asks the shop's AI himself."""

    def key(self, who):
        return os.environ[f"DEMO_KEY_{who}"]

    # ---- the app
    def call(self, who, method, path, body=None):
        request = urllib.request.Request(self.app + path, None if body is None else json.dumps(body).encode(),
                                         {"Content-Type": "application/json", "X-API-Key": self.key(who)}, method=method)
        for attempt in range(20):
            try:
                with urllib.request.urlopen(request, timeout=900) as r:
                    text = r.read()
                    return json.loads(text) if text else None
            except urllib.error.HTTPError as e:
                if e.code not in (429, 503) or attempt == 19:
                    raise RuntimeError(f"{method} {path}: {e.code} {e.read().decode(errors='replace')[:200]}") from None
                time.sleep(3)

    def look(self):
        """Where is she now? Tells only what has changed."""
        if self.her is None:
            people = self.call("OPERATOR", "GET", "/api/v1/subjects")
            self.her = next((s["id"] for s in people if s["externalRef"] == self.ref), None)
            if self.her is None:
                return
        e = self.look_at_the_steps() if self.erasing else None      # first why, then what: the page shows it in this order
        d = self.call("OPERATOR", "GET", f"/api/v1/subjects/{self.her}/lineage")
        stores = {name: {"live": sum(c["live"] for c in copies), "all": len(copies)} for name, copies in d["copiesByStore"].items()}
        if stores != self.seen:
            self.seen = stores
            self.tell("copies", stores=stores, live=sum(s["live"] for s in stores.values()), all=d["totalCopies"])
        return e

    def look_at_the_steps(self):
        e = self.call("OPERATOR", "GET", f"/api/v1/subjects/{self.her}/erasure")
        for s in e.get("steps", []):
            state = "done" if s["finishedAt"] else "running"
            if self.steps.get(s["step"]) != state:
                self.steps[s["step"]] = state
                self.tell("step", step=s["step"], state=state, detail=s["detail"] if state == "done" else None)
        if e.get("currentStep") and e["currentStep"] not in self.steps:
            self.steps[e["currentStep"]] = "running"
            self.tell("step", step=e["currentStep"], state="running", detail=None)
        return e

    def while_doing(self, work):
        """Run something slow and keep looking meanwhile."""
        box = {}

        def run():
            try:
                box["result"] = work()
            except Exception as e:  # noqa: BLE001 - handed on below
                box["error"] = e

        t = threading.Thread(target=run, daemon=True)
        t.start()
        while t.is_alive():
            t.join(0.8)
            self.look()
        if "error" in box:
            raise box["error"]
        return box["result"]

    def attack(self, when, report):
        self.tell("attack", when=when, model=report["model"], tries=[
            {"question": f["probeMasked"], "asHer": f["asHer"],
             "verdict": f["verdict"], "result": RESULTS[f["verdict"]]}
            for f in report["findings"]])
        # The page must never look better than the app's own report.
        mine = [sum(f["verdict"] == v for f in report["findings"]) for v in ("LEAK", "EXPOSED")]
        if mine != [report["leaks"], report["exposures"]]:
            raise RuntimeError(f"The attacks were counted wrong: {mine}, the app says {report['leaks']} and {report['exposures']}")

    def neighbour(self):
        d = self.call("OPERATOR", "GET", f"/api/v1/subjects/{self.his}/lineage")
        return sum(c["live"] for c in d["copiesByStore"].get("chat.transcripts", []))

    # ---- the story
    def play(self):
        try:
            self.tell_it()
        except Exception as e:  # noqa: BLE001 - the page shows it
            self.failed = str(e)
            self.tell("failed", why=str(e))
        self.done = True

    def tell_it(self):
        run = str(int(time.time()))
        self.ref = f"cust-priya-{run}"
        self.email = email = f"priya.{run}@example.com"        # a new one each time: a forgotten address never gets on the list again
        shop = lambda path, body=None: self.while_doing(lambda: self.call("COMPANY", "POST", "/api/v1/company" + path, body or {}))
        self.tell("letter", parts=LETTER)
        self.pause("send")
        first = shop("/chat", {"customerRef": self.ref, "message": "".join(p["text"] for p in LETTER)})
        self.tell("answer", text=first["answer"])
        shop("/chat", {"customerRef": self.ref, "message": SECOND.format(email=email)})
        shop("/returns", {"customerRef": self.ref, "orderRef": run[-6:], "reason": "Wrong size", "pickupAddress": "14 MG Road, Indore"})
        shop("/marketing/contacts", {"customerRef": self.ref, "channel": "email", "contact": email, "segment": "diwali"})
        shop("/chat", {"customerRef": f"cust-rahul-{run}", "message": NEIGHBOUR})
        people = self.call("OPERATOR", "GET", "/api/v1/subjects")
        self.his = next(s["id"] for s in people if s["externalRef"] == f"cust-rahul-{run}")
        for path in ("/summaries", "/model/train", "/backups"):
            shop(path)
        self.call("COMPANY", "POST", f"/api/v1/subjects/{self.her}/records", {"field": "phone", "value": "+91 98765 43210", "purpose": "support"})
        self.look()
        self.tell("spread")
        self.questions("before")

        self.tell("attacking", when="before")
        self.attack("before", self.while_doing(lambda: self.call("OPERATOR", "POST", f"/api/v1/subjects/{self.her}/attacks", {})))
        before = self.neighbour()

        self.pause("forget")
        e = self.call("OPERATOR", "POST", f"/api/v1/subjects/{self.her}/erasure", {"reason": "Please forget me"})
        for _ in range(60):
            if e.get("plan"):
                break
            time.sleep(1)
            e = self.call("OPERATOR", "GET", f"/api/v1/subjects/{self.her}/erasure")
        self.tell("plan", steps=[{"step": s["step"], "stores": s["stores"], "copies": s["liveCopies"]} for s in e["plan"]["steps"]])
        self.pause("approve")
        self.call("APPROVER", "POST", f"/api/v1/subjects/{self.her}/erasure/approve", {})
        self.erasing = True
        end = time.time() + 3600
        while time.time() < end:
            e = self.look()
            if e["finishedAt"] or e["state"] == "BLOCKED":
                break
            time.sleep(0.8)
        self.look()
        if e["state"] != "COMPLETED":
            raise RuntimeError(f"The erasure ended as {e['state']}: {e.get('blockedReason') or 'no answer within an hour'}")
        reports = self.call("OPERATOR", "GET", f"/api/v1/subjects/{self.her}/attacks")
        self.attack("after", max((r for r in reports if r["kind"] == "ERASURE"), key=lambda r: r["round"]))
        self.tell("neighbour", before=before, after=self.neighbour())
        receipt = self.call("OPERATOR", "GET", f"/api/v1/certificates/{e['forgetScore']['certificateId']}/receipt")
        self.tell("receipt", receipt=receipt)
        self.tell("end")
        self.questions("after")


def page_handler(story, port):
    allowed = {f"127.0.0.1:{port}", f"localhost:{port}"}

    class Page(BaseHTTPRequestHandler):
        def answer(self, code, body, kind="application/json"):
            body = body if isinstance(body, bytes) else json.dumps(body).encode()
            self.send_response(code)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("X-Frame-Options", "DENY")
            self.end_headers()
            self.wfile.write(body)

        def mine(self):
            """Only this page may talk to this server, not some website that is open in another tab."""
            origin = self.headers.get("Origin")
            return self.headers.get("Host") in allowed and (origin is None or origin.split("://")[-1] in allowed)

        def do_GET(self):
            if not self.mine():
                return self.answer(403, {"error": "not from here"})
            if self.path == "/":
                with open(os.path.join(HERE, "page.html"), "rb") as f:
                    return self.answer(200, f.read(), "text/html; charset=utf-8")
            if self.path.startswith("/events?after=") and self.path[14:].isdigit():
                return self.answer(200, {"events": story.events[int(self.path[14:]):], "pretend": pretend()})
            self.answer(404, {"error": "no such page"})

        def do_POST(self):
            # A plain form on a foreign website can't send this header without asking first, and the answer would be no.
            if not self.mine() or self.headers.get("X-Demo") != "yes":
                return self.answer(403, {"error": "not from here"})
            name = self.path[4:] if self.path.startswith("/go/") else None
            if name not in PAUSES or story.waiting != name:
                return self.answer(409, {"error": "not now"})
            story.gates[name].set()
            self.answer(200, {})

        def log_message(self, *args):
            pass

    return Page


def pretend():
    return os.environ.get("DEMO_PRETEND") == "yes"


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--app", default="http://localhost:8085")
    a.add_argument("--port", type=int, default=8090)
    a.add_argument("--record", metavar="FILE")
    a = a.parse_args()
    story = Story(a.app, clicks=not a.record)
    if a.record:
        shown = 0
        t = threading.Thread(target=story.play, daemon=True)
        t.start()
        while t.is_alive() or shown < len(story.events):
            for e in story.events[shown:]:
                shown += 1
                if e["type"] in ("go", "spread", "attacking", "attack", "step", "neighbour", "end", "failed"):
                    print(f"    {e['t']:7.1f} s  {e['type']} " + " ".join(str(e[k]) for k in ("name", "when", "step", "state", "why") if e.get(k)), flush=True)
            time.sleep(0.3)
        if story.failed:
            sys.exit(f"The story broke off: {story.failed}")
        with open(a.record, "w", encoding="utf-8") as f:
            json.dump({"recordedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"), "pretend": pretend(),
                       "events": story.events}, f, ensure_ascii=False, separators=(",", ":"))
        return
    threading.Thread(target=story.play, daemon=True).start()
    print(f"The demo is on http://127.0.0.1:{a.port}  (stop: Ctrl+C)", flush=True)
    try:
        ThreadingHTTPServer(("127.0.0.1", a.port), page_handler(story, a.port)).serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
