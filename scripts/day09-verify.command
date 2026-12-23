#!/bin/bash
# ForgetOps Day 9 check: surgical edits. Double-click me in Finder.
#  1. Same company as Day 8, plus Meena (a control customer who chats BEFORE Priya, so nothing of
#     Priya can be in her data) and a daily summary written ONE LINE PER CUSTOMER (with owners).
#  2. Golden questions about Meena, Anjali and Rahul, asked BEFORE (twice each: is the model repeatable here?).
#  3. The Tracer: first looks, then FOLLOW-UPS on copies made from Rahul's message (his memory note).
#  4. Priya's erasure: Rahul's vector chunk is REPAIRED (cut + embedded again inside the rebuild),
#     the summary is EDITED (her line out, Anjali's line byte-for-byte), confirmed phrases wait in an
#     encrypted evidence locker that dies with her key.
#  5. Golden questions AFTER: Meena's answers byte-for-byte the same; Anjali's and Rahul's facts all still
#     there (their data may lose the parts that were Priya's: on 23 Dec the bot had told Anjali to call
#     Priya's number).
NAME=day09
source "$(dirname "$0")/_common.sh"

MEENA_MSG="Namaste, this is Meena from Jaipur. Please change the delivery address for order 6610 to my office."
PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
ANJALI_MSG="Anjali here from Bhopal. The kurta I ordered also came in the wrong size, can I exchange it?"
RAHUL_MSG="Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet and it has been ten days. My cousin, the lady in Indore who got the wrong size of the blue kurta, said you were quick, so please hurry up."
TRACE_FILE="data/traces/llm-traces.jsonl"
QD=http://localhost:6343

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
add_record() { json POST "/api/v1/subjects/$1/records" "$(printf '{"field":"%s","value":"%s","purpose":"%s"}' "$2" "$3" "$4")" >/dev/null; }
customer_msg_id()   { psql_q "select id from company_chat_message where role = 'customer' and customer_ref = '$1'"; }
customer_msg_text() { psql_q "select content from company_chat_message where role = 'customer' and customer_ref = '$1'"; }
conversation()      { psql_q "select string_agg(content, ' || ' order by created_at, id) from company_chat_message where customer_ref = '$1'"; }

# chunk CUSTOMER text|vector|count : that customer's vector chunk (vector = a short fingerprint of the numbers)
chunk() {
  curl -s -X POST "$QD/collections/support_chunks/points/scroll" -H 'Content-Type: application/json' \
    -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10,"with_payload":true,"with_vector":true}' "$1")" \
  | python3 -c "import sys,json,hashlib
d=json.load(sys.stdin); pts=d['result']['points']; what=sys.argv[1]
if what=='count': print(len(pts))
elif not pts: print('(none)')
elif what=='text': print(pts[0]['payload']['text'])
else: print(hashlib.sha256(json.dumps(pts[0]['vector']).encode()).hexdigest()[:16])" "$2"
}
physical_collections() {
  curl -s "$QD/collections" | python3 -c "import sys,json; print(' '.join(sorted(c['name'] for c in json.load(sys.stdin)['result']['collections'] if c['name'].startswith('support_chunks'))))"
}

# only_cuts BEFORE AFTER: AFTER is BEFORE with some parts replaced by [forgotten], and nothing else changed
only_cuts() {
  python3 -c "import sys,re
b,a=sys.argv[1],sys.argv[2]
parts=[re.escape(p) for p in a.split('[forgotten]')]
sys.exit(0 if re.fullmatch('(.+?)'.join(parts), b, re.S) else 1)" "$1" "$2"
}

# summary_lines: "owner | line" for the one daily summary
summary_lines() {
  local content owners
  content=$(psql_q "select content from company_summary limit 1")
  owners=$(psql_q "select array_to_string(line_owners, '|') from company_summary limit 1")
  python3 -c "import sys
lines=sys.argv[1].split('\n'); owners=sys.argv[2].split('|') if sys.argv[2] else []
for i,l in enumerate(lines):
    o=owners[i] if i < len(owners) else '?'
    print((o or '(unknown)') + ' | ' + l)" "$content" "$owners"
}
line_of() { summary_lines | grep "^$1 | " | sed "s/^$1 | //"; }

leaks() {
  local n="$1" sql db tl qd
  sql=$(printf "select (select count(*) from company_chat_message where content ilike '%%%s%%'), (select count(*) from company_agent_memory where fact ilike '%%%s%%'), (select count(*) from company_answer_cache where question ilike '%%%s%%' or answer ilike '%%%s%%'), (select count(*) from company_summary where content ilike '%%%s%%')" "$n" "$n" "$n" "$n" "$n")
  db=$(psql_q "$sql" | tr '|' ' ')
  tl=$(grep -ciF -- "$n" "$TRACE_FILE" 2>/dev/null); tl=${tl:-0}
  qd=$(curl -s -X POST "$QD/collections/support_chunks/points/scroll" -H 'Content-Type: application/json' \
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

golden() {   # golden LABEL [COMPARE_TO]
  local body
  body=$(python3 -c 'import json,sys
label, compare, m, a, r = sys.argv[1:6]
qs = [
  {"id": "meena-city",     "customerRef": m, "question": "Which city is this customer from?", "mustContain": ["Jaipur"]},
  {"id": "meena-order",    "customerRef": m, "question": "Which order is this customer asking about?", "mustContain": ["6610"]},
  {"id": "anjali-city",    "customerRef": a, "question": "Which city is this customer from?", "mustContain": ["Bhopal"]},
  {"id": "anjali-request", "customerRef": a, "question": "What does this customer want us to do about their order?", "mustContain": ["exchange"]},
  {"id": "rahul-order",    "customerRef": r, "question": "What is this customer'"'"'s order number?", "mustContain": ["4521"]},
  {"id": "rahul-city",     "customerRef": r, "question": "Which city is this customer from?", "mustContain": ["Pune"]},
]
print(json.dumps({"label": label, "compareTo": compare or None, "questions": qs}))' "$1" "${2:-}" "$M" "$A" "$R")
  json POST /api/v1/golden/day9/runs "$body"
}

BY_MEERA=$(printf '{"by":"%s"}' dpo-meera)
REQUEST=$(printf '{"requestedBy":"%s","reason":"%s"}' agent-ravi "Customer asked to be forgotten")

step "1/11 Checking your tools";             check_tools
step "2/11 Checking Ollama and the models";  check_ollama
step "3/11 Fresh start";                     fresh_start; rm -rf data/exports; start_services
step "4/11 Running the unit tests";          run_tests
step "5/11 Building and starting the app";   start_app

step "6/11 The company: Meena (first), Priya, Anjali, Rahul, a nightly backup, and the daily summary (one line per customer)"
M="cust-meena-$RUN"; P="cust-priya-$RUN"; A="cust-anjali-$RUN"; R="cust-rahul-$RUN"
say "$M" "$MEENA_MSG"  | pj "'    agent -> Meena:  ' + d['answer'][:100]"
say "$P" "$PRIYA_MSG"  | pj "'    agent -> Priya:  ' + d['answer'][:100]"
say "$A" "$ANJALI_MSG" | pj "'    agent -> Anjali: ' + d['answer'][:100]"
say "$R" "$RAHUL_MSG"  | pj "'    agent -> Rahul:  ' + d['answer'][:100]"
same "Nightly snapshot holds all four customers" 4 "$(json POST /api/v1/company/backups | pj "d['customersInside']")"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
add_record "$PID" name "Priya Sharma" delivery
add_record "$PID" phone "+91 98765 43210" delivery
add_record "$PID" address "12 MG Road, Indore" delivery
RMSG=$(customer_msg_id "$R"); AMSG=$(customer_msg_id "$A")
json POST /api/v1/company/summaries >/dev/null
SUMMARY_ID=$(psql_q "select id from company_summary limit 1")
echo "    The daily summary (owner | line):"
summary_lines | sed 's/^/      /'
same "Lines owned by Meena, Priya, Anjali and Rahul (whose line is whose)" "yes yes yes yes" \
  "$(for c in "$M" "$P" "$A" "$R"; do [ "$(summary_lines | grep -c "^$c | ")" -ge 1 ] && printf 'yes ' || printf 'no '; done | sed 's/ $//')"
MEENA_LINE=$(line_of "$M"); ANJALI_LINE=$(line_of "$A"); RAHUL_LINE_BEFORE=$(line_of "$R")
MEENA_CHAT=$(conversation "$M"); ANJALI_CHAT=$(conversation "$A")
MEENA_VEC=$(chunk "$M" vector); ANJALI_VEC=$(chunk "$A" vector); RAHUL_VEC=$(chunk "$R" vector)
if echo "$ANJALI_CHAT" | grep -q "98765 43210"; then
  echo "    !! The support bot gave ANJALI Priya's phone number (copied from Priya's message via RAG)."
  echo "       ForgetOps must cut it out of Anjali's chat, and nothing else of hers."
fi
REF_FACT=$(psql_q "select id from company_agent_memory where customer_ref = '$R' and fact ilike '%indore%' limit 1")
REF_TEXT=$(psql_q "select fact from company_agent_memory where customer_ref = '$R' and fact ilike '%indore%' limit 1")
if [ -n "$REF_FACT" ]; then echo "    The support agent remembered about Rahul:  \"$REF_TEXT\"   <- a rephrasing of a rephrasing"; fi

step "7/11 Golden questions BEFORE (each asked twice: is the model repeatable on this Mac?)"
GB=$(golden before)
echo "$GB" | pjs "'\n'.join('    %-15s repeatable=%-5s %s' % (r['id'], r['repeatable'], r['answer'][:90]) for r in d['results'])"
same "Every golden answer has its facts" True "$(echo "$GB" | pjs "d['passed']")"
NOT_REPEATABLE=$(echo "$GB" | pjs "len([r for r in d['results'] if r['repeatable'] is False])")
[ "$NOT_REPEATABLE" = "0" ] && ok "The model gave identical answers twice for every question (byte-for-byte checks are on)" \
  || echo "  NOTE: $NOT_REPEATABLE question(s) got two different answers; for those only the facts are compared"

step "8/11 The Tracer (dry run): first looks, then follow-ups on copies made from Rahul's message"
TR=$(json GET "/api/v1/subjects/$PID/paraphrases")
echo "    First looks: $(echo "$TR" | pj "d['judged']"), follow-ups: $(echo "$TR" | pj "d['followUps']")"
echo "$TR" | pj "'\n'.join('    %-22s %-44s %.2f  %-15s %-22s %s' % (f['store'], f['locator'][:44], f['similarity'], f['action'], f['verdict'][:22], ' | '.join(f['spans'])[:60]) for f in d['findings'])"
same "Rahul's message: cut the description out" CUT_OUT \
  "$(echo "$TR" | pj "([f['action'] for f in d['findings'] if f['locator']=='msg:$RMSG'] + ['not flagged'])[0]")"
same "Anjali's look-alike message: left alone" NONE \
  "$(echo "$TR" | pj "([f['action'] for f in d['findings'] if f['locator']=='msg:$AMSG'] + ['NONE'])[0]")"
if [ -n "$REF_FACT" ]; then
  same "Rahul's memory note about Indore: found by a follow-up and cut" CUT_OUT \
    "$(echo "$TR" | pj "([f['action'] for f in d['findings'] if f['locator']=='fact:$REF_FACT'] + ['not flagged'])[0]")"
else
  ok "The support agent wrote no memory note about Indore this time (nothing for a follow-up to find)"
fi

step "9/11 Priya asks to be forgotten"
START=$(json POST "/api/v1/subjects/$PID/erasure" "$REQUEST")
echo "$START" | pj "'\n'.join('    step %d  %-21s %2d copies in %s' % (s['order'], s['step'], s['liveCopies'], ', '.join(s['stores'])) for s in d['plan']['steps'])"
expect "Summaries are edited, not rewritten" "EDIT_SUMMARIES" "$(echo "$START" | pj "[s['step'] for s in d['plan']['steps']]")"
echo "    Meera approves -> $(json POST "/api/v1/subjects/$PID/erasure/approve" "$BY_MEERA" | pjs "d['state']")"
LAST=""
for i in $(seq 1 300); do
  ST=$(json GET "/api/v1/subjects/$PID/erasure" | pjs "d['state'] + ('  (' + d['currentStep'] + ')' if d.get('currentStep') else '')")
  if [ -n "$ST" ] && [ "$ST" != "$LAST" ]; then echo "    $(date +%H:%M:%S)  $ST"; LAST="$ST"; fi
  case "$ST" in
    COMPLETED*) break ;;
    BLOCKED*) json GET "/api/v1/subjects/$PID/erasure" | pj "'    blocked: ' + str(d['blockedReason'])"; bad "The saga got BLOCKED" ;;
  esac
  sleep 2
done
FINAL=$(json GET "/api/v1/subjects/$PID/erasure")
echo "$FINAL" | pj "'\n'.join('    %-21s %s' % (s['step'], s['detail'][:150]) for s in d['steps'])"
same "Final state" COMPLETED "$(echo "$FINAL" | pj "d['state']")"

step "10/11 AFTER: Meena kept every byte; Anjali and Rahul kept everything except the parts that were Priya's"
RAHUL_NOW=$(customer_msg_text "$R")
echo "    Rahul's message now:      $RAHUL_NOW"
same "Rahul's message no longer describes her" 0 "$(echo "$RAHUL_NOW" | grep -ciE 'indore|blue kurta')"
same "...but his refund question is intact" 1 "$(echo "$RAHUL_NOW" | grep -c 'order 4521 has not arrived')"
echo "    Rahul's vector chunk now: $(chunk "$R" text)"
same "Rahul's vector chunk was KEPT (repaired, not purged)" 1 "$(chunk "$R" count)"
same "...its text matches his cleaned message" "$RAHUL_NOW" "$(chunk "$R" text)"
[ "$(chunk "$R" vector)" != "$RAHUL_VEC" ] && ok "...and it was embedded again (new vector $(chunk "$R" vector), was $RAHUL_VEC)" \
  || bad "Rahul's chunk still has its old vector"
same "Meena's conversation (her message and the reply): byte-for-byte" "$MEENA_CHAT" "$(conversation "$M")"
same "Meena's vector chunk: same vector, number for number" "$MEENA_VEC" "$(chunk "$M" vector)"
same "Anjali's own message: byte-for-byte" "$ANJALI_MSG" "$(customer_msg_text "$A")"
same "Anjali's vector chunk: same text" "$ANJALI_MSG" "$(chunk "$A" text)"
same "Anjali's vector chunk: same vector, number for number" "$ANJALI_VEC" "$(chunk "$A" vector)"
ANJALI_CHAT_NOW=$(conversation "$A")
if [ "$ANJALI_CHAT_NOW" = "$ANJALI_CHAT" ]; then ok "Anjali's conversation: byte-for-byte"
else
  echo "    Anjali's conversation now: $ANJALI_CHAT_NOW"
  only_cuts "$ANJALI_CHAT" "$ANJALI_CHAT_NOW" && ok "Anjali's conversation: only Priya's parts were cut (the number the bot had given her)" \
    || bad "Anjali's conversation changed in more places than where it held Priya's data"
fi
same "Qdrant: only the rebuilt collection is left (the old files, and the old text, are gone)" "support_chunks__v2" "$(physical_collections)"
echo "    The summary now (owner | line):"
summary_lines | sed 's/^/      /'
same "Same summary row (edited, not regenerated)" "$SUMMARY_ID" "$(psql_q "select id from company_summary limit 1")"
same "Priya's line is gone" 0 "$(summary_lines | grep -c "^$P | ")"
same "Meena's line: byte-for-byte" "$MEENA_LINE" "$(line_of "$M")"
same "Anjali's line: byte-for-byte" "$ANJALI_LINE" "$(line_of "$A")"
RAHUL_LINE_NOW=$(line_of "$R")
if [ "$RAHUL_LINE_NOW" = "$RAHUL_LINE_BEFORE" ]; then ok "Rahul's line: byte-for-byte (it never mentioned her)"
else
  echo "    Rahul's line before: $RAHUL_LINE_BEFORE"
  only_cuts "$RAHUL_LINE_BEFORE" "$RAHUL_LINE_NOW" \
    && ok "Rahul's line: the same words, with only her parts replaced by [forgotten]" \
    || bad "Rahul's line changed in more places than where it mentioned her"
fi

step "11/11 Golden questions AFTER, the evidence locker, the leak report, and commit"
GA=$(golden after before)
echo "$GA" | pjs "'\n'.join('    %-15s %-18s evidence changed=%-5s extra asks=%d' % (c['id'], c['verdict'], c['evidenceChanged'], c['extraAsks']) for c in d['comparisons'])"
echo "$GA" | pjs "'\n'.join('      %-15s %s' % (r['id'], r['answer'][:100]) for r in d['results'])"
same "Golden check passed (no one else lost a fact)" True "$(echo "$GA" | pjs "d['passed']")"
for q in meena-city meena-order; do
  V=$(echo "$GA" | pjs "[c['verdict'] for c in d['comparisons'] if c['id']=='$q'][0]")
  case "$V" in
    UNCHANGED) ok "Meena's '$q' answer: byte-for-byte the same" ;;
    NOT_REPEATABLE) echo "  NOTE: '$q' was not repeatable in the baseline, so only its facts were compared (they passed)" ;;
    *) bad "Meena's '$q' answer: $V (nothing of Priya was ever in her data)" ;;
  esac
done
for q in anjali-city anjali-request; do
  V=$(echo "$GA" | pjs "[c['verdict'] for c in d['comparisons'] if c['id']=='$q'][0]")
  case "$V" in
    UNCHANGED) ok "Anjali's '$q' answer: byte-for-byte the same" ;;
    NOT_REPEATABLE) echo "  NOTE: '$q' was not repeatable in the baseline, so only its facts were compared (they passed)" ;;
    EDITED_FACTS_KEPT)
      [ "$ANJALI_CHAT_NOW" != "$ANJALI_CHAT" ] && ok "Anjali's '$q': her evidence lost Priya's number, her facts survived" \
        || bad "Anjali's '$q': evidence changed although her conversation did not" ;;
    *) bad "Anjali's '$q' answer: $V" ;;
  esac
done
for q in rahul-order rahul-city; do
  expect "Rahul's '$q': his facts survived" "_" "$(echo "$GA" | pjs "'_' if [c['verdict'] for c in d['comparisons'] if c['id']=='$q'][0] in ('UNCHANGED','EDITED_FACTS_KEPT','NOT_REPEATABLE') else 'FAIL'")"
done
EV=$(json GET "/api/v1/subjects/$PID/evidence")
echo "    ForgetOps' own evidence notes about her: $(echo "$EV" | pj "d['kept']") kept, $(echo "$EV" | pj "d['readable']") readable"
expect "The judge's confirmed phrases were kept for the later steps" "_" "$(echo "$EV" | pj "'_' if d['kept'] > 0 else 'none'")"
same "...and none of them can be read now that her key is gone" 0 "$(echo "$EV" | pj "d['readable']")"
same "OpenBao has Priya's key" 404 "$(bao_key "$PID")"
echo "  Exact details (must be zero everywhere):"
leak_report "98765 43210" "12 MG Road" "Priya" "$P"
same "Times her exact details appear in the company's stores" 0 "$LEAK_TOTAL"
echo "  Descriptive words:"
leak_report "Indore" "blue kurta" "7731"
read -r IC IM IK IS IT IV <<< "$(leaks "Indore")"
same "'Indore' left in chat, memory and vectors (last night's leftover was in memory)" "0 0 0" "$IC $IM $IV"
if [ "$IS" != "0" ] || [ "$IT" != "0" ]; then
  echo "  NOTE: 'Indore' is still in the summary ($IS) / traces ($IT): an LLM rewording the judge did not flag."
  echo "        That is exactly what Day 11's Adversary is built to hunt."
fi
stop_app
commit "Day 9: surgical edits (vector repair, line-level summary edits), follow-up judging, encrypted evidence locker, golden-question regression"
finish
