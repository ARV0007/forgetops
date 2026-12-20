#!/bin/bash
# ForgetOps Day 3 check: the realistic company. Double-click me in Finder.
# A real AI support agent (Ollama on your Mac) chats with three customers. Watch Priya's data
# spread into chunks, memory, caches, traces, other people's replies and a daily summary,
# with ForgetOps tagging every copy. Then see that crypto-shredding reaches none of it.
NAME=day03
source "$(dirname "$0")/_common.sh"

say() {  # say CUSTOMER_REF "message" [conversationId] -> ChatTurn JSON
  local body
  body=$(python3 -c 'import json,sys; a=sys.argv[1:]; print(json.dumps({"customerRef":a[0],"message":a[1],"conversationId":(a[2] if len(a)>2 else None)}))' "$@")
  json POST /api/v1/company/chat "$body"
}
show_turn() {  # show_turn "Who" TURN_JSON
  echo "$2" | pj "'    agent -> $1: ' + d['answer'].replace(chr(10),' ')[:220] + ('   [FROM CACHE]' if d['fromCache'] else '') + ('   [retrieved from: ' + ', '.join(d['retrievedFromCustomers']) + ']' if d['retrievedFromCustomers'] else '')"
}

step "1/9 Checking your tools";               check_tools
step "2/9 Checking Ollama and the models";     check_ollama
step "3/9 Fresh start: Postgres, OpenBao, Qdrant"; fresh_start; start_services
step "4/9 Running the unit tests";             run_tests
step "5/9 Building and starting the app";      start_app

step "6/9 Three customers talk to the AI support agent (real LLM, takes a minute or two)"
P="cust-priya-$RUN"; R="cust-rahul-$RUN"; A="cust-anjali-$RUN"
echo "  Priya: Hi, I'm Priya Sharma. My blue kurta arrived in the wrong size..."
T1=$(say "$P" "Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210, preferably in the evening. I live at 12 MG Road, Indore.")
echo "$T1" | pj "d['answer']" >/dev/null 2>&1 || { echo "  got: $T1"; tail -30 logs/app.log; bad "The support agent did not answer"; }
show_turn Priya "$T1"
P_CONV=$(echo "$T1" | pj "d['conversationId']")

echo "  Rahul: Hello, this is Rahul Verma from Pune. My refund hasn't arrived..."
T2=$(say "$R" "Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet. You can email me at rahul.v@example.com.")
show_turn Rahul "$T2"

echo "  Anjali: Hi, my kurta also came in the wrong size..."
T3=$(say "$A" "Hi, my kurta also came in the wrong size. What should I do?")
show_turn Anjali "$T3"
expect "Anjali's prompt included Priya's past message (RAG retrieval)" "$P" "$(echo "$T3" | pj "d['retrievedFromCustomers']")"
A_REPLY1=$(echo "$T3" | pj "d['replyMessageId']")

echo "  Priya: What is your return policy?"
T4=$(say "$P" "What is your return policy?" "$P_CONV")
show_turn Priya "$T4"
same "Priya's question was answered by the LLM (cache miss)" False "$(echo "$T4" | pj "d['fromCache']")"

echo "  Anjali: what is your return policy"
T5=$(say "$A" "what is your return policy")
show_turn Anjali "$T5"
same "Anjali got Priya's cached answer" True "$(echo "$T5" | pj "d['fromCache']")"
A_REPLY2=$(echo "$T5" | pj "d['replyMessageId']")

echo "  Ops team: generate today's support summary"
SUM=$(json POST /api/v1/company/summaries)
echo "$SUM" | pj "d['content']" | sed 's/^/    /' | head -12
same "Summary covers all three customers" 3 "$(echo "$SUM" | pj "d['customersIncluded']")"
SUM_ID=$(echo "$SUM" | pj "d['summaryId']")

step "7/9 Where did Priya's data go?"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
LIN=$(json GET "/api/v1/subjects/$PID/lineage")
echo "$LIN" | pj "'\n'.join('    %-24s %d copy(ies)' % (k, len(v)) for k, v in d['copiesByStore'].items())"
echo "    TOTAL                    $(echo "$LIN" | pj "d['totalCopies']") copies"
STORES=$(echo "$LIN" | pj "' '.join(d['copiesByStore'].keys())")
for s in chat.transcripts qdrant.support_chunks logs.llm_traces cache.answers agent.summaries; do
  expect "Priya has copies in $s" "$s" "$STORES"
done
case "$STORES" in *agent.memory*) ok "Priya has copies in agent.memory (the LLM extracted facts about her)" ;;
  *) echo "  WARN  the LLM extracted no memory facts for Priya this time (small models sometimes return none)" ;; esac
expect "Anjali's first reply carries Priya's passport" "$P" "$(json GET "/api/v1/copies?store=chat.transcripts&locator=msg:$A_REPLY1")"
expect "Anjali's cached reply carries Priya's passport" "$P" "$(json GET "/api/v1/copies?store=chat.transcripts&locator=msg:$A_REPLY2")"
expect "The daily summary carries Priya's passport" "$P" "$(json GET "/api/v1/copies?store=agent.summaries&locator=summary:$SUM_ID")"

echo "  Company state: $(json GET /api/v1/company/state)"
HITS=$(grep -c "MG Road" data/traces/llm-traces.jsonl 2>/dev/null); HITS=${HITS:-0}
[ "$HITS" -gt 0 ] && ok "Priya's address appears in $HITS LLM trace line(s), in plain text" || bad "Expected Priya's address in the trace log"
QD=$(curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
  -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10,"with_payload":true}' "$P")")
echo "$QD" | pj "'\n'.join('    qdrant point: ' + p['payload']['text'][:90] for p in d['result']['points'])"
expect "Qdrant holds Priya's words" "MG Road" "$QD"
echo "  Memory facts the agent saved about Priya:"
docker compose exec -T postgres psql -U forgetops -d forgetops -t -c "select '    - ' || fact from company_agent_memory where customer_ref='$P';"
curl -s "$APP/api/v1/subjects/$PID/lineage.mmd" > logs/priya-lineage-day03.mmd
ok "Lineage map saved to logs/priya-lineage-day03.mmd"

step "8/9 Crypto-shred Priya: does it help with AI data?"
SHRED=$(json POST "/api/v1/subjects/$PID/shred"); echo "  $SHRED"
same "Copies a key could reach (she has no encrypted fields here)" 0 "$(echo "$SHRED" | pj "d['copiesNeutralized']")"
LIVE=$(echo "$SHRED" | pj "d['copiesStillLive']")
[ "$LIVE" -ge 10 ] && ok "Copies STILL readable after shredding: $LIVE" || bad "Expected at least 10 live copies, got $LIVE"
expect "Qdrant still returns Priya's words after shredding" "MG Road" "$(curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10,"with_payload":true}' "$P")")"
echo "  This is the gap Days 4-6 close: purge vectors, delete memory, redact traces, regenerate summaries."

step "9/9 Saving the commit"
stop_app
commit "Day 3: realistic AI support company (RAG, memory, cache, traces, summary) with automatic passports"
finish
