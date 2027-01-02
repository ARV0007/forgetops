#!/usr/bin/env python3
"""The canary person. On every push an invented customer walks through the whole shop and leaves traces everywhere.
Then she asks to be forgotten, and we look for her in all raw data: not through ForgetOps, but past it.

    canary.py --app URL --database "COMMAND" --look "NAME=COMMAND" ... [--rest "NAME=COMMAND" ...] [--report FILE]

--database  prints a complete dump of the database (pg_dump)
--look      prints raw data in which she must not be found afterwards; "!" after the name: before, she must be in it
--rest      the same, but only reported (known leftovers)
Keys for the API: CANARY_KEY_COMPANY, CANARY_KEY_OPERATOR, CANARY_KEY_APPROVER, CANARY_KEY_ADMIN

She has random details, so a hit can only be her. She is also searched for in other clothes: without spaces, encoded
as Base64, hex, URL or UTF-16. A second invented customer stays, and must still be there at the end.
"""
import argparse
import base64
import json
import os
import random
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
failures = []


def say(ok, text):
    print(("  OK  " if ok else "  FAIL ") + text, flush=True)
    if not ok:
        failures.append(text)


class Person:
    def __init__(self, first, run):
        letters = lambda n: "".join(random.choices("bcdfghjklmnpqrstvwxz", k=n))
        digits = lambda n: "".join(random.choices("0123456789", k=n))
        self.ref = f"canary-{first.lower()}-{run}"
        self.name = f"{first} {letters(9).capitalize()}"
        self.phone = f"+91 9{digits(4)} {digits(5)}"
        self.email = f"{letters(10)}@example.org"
        self.street = f"{letters(9).capitalize()} Gali"

    def needles(self):
        """What to look for. The customer number is not among them: the proof is allowed to carry it."""
        national = re.sub(r"\D", "", self.phone)[-10:]
        return {"name": [self.name.split()[1]], "phone": [f"{national[:5]} {national[5:]}", national, f"{national[:5]}-{national[5:]}"],
                "email": [self.email.split("@")[0]], "address": [self.street.split()[0]]}


def disguises(text):
    """The same text as it may lie on a disk. Lower case, because the haystack is made lower case too."""
    raw = text.encode()
    forms = {raw.lower(), raw.hex().encode(), urllib.parse.quote(text).lower().encode(),
             urllib.parse.quote_plus(text).lower().encode(), text.lower().encode("utf-16-le")}
    b64 = set()
    for pad in range(3):                              # Base64 looks different at each of three positions
        whole = base64.b64encode(b"\0" * pad + raw)
        inner = whole[(pad * 8 + 5) // 6: (len(raw) + pad) * 8 // 6]
        if len(inner) >= 8:
            b64 |= {inner, inner.replace(b"+", b"-").replace(b"/", b"_")}
    return forms, b64


def hits(data, person):
    """{kind of detail: how often} in these bytes."""
    low, out = data.lower(), {}
    for kind, texts in person.needles().items():
        n = 0
        for text in texts:
            plain, b64 = disguises(text)
            n += sum(low.count(f) for f in plain) + sum(data.count(f) for f in b64)
        if n:
            out[kind] = n
    return out


def columns_with(dump, person):
    """{(table, column)} of a pg_dump in which a detail of hers stands."""
    found, table, names = set(), None, []
    for line in dump.split(b"\n"):
        if table is None:
            m = re.match(rb"COPY (?:public\.)?(\w+) \((.*)\) FROM stdin;", line)
            if m:
                table, names = m[1].decode(), [c.strip().strip('"') for c in m[2].decode().split(",")]
        elif line == b"\\.":
            table = None
        elif hits(line, person):
            for name, value in zip(names, line.split(b"\t")):
                if value.startswith(b"\\\\x"):        # bytea: look inside
                    value += b" " + bytes.fromhex(value[3:].decode())
                if hits(value, person):
                    found.add((table, name))
    return found


def read(command):
    for attempt in range(8):                          # files that change while they are being read: once more
        done = subprocess.run(command, shell=True, capture_output=True)
        if done.returncode == 0 and done.stdout:
            return done.stdout
        time.sleep(1)
    raise SystemExit(f"  FAIL could not read raw data: {command}\n{done.stderr.decode(errors='replace')[-500:]}")


class Shop:
    timeout = 300

    def __init__(self, app):
        self.app = app

    def call(self, who, method, path, body=None):
        request = urllib.request.Request(self.app + path, None if body is None else json.dumps(body).encode(),
                                         {"Content-Type": "application/json", "X-API-Key": os.environ[f"CANARY_KEY_{who}"]},
                                         method=method)
        for attempt in range(5):
            try:
                with urllib.request.urlopen(request, timeout=self.timeout) as r:
                    text = r.read()
                    return json.loads(text) if text else None
            except urllib.error.URLError as e:
                if not isinstance(e, urllib.error.HTTPError):
                    raise SystemExit(f"  FAIL {self.app} doesn't answer: {e.reason}")
                if e.code != 503 or attempt == 4:     # 503 = "ask again"
                    raise SystemExit(f"  FAIL {method} {path}: {e.code} {e.read().decode(errors='replace')[:300]}")
                time.sleep(2)

    def visit(self, p):
        """Everything a customer can do here. What isn't walked is not proven."""
        company = lambda path, body=None: self.call("COMPANY", "POST", "/api/v1/company" + path, body or {})
        p.question = f"Hi, I am {p.name}. My kurta arrived in the wrong size, please call {p.phone}."
        company("/chat", {"customerRef": p.ref, "message": p.question})
        company("/chat", {"customerRef": p.ref, "message": f"The parcel is at {p.street} 12, Indore. You can also write to {p.email}."})
        company("/returns", {"customerRef": p.ref, "orderRef": "7731", "reason": f"{p.name} says it is too small",
                             "pickupAddress": f"{p.street} 12, Indore"})
        company("/marketing/contacts", {"customerRef": p.ref, "channel": "email", "contact": p.email, "segment": "canary"})
        people = self.call("OPERATOR", "GET", "/api/v1/subjects")
        p.id = next(s["id"] for s in people if s["externalRef"] == p.ref)
        self.call("COMPANY", "POST", f"/api/v1/subjects/{p.id}/records", {"field": "phone", "value": p.phone, "purpose": "support"})

    def everybody(self):
        for path in ("/summaries", "/model/train", "/backups"):
            self.call("COMPANY", "POST", "/api/v1/company" + path, {})

    def forget(self, p, seconds):
        path = f"/api/v1/subjects/{p.id}/erasure"
        self.call("OPERATOR", "POST", path, {"reason": "Please forget me"})
        self.call("APPROVER", "POST", path + "/approve", {})
        end = time.time() + seconds
        while time.time() < end:
            s = self.call("OPERATOR", "GET", path)
            if s.get("finishedAt") or s["state"] == "BLOCKED":
                return s["state"]
            time.sleep(2)
        return f"not finished after {seconds} seconds"


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--app", required=True)
    a.add_argument("--database", required=True)
    a.add_argument("--look", action="append", default=[])
    a.add_argument("--rest", action="append", default=[])
    a.add_argument("--seconds", type=int, default=600)
    a.add_argument("--report")
    a = a.parse_args()
    split = lambda items: [(n.rstrip("!"), n.endswith("!"), c) for n, _, c in (i.partition("=") for i in items)]
    look, rest = split(a.look), split(a.rest)
    with open(os.path.join(HERE, "privacy-map.json"), encoding="utf-8") as f:
        tables = json.load(f)["tables"]
    personal = {(t, c) for t, v in tables.items() for c in v["personal"]}

    run = str(int(time.time()))
    canary, neighbour, shop = Person("Canary", run), Person("Neighbour", run), Shop(a.app)
    print("The canary and her neighbour walk through the shop")
    shop.visit(canary)
    shop.visit(neighbour)
    shop.everybody()

    print("Before: is she really everywhere? (Otherwise the search afterwards proves nothing)")
    dump = read(a.database)
    where = columns_with(dump, canary)
    say(len(where) >= 6, f"She stands readable in {len(where)} columns of the database")
    for name, must, command in look:
        if must:
            h = hits(read(command), canary)
            say(bool(h), f"She is in: {name} ({', '.join(sorted(h)) or 'nothing found'})")
    lies = sorted((where | columns_with(dump, neighbour)) - personal)
    say(not lies, "The privacy map tells the truth: every column she is in is declared as personal" if not lies else
        "The privacy map calls these columns not personal, but she is in them: " + ", ".join(".".join(c) for c in lies))

    print("She asks to be forgotten")
    state = shop.forget(canary, a.seconds)
    say(state == "COMPLETED", f"Her erasure: {state}")

    # Postgres keeps deleted rows in its files. ForgetOps cleans up by itself every few minutes; here we don't wait.
    for attempt in range(6):
        swept = shop.call("ADMIN", "POST", "/api/v1/storage/sweep", {})
        if swept["coversUntil"]:
            break
        time.sleep(5)
    say(bool(swept["coversUntil"]) and shop.call("OPERATOR", "GET", "/api/v1/storage/sweep")["waiting"] == 0,
        "The files of Postgres were cleaned" if swept["coversUntil"] else f"The files of Postgres were not cleaned: {swept['problems']}")

    print("After: the search in the raw data")
    report = {"state": state, "columnsBefore": sorted(".".join(c) for c in where), "after": {}, "leftovers": {}}
    dump = read(a.database)
    h = report["after"]["database"] = hits(dump, canary)
    say(not h, "Nowhere in the database" if not h else
        f"Still in the database: {h} in {sorted('.'.join(c) for c in columns_with(dump, canary))}")
    say(bool(hits(dump, neighbour)), "Her neighbour still is")
    for name, must, command in look:
        data = read(command)
        h = report["after"][name] = hits(data, canary)
        say(not h, f"Nowhere in: {name}" if not h else f"Still in {name}: {h}")
        if must:
            say(bool(hits(data, neighbour)), f"Her neighbour still is in: {name}")
    # Her erasure threw away saved answers that he was in, too. The same question must work again (it once didn't).
    shop.call("COMPANY", "POST", "/api/v1/company/chat", {"customerRef": neighbour.ref, "message": neighbour.question})
    say(True, "The shop still works: her neighbour asks the same question again and gets an answer")
    for name, _, command in rest:
        h = report["leftovers"][name] = hits(read(command), canary)
        print(f"  ..  {name}: " + (f"known leftovers: {h}" if h else "nothing"))
    never = sorted(".".join(c) for c in personal - where if tables[c[0]]["forgotten"] not in
                   ("store:postgres.personal_record", "store:forgetops.evidence", "store:ml.intent_model"))
    if never:
        print("  ..  Personal, but the canary never got there (so not proven by this test): " + ", ".join(never))
    report["neverVisited"] = never
    if a.report:
        with open(a.report, "w", encoding="utf-8") as f:
            json.dump(report, f, indent=2)
    print("CANARY: " + (f"{len(failures)} PROBLEM(S)" if failures else "FORGOTTEN"))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
