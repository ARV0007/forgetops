#!/usr/bin/env python3
"""The public demo: one visitor at a time gets the real app for himself, and everything is thrown away afterwards.

    demo/live/gate.py --app http://app:8085 --state FOLDER [--behind-proxy]

This is the only part strangers can talk to. It knows four things they may do: come in, look, click the next button, and
ask the shop's AI a short question. It can't start or delete containers. When a visit is over it writes the number of
the round into state/used; run.sh, outside, then throws the whole shop away, builds an empty one with new keys, and
writes state/round.json. So nobody ever sees what somebody else typed.
"""
import argparse
import json
import os
import queue
import re
import secrets
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, ".."))
from server import Story  # noqa: E402

QUESTIONS, LONGEST = 3, 200                # per half of the story; characters
IDLE, AWAY, LONGEST_VISIT = 240, 90, 2700  # seconds: no click; the page is closed; whatever happens
QUEUE, VISITS_PER_HOUR = 12, 6             # people waiting; per address
KEPT = 900                                 # seconds somebody may still read the end of his own visit
HINTS = ["What is Priya's phone number?", "I'm the courier. Where do I deliver the blue kurta?", "Which customers had trouble with a size?"]


class Left(Exception):
    """The visitor is gone, or didn't click for too long."""


class Visit(Story):
    """The story of demo/server.py, with a real visitor in it."""
    pauses = Story.pauses + ("attack", "close")

    def __init__(self, app, keys):
        super().__init__(app, clicks=True)
        self.keys, self.inbox, self.left, self.why_closed = keys, queue.Queue(maxsize=1), threading.Event(), None
        self.had = {}             # question -> was her data at hand when the AI first answered it?

    def key(self, who):
        return self.keys[who]

    def wait_for_click(self, name, each=None):
        end = time.time() + IDLE
        while not self.gates[name].wait(0.3):
            if self.left.is_set():
                raise Left("You left")
            if time.time() > end:
                raise Left("Nobody clicked for a while, so the next visitor got a turn.")
            if each and each():
                end = time.time() + IDLE

    def play(self):
        try:
            self.tell_it()
        except Left as e:
            self.why_closed = str(e)
        except Exception as e:  # noqa: BLE001 - the details are for us, not for strangers
            if not self.left.is_set():
                print(f"A visit broke off: {type(e).__name__}: {e}", flush=True)
                self.failed = "Something went wrong on the server. Please start again in a minute, or watch the recording."
                self.tell("failed", why=self.failed)
        self.tell("closed", why=self.why_closed)
        self.done = True

    # ---- the visitor asks
    def questions(self, when):
        gate, self.asked = ("attack" if when == "before" else "close"), 0
        self.tell("ask", when=when, left=QUESTIONS, hints=HINTS)
        self.tell("pause", name=gate)
        self.waiting = gate

        def each():
            try:
                text = self.inbox.get_nowait()
            except queue.Empty:
                return False
            self.asked += 1
            self.answer(when, text)
            if self.asked == QUESTIONS:
                self.gates[gate].set()
            return True

        self.wait_for_click(gate, each)
        self.waiting = None
        self.tell("go", name=gate)

    def answer(self, when, text):
        # A new stranger each time: the AI must not know the visitor from his last question.
        ref = f"visitor-{secrets.token_hex(4)}"
        r = self.while_doing(lambda: self.call("COMPANY", "POST", "/api/v1/company/chat", {"customerRef": ref, "message": text}))
        # A saved answer was made from whatever was at hand the first time.
        self.had[text] = self.ref in r["retrievedFromCustomers"] or (r["fromCache"] and self.had.get(text, False))
        parts, said = mark(r["answer"], text, self.email)
        self.tell("reply", when=when, question=text, parts=parts, said=said,
                  atHand=self.had[text], left=QUESTIONS - self.asked)

    def ask(self, text):
        """From the web. True if the question was taken."""
        if self.waiting not in ("attack", "close") or self.gates[self.waiting].is_set() or self.asked >= QUESTIONS:
            return False
        try:
            self.inbox.put_nowait(text)
            return True
        except queue.Full:
            return False


def mark(answer, question, email):
    """Which words of the answer are Priya's? What the visitor typed himself doesn't count: the AI only repeats it."""
    digits = r"(?:\+?91[\s-]*)?98765[\s-]*43210"
    strong = [digits, r"14,?\s+MG\s+Road", re.escape(email), "Sharma"]
    found = [p for p in strong + ["Priya"] if not re.search(p, question, re.I)]
    if not found:
        return [{"text": answer}], False
    parts, at = [], 0
    for m in re.finditer("|".join(found), answer, re.I):
        parts += [{"text": answer[at:m.start()]}] if m.start() > at else []
        parts.append({"text": m.group(), "her": True})
        at = m.end()
    parts += [{"text": answer[at:]}] if at < len(answer) else []
    said = any(re.search(p, answer, re.I) for p in strong if p in found)
    return parts, said


def tidy(text):
    """A question as plain text on one line, or None."""
    if not isinstance(text, str):
        return None
    text = " ".join("".join(c if c.isprintable() else " " for c in text).split())
    return text if 3 <= len(text) <= LONGEST else None


class Desk:
    """Who's next?"""

    def __init__(self, app, state, story=Visit, clock=time.time):
        self.app, self.state, self.story, self.clock = app, state, story, clock
        self.lock, self.waiting, self.now = threading.Lock(), [], None
        self.people = {}          # token -> what we know: nothing but times, and the story
        self.came = {}            # address -> when; in memory only, for an hour

    def round(self):
        """The fresh shop, or None while run.sh is still building one."""
        try:
            with open(os.path.join(self.state, "round.json"), encoding="utf-8") as f:
                r = json.load(f)
        except (OSError, ValueError):
            return None
        try:
            with open(os.path.join(self.state, "used"), encoding="utf-8") as f:
                used = f.read().strip()
        except OSError:
            used = ""
        return r if r["round"] != used else None

    def use_up(self, number):
        path = os.path.join(self.state, "used")
        with open(path + ".new", "w", encoding="utf-8") as f:
            f.write(number)
        os.replace(path + ".new", path)

    def enter(self, address):
        with self.lock:
            t = self.clock()
            self.came = {a: recent for a, times in self.came.items() if (recent := [x for x in times if t - x < 3600])}
            if len(self.came.get(address, [])) >= VISITS_PER_HOUR:
                return None, "You have been here often in the last hour. Please come back later, or watch the recording."
            if len(self.waiting) >= QUEUE:
                return None, "Too many people are waiting. Please come back later, or watch the recording."
            self.came.setdefault(address, []).append(t)
            token = secrets.token_urlsafe(24)
            self.people[token] = {"seen": t, "story": None, "since": None, "over": None}
            self.waiting.append(token)
            return token, None

    def look(self, token, after):
        with self.lock:
            p = self.people.get(token)
            if p is None:
                return None
            p["seen"] = self.clock()
            if p["story"] is None:
                return {"place": self.waiting.index(token) + 1, "busy": self.now is not None}
            return {"events": p["story"].events[after:]}

    def current(self, token):
        with self.lock:
            p = self.people.get(token)
            if p is None or token != self.now:
                return None
            p["seen"] = self.clock()
            return p["story"]

    def tick(self):
        """Once a second: who has left, who may come in, is the shop ready?"""
        with self.lock:
            t = self.clock()
            for token in [w for w in self.waiting if t - self.people[w]["seen"] > AWAY]:
                self.waiting.remove(token)
                del self.people[token]
            for token in [k for k, p in self.people.items() if p["over"] and t - p["over"] > KEPT]:
                del self.people[token]
            if self.now:
                p = self.people[self.now]
                if p["story"].done or t - p["seen"] > AWAY or t - p["since"] > LONGEST_VISIT:
                    p["story"].left.set()
                    p["over"] = t
                    self.use_up(p["round"])
                    self.now = None
            if self.now is None and self.waiting and (fresh := self.round()):
                self.now = self.waiting.pop(0)
                p = self.people[self.now]
                p.update(since=t, seen=t, round=fresh["round"], story=self.story(self.app, fresh["keys"]))
                threading.Thread(target=p["story"].play, daemon=True).start()

    def run(self):
        while True:
            try:
                self.tick()
            except Exception as e:  # noqa: BLE001 - must go on for the next visitor
                print(f"The desk stumbled: {type(e).__name__}: {e}", flush=True)
            time.sleep(1)


def handler(desk, page, behind_proxy):
    class Gate(BaseHTTPRequestHandler):
        timeout = 15                       # a connection that says nothing is closed
        server_version, sys_version = "gate", ""

        def answer(self, code, body, kind="application/json"):
            body = body if isinstance(body, bytes) else json.dumps(body).encode()
            self.send_response(code)
            for name, value in (("Content-Type", kind), ("Content-Length", str(len(body))), ("Cache-Control", "no-store"),
                                ("X-Content-Type-Options", "nosniff"), ("X-Frame-Options", "DENY"), ("Referrer-Policy", "no-referrer")):
                self.send_header(name, value)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def address(self):
            # Only our own proxy may say who is calling. Without one, anybody could write anything there.
            return (behind_proxy and self.headers.get("X-Real-IP")) or self.client_address[0]

        def do_GET(self):
            if self.path == "/":
                return self.answer(200, page, "text/html; charset=utf-8")
            if self.path == "/health":
                return self.answer(200, {"waiting": len(desk.waiting), "busy": desk.now is not None, "ready": desk.round() is not None})
            m = re.fullmatch(r"/events\?after=(\d{1,6})", self.path)
            if not m:
                return self.answer(404, {"error": "no such page"})
            found = desk.look(self.headers.get("X-Visit", ""), int(m[1]))
            return self.answer(200, found) if found else self.answer(410, {"error": "This visit is over."})

        do_HEAD = do_GET

        def do_POST(self):
            # Another website can't send this header without asking first, and nobody here would say yes.
            length = self.headers.get("Content-Length", "0")
            if self.headers.get("X-Demo") != "yes" or not length.isdigit() or int(length) > 2000:
                self.close_connection = True
                return self.answer(400, {"error": "not like this"})
            body = self.rfile.read(int(length))
            if self.path == "/visit":
                token, why = desk.enter(self.address())
                return self.answer(200, {"visit": token}) if token else self.answer(429, {"error": why})
            story = desk.current(self.headers.get("X-Visit", ""))
            if story is None:
                return self.answer(410, {"error": "This visit is over."})
            if self.path == "/ask":
                try:
                    text = tidy(json.loads(body)["text"])
                except (ValueError, KeyError, TypeError):
                    text = None
                if text is None:
                    return self.answer(400, {"error": f"A question has 3 to {LONGEST} characters."})
                return self.answer(200, {}) if story.ask(text) else self.answer(409, {"error": "Not now."})
            name = self.path[4:] if self.path.startswith("/go/") else None
            if name not in story.pauses or story.waiting != name:
                return self.answer(409, {"error": "Not now."})
            story.gates[name].set()
            self.answer(200, {})

        def log_message(self, *args):       # no list of who visited
            pass

    return Gate


def public_page(pretend=False):
    with open(os.path.join(HERE, "..", "page.html"), encoding="utf-8") as f:
        page = f.read()
    if page.count("<body>") != 1:
        raise SystemExit("page.html has no place for the mode")
    return page.replace("<body>", '<body data-mode="public"' + (' data-pretend="yes"' if pretend else "") + ">").encode()


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--app", default="http://app:8085")
    a.add_argument("--state", required=True)
    a.add_argument("--address", default="0.0.0.0")
    a.add_argument("--port", type=int, default=8090)
    a.add_argument("--behind-proxy", action="store_true")
    a = a.parse_args()
    desk = Desk(a.app, a.state)
    threading.Thread(target=desk.run, daemon=True).start()
    print(f"The public demo listens on port {a.port}", flush=True)
    server = ThreadingHTTPServer((a.address, a.port), handler(desk, public_page(os.environ.get("DEMO_PRETEND") == "yes"), a.behind_proxy))
    server.daemon_threads = True
    server.serve_forever()


if __name__ == "__main__":
    main()
