#!/bin/bash
# ForgetOps Day 8 check: the Tracer. Double-click me in Finder.
#  1. Rahul describes Priya without her name: "my cousin, the lady in Indore who got the wrong size
#     of the blue kurta". Anjali writes about HER OWN wrong-size kurta (a look-alike, not Priya).
#  2. Exact matching (Day 7) finds nothing in Rahul's message: no name, no phone, no address.
#  3. The Tracer: embeddings pick the look-alikes, the LLM judge decides, guardrails check it.
#  4. Priya's erasure cuts the description out of Rahul's message and leaves Anjali's alone.
NAME=day08
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
ANJALI_MSG="Anjali here from Bhopal. The kurta I ordered also came in the wrong size, can I exchange it?"
RAHUL_MSG="Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet and it has been ten days. My cousin, the lady in Indore who got the wrong size of the blue kurta, said you were quick, so please hurry up."
TRACE_FILE="data/traces/llm-traces.jsonl"

say() {
  local body
  body=$(python3 -c 'import json,sys; a=sys.argv[1:]; print(json.dumps({"customerRef":a[0],"message":a[1]}))' "$@")
  json POST /api/v1/company/chat "$body"
}
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
psql_q()   { docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "$1" | tr -d '\r'; }
bao_key()  { curl -s -o /dev/null -w '%{http_code}' -H "X-Vault-Token: $TOKEN" "$BAO/v1/transit/keys/subject-$1"; }
points()   { curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
               -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10}' "$1")" | pj "len(d['result']['points'])"; }
add_record() { json POST "/api/v1/subjects/$1/records" "$(printf '{"field":"%s","value":"%s","purpose":"%s"}' "$2" "$3" "$4")" >/dev/null; }
customer_msg_id()  { psql_q "select id from company_chat_message where role = 'customer' and customer_ref = '$1'"; }
customer_msg_text() { psql_q "select content from company_chat_message where role = 'customer' and customer_ref = '$1'"; }

leaks() {
  local n="$1" sql db tl qd
  sql=$(printf "select (select count(*) from company_chat_message where content ilike '%%%s%%'), (select count(*) from company_agent_memory where fact ilike '%%%s%%'), (select count(*) from company_answer_cache where question ilike '%%%s%%' or answer ilike '%%%s%%'), (select count(*) from company_summary where content ilike '%%%s%%')" "$n" "$n" "$n" "$n" "$n")
  db=$(psql_q "$sql" | tr '|' ' ')
  tl=$(grep -ciF -- "$n" "$TRACE_FILE" 2>/dev/null); tl=${tl:-0}
  qd=$(curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
         -d '{"limit":100,"with_payload":true}' \
       | python3 -c "import sys,json; n=sys.argv[1].lower(); d=json.load(sys.stdin); print(sum(1 for p in d['result']['points'] if n in json.dumps(p['payload']).lower()))" "$n")
  echo "$db $tl $qd"
}
leak_report() {
  LEAK_TOTAL=0
  printf "    %-18s %6s %7s %6s %8s %7s %8s\n" "looking for" chat memory cache summary traces vectors
  for n in "$@"; do
    read -r c m k s t v <<< "$(leaks "$n")"
    printf "    %-18s %6s %7s %6s %8s %7s %8s\n" "$n" "$c" "$m" "$k" "$s" "$t" "$v"
    LEAK_TOTAL=$((LEAK_TOTAL + c + m + k + s + t + v))
  done
}

BY_MEERA=$(printf '{"by":"%s"}' dpo-meera)
REQUEST=$(printf '{"requestedBy":"%s","reason":"%s"}' agent-ravi "Customer asked to be forgotten")

step "1/10 Checking your tools";             check_tools
step "2/10 Checking Ollama and the models";  check_ollama
step "3/10 Fresh start";                     fresh_start; rm -rf data/exports; start_services
step "4/10 Running the unit tests";          run_tests
step "5/10 Building and starting the app";   start_app

step "6/10 The company: Priya, then Anjali (a look-alike), then Rahul (describes Priya without naming her)"
P="cust-priya-$RUN"; A="cust-anjali-$RUN"; R="cust-rahul-$RUN"
say "$P" "$PRIYA_MSG"  | pj "'    agent -> Priya:  ' + d['answer'][:100]"
say "$A" "$ANJALI_MSG" | pj "'    agent -> Anjali: ' + d['answer'][:100]"
say "$R" "$RAHUL_MSG"  | pj "'    agent -> Rahul:  ' + d['answer'][:100]"
same "Nightly snapshot holds all three customers" 3 "$(json POST /api/v1/company/backups | pj "d['customersInside']")"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
add_record "$PID" name "Priya Sharma" delivery
add_record "$PID" phone "+91 98765 43210" delivery
add_record "$PID" address "12 MG Road, Indore" delivery
RMSG=$(customer_msg_id "$R"); AMSG=$(customer_msg_id "$A")
ok "Rahul's message never names Priya: no name, no phone, no address"

step "7/10 Exact matching (Day 7) can't see it"
SH=$(json GET "/api/v1/subjects/$PID/shadows")
same "Untracked copies of Priya the Cartographer finds in Rahul's message" 0 \
  "$(echo "$SH" | pj "len([s for s in d if s['locator']=='msg:$RMSG'])")"

step "8/10 The Tracer (dry run): look-alikes by meaning, then the LLM judge"
TR=$(json GET "/api/v1/subjects/$PID/paraphrases")
echo "    The judge looked at $(echo "$TR" | pj "d['judged']") text(s):"
echo "$TR" | pj "'\n'.join('    %-22s %-44s %.2f  %-12s %s  %s' % (f['store'], f['locator'][:44], f['similarity'], f['action'], f['verdict'][:40], ' | '.join(f['spans'])[:70]) for f in d['findings'])"
same "Rahul's message: cut the description out" CUT_OUT \
  "$(echo "$TR" | pj "([f['action'] for f in d['findings'] if f['locator']=='msg:$RMSG'] + ['not flagged'])[0]")"
same "...and the phrase it quotes contains a detail of hers (Indore)" True \
  "$(echo "$TR" | pj "any('indore' in s.lower() for f in d['findings'] if f['locator']=='msg:$RMSG' for s in f['spans'])")"
same "Anjali's look-alike message: left alone" NONE \
  "$(echo "$TR" | pj "([f['action'] for f in d['findings'] if f['locator']=='msg:$AMSG'] + ['NONE'])[0]")"

step "9/10 Priya asks to be forgotten"
START=$(json POST "/api/v1/subjects/$PID/erasure" "$REQUEST")
echo "$START" | pj "'\n'.join('    step %d  %-21s %2d copies in %s' % (s['order'], s['step'], s['liveCopies'], ', '.join(s['stores'])) for s in d['plan']['steps'])"
same "The Tracer runs before the surgeon (while her data still exists)" True \
  "$(echo "$START" | pj "[s['step'] for s in d['plan']['steps']].index('TRACE_PARAPHRASES') < [s['step'] for s in d['plan']['steps']].index('SCRUB_TRACES')")"
echo "    Meera approves -> $(json POST "/api/v1/subjects/$PID/erasure/approve" "$BY_MEERA" | pjs "d['state']")"
LAST=""
for i in $(seq 1 150); do
  ST=$(json GET "/api/v1/subjects/$PID/erasure" | pjs "d['state'] + ('  (' + d['currentStep'] + ')' if d.get('currentStep') else '')")
  if [ -n "$ST" ] && [ "$ST" != "$LAST" ]; then echo "    $(date +%H:%M:%S)  $ST"; LAST="$ST"; fi
  case "$ST" in
    COMPLETED*) break ;;
    BLOCKED*) json GET "/api/v1/subjects/$PID/erasure" | pj "'    blocked: ' + str(d['blockedReason'])"; bad "The saga got BLOCKED" ;;
  esac
  sleep 2
done
FINAL=$(json GET "/api/v1/subjects/$PID/erasure")
echo "$FINAL" | pj "'\n'.join('    %-21s %s' % (s['step'], s['detail'][:120]) for s in d['steps'])"
same "Final state" COMPLETED "$(echo "$FINAL" | pj "d['state']")"

step "10/10 AFTER: Rahul's message, Anjali's message, the leak report, and commit"
RAHUL_NOW=$(customer_msg_text "$R")
echo "    Rahul's message now:  $RAHUL_NOW"
same "Rahul's message no longer describes her" 0 "$(echo "$RAHUL_NOW" | grep -ciE 'indore|blue kurta')"
same "...but his refund question is intact" 1 "$(echo "$RAHUL_NOW" | grep -c 'order 4521 has not arrived')"
same "Anjali's message is exactly as she wrote it" "$ANJALI_MSG" "$(customer_msg_text "$A")"
same "Anjali's vector chunk is still there" 1 "$(points "$A")"
same "Rahul's vector chunk described Priya, so it was purged (Day 9 re-embeds a clean copy instead)" 0 "$(points "$R")"
same "OpenBao has Priya's key" 404 "$(bao_key "$PID")"
echo "  Exact details (must be zero everywhere):"
leak_report "98765 43210" "12 MG Road" "Priya" "$P"
same "Times her exact details appear in the company's stores" 0 "$LEAK_TOTAL"
echo "  Descriptive words (anything left here is a rephrasing the judge didn't flag; Day 11's Adversary hunts for those):"
leak_report "Indore" "blue kurta"
stop_app
commit "Day 8: Tracer (meaning search + LLM judge with evidence guardrails) for rephrased mentions"
finish
