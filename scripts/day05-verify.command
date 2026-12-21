#!/bin/bash
# ForgetOps Day 5 check: the erasure saga on Temporal. Double-click me in Finder.
#  1. Priya asks to be forgotten. ForgetOps makes a dry-run PLAN and touches nothing.
#  2. Safety rules: one request at a time, no approving your own request, rejection = nothing happens.
#  3. THE KILL TEST: a manager approves; the app crashes right after purging Priya's vectors,
#     BEFORE Temporal hears about it. We restart the app. Temporal hands the step out again,
#     the retry notices the work is already done, and the saga finishes. Nothing is done twice.
NAME=day05
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210. I live at 12 MG Road, Indore."
RAHUL_MSG="Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet. You can email me at rahul.v@example.com."

say() {
  local body
  body=$(python3 -c 'import json,sys; a=sys.argv[1:]; print(json.dumps({"customerRef":a[0],"message":a[1]}))' "$@")
  json POST /api/v1/company/chat "$body"
}
# pjs: like pj, but prints nothing instead of failing when the input is not JSON (e.g. the app just died)
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
points()   { curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
               -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10}' "$1")" | pj "len(d['result']['points'])"; }
bao_key()  { curl -s -o /dev/null -w '%{http_code}' -H "X-Vault-Token: $TOKEN" "$BAO/v1/transit/keys/subject-$1"; }
readable() { json GET "/api/v1/subjects/$1/records" | pj "len([r for r in d if r['readable']])"; }
live()     { json GET "/api/v1/subjects/$1/lineage" | pj "d['copiesByStatus']['LIVE']"; }
add_record() { json POST "/api/v1/subjects/$1/records" "$(printf '{"field":"%s","value":"%s","purpose":"%s"}' "$2" "$3" "$4")" >/dev/null; }

BY_RAVI=$(printf '{"by":"%s"}' agent-ravi)
BY_MEERA=$(printf '{"by":"%s"}' dpo-meera)
REQUEST=$(printf '{"requestedBy":"%s","reason":"%s"}' agent-ravi "Customer asked to be forgotten")
REJECTION=$(printf '{"by":"%s","reason":"%s"}' dpo-meera "Legal hold: open chargeback dispute")

step "1/10 Checking your tools";               check_tools
step "2/10 Checking Ollama and the models";    check_ollama
step "3/10 Fresh start (now with Temporal)";   fresh_start; start_services
step "4/10 Running the unit tests";            run_tests
step "5/10 Building and starting the app";     start_app

step "6/10 The company: customers chat, the vector DB is backed up, details are stored encrypted"
P="cust-priya-$RUN"; R="cust-rahul-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:110]"
say "$R" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:110]"
same "Nightly snapshot holds both customers" 2 "$(json POST /api/v1/company/backups | pj "d['customersInside']")"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
RID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
add_record "$PID" phone "+91 98765 43210" delivery
add_record "$PID" address "12 MG Road, Indore" delivery
add_record "$RID" phone "+91 90000 11111" delivery
LIVE_BEFORE=$(live "$PID")
ok "Priya now lives in $LIVE_BEFORE places (chat, vectors, memory, cache, traces, backup, encrypted records)"

step "7/10 Priya asks to be forgotten: the DRY RUN"
START=$(json POST "/api/v1/subjects/$PID/erasure" "$REQUEST")
echo "$START" | pj "'\n'.join(['    step %d  %-14s %2d live copies in %s' % (s['order'], s['step'], s['liveCopies'], ', '.join(s['stores'])) for s in d['plan']['steps']] + ['    GAP     %-18s %2d live copies (%s): no eraser yet' % (g['store'], g['liveCopies'], g['method']) for g in d['plan']['gaps']])"
same "Request is waiting for approval" AWAITING_APPROVAL "$(echo "$START" | pj "d['state']")"
same "Plan order (the key is destroyed LAST)" "PURGE_VECTORS,SHRED_KEY" "$(echo "$START" | pj "','.join(s['step'] for s in d['plan']['steps'])")"
GAPS=$(echo "$START" | pj "len(d['plan']['gaps'])")
[ "$GAPS" -ge 1 ] && ok "The plan honestly lists $GAPS store(s) it cannot erase yet" || bad "Expected the plan to list stores without an eraser"
echo "  A dry run must not touch anything:"
same "Priya's points still in Qdrant" 1 "$(points "$P")"
same "OpenBao still has her key" 200 "$(bao_key "$PID")"
same "Her records are still readable" 2 "$(readable "$PID")"
same "Her LIVE copies are unchanged" "$LIVE_BEFORE" "$(live "$PID")"
echo "  Safety rules:"
same "A second request for Priya while one is open" 409 "$(code POST "/api/v1/subjects/$PID/erasure" "$REQUEST")"
same "Ravi approves his own request (four-eyes rule)" 409 "$(code POST "/api/v1/subjects/$PID/erasure/approve" "$BY_RAVI")"
same "Erasure request for an unknown person" 404 "$(code POST /api/v1/subjects/00000000-0000-0000-0000-000000000000/erasure "$REQUEST")"

step "8/10 Rahul's request is REJECTED (legal hold): nothing may change"
same "Status of an erasure nobody asked for" 404 "$(code GET "/api/v1/subjects/$RID/erasure")"
same "Rahul's request is waiting for approval" AWAITING_APPROVAL "$(json POST "/api/v1/subjects/$RID/erasure" "$REQUEST" | pj "d['state']")"
same "After the rejection" REJECTED "$(json POST "/api/v1/subjects/$RID/erasure/reject" "$REJECTION" | pj "d['state']")"
same "Approving a rejected request" 409 "$(code POST "/api/v1/subjects/$RID/erasure/approve" "$BY_MEERA")"
same "Rahul's points still in Qdrant" 1 "$(points "$R")"
same "OpenBao still has Rahul's key" 200 "$(bao_key "$RID")"

step "9/10 THE KILL TEST: approve Priya's erasure, crash mid-way, restart"
echo "  Restarting the app with the chaos switch armed..."
stop_app
launch_app FORGETOPS_CRASH_AFTER_STEP=PURGE_VECTORS
grep -q "CHAOS TEST ARMED" logs/app.log && ok "Chaos switch armed: the app will die right after PURGE_VECTORS does its work" \
  || bad "The chaos switch did not arm (look for 'CHAOS TEST ARMED' in logs/app.log)"
same "Priya's request survived the restart, still waiting" AWAITING_APPROVAL "$(json GET "/api/v1/subjects/$PID/erasure" | pj "d['state']")"
APPROVED=$(json POST "/api/v1/subjects/$PID/erasure/approve" "$BY_MEERA" | pjs "d['state']")
echo "    Meera approves -> ${APPROVED:-(the app died before it could answer)}"
for i in $(seq 1 90); do alive "$APP_PID" || break; sleep 1; done
alive "$APP_PID" && bad "The app should have crashed after PURGE_VECTORS"
wait "$APP_PID" 2>/dev/null; EXIT=$?; APP_PID=""
same "The app died with exit code (137 = same as kill -9)" 137 "$EXIT"
grep "CHAOS:" logs/app.log | tail -1 | sed -E 's/^.*CHAOS:/    app.log> CHAOS:/' | cut -c1-150
echo "  While the app is dead:"
same "Priya's points in Qdrant (the purge DID happen)" 0 "$(points "$P")"
same "OpenBao still has her key (SHRED_KEY never started)" 200 "$(bao_key "$PID")"
docker compose exec -T temporal temporal workflow describe --workflow-id "erasure-$PID" 2>/dev/null \
  | grep -iE "^ *(Status|ActivityType|Attempt|State) " | head -5 | sed 's/^ */    temporal> /'
echo "  Restarting the app normally. Temporal will notice the missing heartbeats (15s) and hand the step out again."
launch_app
LAST=""
for i in $(seq 1 90); do
  ST=$(json GET "/api/v1/subjects/$PID/erasure" | pjs "d['state'] + ('  (' + d['currentStep'] + ')' if d.get('currentStep') else '')")
  if [ -n "$ST" ] && [ "$ST" != "$LAST" ]; then echo "    $(date +%H:%M:%S)  $ST"; LAST="$ST"; fi
  case "$ST" in
    COMPLETED*) break ;;
    BLOCKED*) json GET "/api/v1/subjects/$PID/erasure" | pj "'    blocked: ' + str(d['blockedReason'])"; bad "The saga got BLOCKED" ;;
  esac
  sleep 2
done
FINAL=$(json GET "/api/v1/subjects/$PID/erasure")
echo "$FINAL" | pj "'\n'.join('    %-14s attempt %d  %s' % (s['step'], s['attempt'], s['detail']) for s in d['steps'])"
same "Final state" COMPLETED_WITH_GAPS "$(echo "$FINAL" | pj "d['state']")"
same "PURGE_VECTORS was handed out again after the crash" True "$(echo "$FINAL" | pj "d['steps'][0]['attempt'] >= 2")"
same "...and the retry saw the work was already done" True "$(echo "$FINAL" | pj "d['steps'][0]['alreadyDone']")"
same "SHRED_KEY ran once, after the restart" "SHRED_KEY 1" "$(echo "$FINAL" | pj "d['steps'][1]['step'] + ' ' + str(d['steps'][1]['attempt'])")"
ALIAS=$(curl -s http://localhost:6343/aliases | pj "[a['collection_name'] for a in d['result']['aliases'] if a['alias_name']=='support_chunks'][0]")
same "Qdrant was rebuilt exactly ONCE (v2, not v3)" support_chunks__v2 "$ALIAS"
same "Priya's points in Qdrant" 0 "$(points "$P")"
same "OpenBao has Priya's key" 404 "$(bao_key "$PID")"
same "Priya's records readable" 0 "$(readable "$PID")"
same "Rahul's points in Qdrant" 1 "$(points "$R")"
same "OpenBao has Rahul's key" 200 "$(bao_key "$RID")"
same "Rahul's records readable" 1 "$(readable "$RID")"

step "10/10 The honest part, and commit"
same "Saga's own recount: key destroyed" True "$(echo "$FINAL" | pj "d['verification']['keyDestroyed']")"
echo "$FINAL" | pj "'\n'.join('    still LIVE  %-18s %d' % (k, v) for k, v in d['verification']['liveByStore'].items())"
echo "  These stores have no eraser yet, and ForgetOps says so instead of claiming success. Day 6 fixes that."
echo "  See every step of the saga: http://localhost:8235  (workflow erasure-$PID)"
stop_app
commit "Day 5: Temporal erasure saga (dry run, approval, forward-only retries, kill-and-resume)"
finish
