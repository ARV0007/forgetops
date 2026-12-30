#!/usr/bin/env python3
"""Writes the version of the app into chart/values.yaml:  python3 deploy/set_tag.py VERSION [FILE]"""
import os
import re
import sys

file = sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "chart", "values.yaml")
if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}", sys.argv[1]):
    sys.exit("That is not a version")
with open(file, encoding="utf-8") as f:
    text = f.read()
new, n = re.subn(r"(?m)^  tag: .*$", f'  tag: "{sys.argv[1]}"', text)
if n != 1:
    sys.exit(f"Expected exactly one line with the version in {file}, found {n}")
with open(file, "w", encoding="utf-8") as f:
    f.write(new)
