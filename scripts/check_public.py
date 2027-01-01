#!/usr/bin/env python3
"""Is this repository ready for strangers? Looks through every version of every file, not only the newest.

    scripts/check_public.py
"""
import os
import re
import subprocess
import sys

KEYS = re.compile(r"ghp_[A-Za-z0-9]{30}|github_pat_\w{30}|AKIA[0-9A-Z]{16}|AIza[\w-]{30}|sk-[A-Za-z0-9]{20}|hvs\.[A-Za-z0-9]{20}"
                  r"|xox[bp]-\w{10}|ocid1\.(?:tenancy|user)\.oc1\.\.[a-z0-9]{20}|BEGIN [A-Z ]*PRIVATE KEY-----\s*$", re.M)
FILES = re.compile(r"(^|/)(\.env|api-keys\.txt|id_rsa|id_ed25519)$|\.(pem|p12|tfvars|tfstate)$")
HOME = re.compile(r"/Users/(?!YOUR-NAME)[A-Za-z0-9._-]+")
MAIL = re.compile(r"[\w.+-]+@[\w-]+(?:\.[\w-]+)+")
INVENTED = re.compile(r"@(?:[\w-]+\.)*example\.(?:com|org|net)$|@x\.in$|@sha256")


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, check=True).stdout.decode("utf-8", "replace")


def main():
    bad = []
    names = set(git("log", "--all", "--name-only", "--format=").split("\n"))
    bad += [f"a secret file is in the history: {n}" for n in names if FILES.search(n)]
    added = "\n".join(x[1:] for x in git("log", "--all", "-p", "--no-color", "--format=").split("\n") if x.startswith("+") and not x.startswith("+++"))
    bad += [f"looks like a key: {m[0][:12]}..." for m in KEYS.finditer(added)]
    bad += [f"a path of a private computer: {h}" for h in sorted(set(HOME.findall(added)))]
    bad += [f"a real-looking e-mail address: {m}" for m in sorted(set(MAIL.findall(added))) if not INVENTED.search(m) and re.search(r"\.(com|in|org|net|io)$", m)]
    for page in (n for n in git("ls-files").split("\n") if n.endswith(".md")):
        with open(page, encoding="utf-8") as f:
            text = re.sub(r"```.*?```", "", f.read(), flags=re.S)
        for target in re.findall(r"\]\(([^)#\s]+)[^)]*\)", text):
            if not re.match(r"[a-z]+:", target) and not os.path.exists(os.path.join(os.path.dirname(page), target)):
                bad.append(f"{page}: a link leads nowhere: {target}")
    for b in bad:
        print("  !!", b)
    print(f"  Looked through {len(names)} files, {len(added) // 1024} KB of history, and every link in the documents")
    print("  Anyone will see these commit addresses:", ", ".join(sorted(set(git("log", "--format=%ae").split()))))
    sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
