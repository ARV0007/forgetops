#!/bin/bash
# ForgetOps Day 17 check: lineage events through Kafka. Double-click me in Finder.
#  1. The returns desk saves Priya's pick-up address and never calls ForgetOps. The news travels by Kafka.
#     A planted crash (FORGETOPS_CHAOS_RELAY_CRASH) sends it twice; it must count once.
#  2. Kafka is down and the app is killed with kill -9. Nothing may be lost.
#  3. A junk message must not block the ones behind it.
#  4. An erasure while a copy is still "in the post" must stop and wait, not finish without it.
#  5. A copy made after she was forgotten is recorded and marked as late.
NAME=day17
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
TOPIC=forgetops.lineage.v1
topic_dump() { docker compose exec -T redpanda rpk topic consume $TOPIC -X brokers=redpanda:9092 -o :end -f '%v\n' 2>/dev/null; }
topic_put()  { printf '%s\n' "$1" | docker compose exec -T redpanda rpk topic produce $TOPIC -X brokers=redpanda:9092 -k junk >/dev/null 2>&1; }
kafka_stop() { docker compose stop -t 5 redpanda >/dev/null 2>&1; }
kafka_start() { docker compose start redpanda >/dev/null 2>&1; wait_for_kafka; }
events() { as ops-admin GET /api/v1/lineage/events | pjs "d['$1']"; }
state() { status | pjs "d['state']"; }
known() { sql "select count(*) from data_passport where store='returns.requests' and status='LIVE' and subject_id='$PID'"; }
until_is() { for i in $(seq 1 40); do [ "$($2 $3)" = "$1" ] && break; sleep 1; done; $2 $3; }   # until_is 2 known
open_return() {
  local body; body=$(printf '{"customerRef":"%s","orderRef":"%s","reason":"%s","pickupAddress":"14 MG Road, Indore, call +91 98765 43210"}' "$P" "$1" "$2")
  as_code dukaan-express POST /api/v1/company/returns "$body"
}

step "1/12 Checking your tools";             check_tools
step "2/12 Checking Ollama and the models";  check_ollama
step "3/12 Fresh start";                     fresh_start; start_services
step "4/12 Running the unit tests";          run_tests
step "5/12 Building and starting the app, with the relay crash armed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_CHAOS_RELAY_CRASH=true FORGETOPS_ADVERSARY_TURNS=2

step "6/12 The returns desk saves a copy. ForgetOps hears about it through Kafka"
P="cust-priya-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:100]"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"full_name","value":"Priya Sharma","purpose":"account"}' >/dev/null
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
same "A return request is saved" 201 "$(open_return 7731 'Wrong size')"
same "ForgetOps knows the copy, though nobody called it" 1 "$(until_is 1 known)"
sleep 4
same "The relay died after sending, so Kafka got the message twice" 2 "$(topic_dump | grep -c COPY_CREATED)"
same "...but it counted once" 1 "$(events applied)"
topic_dump | head -1 | cut -c1-170 | sed 's/^/    in Kafka: /'
same "Nothing personal is in Kafka" 0 "$(topic_dump | grep -cE '98765|MG Road|Priya|Wrong size|cust-')"

step "7/12 Kafka is down, and then the app is killed too"
kafka_stop
same "The shop keeps working without Kafka" 201 "$(open_return 7732 'Colour not as shown')"
same "One announcement waits in the outbox" 1 "$(sql "select count(*) from company_outbox where sent_at is null")"
same "ForgetOps doesn't know this copy yet" 1 "$(known)"
kill -9 "$APP_PID"; wait "$APP_PID" 2>/dev/null; APP_PID=""
echo "    app killed with kill -9"
kafka_start
launch_app FORGETOPS_ADVERSARY_TURNS=2
same "After the restart the announcement arrives" 2 "$(until_is 2 known)"
same "Nothing is left in the outbox" 0 "$(until_is 0 events waitingToBeSent)"

step "8/12 Someone sends junk"
topic_put 'hello, call Priya on +91 98765 43210'
same "It is put aside" 1 "$(until_is 1 events deadLetters)"
same "...without its content" 0 "$(as ops-admin GET /api/v1/lineage/events/dead-letters | grep -c 98765)"
same "The queue moves on" 201 "$(open_return 7733 'Changed my mind')"
same "...and the next copy is known" 3 "$(until_is 3 known)"

step "9/12 An erasure while a copy is still in the post"
kafka_stop
same "A fourth return is saved, and can't be announced" 201 "$(open_return 7734 'Too late')"
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Customer asked to be forgotten"}' >/dev/null
for i in $(seq 1 40); do [ "$(state)" = AWAITING_APPROVAL ] && break; sleep 2; done
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (trying a few times: about a minute or two)"
same "The erasure stops before touching anything" BLOCKED "$(wait_state 'BLOCKED COMPLETED COMPLETED_WITH_GAPS')"
status | pj "'    ' + str(d['blockedReason'])"
same "All four return requests are still there" 4 "$(sql "select count(*) from company_return_request")"

step "10/12 Kafka is back, but one message is still unexplained"
kafka_start
as dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}' >/dev/null
sleep 2
same "The junk could have been about her, so it still doesn't go on" BLOCKED "$(wait_state 'BLOCKED COMPLETED COMPLETED_WITH_GAPS')"
expect "It says why" "may be about her" "$(status)"
DL=$(as ops-admin GET /api/v1/lineage/events/dead-letters | pjs "d[0]['id']")
same "Ravi can't wave it through" 403 "$(as_code agent-ravi POST "/api/v1/lineage/events/dead-letters/$DL/resolve")"
same "The admin looked at it and says so" 204 "$(as_code ops-admin POST "/api/v1/lineage/events/dead-letters/$DL/resolve")"
as dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}' >/dev/null
echo "    (erasing, then attacking: a few minutes of model calls)"
sleep 2
same "Now it finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
same "All four are gone, the late one too" 0 "$(sql "select count(*) from company_return_request")"
sleep 1
status | pj "'    ' + [s['detail'] for s in d['steps'] if s['step']=='DELETE_RETURNS'][-1] + '\n    Forget Score: %d %s' % (d['forgetScore']['score'], d['forgetScore']['grade'])"

step "11/12 A copy made after she was forgotten"
same "The returns desk saves another request for her" 201 "$(open_return 7735 'I am back')"
same "ForgetOps records it" 1 "$(until_is 1 known)"
same "...and marks it as late" 1 "$(events late)"

step "12/12 Logs, and commit"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
expect "The late copy was logged loudly" "LATE COPY" "$(grep 'LATE COPY' logs/app.log)"
stop_app
commit "Day 17: lineage events through Kafka (outbox, inbox, dead letters); erasures wait for copies still in the post"
finish
