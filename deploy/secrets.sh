#!/bin/bash
# Makes the cluster's secrets once, with random values, straight into the cluster. They are never in Git, and Argo CD
# doesn't touch them. Running it again changes nothing.
#   KUBECTL="..."          how to reach the cluster (default: kubectl)
#   FORGETOPS_API_KEYS     hashes of the API keys; if empty, new keys are made and written to deploy/api-keys.txt
set -euo pipefail
cd "$(dirname "$0")"
k() { ${KUBECTL:-kubectl} "$@"; }
random() { openssl rand -hex 32; }
# "Not there" must be a real answer. If the cluster can't be reached, stop: a new seal key would lock the old vault for ever.
missing() {
  local out; out=$(k get secret "$2" -n "$1" --ignore-not-found -o name) || { echo "Can't ask the cluster. Nothing changed." >&2; exit 1; }
  [ -z "$out" ]
}
if ! missing forgetops-vault openbao && ! missing forgetops forgetops; then echo "The secrets are there already."; exit 0; fi
if ! missing forgetops-vault openbao || ! missing forgetops forgetops; then
  echo "Only one of the two secrets exists. They belong together, so a person has to look. Nothing changed." >&2; exit 1
fi
# A vault with data, but no secret: the old seal key is lost or somewhere else. A new one can't open it.
if [ -n "$(k get pvc openbao -n forgetops-vault --ignore-not-found -o name)" ] && [ "${NEW_VAULT:-}" != yes ]; then
  echo "The vault's disk exists, but its key doesn't. Restore the old secret. Nothing changed." >&2; exit 1
fi
if [ -z "${FORGETOPS_API_KEYS:-}" ]; then
  ( umask 077; : > api-keys.txt )
  for who in agent-ravi:OPERATOR dpo-meera:APPROVER legal-asha:LEGAL dukaan-express:COMPANY ops-admin:ADMIN; do
    key=$(random); echo "${who%%:*} $key" >> api-keys.txt
    FORGETOPS_API_KEYS="${FORGETOPS_API_KEYS:+$FORGETOPS_API_KEYS,}$who:$(printf %s "$key" | openssl dgst -sha256 -r | cut -d' ' -f1)"
  done
  echo "New API keys are in deploy/api-keys.txt. Git ignores that file; keep it safe."
fi
SECRET_ID=$(random)
# Through the input, not as arguments: arguments can be seen by every program on this computer.
k create -f - >/dev/null <<Y
apiVersion: v1
kind: Secret
metadata: { name: openbao, namespace: forgetops-vault }
stringData: { OPENBAO_SEAL_KEY: "$(random)", OPENBAO_SECRET_ID: "$SECRET_ID" }
---
apiVersion: v1
kind: Secret
metadata: { name: forgetops, namespace: forgetops }
stringData:
  DB_PASSWORD: "$(random)"
  OPENBAO_SECRET_ID: "$SECRET_ID"
  FORGETOPS_SUPPRESSION_PEPPER: "$(random)"
  FORGETOPS_API_KEYS: "$FORGETOPS_API_KEYS"
Y
echo "Secrets made."
