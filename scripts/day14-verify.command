#!/bin/bash
# ForgetOps Day 14 check: the Notary. Double-click me in Finder.
#  1. Rahul withdraws marketing: his certificate is signed (Ed25519, key inside OpenBao) and becomes entry 0
#     of a Merkle log. We SAVE the signed head, the way a customer or an auditor would.
#  2. Priya is erased: her certificate becomes entry 1.
#  3. Offline, with plain Python: her receipt is genuine, and the log only grew since the saved head.
#  4. Three cheaters: one edits a receipt, one edits the database, one owns the database AND the signing key.
#     Each must be caught, the last one only by the head we saved.
NAME=day14
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
RAHUL_MSG="Hi, I am Rahul Verma. My refund for order 6610 has not reached my account yet."
sql() { docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "$1" | tr -d ' \r'; }
psql_err() { docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "$1" 2>&1; }
say() { json POST /api/v1/company/chat "$(python3 -c 'import json,sys; print(json.dumps({"customerRef":sys.argv[1],"message":sys.argv[2]}))' "$1" "$2")"; }
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
status() { as agent-ravi GET "/api/v1/subjects/$PID/erasure"; }
# her_details JSON: how many of her details are in it, ignoring ids and SHA-256 hashes (hex can contain "7731")
her_details() { printf %s "$1" | sed -E 's/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}//g; s/[0-9a-f]{64}//g; s/ed25519:[0-9a-f]+//g' | grep -ciE '98765|MG Road|Priya|kurta|7731|Indore'; }
wait_state() {   # wait_state "BLOCKED COMPLETED": the attacks make many model calls, so this can take minutes
  local s i
  for i in $(seq 1 300); do
    s=$(status | pjs "d['state']")
    for want in $1; do [ "$s" = "$want" ] && { echo "$s"; return; }; done
    [ $((i % 15)) -eq 0 ] && echo "    ...still $s ($(status | pjs "d['currentStep']"))" >&2
    sleep 4
  done
  echo "TIMEOUT($s)"
}
verifier() { python3 scripts/verify_receipt.py "$@"; }
BAO="${BAO:-http://localhost:8210}"
BAO_TOKEN="${OPENBAO_TOKEN:-forgetops-dev-root}"

step "1/11 Checking your tools";             check_tools
step "2/11 Checking Ollama and the models";  check_ollama
step "3/11 Fresh start";                     fresh_start; start_services
step "4/11 Running the unit tests";          run_tests
step "5/11 Building and starting the app"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_ADVERSARY_TURNS=2
same "The log is empty, so there is no head yet" 404 "$(as_code legal-asha GET /api/v1/log/head)"

step "6/11 Rahul withdraws marketing: entry 0 of the log"
P="cust-priya-$RUN"
R="cust-rahul-$RUN"
say "$R" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:100]"
RID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
BODY=$(printf '{"customerRef":"%s","channel":"whatsapp","contact":"+91 90000 22222","segment":"festive-offers"}' "$R")
json POST /api/v1/company/marketing/contacts "$BODY" >/dev/null
PID=$RID
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"No more offers please","kind":"WITHDRAW_PURPOSES","purposes":["marketing"]}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
same "His withdrawal finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
sleep 1
same "His certificate is entry 0" 0 "$(status | pjs "d['notarized']['leafIndex']")"
as legal-asha GET /api/v1/log/head > logs/day14-saved-head.json
pj "'    saved head: size %s, root %s..., %s' % (d['treeSize'], d['rootHash'][:16], d['keyId'])" < logs/day14-saved-head.json
KEY=$(pj "d['keyId']" < logs/day14-saved-head.json)
curl -s "$BAO/v1/transit/keys/forgetops-notary" -H "X-Vault-Token: $BAO_TOKEN" > logs/day14-vault-key.json
python3 -c '
import json, base64, hashlib
k = json.load(open("logs/day14-vault-key.json"))["data"]
pub = k["keys"][str(k["latest_version"])]["public_key"]
print("ed25519:" + hashlib.sha256(base64.b64decode(pub)).hexdigest()[:32])
print("exportable=%s deletable=%s" % (k["exportable"], k["deletion_allowed"]))
' > logs/day14-vault-key.txt
same "OpenBao itself says that key is the Notary's" "$KEY" "$(sed -n 1p logs/day14-vault-key.txt)"
same "...and it can't be exported or deleted" "exportable=False deletable=False" "$(sed -n 2p logs/day14-vault-key.txt)"

step "7/11 Priya's full erasure: entry 1"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:100]"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"full_name","value":"Priya Sharma","purpose":"account"}' >/dev/null
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Customer asked to be forgotten"}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (erasing, then attacking: a few minutes of model calls)"
END=$(wait_state 'BLOCKED COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION')
if [ "$END" = BLOCKED ]; then
  echo "  NOTE: the Adversary found something: $(status | pjs "d['blockedReason']")"
  as dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}' >/dev/null
  END=$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')
fi
same "The erasure finishes" COMPLETED "$END"
sleep 1
ST=$(status)
same "Her certificate is entry 1" 1 "$(echo "$ST" | pjs "d['notarized']['leafIndex']")"
CERT=$(echo "$ST" | pjs "d['forgetScore']['certificateId']")
as legal-asha GET "/api/v1/certificates/$CERT/receipt" > logs/day14-receipt.json
same "Her receipt holds none of her details" 0 "$(her_details "$(cat logs/day14-receipt.json)")"
same "The company can't fetch it" 403 "$(as_code dukaan-express GET "/api/v1/certificates/$CERT/receipt")"
same "Nor can someone without a key" 401 "$(as_code "" GET "/api/v1/certificates/$CERT/receipt")"
same "Ravi can't make the Notary sign" 403 "$(as_code agent-ravi POST /api/v1/log/pending)"
BODY=$(printf '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"erasure_status","arguments":{"subject_id":"%s"}}}' "$PID")
MC=$(curl -s -X POST "$APP/mcp" -H "Authorization: Bearer $KEY_claude_agent" -H 'Content-Type: application/json' -H 'MCP-Protocol-Version: 2025-06-18' -d "$BODY")
same "An AI agent sees that it is signed" True "$(echo "$MC" | pjs "d['result']['structuredContent']['forget_score']['signed']")"

step "8/11 Offline checks: plain Python, no ForgetOps code, nothing asked from the app"
verifier receipt logs/day14-receipt.json --key "$KEY"
same "Her receipt is genuine" 0 "$?"
as legal-asha GET "/api/v1/log/consistency?first=1&second=2" > logs/day14-consistency.json
verifier consistency logs/day14-consistency.json --saved logs/day14-saved-head.json --key "$KEY"
same "The log only grew since the head we saved" 0 "$?"
AUDIT=$(as legal-asha GET /api/v1/log/audit)
same "The app's own audit is clean" "True 2 [] []" "$(echo "$AUDIT" | pjs "d['ok'], d['entries'], d['problems'], d['warnings']" | tr -d '(),')"

step "9/11 Cheater 1: edits a receipt file"
python3 -c '
import json
r = json.load(open("logs/day14-receipt.json"))
b = json.loads(r["certificateBody"]); b["score"]["value"] = 12; b["score"]["grade"] = "NOT_FORGOTTEN"
r["certificateBody"] = json.dumps(b, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
json.dump(r, open("logs/day14-forged.json", "w"))
'
echo "    (FAIL and NOT VALID are what we want to see here)"
verifier receipt logs/day14-forged.json --key "$KEY"
same "Caught by the offline check" 1 "$?"

step "10/11 Cheater 2: edits the database, turning Rahul's withdrawal into FORGOTTEN"
expect "Ordinary SQL can't change a certificate" "can only be signed once" "$(psql_err "update erasure_certificate set grade='FORGOTTEN' where subject_id='$RID'")"
expect "...or delete from the log" "append-only" "$(psql_err "delete from notary_log")"
same "Two entries, as before" 2 "$(sql "select count(*) from notary_log")"
sql "create table keep as select * from erasure_certificate" >/dev/null
sql "alter table erasure_certificate disable trigger user" >/dev/null
sql "update erasure_certificate set grade='FORGOTTEN', body=replace(body,'WITHDRAWAL_DONE','FORGOTTEN') where subject_id='$RID'" >/dev/null
sql "update erasure_certificate set body_sha256=encode(sha256(convert_to(body,'UTF8')),'hex') where subject_id='$RID'" >/dev/null
echo "    (as the database's owner: triggers off, body changed, hash recomputed to match)"
A2=$(as legal-asha GET /api/v1/log/audit)
echo "$A2" | pj "'    audit: ' + '\n           '.join(d['problems'])"
same "The audit finds it" False "$(echo "$A2" | pjs "d['ok']")"
expect "...because the signature doesn't fit" "the signature does not match the body" "$A2"
sql "update erasure_certificate c set grade=k.grade, body=k.body, body_sha256=k.body_sha256 from keep k where k.id=c.id" >/dev/null
same "Put back, the audit is clean again" True "$(as legal-asha GET /api/v1/log/audit | pjs "d['ok']")"

step "11/11 Cheater 3: owns the database AND the signing key, and rebuilds the log without Rahul"
for t in notary_log notary_head; do sql "alter table $t disable trigger user" >/dev/null; done
sql "delete from notary_head" >/dev/null
sql "delete from notary_log" >/dev/null
sql "delete from erasure_certificate where subject_id='$RID'" >/dev/null
sql "update erasure_certificate set signature=null, key_id=null" >/dev/null
same "The real key signs the new log" 1 "$(as ops-admin POST /api/v1/log/pending | pjs "d['signedNow']")"
same "From the inside everything looks perfect" "True [] []" "$(as legal-asha GET /api/v1/log/audit | pjs "d['ok'], d['problems'], d['warnings']" | tr -d '(),')"
as legal-asha GET "/api/v1/log/consistency?first=1&second=1" > logs/day14-rewritten.json
echo "    (again, NOT VALID is what we want)"
verifier consistency logs/day14-rewritten.json --saved logs/day14-saved-head.json --key "$KEY"
same "But the head we saved exposes the rewrite" 1 "$?"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
stop_app
fresh_start   # this database was tampered with on purpose, so don't leave it around
commit "Day 14: the Notary (Ed25519 signatures from OpenBao, Merkle transparency log, receipts, offline verifier)"
finish
