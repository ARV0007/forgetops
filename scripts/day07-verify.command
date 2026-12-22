#!/bin/bash
# ForgetOps Day 7 check: the Cartographer. Double-click me in Finder.
#  1. Rahul mentions Priya (name + phone) in HIS OWN message. Nothing tags that as Priya's data.
#  2. Marketing exports customers into a new table and a CSV file. Nobody registers them.
#  3. The Cartographer looks at every unregistered table/file (LLM + regex) and hunts for Priya.
#  4. Priya's erasure adopts what it found first, erases the reachable copies, and honestly
#     reports the ones it can see but has no connector for.
NAME=day07
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
RAHUL_MSG="Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet. My friend Priya Sharma (+91 98765 43210) recommended your shop to me."
TRACE_FILE="data/traces/llm-traces.jsonl"
CSV_FILE="data/exports/marketing-leads.csv"
CRM="table:company_crm_export"
CSV="file:exports/marketing-leads.csv"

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
readable() { json GET "/api/v1/subjects/$1/records" | pj "len([r for r in d if r['readable']])"; }
points()   { curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
               -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10}' "$1")" | pj "len(d['result']['points'])"; }
add_record() { json POST "/api/v1/subjects/$1/records" "$(printf '{"field":"%s","value":"%s","purpose":"%s"}' "$2" "$3" "$4")" >/dev/null; }

# leaks NEEDLE -> "chat memory cache summary traces vectors" (the company's REGISTERED stores)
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

step "1/11 Checking your tools";             check_tools
step "2/11 Checking Ollama and the models";  check_ollama
step "3/11 Fresh start";                     fresh_start; rm -rf data/exports; start_services
step "4/11 Running the unit tests";          run_tests
step "5/11 Building and starting the app";   start_app

step "6/11 The company: Priya chats, then Rahul mentions her in his own message"
P="cust-priya-$RUN"; R="cust-rahul-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:105]"
say "$R" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:105]"
same "Nightly snapshot holds both customers" 2 "$(json POST /api/v1/company/backups | pj "d['customersInside']")"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
RID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
add_record "$PID" name "Priya Sharma" delivery
add_record "$PID" phone "+91 98765 43210" delivery
add_record "$PID" address "12 MG Road, Indore" delivery
add_record "$RID" phone "+91 90000 11111" delivery
ok "Rahul's message carries only Rahul's passport, even though Priya's name and phone are inside it"

step "7/11 Marketing makes copies and tells nobody"
psql_q "create table company_crm_export (id int primary key, full_name text, mobile text, city text, notes text)" >/dev/null
psql_q "insert into company_crm_export values
  (1, 'Priya Sharma', '9876543210', 'Indore', 'VIP. Prefers calls in the evening.'),
  (2, 'Rahul Verma',  '9000011111', 'Pune',   'Refund pending on order 4521'),
  (3, 'Priya Sharma', '9123456780', 'Bengaluru', 'A different Priya Sharma: same name, different phone'),
  (4, 'Meena Iyer',   '9988776655', 'Chennai', 'Newsletter only')" >/dev/null
psql_q "create table company_product_catalog (sku text primary key, title text, price_inr int)" >/dev/null
psql_q "insert into company_product_catalog values
  ('KUR-BLU-M', 'Blue cotton kurta (M)', 899),
  ('KUR-BLU-L', 'Blue cotton kurta (L)', 899),
  ('DUP-RED',   'Red silk dupatta', 1299)" >/dev/null
mkdir -p data/exports
printf 'name,mobile,city,consent\nPriya Sharma,+91 98765 43210,Indore,yes\nMeena Iyer,+91 99887 76655,Chennai,yes\n' > "$CSV_FILE"
ok "New table company_crm_export (4 people), company_product_catalog (3 products), and $CSV_FILE"
same "Stores ForgetOps knows about (none of the new ones)" 9 "$(json GET /api/v1/stores | pj "len(d)")"

step "8/11 The Cartographer looks around (the LLM judges each place, a regex double-checks)"
DISC=$(json POST /api/v1/cartographer/discover)
echo "$DISC" | pj "'\n'.join('    %-34s personal=%-5s by %-26s %s' % (x['name'], x['personal'], x['decidedBy'], ','.join(x['personalColumns'])) for x in d)"
echo "$DISC" | pj "'\n'.join('      why (%s): %s' % (x['name'].split(':')[1], x['reason'][:110]) for x in d)"
same "Marketing's CRM table holds personal data" True "$(echo "$DISC" | pj "[x['personal'] for x in d if x['name']=='$CRM'][0]")"
same "The CSV export holds personal data" True "$(echo "$DISC" | pj "[x['personal'] for x in d if x['name']=='$CSV'][0]")"
same "The product catalog is NOT personal data" False "$(echo "$DISC" | pj "[x['personal'] for x in d if x['name']=='table:company_product_catalog'][0]")"

step "9/11 The hunt: copies of Priya that no passport tracks"
SH=$(json GET "/api/v1/subjects/$PID/shadows")
echo "$SH" | pj "'\n'.join('    %-34s %-44s %-9s %s%s' % (s['store'], s['locator'][:44], s['confidence'], ','.join(s['matchedKinds']), '  (shared)' if s['sharedWithOthers'] else '') for s in d)"
same "In Rahul's own chat message" 1 "$(echo "$SH" | pj "len([s for s in d if s['store']=='chat.transcripts'])")"
same "In Rahul's vector chunk" 1 "$(echo "$SH" | pj "len([s for s in d if s['store']=='qdrant.support_chunks'])")"
same "In marketing's CRM table (confirmed by her phone)" 1 "$(echo "$SH" | pj "len([s for s in d if s['store']=='$CRM' and s['confidence']=='CONFIRMED'])")"
same "The other Priya Sharma in the CRM table: only a POSSIBLE match" 1 "$(echo "$SH" | pj "len([s for s in d if s['store']=='$CRM' and s['confidence']=='POSSIBLE'])")"
same "In the CSV export" 1 "$(echo "$SH" | pj "len([s for s in d if s['store']=='$CSV'])")"

step "10/11 Priya asks to be forgotten: adopt first, then erase"
START=$(json POST "/api/v1/subjects/$PID/erasure" "$REQUEST")
echo "$START" | pj "'\n'.join(['    step %d  %-21s %2d copies in %s' % (s['order'], s['step'], s['liveCopies'], ', '.join(s['stores'])) for s in d['plan']['steps']] + ['    GAP     %-34s %d (%s): %s' % (g['store'], g['liveCopies'], g['method'], g['why'][:60]) for g in d['plan']['gaps']])"
same "The first step adopts the untracked copies" ADOPT_SHADOWS "$(echo "$START" | pj "d['plan']['steps'][0]['step']")"
echo "    Meera approves -> $(json POST "/api/v1/subjects/$PID/erasure/approve" "$BY_MEERA" | pjs "d['state']")"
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
echo "$FINAL" | pj "'\n'.join('    %-21s %s' % (s['step'], s['detail'][:120]) for s in d['steps'])"
same "Final state (honest: two places have no connector)" COMPLETED_WITH_GAPS "$(echo "$FINAL" | pj "d['state']")"
same "Where she is still LIVE" "$CSV,$CRM" "$(echo "$FINAL" | pj "','.join(sorted(d['verification']['liveByStore']))")"

step "11/11 AFTER: the registered stores are clean, Rahul keeps his message, and commit"
leak_report "98765 43210" "12 MG Road" "Priya" "$P"
same "Times Priya's details appear in the company's registered stores" 0 "$LEAK_TOTAL"
RAHUL_NOW=$(psql_q "select content from company_chat_message where role = 'customer' and customer_ref = '$R'")
echo "    Rahul's message now: $RAHUL_NOW"
same "Rahul's message is kept, his refund question intact" 1 "$(echo "$RAHUL_NOW" | grep -c 'order 4521 has not arrived')"
same "...and Priya is cut out of it" 0 "$(echo "$RAHUL_NOW" | grep -ciE 'priya|98765')"
same "Rahul's vector chunk mentioned Priya, so it was purged (Day 9 will re-embed a clean copy instead)" 0 "$(points "$R")"
same "OpenBao has Priya's key" 404 "$(bao_key "$PID")"
same "OpenBao has Rahul's key" 200 "$(bao_key "$RID")"
same "Rahul's record readable" 1 "$(readable "$RID")"
same "The other Priya Sharma (CRM row 3) was not touched or adopted" 1 "$(psql_q "select count(*) from company_crm_export where id = 3")"
same "ForgetOps now tracks the two places it discovered" 11 "$(json GET /api/v1/stores | pj "len(d)")"
echo "  The CRM row and the CSV line are tracked and reported, but someone has to delete them:"
echo "  ForgetOps has no connector for places marketing never told it about."
stop_app
rm -rf data/exports
commit "Day 7: Cartographer (LLM + regex discovery, hunting untracked copies, adoption before erasure)"
finish
