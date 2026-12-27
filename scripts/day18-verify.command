#!/bin/bash
# ForgetOps Day 18 check: one erasure, one timeline, nothing personal in it. Double-click me in Finder.
#  1. A colleague is debugging and writes every prompt into the traces (FORGETOPS_CHAOS_CHATTY_TRACES),
#     until the app crashes. Priya's name, phone number and address are in those prompts. None of it may reach Jaeger.
#  2. The whole erasure is ONE trace: request, plan, the wait for approval, every step, every AI call.
#  3. The app is killed with kill -9 in the middle. The rest of the work lands in the same trace.
#  4. YOUR TURN: look at it in your browser.
#  5. With Jaeger down, erasing works exactly the same.
NAME=day18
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
  echo "$1" | pj "'\n'.join('      %-22s message %s: hers %.4f | closest twin %.4f | twins on average %.4f | p %.3f -> %s' % (m['store'], m['messageNo'], m['score'], m['bestTwin'], m['meanTwin'], m['pValue'], m['verdict']) for m in d['membership'])"
}
JAEGER="${JAEGER:-http://localhost:8236}"
state() { status | pjs "d['state']"; }
# Jaeger's own API (the one its web page uses)
trace_of() { curl -s "$JAEGER/api/traces/$1"; }
names() { pjs "'\n'.join(sorted(s['operationName'] for s in d['data'][0]['spans']))"; }
your_turn() {
  if [ -r /dev/tty ]; then
    printf '\n  >>> Press Enter when you are done (I go on by myself after 10 minutes) '
    read -r -t 600 _ < /dev/tty 2>/dev/null; echo
  fi
}
jaeger_stop() { docker compose stop -t 5 jaeger >/dev/null 2>&1; }

step "1/11 Checking your tools";             check_tools
step "2/11 Checking Ollama and the models";  check_ollama
step "3/11 Fresh start";                     fresh_start; start_services
step "4/11 Running the unit tests";          run_tests
step "5/11 Building and starting the app: chatty traces on, and a crash after DROP_CACHE"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_CHAOS_CHATTY_TRACES=true FORGETOPS_CRASH_AFTER_STEP=DROP_CACHE FORGETOPS_ADVERSARY_TURNS=1
same "The chatty colleague is armed (and logged loudly)" 1 "$(grep -c 'every prompt is written into its trace' logs/app.log)"

step "6/11 Priya writes, and asks to be forgotten"
P="cust-priya-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:100]"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"full_name","value":"Priya Sharma","purpose":"account"}' >/dev/null
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Customer asked to be forgotten"}' >/dev/null
for i in $(seq 1 40); do [ "$(state)" = AWAITING_APPROVAL ] && break; sleep 2; done
TRACE=$(status | pjs "d['traceparent'].split('-')[1]")
expect "The erasure knows its trace" "32" "${#TRACE}"
echo "    trace $TRACE; Meera takes 5 seconds to decide"
sleep 5
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null

step "7/11 The app dies in the middle, and another one carries on"
for i in $(seq 1 120); do alive "$APP_PID" || break; sleep 1; done
alive "$APP_PID" && bad "The app should have crashed after DROP_CACHE"
wait "$APP_PID" 2>/dev/null; APP_PID=""
echo "    crashed right after DROP_CACHE; starting a new one, without the chatty colleague"
SECOND=$(python3 -c 'import time; print(int(time.time() * 1000000))')
launch_app FORGETOPS_ADVERSARY_TURNS=1
echo "    (the rest of the erasure, then the attack: a few minutes of model calls)"
END=$(wait_state 'COMPLETED COMPLETED_WITH_GAPS BLOCKED')
if [ "$END" = BLOCKED ]; then
  echo "  NOTE: the Adversary found something: $(status | pjs "d['blockedReason']")"
  as dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}' >/dev/null
  END=$(wait_state 'COMPLETED COMPLETED_WITH_GAPS BLOCKED')
fi
same "The erasure finishes" COMPLETED "$END"
sleep 4      # the last batch of spans is on its way

step "8/11 The timeline"
trace_of "$TRACE" > logs/day18-trace.json
names < logs/day18-trace.json | sort | uniq -c | sort -rn | sed 's/^/    /'
N=$(names < logs/day18-trace.json)
for want in "POST /api/v1/subjects/{id}/erasure" plan "agent cartographer" "wait for approval" "step CATCH_UP_EVENTS" \
            "step DROP_CACHE" "step SHRED_KEY" attack "agent adversary" "ask support-agent" chat embeddings verify score notarize; do
  expect "On the timeline: $want" "$want" "$N"
done
same "The wait for Meera is there, at least 5 seconds long" True "$(pjs "[s['duration'] for s in d['data'][0]['spans'] if s['operationName']=='wait for approval'][0] >= 5000000" < logs/day18-trace.json)"
same "One trace before and after the crash" "True True" "$(pjs "str(any(s['operationName']=='step CATCH_UP_EVENTS' for s in d['data'][0]['spans'])) + ' ' + str(any(s['operationName']=='step SHRED_KEY' for s in d['data'][0]['spans']))" < logs/day18-trace.json)"
# (what the first app did in its last second died with it, so only the second app's bars are checked)
same "Every bar of the second app hangs on another one" 0 "$(pjs "sum(1 for s in d['data'][0]['spans'] if s['startTime'] > $SECOND and (not s['references'] or s['references'][0]['spanID'] not in set(x['spanID'] for x in d['data'][0]['spans'])))" < logs/day18-trace.json)"
same "The log lines carry the trace id" True "$(grep -q "\[$TRACE\]" logs/app.log && echo True || echo False)"

step "9/11 The privacy check: every trace in Jaeger, not just this one"
curl -s "$JAEGER/api/traces?service=forgetops&limit=1000&lookback=1h" > logs/day18-all.json
same "There are traces to look at" True "$(pjs "len(d['data']) > 3" < logs/day18-all.json)"
same "Her name, number, address or order anywhere" 0 "$(sed -E 's/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}//g; s/"[0-9a-f]{16}"//g; s/"[0-9a-f]{32}"//g; s/"(startTime|duration|timestamp|intValue|value)": ?[0-9]+//g' logs/day18-all.json | grep -ciE 'Priya|Sharma|98765|43210|MG Road|Indore|kurta|7731|cust-')"
same "The prompt field never got out" 0 "$(grep -c 'debug.prompt' logs/day18-all.json)"
same "Some span lost its name, because the prompt was in it" True "$(grep -q 'name removed' logs/day18-all.json && echo True || echo False)"
expect "The app says that something was dropped" "not on the list" "$(grep 'not on the list' logs/app.log | head -1)"

step "10/11 YOUR TURN: look at it"
echo "    Your browser opens the erasure's trace. Each bar is one piece of work."
echo "    - The long gap at the start is Meera deciding ('wait for approval')."
echo "    - Click 'attack' to unfold it: every question to the shop's AI is a bar, with the model call inside."
echo "    - Click any bar and open its Tags: numbers and step names, no names of people."
if command -v open >/dev/null; then open "$JAEGER/trace/$TRACE"; fi
your_turn

step "11/11 Jaeger is down: nobody notices"
jaeger_stop
R="cust-rahul-$RUN"
say "$R" "$RAHUL_MSG" >/dev/null
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Forget me","kind":"WITHDRAW_PURPOSES","purposes":["marketing"]}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
same "Rahul's request finishes without Jaeger" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
stop_app
commit "Day 18: OpenTelemetry (one trace per erasure across approval and crashes; allowlist PrivacyGuard in front of the exporter)"
finish
