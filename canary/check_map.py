#!/usr/bin/env python3
"""The privacy check for every pull request: does privacy-map.json describe the real database, completely?

    psql ... -tAc "$(python3 check_map.py --sql)" | python3 check_map.py

Somebody adds a table or a column and doesn't say whether it is about people, and how it gets forgotten? Then this
fails, and the change can't be merged. Only what comes with Python.
"""
import json
import os
import re
import sys

MAP = os.path.join(os.path.dirname(os.path.abspath(__file__)), "privacy-map.json")
SQL = ("select 'C|'||table_name||'|'||column_name from information_schema.columns where table_schema = 'public' "
       "union all select 'S|'||name||'|' from data_store order by 1")
KINDS = ("personal", "linked", "harmless")
# Names that sound like something about a person. Calling such a column harmless needs a sentence.
SOUNDS_PERSONAL = re.compile(r"(^|_)(name|mail|email|phone|mobile|contact|address|city|birth|dob|gender|age|ip|message|"
                             r"messages|content|text|body|reason|note|comment|question|answer|fact|payload|location)(_|$)")


def problems(columns, stores, tables):
    """columns: {table: {column}}, stores: {name}, tables: the map. Returns sentences a colleague understands."""
    found = []
    for table in sorted(columns.keys() - tables.keys()):
        found.append(f"New table {table}: is anybody in it, and how is it forgotten? Describe it in canary/privacy-map.json")
    for table in sorted(tables.keys() - columns.keys()):
        found.append(f"{table} is in the map, but not in the database")
    for table in sorted(columns.keys() & tables.keys()):
        t = tables[table]
        declared = [c for kind in KINDS for c in t.get(kind, [])]
        for c in sorted(columns[table] - set(declared)):
            found.append(f"New column {table}.{c}: personal, linked or harmless?")
        for c in sorted(set(declared) - columns[table]):
            found.append(f"{table}.{c} is in the map, but not in the database")
        for c in sorted({c for c in declared if declared.count(c) > 1}):
            found.append(f"{table}.{c} is declared twice")
        remarks = t.get("remarks", {})
        for c in sorted(set(t.get("harmless", [])) & columns[table]):
            if SOUNDS_PERSONAL.search(c) and not remarks.get(c, "").strip():
                found.append(f"{table}.{c} sounds personal. If it is harmless, say why under \"remarks\"")
        how = t.get("forgotten", "")
        if how.startswith("store:"):
            if how[6:] not in stores:
                found.append(f"{table}: no store named {how[6:]} is registered, so no erasure would ever touch it")
        elif t.get("personal"):
            found.append(f"{table} holds personal data, but no store that forgets it (\"forgotten\": \"store:...\")")
        elif t.get("linked") and not (how.startswith("kept:") and len(how) > 20):
            found.append(f"{table} points to people and is not forgotten. Say why (\"forgotten\": \"kept: ...\")")
        elif not how:
            found.append(f"{table}: \"forgotten\" is empty")
    return found


def read(lines):
    columns, stores = {}, set()
    for line in lines:
        kind, _, rest = line.strip().partition("|")
        a, _, b = rest.partition("|")
        if kind == "C":
            columns.setdefault(a, set()).add(b)
        elif kind == "S":
            stores.add(a)
    return columns, stores


def main():
    if "--sql" in sys.argv:
        print(SQL)
        return 0
    columns, stores = read(sys.stdin)
    if len(columns) < 5 or not stores:
        print("Could not read the database, so nothing was checked.")
        return 1
    with open(MAP, encoding="utf-8") as f:
        found = problems(columns, stores, json.load(f)["tables"])
    for p in found:
        print("  -", p)
    print(f"PRIVACY MAP: {len(found)} problem(s)" if found else
          f"PRIVACY MAP: complete ({len(columns)} tables, {sum(map(len, columns.values()))} columns)")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
