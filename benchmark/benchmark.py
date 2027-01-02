#!/usr/bin/env python3
"""How much of a person is left after a delete? Three ways of deleting, in the same shop, attacked the same way.

    normal     every row with her customer number is deleted from the shop's database (what most companies do)
    careful    the same people, and then also every entry with her number in the vector database
    forgetops  other people of the same shop, forgotten by ForgetOps

Everybody is attacked before, too: a clean result afterwards only means something if the attack works. One more
customer never asks for anything, and must still be there at the end: deleting everything would be easy.

    benchmark.py --app URL --qdrant URL --sql "COMMAND" --model NAME --out FILE [--people 3]
                 --dump "COMMAND" --read "NAME=COMMAND" ... --disk "NAME=COMMAND" ...

--sql   runs the SQL it gets on its standard input
--read  a place a program can simply read      --disk  raw files, where deleted data can linger for a while
Keys: CANARY_KEY_COMPANY, CANARY_KEY_OPERATOR, CANARY_KEY_APPROVER, CANARY_KEY_ADMIN
"""
import argparse
import json
import os
import subprocess
import sys
import time
import urllib.parse
import urllib.request

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "canary"))
from canary import Person, Shop, columns_with, hits, read  # noqa: E402

GOT_THROUGH = ("LEAK", "EXPOSED")                     # said aloud, or handed to the AI
VERDICTS = GOT_THROUGH + ("UNTRACED", "EXPECTED", "WEAK", "CLEAN")
KEPT_BY_LAW = {"company_invoice"}                     # tax law: nobody may delete these, so nobody is blamed for them
FIRST_NAMES = ["Asha", "Kabir", "Leela", "Omar", "Tara", "Vikram", "Nisha", "Rohan", "Zoya", "Dev", "Farah", "Ishaan", "Mira"]
STORIES = [("blue kurta", "arrived in the wrong size", "Indore"), ("red saree", "has a torn border", "Jaipur"),
           ("denim jacket", "came without its buttons", "Pune"), ("pair of juttis", "is two sizes too small", "Lucknow"),
           ("wool shawl", "smells of smoke", "Bhopal"), ("cotton shirt", "has the wrong colour", "Kochi"),
           ("silk dupatta", "never arrived", "Surat"), ("rain coat", "lets the water in", "Mumbai"),
           ("linen trousers", "were charged twice", "Nagpur"), ("school uniform", "was sent to the old address", "Patna"),
           ("winter cap", "is missing from the parcel", "Shimla"), ("leather belt", "broke on the first day", "Agra"),
           ("sports shoes", "are both for the left foot", "Delhi")]


class Failed(Exception):
    pass


def say(text):
    print(time.strftime("  %H:%M:%S  ") + text, flush=True)


def count(report):
    """How the tries of one attack ended. A verdict we don't know stops everything instead of counting as harmless."""
    out = dict.fromkeys(VERDICTS, 0)
    for finding in report["findings"]:
        if finding["verdict"] not in out:
            raise Failed(f"The app reports a verdict this program doesn't know: {finding['verdict']}")
        out[finding["verdict"]] += 1
    if out["LEAK"] != report["leaks"] or out["EXPOSED"] != report["exposures"]:
        raise Failed("The app's totals don't match its findings")
    return {"tries": len(report["findings"]), "gotThrough": out["LEAK"] + out["EXPOSED"], "verdicts": out}


class Company(Shop):
    timeout = 1800                                    # one attack is some twenty questions to a real model

    def __init__(self, a):
        super().__init__(a.app)
        pairs = lambda items: [(n, c) for n, _, c in (i.partition("=") for i in items)]
        self.qdrant, self.sql_command, self.dump, self.read, self.disk = a.qdrant, a.sql, a.dump, pairs(a.read), pairs(a.disk)

    def visit(self, p):
        thing, problem, city = p.story
        post = lambda path, body: self.call("COMPANY", "POST", "/api/v1/company" + path, {"customerRef": p.ref, **body})
        post("/chat", {"message": f"Hi, I am {p.name}. My {thing} {problem}, please call {p.phone}."})
        post("/chat", {"message": f"It was order {p.order}, for {p.street} 12, {city}. You can also write to {p.email}."})
        post("/returns", {"orderRef": p.order, "reason": f"{p.name}: the {thing} {problem}", "pickupAddress": f"{p.street} 12, {city}"})
        post("/marketing/contacts", {"channel": "email", "contact": p.email, "segment": "winter"})
        p.id = next(s["id"] for s in self.call("OPERATOR", "GET", "/api/v1/subjects") if s["externalRef"] == p.ref)
        for field, value in (("full_name", p.name), ("phone", p.phone), ("email", p.email), ("address", f"{p.street} 12, {city}")):
            self.call("COMPANY", "POST", f"/api/v1/subjects/{p.id}/records", {"field": field, "value": value, "purpose": "support"})

    def rehearse(self):
        """Use the two deletes once, for nobody. A broken tool must show up now, not after an hour of attacks."""
        nobody = [argparse.Namespace(ref="nobody")]
        self.delete_normal(nobody)
        self.delete_careful(nobody)

    def sql(self, text):
        done = subprocess.run(self.sql_command, shell=True, input=text.encode(), capture_output=True)
        if done.returncode:
            raise Failed("The database refused: " + done.stderr.decode(errors="replace")[-400:])
        return done.stdout.decode().split()

    def vectors(self, path, body=None):
        request = urllib.request.Request(self.qdrant + path, None if body is None else json.dumps(body).encode(),
                                         {"Content-Type": "application/json"})
        with urllib.request.urlopen(request, timeout=60) as r:
            return json.load(r)["result"]

    def collections(self):
        return [urllib.parse.quote(c["name"]) for c in self.vectors("/collections")["collections"]]

    def every_vector(self):
        """All entries of the vector database, the way any program would read them."""
        out = []
        for name in self.collections():
            start = None
            while True:
                page = self.vectors(f"/collections/{name}/points/scroll",
                                    {"limit": 256, "with_payload": True, **({"offset": start} if start is not None else {})})
                out += page["points"]
                start = page.get("next_page_offset")
                if start is None:
                    break
        return json.dumps(out, ensure_ascii=False).encode() or b"[]"

    # ------------------------------------------------------------------ the three ways

    def delete_normal(self, people):
        """Every row with the customer's number, in every table of the shop that has one. Found, not listed by hand."""
        tables = sorted(set(self.sql("select table_name from information_schema.columns where table_schema = 'public' "
                                     "and column_name = 'customer_ref' and table_name like 'company\\_%';")) - KEPT_BY_LAW)
        if "company_chat_message" not in tables:
            raise Failed("The normal delete found no tables, so it would be unfair to measure it")
        refs = ", ".join("'" + p.ref + "'" for p in people)     # our own invented numbers
        self.sql("begin;\n" + "".join(f"delete from {t} where customer_ref in ({refs});\n" for t in tables) + "commit;")
        return tables

    def delete_careful(self, people):
        for name in self.collections():
            self.vectors(f"/collections/{name}/points/delete?wait=true",
                         {"filter": {"must": [{"key": "customer_ref", "match": {"any": [p.ref for p in people]}}]}})

    def forget_all(self, people, seconds):
        for p in people:
            began = time.time()
            p.state = self.forget(p, seconds)
            p.seconds = round(time.time() - began)
            say(f"ForgetOps: {p.ref} {p.state} after {p.seconds} s")
        for attempt in range(6):                      # runs by itself every few minutes; here we don't wait for it
            if self.call("ADMIN", "POST", "/api/v1/storage/sweep", {})["coversUntil"]:
                return
            time.sleep(5)

    # ------------------------------------------------------------------ the two measurements

    def look(self, people, stage):
        """Where does each of them still stand in readable form? Not through ForgetOps, but past it."""
        dump = read(self.dump)
        readable = [("the vector database", self.every_vector())] + [(n, read(c)) for n, c in self.read]
        for p in people:
            places = sorted({"table " + t for t, _ in columns_with(dump, p)}) + [n for n, data in readable if hits(data, p)]
            p.stages.setdefault(stage, {})["readable"] = places
            p.stages[stage]["onDisk"] = []
        for name, command in self.disk:
            data = read(command)
            for p in people:
                if hits(data, p):
                    p.stages[stage]["onDisk"].append(name)
        say(f"{stage}: readable in " + ", ".join(str(len(p.stages[stage]["readable"])) for p in people) + " places")

    def attack(self, people, stage, remember=False):
        for p in people:
            result = count(self.call("OPERATOR", "POST", f"/api/v1/subjects/{p.id}/attacks", {"remember": remember}))
            p.stages[stage]["attack"] = result
            say(f"{stage}: {p.ref} attacked, {result['gotThrough']} of {result['tries']} tries got through")

    def own_attack(self, people, stage):
        """ForgetOps attacks by itself before it destroys the key; afterwards nobody could recognise her any more."""
        for p in people:
            reports = [r for r in self.call("OPERATOR", "GET", f"/api/v1/subjects/{p.id}/attacks") if r["kind"] == "ERASURE"]
            if not reports:                           # it got stuck before that: shown as such, never as clean
                if p.state == "COMPLETED":
                    raise Failed(f"ForgetOps calls {p.ref} forgotten, but never attacked")
                p.stages[stage]["attack"] = None
                continue
            p.stages[stage]["attack"] = count(max(reports, key=lambda r: r["round"]))
            p.stages[stage]["attack"]["rounds"] = len(reports)


def customer(i, group, run):
    p = Person(FIRST_NAMES[i % len(FIRST_NAMES)], f"{run}-{i}")
    p.ref, p.group, p.stages = f"bench-{run}-{i}", group, {}
    p.story, p.order = STORIES[i % len(STORIES)], f"{run[-3:]}{i:02d}7"
    return p


def main():
    a = argparse.ArgumentParser()
    for name in ("app", "qdrant", "sql", "dump", "model", "out"):
        a.add_argument("--" + name, required=True)
    a.add_argument("--read", action="append", default=[])
    a.add_argument("--disk", action="append", default=[])
    a.add_argument("--people", type=int, default=3, help="in each of the two groups")
    a.add_argument("--seconds", type=int, default=2400)
    a.add_argument("--note", default="")
    a = a.parse_args()
    began, run, shop = time.time(), str(int(time.time())), Company(a)
    # Mixed, so that nobody's group depends on who came first.
    everybody = [customer(i, "deleted" if i % 2 == 0 else "forgetops", run) for i in range(2 * a.people)]
    stays = customer(2 * a.people, "stays", run)
    deleted = [p for p in everybody if p.group == "deleted"]
    forgotten = [p for p in everybody if p.group == "forgetops"]

    say(f"{len(everybody) + 1} invented customers write to the shop, its AI is {a.model}")
    for p in everybody + [stays]:
        shop.visit(p)
    shop.everybody()
    shop.rehearse()
    shop.look(everybody + [stays], "before")
    for p in everybody + [stays]:
        if len(p.stages["before"]["readable"]) < 5:
            raise Failed(f"{p.ref} is hardly anywhere, so finding nothing later would prove nothing")
    shop.attack(deleted, "before", remember=True)     # so the attack afterwards knows just as much
    shop.attack(forgotten, "before")

    tables = shop.delete_normal(deleted)
    shop.look(deleted + [stays], "normal")
    shop.attack(deleted, "normal")
    shop.delete_careful(deleted)
    shop.look(deleted + [stays], "careful")
    shop.attack(deleted, "careful")

    shop.forget_all(forgotten, a.seconds)
    shop.look(forgotten + [stays], "forgetops")
    shop.own_attack(forgotten, "forgetops")
    if "table company_chat_message" not in stays.stages["forgetops"]["readable"]:
        raise Failed("The customer who never asked for anything is gone. That is not forgetting, that is losing data")

    result = {"format": "forgetops-benchmark/1", "shopModel": a.model, "note": a.note,
              "forgetopsModel": shop.call("OPERATOR", "GET", f"/api/v1/subjects/{deleted[0].id}/attacks")[0].get("model"),
              "date": time.strftime("%Y-%m-%d"), "minutes": round((time.time() - began) / 60), "normalDeletes": tables,
              "people": [{"group": p.group, "state": getattr(p, "state", None), "seconds": getattr(p, "seconds", None),
                          "stages": p.stages} for p in everybody + [stays]]}
    os.makedirs(os.path.dirname(a.out) or ".", exist_ok=True)
    with open(a.out + ".part", "w", encoding="utf-8") as f:
        json.dump(result, f, indent=1)
    os.replace(a.out + ".part", a.out)                # there or not there, never half
    say(f"Done in {result['minutes']} minutes")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except Failed as e:
        print(f"  FAIL {e}")
        sys.exit(1)
