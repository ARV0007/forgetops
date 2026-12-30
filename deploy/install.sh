#!/bin/bash
# Puts Argo CD and ForgetOps into a cluster that infra/ has prepared (or into the test cluster on your computer).
#   REPO=https://... BRANCH=main VALUES='{"ai":{...}}' KUBECTL="..." deploy/install.sh
# After that nobody deploys by hand any more: what is in Git runs.
set -euo pipefail
cd "$(dirname "$0")"
k() { ${KUBECTL:-kubectl} "$@"; }
: "${REPO:?which Git repository?}" "${BRANCH:=main}"
VALUES=${VALUES:-}; [ -n "$VALUES" ] || VALUES='{}'
read -r VERSION SUM < argocd/version.lock
FILE="${CACHE:-/tmp}/argocd-$VERSION.yaml"
[ -s "$FILE" ] || curl -fsSL --connect-timeout 20 --retry 8 --retry-delay 5 --retry-all-errors -o "$FILE" \
  "https://raw.githubusercontent.com/argoproj/argo-cd/$VERSION/manifests/core-install.yaml"
[ "$(openssl dgst -sha256 -r "$FILE" | cut -d' ' -f1)" = "$SUM" ] || { echo "Argo CD's file isn't the pinned one: $FILE"; exit 1; }

k get namespace argocd >/dev/null 2>&1 || k create namespace argocd
k apply -n argocd --server-side --force-conflicts -f - < "$FILE" >/dev/null
./secrets.sh
FILLED=$(<argocd/forgetops.yaml)
FILLED=${FILLED//@REPO@/$REPO}; FILLED=${FILLED//@BRANCH@/$BRANCH}; FILLED=${FILLED//@VALUES@/$VALUES}
printf '%s\n' "$FILLED" | k apply -f - >/dev/null
echo "Argo CD $VERSION watches $REPO ($BRANCH)."
