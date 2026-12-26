#!/bin/bash
# ForgetOps Day 15 check: Priya checks her own receipt, in her browser. Double-click me in Finder.
#  1. /verify is public, and nothing else is: a strict content policy, a limit per address.
#  2. Two real receipts. The page's own JavaScript, run without a browser, must agree with yesterday's Python.
#  3. A forged receipt is refused, and the page repeats nothing it claims.
#  4. YOUR TURN: the page opens in your browser. Try both files.
#  5. The company secretly rebuilds its log without Rahul. Priya's old receipt must expose it.
NAME=day15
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
page() { python3 scripts/check_in_js.py receipt "$@"; }      # the page's own JavaScript, without a browser
public_log() { curl -s "$APP/api/v1/public/log?since=$1"; }  # no key, like any visitor
your_turn() {   # wait for Enter, but never for ever: after 10 minutes the check goes on by itself
  if [ -t 1 ] || [ -r /dev/tty ]; then
    printf '\n  >>> Press Enter when you are done (I go on by myself after 10 minutes) '
    read -r -t 600 _ < /dev/tty 2>/dev/null; echo
  fi
}

step "1/12 Checking your tools";             check_tools
step "2/12 Checking Ollama and the models";  check_ollama
step "3/12 Fresh start";                     fresh_start; start_services
step "4/12 Running the unit tests";          run_tests
step "5/12 Building and starting the app"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_ADVERSARY_TURNS=2

step "6/12 The page is public, and nothing else is"
curl -s -D logs/day15-headers.txt -o logs/day15-page.html "$APP/verify"
expect "Anyone can open /verify" "200" "$(head -1 logs/day15-headers.txt)"
POLICY=$(grep -i '^content-security-policy:' logs/day15-headers.txt | tr -d '\r')
expect "Only the page's own script may run" "script-src 'sha256-" "$POLICY"
refuse "...with no exceptions" "unsafe" "$POLICY"
same "Exactly one content policy is sent" 1 "$(grep -ic '^content-security-policy:' logs/day15-headers.txt)"
same "Before any erasure there is no log to compare with" None "$(public_log 1 | pjs "d['head']")"
same "The audit still needs a key" 401 "$(as_code "" GET /api/v1/log/audit)"
same "So do receipts" 401 "$(as_code "" GET /api/v1/certificates/$(python3 -c 'import uuid; print(uuid.uuid4())')/receipt)"
python3 scripts/check_in_js.py selftest
same "The page's own hashing agrees with Python's" 0 "$?"

step "7/12 Rahul withdraws marketing: entry 0 of the log"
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

step "8/12 Priya's full erasure: entry 1"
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
as legal-asha GET "/api/v1/certificates/$CERT/receipt" > logs/day15-priya-receipt.json
same "Her receipt holds none of her details" 0 "$(her_details "$(cat logs/day15-priya-receipt.json)")"
KEY=$(as legal-asha GET /api/v1/log/head | pjs "d['keyId']")
CERT=$(as legal-asha GET "/api/v1/subjects/$RID/certificates" | pjs "d[0]['id']")
as legal-asha GET "/api/v1/certificates/$CERT/receipt" > logs/day15-rahul-receipt.json

step "9/12 Two programs, one answer: the page's JavaScript and the Python verifier"
for who in priya rahul; do
  verifier receipt "logs/day15-$who-receipt.json" --key "$KEY" > "logs/day15-$who-python.txt"; PY=$?
  page "logs/day15-$who-receipt.json" --key "$KEY" --page logs/day15-page.html > "logs/day15-$who-page.json"; JS=$?
  same "$who's receipt is genuine for both" "0 0" "$PY $JS"
done
same "The page reads the same score as the app" "$(echo "$ST" | pjs "str(d['forgetScore']['score']) + ' ' + d['forgetScore']['grade']")" "$(pjs "str(d['receipt']['certificate']['score']['value']) + ' ' + d['receipt']['certificate']['score']['grade']" < logs/day15-priya-page.json)"
public_log 2 > logs/day15-log.json
page logs/day15-priya-receipt.json --log logs/day15-log.json >/dev/null
same "...and the log today still contains it" 0 "$?"
same "The public log names nobody" 0 "$(grep -cE "$PID|$RID|$CERT" logs/day15-log.json)"
python3 -c '
r = open("logs/day15-rahul-receipt.json").read()
f = r.replace("WITHDRAWAL_DONE", "FORGOTTEN")
assert f != r
open("logs/day15-forged-receipt.json", "w").write(f)
'
page logs/day15-forged-receipt.json --key "$KEY" > logs/day15-forged-page.json
same "A forged receipt (Rahul's, turned into FORGOTTEN) is refused" 1 "$?"
same "...and the page repeats nothing it claims" False "$(pjs "'certificate' in d['receipt']" < logs/day15-forged-page.json)"

step "10/12 YOUR TURN: be Priya"
echo "    Your browser opens $APP/verify, and Finder shows the receipt files (folder: logs)."
echo "    1. Drag day15-priya-receipt.json onto the page. It says: Intact, but who signed it?"
echo "    2. Click 'Compare with the company's log'.       It says: This receipt is genuine"
echo "    3. Drag day15-forged-receipt.json onto it.       It says: Don't trust this receipt"
echo "    4. Drag day15-priya-receipt.json on again and leave that page open."
if command -v open >/dev/null; then open -R logs/day15-priya-receipt.json; open "$APP/verify"; fi
your_turn

step "11/12 The company secretly rebuilds its log without Rahul, using the real key"
for t in notary_log notary_head; do sql "alter table $t disable trigger user" >/dev/null; done
sql "alter table erasure_certificate disable trigger user" >/dev/null
sql "delete from notary_head" >/dev/null
sql "delete from notary_log" >/dev/null
sql "delete from erasure_certificate where subject_id='$RID'" >/dev/null
sql "update erasure_certificate set signature=null, key_id=null" >/dev/null
same "The real key signs the new log" 1 "$(as ops-admin POST /api/v1/log/pending | pjs "d['signedNow']")"
same "The company's own audit sees nothing" True "$(as legal-asha GET /api/v1/log/audit | pjs "d['ok']")"
public_log 2 > logs/day15-rewritten-log.json
page logs/day15-priya-receipt.json --key "$KEY" --log logs/day15-rewritten-log.json > logs/day15-rewritten-page.json
same "Priya's receipt itself is still genuine" True "$(pjs "d['receipt']['ok']" < logs/day15-rewritten-page.json)"
same "...and it exposes the rewrite" "['kept']" "$(pjs "[c['id'] for c in d['log']['checks'] if not c['ok']]" < logs/day15-rewritten-page.json)"
echo "    In your browser: click 'Compare with the company's log' again. Now it says: The company's log has been rewritten"
your_turn

step "12/12 The limit per address, logs, and commit"
LIMITED=no
for i in $(seq 1 40); do [ "$(as_code "" GET "/api/v1/public/log?since=1")" = 429 ] && LIMITED=yes; done
same "A visitor who hammers the log is slowed down" yes "$LIMITED"
same "...while staff with keys are not" 200 "$(as_code legal-asha GET /api/v1/log/head)"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
stop_app
fresh_start   # this database was tampered with on purpose, so don't leave it around
commit "Day 15: public receipt checker (all checking in the visitor's browser, strict CSP, log comparison exposes a rewrite)"
finish
