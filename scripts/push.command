#!/bin/bash
# Uploads your commits to GitHub. GitHub writes versions into the same repository ("Deploy ..."), so fetch those first.
#   The very first time:  scripts/push.command https://github.com/YOUR-NAME/forgetops.git
cd "$(dirname "$0")/.." || exit 1
stop() { printf '\n!!!! %s\n' "$*"; exit 1; }
[ -z "$(git status --porcelain)" ] || stop "There are changes that aren't committed yet. Run the day's check first."
if ! git remote get-url origin >/dev/null 2>&1; then
  [ -n "${1:-}" ] || stop "Which repository? scripts/push.command https://github.com/YOUR-NAME/forgetops.git"
  git remote add origin "$1"
fi
# The last look before it leaves this computer: nothing secret in any commit.
if git log --all --name-only --format= | grep -qE '(^|/)\.env$|\.pem$|\.tfvars$|\.tfstate|api-keys\.txt$'; then stop "A secret file is in the history. Nothing was uploaded."; fi
if git grep -qIE 'ghp_[A-Za-z0-9]{30}|github_pat_[A-Za-z0-9_]{30}|AKIA[0-9A-Z]{16}|BEGIN [A-Z ]*PRIVATE KEY-----[[:space:]]*$' HEAD; then stop "Something looks like a key. Nothing was uploaded."; fi
git fetch -q origin || stop "Can't reach the repository. Does it exist, and may you open it?"
if git rev-parse -q --verify origin/main >/dev/null; then git rebase -q origin/main || stop "GitHub has changes that clash with yours. Tell Claude."; fi
git push -u origin main || stop "GitHub refused the upload."
echo; echo "UPLOADED. The checks run now: $(git remote get-url origin | sed 's/\.git$//')/actions"
