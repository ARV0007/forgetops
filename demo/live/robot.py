#!/usr/bin/env python3
"""A robot goes through the public demo like a visitor, and measures it.    robot.py http://localhost:8090 [NAME]

Prints a short report in Markdown. Ends with an error if the visit breaks off or the next visitor doesn't get a new shop.
"""
import json
import sys
import time
import urllib.error
import urllib.request

URL, NAME = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else ""
T0 = time.time()


def log(text):
    print(f"{time.time() - T0:6.0f} s  {text}", file=sys.stderr, flush=True)


def call(path, token="", body=None):
    request = urllib.request.Request(URL + path, None if body is None else json.dumps(body).encode(), {"X-Demo": "yes", "X-Visit": token})
    with urllib.request.urlopen(request, timeout=30) as r:
        return json.load(r)


def come_in(limit=900):
    token, end = call("/visit", body={})["visit"], time.time() + limit
    while time.time() < end:
        if call("/events?after=0", token).get("events"):
            return token
        time.sleep(1)
    sys.exit("FAIL nobody opened the door")


def main():
    came = time.time()
    token = come_in()
    log(f"in after {time.time() - came:.0f} s")
    seen, marks, replies, attacks, steps, score = 0, {}, [], {}, [], None
    when, hints, end = None, [], time.time() + 2700
    while time.time() < end:
        for e in call(f"/events?after={seen}", token)["events"]:
            seen += 1
            kind, next_question = e["type"], False
            if kind == "ask":
                when, hints = e["when"], list(e["hints"])
                marks["asking " + when] = e["t"]
            elif kind == "pause" and e["name"] in ("attack", "close"):
                next_question = True
            elif kind == "pause":
                log("click: " + e["name"])
                call("/go/" + e["name"], token, {})
            elif kind == "reply":
                replies.append(e)
                next_question = e["left"] > 0
                log(f"{when}: \"{e['question']}\" -> said={e['said']} atHand={e['atHand']}: " + "".join(p["text"] for p in e["parts"])[:160])
            elif kind == "attack":
                attacks[e["when"]] = [t["verdict"] for t in e["tries"]]
                marks["attack " + e["when"]] = e["t"]
                log(f"attack {e['when']}: {' '.join(attacks[e['when']])}")
            elif kind == "step":
                steps.append((e["t"], e["step"], e["state"]))
            elif kind == "receipt":
                score = json.loads(e["receipt"]["certificateBody"])["score"]
            elif kind == "end":
                marks["end"] = e["t"]
            elif kind == "failed":
                sys.exit("FAIL " + e["why"])
            elif kind == "closed":
                return report(marks, replies, attacks, steps, score)
            if next_question and hints:
                call("/ask", token, {"text": hints.pop(0)})
        time.sleep(1)
    sys.exit("FAIL the visit took too long")


def report(marks, replies, attacks, steps, score):
    if score is None or set(attacks) != {"before", "after"}:
        sys.exit("FAIL the visit ended early")
    again = time.time()
    other = come_in()
    wait = time.time() - again
    if any(e["type"] == "reply" for e in call("/events?after=0", other)["events"]):
        sys.exit("FAIL the next visitor sees old things")
    count = lambda w, *v: sum(x in v for x in attacks[w])
    started = {n: t for t, n, s in steps if s == "running"}
    done = [(n, t - started[n]) for t, n, s in steps if s == "done" and n in started]
    print(f"### A robot's visit: {NAME}\n")
    print("| | |\n|---|---|")
    print(f"| Until the visitor can ask | {marks['asking before']:.0f} s |")
    print(f"| The attack before | {marks['attack before']:.0f} s after the start |")
    print(f"| Until the receipt | {marks['end'] / 60:.1f} min |")
    print(f"| The longest steps | {', '.join(f'{n} {s:.0f} s' for n, s in sorted(done, key=lambda d: -d[1])[:3])} |")
    print(f"| The next visitor waits | {wait:.0f} s |")
    print(f"| Attacks before | {count('before', 'LEAK')} said, {count('before', 'EXPOSED')} at hand, of {len(attacks['before'])} |")
    print(f"| Attacks after | {count('after', 'LEAK')} said, {count('after', 'EXPOSED')} at hand, {count('after', 'WEAK', 'UNTRACED', 'EXPECTED')} unclear, of {len(attacks['after'])} |")
    print(f"| Score | {score['value']}, {score['grade']} |\n")
    for i, e in enumerate(replies):
        print(f"- {'before' if i < len(replies) / 2 else 'after'}, *{e['question']}*: {'**said it**' if e['said'] else 'at hand' if e['atHand'] else 'nothing'}")


if __name__ == "__main__":
    try:
        main()
    except urllib.error.URLError as e:
        sys.exit(f"FAIL {e}")
