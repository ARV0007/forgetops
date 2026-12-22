#!/bin/bash
# ForgetOps Day 6 check: Surgeon v1. Double-click me in Finder.
#  1. Three customers chat; the company backs up its vectors and writes a daily summary.
#  2. LEAK REPORT: where do Priya's phone, address, name and customer id physically appear?
#  3. Priya is erased through the saga: every store, in the right order.
#  4. LEAK REPORT again: zero everywhere. Rahul and Anjali keep their conversations.
NAME=day06
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
RAHUL_MSG="Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet. You can email me at rahul.v@example.com."
ANJALI_MSG="Anjali here from Bhopal. The kurta I ordered also came in the wrong size, can I exchange it?"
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
points()   { curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
               -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10}' "$1")" | pj "len(d['result']['points'])"; }
bao_key()  { curl -s -o /dev/null -w '%{http_code}' -H "X-Vault-Token: $TOKEN" "$BAO/v1/transit/keys/subject-$1"; }
readable() { json GET "/api/v1/subjects/$1/records" | pj "len([r for r in d if r['readable']])"; }
add_record() { json POST "/api/v1/subjects/$1/records" "$(printf '{"field":"%s","value":"%s","purpose":"%s"}' "$2" "$3" "$4")" >/dev/null; }
rows_of()  { psql_q "select count(*) from company_chat_message where customer_ref = '$1'"; }
facts_of() { psql_q "select count(*) from company_agent_memory where customer_ref = '$1'"; }

# leaks NEEDLE -> "chat memory cache summary traces vectors": rows / lines / points whose text contains it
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
# leak_report NEEDLE... : prints one line per needle and sets LEAK_TOTAL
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
step "3/10 Fresh start";                     fresh_start; start_services
step "4/10 Running the unit tests";          run_tests
step "5/10 Building and starting the app";   start_app

step "6/10 The company: three customers chat, a backup, a daily summary"
P="cust-priya-$RUN"; R="cust-rahul-$RUN"; A="cust-anjali-$RUN"
say "$P" "$PRIYA_MSG"  | pj "'    agent -> Priya:  ' + d['answer'][:105]"
say "$R" "$RAHUL_MSG"  | pj "'    agent -> Rahul:  ' + d['answer'][:105]"
say "$A" "$ANJALI_MSG" | pj "'    agent -> Anjali: ' + d['answer'][:105]"
same "Nightly snapshot holds all three customers" 3 "$(json POST /api/v1/company/backups | pj "d['customersInside']")"
same "Daily summary covers all three customers" 3 "$(json POST /api/v1/company/summaries | pj "d['customersIncluded']")"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
RID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
AID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$A'][0]")
add_record "$PID" name "Priya Sharma" delivery
add_record "$PID" phone "+91 98765 43210" delivery
add_record "$PID" address "12 MG Road, Indore" delivery
add_record "$RID" phone "+91 90000 11111" delivery
RAHUL_FACTS=$(facts_of "$R"); ANJALI_FACTS=$(facts_of "$A")
ok "Profiles stored encrypted; the support agent remembers $RAHUL_FACTS fact(s) about Rahul, $ANJALI_FACTS about Anjali"

step "7/10 BEFORE: where does Priya physically live?"
json GET "/api/v1/subjects/$PID/lineage" \
  | pj "'\n'.join('    %-24s %d LIVE copies' % (k, len([p for p in v if p['status']=='LIVE'])) for k, v in d['copiesByStore'].items())"
echo "  Leak report (rows, log lines and vector points that contain each detail):"
leak_report "98765 43210" "12 MG Road" "Priya" "$P"
[ "$LEAK_TOTAL" -gt 0 ] && ok "Priya's details physically appear $LEAK_TOTAL times across the company's stores" \
  || bad "Expected Priya's details to be in the stores before erasure"

step "8/10 Priya asks to be forgotten: the DRY RUN"
START=$(json POST "/api/v1/subjects/$PID/erasure" "$REQUEST")
echo "$START" | pj "'\n'.join('    step %d  %-21s %2d live copies in %s' % (s['order'], s['step'], s['liveCopies'], ', '.join(s['stores'])) for s in d['plan']['steps'])"
same "Request is waiting for approval" AWAITING_APPROVAL "$(echo "$START" | pj "d['state']")"
same "Plan order" "SCRUB_TRACES,PURGE_VECTORS,DROP_CACHE,FORGET_MEMORY,ERASE_CHAT,REGENERATE_SUMMARIES,SHRED_KEY" \
  "$(echo "$START" | pj "','.join(s['step'] for s in d['plan']['steps'])")"
same "Stores ForgetOps cannot erase yet (gaps)" 0 "$(echo "$START" | pj "len(d['plan']['gaps'])")"

step "9/10 Meera approves: the surgeon at work"
echo "    Meera approves -> $(json POST "/api/v1/subjects/$PID/erasure/approve" "$BY_MEERA" | pjs "d['state']")"
LAST=""
for i in $(seq 1 120); do
  ST=$(json GET "/api/v1/subjects/$PID/erasure" | pjs "d['state'] + ('  (' + d['currentStep'] + ')' if d.get('currentStep') else '')")
  if [ -n "$ST" ] && [ "$ST" != "$LAST" ]; then echo "    $(date +%H:%M:%S)  $ST"; LAST="$ST"; fi
  case "$ST" in
    COMPLETED*) break ;;
    BLOCKED*) json GET "/api/v1/subjects/$PID/erasure" | pj "'    blocked: ' + str(d['blockedReason'])"; bad "The saga got BLOCKED" ;;
  esac
  sleep 2
done
FINAL=$(json GET "/api/v1/subjects/$PID/erasure")
echo "$FINAL" | pj "'\n'.join('    %-21s %s' % (s['step'], s['detail']) for s in d['steps'])"
same "Final state" COMPLETED "$(echo "$FINAL" | pj "d['state']")"
same "Saga's own recount: LIVE copies left" 0 "$(echo "$FINAL" | pj "d['verification']['liveCopies']")"
same "Saga's own recount: key destroyed" True "$(echo "$FINAL" | pj "d['verification']['keyDestroyed']")"

step "10/10 AFTER: the leak report again, the controls, and commit"
leak_report "98765 43210" "12 MG Road" "Priya" "$P"
same "Times Priya's details appear anywhere in the company's stores" 0 "$LEAK_TOTAL"
same "Priya's LIVE copies (passports)" 0 "$(json GET "/api/v1/subjects/$PID/lineage" | pj "d['copiesByStatus'].get('LIVE', 0)")"
same "OpenBao has Priya's key" 404 "$(bao_key "$PID")"
same "Priya's records readable" 0 "$(readable "$PID")"
echo "  The others must not notice:"
same "Rahul's chat messages (his message + the reply)" 2 "$(rows_of "$R")"
same "Anjali's chat messages (her message + the reply)" 2 "$(rows_of "$A")"
same "Facts the agent remembers about Rahul" "$RAHUL_FACTS" "$(facts_of "$R")"
same "Facts the agent remembers about Anjali" "$ANJALI_FACTS" "$(facts_of "$A")"
same "Rahul's vector points" 1 "$(points "$R")"
same "Anjali's vector points" 1 "$(points "$A")"
same "Rahul's record readable" 1 "$(readable "$RID")"
same "OpenBao has Rahul's key" 200 "$(bao_key "$RID")"
same "Daily summaries (the old one was rebuilt, not just deleted)" 1 "$(psql_q 'select count(*) from company_summary')"
same "Rahul's own message about order 4521 is untouched" 1 "$(psql_q "select count(*) from company_chat_message where role = 'customer' and content = '$RAHUL_MSG'")"
curl -s "$APP/api/v1/subjects/$PID/lineage.mmd" > logs/priya-lineage-day06.mmd
ok "Priya's final lineage map saved to logs/priya-lineage-day06.mmd"
echo "  Every step of the erasure: http://localhost:8235  (workflow erasure-$PID)"
stop_app
commit "Day 6: Surgeon v1 (connectors, redaction of shared copies, summary rebuild) - full erasure across all stores"
finish
