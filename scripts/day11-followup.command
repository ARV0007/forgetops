#!/bin/bash
# ForgetOps Day 11 follow-up: two things the Day 11 run on the Mac showed.
#  1. "Not in the rulebook" must be Counsel's own sentence. The model had added "...the capital of France is
#     Paris", which no check had looked at.
#  2. Ollama counts the whole prompt whether or not it came from the cache, so "fewer tokens" was the wrong
#     signal. ForgetOps now reads prompt_eval_cached_count (how many came from the cache) when Ollama sends it.
# Also runs MCP Inspector against ForgetOps if Node is installed (brew install node).
# Double-click me in Finder.
NAME=day11-followup
source "$(dirname "$0")/_common.sh"

INSPECTOR_ORIGIN="http://localhost:6274"
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
ask_as_legal() {   # ask_as_legal QUESTION [SUBJECT_ID] -> Counsel's advice (JSON)
  as legal-asha POST /api/v1/counsel/ask "$(python3 -c 'import json,sys; d={"question":sys.argv[1]}; d.update({"subjectId":sys.argv[2]} if len(sys.argv)>2 and sys.argv[2] else {}); print(json.dumps(d))' "$@")"; }
show() {   # show LABEL ADVICE
  echo "$2" | pj "'    $1 ' + d['status'] + ' ' + str(d['citations']) + '\n       ' + d['answer'][:160] + ('\n       problems: ' + str(d['problems']) if d['problems'] else '') + '\n       prompt ' + str(d['promptTokens']) + ' tokens, ' + (str(d['promptTokensCached']) if d['promptTokensCached'] >= 0 else '(not reported)') + ' from the cache, ' + str(d['promptMillis']) + ' ms on the rest'"
}
cache_check() {   # same check as day11-verify
  local total cached ms1 ms2 t1
  total=$(echo "$2" | pjs "d['promptTokens']"); cached=$(echo "$2" | pjs "d['promptTokensCached']")
  ms1=$(echo "$1" | pjs "d['promptMillis']"); ms2=$(echo "$2" | pjs "d['promptMillis']"); t1=$(echo "$1" | pjs "d['promptTokens']")
  if [ -n "$cached" ] && [ "$cached" -ge 0 ] 2>/dev/null; then
    if [ "$cached" -ge 1000 ]; then ok "The model's cache kept the rulebook: $cached of $total prompt tokens came from it"
    else echo "  NOTE: only $cached of $total prompt tokens came from the cache (was the model reloaded in between?)"; fi
  else
    echo "  NOTE: this Ollama doesn't report cached tokens (prompt_eval_cached_count); upgrading Ollama adds it."
    echo "        Prompt time: first question $ms1 ms for $t1 tokens, later one $ms2 ms for $total tokens."
    echo "        Faster later is consistent with the cache, but the first call also warms the model up."
  fi
}

step "1/8 Checking your tools";             check_tools
step "2/8 Checking Ollama and the models";  check_ollama
step "3/8 Fresh start";                     fresh_start; start_services
step "4/8 Running the unit tests";          run_tests
step "5/8 Building and starting the app"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_MCP_ALLOWED_ORIGINS="$INSPECTOR_ORIGIN"

step "6/8 One person, added through the API"
P="cust-priya-$RUN"
PID=$(json POST /api/v1/subjects "$(printf '{"externalRef":"%s"}' "$P")" | pj "d['id']")
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
json POST /api/v1/company/invoices "$(printf '{"customerRef":"%s","orderRef":"ORD-7731","billingName":"Priya Sharma","amountPaise":129900}' "$P")" >/dev/null
ok "Priya is $PID"

step "7/8 Counsel: the cache, and 'not in the rulebook' in its own words"
A1=$(ask_as_legal "How long do we have to answer an erasure request?");  show Q1 "$A1"
A2=$(ask_as_legal "Why is her invoice still kept?" "$PID");             show Q2 "$A2"
A1B=$(ask_as_legal "How long do we have to answer an erasure request?"); show "Q1 again" "$A1B"
cache_check "$A1" "$A2"
same "Asking Q1 again gives the same status (temperature 0, seed 42)" "$(echo "$A1" | pjs "d['status']")" "$(echo "$A1B" | pjs "d['status']")"
A3=$(ask_as_legal "What is the capital of France?"); show Q3 "$A3"
case "$(echo "$A3" | pjs "d['status']")" in
  NOT_IN_RULEBOOK) ok "An off-topic question gets 'not covered'"
    same "...in Counsel's own words, nothing the model added" "The rulebook does not cover this question." "$(echo "$A3" | pjs "d['answer']")" ;;
  NEEDS_HUMAN) ok "An off-topic question went to a person" ;;
  *) echo "  NOTE: the model answered an off-topic question with citations; the Adversary (Day 12) tests this." ;;
esac

step "8/8 MCP Inspector asks \"where is Priya's data?\", then the logs, and commit"
if command -v npx >/dev/null 2>&1; then
  INSP=(npx -y @modelcontextprotocol/inspector --cli "$APP/mcp" --transport http --header "Authorization: Bearer $KEY_claude_agent")
  IF=$("${INSP[@]}" --method tools/call --tool-name find_person --tool-arg "query=$P" 2>logs/inspector.log)
  if [ -n "$(echo "$IF" | pjs "d['structuredContent']['found']")" ]; then
    same "Inspector: find_person" "$PID" "$(echo "$IF" | pjs "d['structuredContent']['people'][0]['subject_id']")"
    IW=$("${INSP[@]}" --method tools/call --tool-name where_is --tool-arg "subject_id=$PID" 2>>logs/inspector.log)
    echo "$IW" | pj "'\n'.join('    %-26s live %s %s' % (s['store'], s['live_copies'], sorted(s['purposes'])) for s in d['structuredContent']['stores'])"
    same "Inspector: where_is lists her record and her invoice" "True" \
      "$(echo "$IW" | pjs "set(['postgres.personal_record','billing.invoices']) <= set(s['store'] for s in d['structuredContent']['stores'])")"
    same "Inspector: no phone number in the answer" 0 "$(echo "$IW" | grep -c '98765')"
    grep "MCP initialize" logs/app.log | tail -1 | sed 's/^.*: MCP/    server log: MCP/'
  else
    tail -5 logs/inspector.log
    echo "  NOTE: MCP Inspector didn't run (download or Node problem, above). Day 11's curl checks covered the protocol."
  fi
else
  echo "  NOTE: Node isn't installed, so MCP Inspector can't run here (brew install node, then run me again)."
fi
same "The agent's key never appears in the log" 0 "$(grep -c -- "$KEY_claude_agent" logs/app.log)"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
stop_app
commit "Day 11 follow-up: 'not in the rulebook' is always Counsel's own sentence; cache measured by prompt_eval_cached_count"
finish
