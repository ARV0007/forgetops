"""Day 19: after the load test, trust nobody's report. Read the raw data and count.

  python3 loadtest/after.py PEOPLE STAYING DATABASE_DUMP TRACES_FILE QDRANT_URL QDRANT_FILES

Everyone who asked to be forgotten must be nowhere; everyone who stayed must still have everything.
Prints one line of JSON. Uses only what comes with Python.
"""
import json
import os
import sys
import urllib.request


def phone(i):
    """The same formula as person(i) in erasures.js."""
    p = str(9000000000 + ((i * 7919 + 123457) % 999999999)).zfill(10)
    return f"{p[:5]} {p[5:]}"


def files(folder):
    for root, _, names in os.walk(folder):
        for name in names:
            with open(os.path.join(root, name), "rb") as f:
                yield f.read()


def points(url):
    offset, out = None, []
    while True:
        body = {"limit": 256, "with_payload": True}
        if offset:
            body["offset"] = offset
        request = urllib.request.Request(f"{url}/collections/support_chunks/points/scroll", json.dumps(body).encode(),
                                         {"Content-Type": "application/json"})
        page = json.load(urllib.request.urlopen(request))["result"]
        out += page["points"]
        offset = page.get("next_page_offset")
        if not offset:
            return out


def main():
    people, staying = int(sys.argv[1]), int(sys.argv[2])
    dump = open(sys.argv[3], encoding="utf-8", errors="replace").read()
    traces = open(sys.argv[4], encoding="utf-8").read() if os.path.exists(sys.argv[4]) else ""
    chunks = json.dumps(points(sys.argv[5]), ensure_ascii=False)
    disk = b"".join(files(sys.argv[6]))
    gone, left = [phone(i) for i in range(people)], [phone(i) for i in range(people, people + staying)]
    print(json.dumps({
        "goneButInDatabase": sum(p in dump for p in gone),
        "goneButInAiLogs": sum(p in traces for p in gone),
        "goneButInVectorIndex": sum(p in chunks for p in gone),
        "goneButInVectorFiles": sum(p.encode() in disk for p in gone),
        "stayingInDatabase": sum(p in dump for p in left),
        "stayingInAiLogs": sum(p in traces for p in left),
        "stayingInVectorIndex": sum(p in chunks for p in left),
        "stayingInVectorFiles": sum(p.encode() in disk for p in left),
    }))


main()
