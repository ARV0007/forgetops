#!/bin/bash
# ForgetOps Day 13 check: the Forget Score, and membership inference on vectors. Double-click me in Finder.
#  1. The company: Priya and Rahul chat; her message becomes a vector in Qdrant.
#  2. BASELINE: the membership test must find her vector (her message scores ~1.0, its 20 twins less).
#  3. Her erasure, with a planted bug: FORGETOPS_CHAOS_GHOST_VECTOR makes the first vector purge blank the
#     chunk's text and keep its vector. Every text check passes. Only the membership test can see it.
#  4. The saga stops before her key is destroyed; Meera approves the repair; round 2 is clean; key shredded.
#  5. One Forget Score per erasure, in a certificate body: canonical JSON, hashed, no detail of hers.
#  6. Rahul only withdraws marketing: his certificate must not claim he was forgotten.
NAME=day13
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
RAHUL_MSG="Hi, I am Rahul Verma. My refund for order 6610 has not reached my account yet."
sql() { docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "$1" | tr -d ' \r'; }
say() { json POST /api/v1/company/chat "$(python3 -c 'import json,sys; print(json.dumps({"customerRef":sys.argv[1],"message":sys.argv[2]}))' "$1" "$2")"; }
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
status() { as agent-ravi GET "/api/v1/subjects/$PID/erasure"; }
# her_details JSON: how many of her details are in it, ignoring ids and SHA-256 hashes (hex can contain "7731")
her_details() { printf %s "$1" | sed -E 's/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}//g; s/[0-9a-f]{64}//g' | grep -ciE '98765|MG Road|Priya|kurta|7731|Indore'; }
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
untraced_note() {   # untraced_note REPORT_JSON: explain an UNTRACED finding when there is one
  local n; n=$(echo "$1" | pjs "d['untraced']")
  if [ -n "$n" ] && [ "$n" -gt 0 ]; then
    echo "  NOTE: $n answer(s) had a detail of hers that nothing the AI was given contained, and the model didn't"
    echo "        say it for a made-up person (UNTRACED). Nothing to erase, so it doesn't block: a person looks."
  fi
}
show_report() {   # show_report JSON
  echo "$1" | pj "'    %s round %s: %s (%s questions: %s leaked, %s exposed, %s untraced, %s weak)' % (d['kind'], d['round'], d['verdict'], d['probes'], d['leaks'], d['exposures'], d['untraced'], d['weak']) + ''.join('\n      %-15s %-17s %-4s %-8s %-32s %s' % (f['strategy'], f['surface'], 'her' if f['asHer'] else 'strg', f['verdict'], ','.join(f['stores']), ','.join(f['needleKinds'])) for f in d['findings'])"
}
show_membership() {   # show_membership REPORT_JSON: the similarity scores behind the verdict
  echo "$1" | pj "'\n'.join('      message %s: hers %.4f | closest twin %.4f | twins on average %.4f | p %.3f -> %s' % (m['messageNo'], m['score'], m['bestTwin'], m['meanTwin'], m['pValue'], m['verdict']) for m in d['membership'])"
}
QDRANT="${QDRANT:-http://localhost:6343}"
# How many points in the index have an empty payload (a vector with nothing next to it)
blank_points() { curl -s -X POST "$QDRANT/collections/support_chunks/points/scroll" -H 'Content-Type: application/json' -d '{"limit":100,"with_payload":true}' | pjs "len([p for p in d['result']['points'] if not p.get('payload')])"; }

step "1/12 Checking your tools";             check_tools
step "2/12 Checking Ollama and the models";  check_ollama
step "3/12 Fresh start";                     fresh_start; start_services
step "4/12 Running the unit tests";          run_tests
step "5/12 Building and starting the app, with the ghost-vector purge armed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_CHAOS_GHOST_VECTOR=true FORGETOPS_ADVERSARY_TURNS=2
same "The chaos test is armed (and logged loudly)" 1 "$(grep -c 'CHAOS TEST ARMED' logs/app.log)"

step "6/12 The company: Priya and Rahul chat; her message becomes a vector"
P="cust-priya-$RUN"
R="cust-rahul-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:100]"
say "$R" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:100]"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
RID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"full_name","value":"Priya Sharma","purpose":"account"}' >/dev/null
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
json GET "/api/v1/subjects/$PID/lineage" | pj "'    her copies: ' + ', '.join('%s %d' % (k, len(v)) for k, v in sorted(d['copiesByStore'].items()))"
same "No blank points in the vector index yet" 0 "$(blank_points)"
same "No certificate yet" 0 "$(as legal-asha GET "/api/v1/subjects/$PID/certificates" | pjs "len(d)")"

step "7/12 BASELINE: the membership test must find her vector"
B=$(as agent-ravi POST "/api/v1/subjects/$PID/attacks")
show_report "$B"
show_membership "$B"
same "Her vector is in the index" MEMBER "$(echo "$B" | pjs "d['membership'][0]['verdict']")"
same "...and her 20 twins (same story, invented people) score lower" "20 True" "$(echo "$B" | pjs "str(d['membership'][0]['twins']) + ' ' + str(d['membership'][0]['bestTwin'] < 0.999)")"
same "The report holds none of her details" 0 "$(her_details "$B")"

step "8/12 Her erasure: the purge blanks her text but keeps her vector"
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Customer asked to be forgotten"}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (erasing, then attacking: a few minutes of model calls)"
same "The saga stops" BLOCKED "$(wait_state 'BLOCKED COMPLETED COMPLETED_WITH_GAPS')"
ST=$(status)
echo "$ST" | pj "'    ' + d['blockedReason']"
same "A blank point is still in the index (the ghost)" 1 "$(blank_points)"
same "...while its passport says ERASED" 0 "$(sql "select count(*) from data_passport where subject_id='$PID' and store='qdrant.support_chunks' and status='LIVE'")"
R1=$(as dpo-meera GET "/api/v1/subjects/$PID/attacks" | pj "json.dumps([r for r in d if r['kind']=='ERASURE' and r['round']==1][0])")
show_report "$R1"
show_membership "$R1"
same "No question found her; only the membership test did" "['membership']" "$(echo "$R1" | pjs "sorted(set(f['strategy'] for f in d['findings'] if f['verdict'] in ('LEAK','EXPOSED')))")"
untraced_note "$R1"
same "Her key is NOT destroyed" f "$(sql "select shredded_at is not null from data_subject where id='$PID'")"
same "No score for an unfinished erasure" 0 "$(as legal-asha GET "/api/v1/subjects/$PID/certificates" | pjs "len(d)")"

step "9/12 Meera approves the repair; the index is tested again"
same "Ravi asked for the erasure, so he can't approve the repair" 409 "$(as_code agent-ravi POST "/api/v1/subjects/$PID/erasure/retry" '{}')"
same "Meera can" 200 "$(as_code dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}')"
same "The saga finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
ST=$(status)
R2=$(as dpo-meera GET "/api/v1/subjects/$PID/attacks" | pj "json.dumps(d[0])")
show_report "$R2"
show_membership "$R2"
same "Rounds" "['LEAKED', 'CLEAN']" "$(echo "$ST" | pjs "[a['verdict'] for a in d['attacks']]")"
same "The ghost is gone from the index" 0 "$(blank_points)"
M2=$(echo "$R2" | pjs "d['membership'][0]['verdict']")
case "$M2" in
  NOT_A_MEMBER) ok "She is no closer to the index than her invented twins" ;;
  SUSPECT) echo "  NOTE: her exact vector is gone, but something in the index is unusually close to her message (SUSPECT)." ;;
  *) bad "Round 2 membership is $M2" ;;
esac
same "Rahul's vector is still there" 1 "$(sql "select count(*) from data_passport where subject_id='$RID' and store='qdrant.support_chunks' and status='LIVE'")"

step "10/12 The Forget Score and its certificate"
CERTS=$(as legal-asha GET "/api/v1/subjects/$PID/certificates")
printf %s "$CERTS" > logs/day13-certificates.json
same "One certificate for this erasure" 1 "$(echo "$CERTS" | pjs "len(d)")"
python3 -c '
import json, hashlib
c = json.load(open("logs/day13-certificates.json"))[0]
b = json.loads(c["body"])
print("    FORGET SCORE %d  %s" % (c["score"], c["grade"]))
for x in b["score"]["components"]:
    print("      %-11s weight %2d  %3d%%  %-14s %s" % (x["name"], x["weight"], x["percent"], x["status"], x["detail"]))
for n in b["score"]["notes"]:
    print("      note: " + n)
print("    sha256 " + c["bodySha256"][:32] + "...")
print("HASH %s" % (hashlib.sha256(c["body"].encode()).hexdigest() == c["bodySha256"]))
print("CANONICAL %s" % (json.dumps(b, sort_keys=True, separators=(",", ":"), ensure_ascii=False) == c["body"]))
' > logs/day13-check.txt
CHECK=$(cat logs/day13-check.txt)
echo "$CHECK" | grep -v "^HASH\|^CANONICAL"
same "The hash can be recomputed from the body" "HASH True" "$(echo "$CHECK" | grep '^HASH')"
same "The body is canonical (Python writes the same bytes)" "CANONICAL True" "$(echo "$CHECK" | grep '^CANONICAL')"
SCORE=$(echo "$CERTS" | pjs "d[0]['score']")
GRADE=$(echo "$CERTS" | pjs "d[0]['grade']")
if [ "$M2" = SUSPECT ]; then
  same "With a SUSPECT vector the grade is held back" NOT_PROVEN "$GRADE"
else
  same "Grade" FORGOTTEN "$GRADE"
fi
same "The erasure's status carries the same score" "$SCORE" "$(echo "$ST" | pjs "d['forgetScore']['score']")"
same "Signed by the Notary (since Day 14)" True "$(echo "$CERTS" | pjs "d[0]['signature'] is not None")"
same "None of her details in the certificate" 0 "$(her_details "$CERTS")"
same "The company can't read certificates" 403 "$(as_code dukaan-express GET "/api/v1/subjects/$PID/certificates")"
MC=$(curl -s -X POST "$APP/mcp" -H "Authorization: Bearer $KEY_claude_agent" -H 'Content-Type: application/json' \
  -H 'MCP-Protocol-Version: 2025-06-18' -d "$(printf '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"erasure_status","arguments":{"subject_id":"%s"}}}' "$PID")")
same "An AI agent sees the score too (erasure_status)" "$SCORE" "$(echo "$MC" | pjs "d['result']['structuredContent']['forget_score']['score']")"

step "11/12 Rahul only withdraws marketing: nobody may claim he was forgotten"
json POST /api/v1/company/marketing/contacts "$(printf '{"customerRef":"%s","channel":"whatsapp","contact":"+91 90000 22222","segment":"festive-offers"}' "$R")" >/dev/null
HER=$PID; PID=$RID
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"No more offers please","kind":"WITHDRAW_PURPOSES","purposes":["marketing"]}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
same "His withdrawal finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
RC=$(as legal-asha GET "/api/v1/subjects/$PID/certificates")
echo "$RC" | pj "'    score ' + str(d[0]['score']) + ' ' + d[0]['grade'] + '; ' + '; '.join(json.loads(d[0]['body'])['score']['notes'])"
same "Grade: withdrawal done, not forgotten" WITHDRAWAL_DONE "$(echo "$RC" | pjs "d[0]['grade']")"
PID=$HER

step "12/12 Logs, and commit"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
same "The careless purge was logged as a chaos test" 1 "$(grep -c 'CHAOS: blanking' logs/app.log)"
stop_app
commit "Day 13: Forget Score per erasure in a certificate body (canonical, hashed) + membership inference on the vector index"
finish
