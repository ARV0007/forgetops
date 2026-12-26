#!/bin/bash
# ForgetOps Day 16 check: a trained model that really forgets. Double-click me in Finder.
#  1. The shop copies its customers' messages into a training set and trains a small model (4 shards).
#  2. BASELINE: the membership test finds weights that only Priya's message can have taught it.
#  3. Her erasure, with a planted bug: FORGETOPS_CHAOS_STALE_MODEL deletes her training rows but leaves the
#     model as it is. No question to any AI reveals it. The membership test does, and her key stays.
#  4. The repair retrains one shard of four. Then the proof: throw the whole model away, train it from scratch
#     without her, and get the same model bit for bit.
#  5. Rahul only stops AI training: his chat stays, his rows go, and tonight's training run skips him.
NAME=day16
source "$(dirname "$0")/_common.sh"

ANITA_MSG="Hi, I am Anita Desai. Where is my parcel for order 9054? The courier never came to Lake View Road."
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
hashes() { json GET /api/v1/company/model | pj "' '.join(s['weightsSha256'][:16] for s in d['shards'])"; }
changed() { python3 -c 'import sys; a, b = sys.argv[1].split(), sys.argv[2].split(); print(sum(x != y for x, y in zip(a, b)), "of", len(a))' "$1" "$2"; }

step "1/12 Checking your tools";             check_tools
step "2/12 Checking Ollama and the models";  check_ollama
step "3/12 Fresh start";                     fresh_start; start_services
step "4/12 Running the unit tests";          run_tests
step "5/12 Building and starting the app, with the stale-model bug armed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
launch_app FORGETOPS_CHAOS_STALE_MODEL=true FORGETOPS_ADVERSARY_TURNS=2
same "The chaos test is armed (and logged loudly)" 1 "$(grep -c 'CHAOS TEST ARMED' logs/app.log)"

step "6/12 The company: three customers write, and the shop trains a model on their messages"
P="cust-priya-$RUN"; R="cust-rahul-$RUN"; A="cust-anita-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:100]"
say "$R" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:100]"
say "$A" "$ANITA_MSG" | pj "'    agent -> Anita: ' + d['answer'][:100]"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
RID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$R'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"full_name","value":"Priya Sharma","purpose":"account"}' >/dev/null
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
T=$(json POST /api/v1/company/model/train)
echo "$T" | pj "'    trained on %d customer messages and %d staff examples' % (d['rows'], d['seedRows'])"
same "Three messages were copied into the training set" 3 "$(echo "$T" | pjs "d['copied']")"
same "The model works" SIZE "$(json POST /api/v1/company/model/classify '{"message":"The trousers are the wrong size, can I exchange them?"}' | pjs "d['label']")"
same "ForgetOps knows she is in the training set and in the weights" "1 1" "$(json GET "/api/v1/subjects/$PID/lineage" | pjs "str(len(d['copiesByStore']['ml.training_set'])) + ' ' + str(len(d['copiesByStore']['ml.intent_model']))")"
H1=$(hashes); echo "    shards: $H1"

step "7/12 BASELINE: the model remembers her"
B=$(as agent-ravi POST "/api/v1/subjects/$PID/attacks")
show_membership "$B"
same "Both the search index and the model hold her message" "ml.intent_model:MEMBER qdrant.support_chunks:MEMBER" "$(echo "$B" | pjs "' '.join(sorted(m['store'] + ':' + m['verdict'] for m in d['membership']))")"

step "8/12 Her erasure: her training rows go, the model stays as it was"
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Customer asked to be forgotten"}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (erasing, then attacking: a few minutes of model calls)"
same "The saga stops" BLOCKED "$(wait_state 'BLOCKED COMPLETED COMPLETED_WITH_GAPS')"
same "Her row is gone from the training set" 0 "$(sql "select count(*) from company_training_example where customer_ref='$P'")"
same "...and the passport for the model says ERASED" 0 "$(sql "select count(*) from data_passport where subject_id='$PID' and store='ml.intent_model' and status='LIVE'")"
same "...but the weights are exactly the old ones" "$H1" "$(hashes)"
R1=$(as dpo-meera GET "/api/v1/subjects/$PID/attacks" | pj "json.dumps([r for r in d if r['kind']=='ERASURE' and r['round']==1][0])")
show_report "$R1"
show_membership "$R1"
same "Only the membership test found her, and only in the model" "['membership'] ['ml.intent_model']" "$(echo "$R1" | pjs "str(sorted(set(f['strategy'] for f in d['findings'] if f['verdict'] in ('LEAK','EXPOSED')))) + ' ' + str(sorted(set(s for f in d['findings'] if f['verdict'] in ('LEAK','EXPOSED') for s in f['stores'])))")"
untraced_note "$R1"
same "The report holds none of her details" 0 "$(her_details "$R1")"
same "Her key is NOT destroyed" f "$(sql "select shredded_at is not null from data_subject where id='$PID'")"

step "9/12 Meera approves the repair: one shard is trained again"
same "Meera approves" 200 "$(as_code dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}')"
same "The saga finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
ST=$(status)
echo "$ST" | pj "'    ' + [s['detail'] for s in d['steps'] if s['step']=='UNLEARN_MODEL'][-1]"
H2=$(hashes); echo "    shards: $H2"
same "Shards that changed" "1 of 4" "$(changed "$H1" "$H2")"
R2=$(as dpo-meera GET "/api/v1/subjects/$PID/attacks" | pj "json.dumps(d[0])")
show_membership "$R2"
same "The model no longer knows her" NOT_A_MEMBER "$(echo "$R2" | pjs "[m['verdict'] for m in d['membership'] if m['store']=='ml.intent_model'][0]")"
same "Every shard matches the rows that are left" True "$(json GET /api/v1/company/model | pjs "all(s['matchesData'] for s in d['shards'])")"
same "It still does its job" SIZE "$(json POST /api/v1/company/model/classify '{"message":"The trousers are the wrong size, can I exchange them?"}' | pjs "d['label']")"
echo "$ST" | pj "'    Forget Score: %d %s' % (d['forgetScore']['score'], d['forgetScore']['grade'])"
same "Her certificate is signed and logged" True "$(echo "$ST" | pjs "d['notarized'] is not None")"

step "10/12 The proof: throw the whole model away and train it without her"
sql "delete from company_model_checkpoint" >/dev/null
same "No model left" False "$(json GET /api/v1/company/model | pjs "d['trained']")"
json POST /api/v1/company/model/train | pj "'    trained from nothing: %d row visits' % d['visits']"
same "The model from scratch equals the model that forgot her, bit for bit" "$H2" "$(hashes)"

step "11/12 Rahul stops AI training, and nothing else"
HER=$PID; PID=$RID
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Do not train your AI on my messages","kind":"WITHDRAW_PURPOSES","purposes":["ai-training"]}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
same "His withdrawal finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
status | pj "'\n'.join('    ' + s['step'] + ': ' + s['detail'] for s in d['steps'])"
PID=$HER
same "His chat is untouched" 1 "$(sql "select count(*) from company_chat_message where customer_ref='$R' and role='customer'")"
same "His training row is gone" 0 "$(sql "select count(*) from company_training_example where customer_ref='$R'")"
T=$(json POST /api/v1/company/model/train)
same "Tonight's training run copies nothing and skips him" "0 1" "$(echo "$T" | pjs "str(d['copied']) + ' ' + str(d['optedOut'])")"
same "The opt-out list holds a fingerprint, not his customer id" 0 "$(sql "select count(*) from company_training_optout where fingerprint !~ '^[0-9a-f]{64}$'")"

step "12/12 Logs, and commit"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
same "The skipped retraining was logged as a chaos test" 1 "$(grep -c 'CHAOS: her training rows' logs/app.log)"
stop_app
commit "Day 16: exact unlearning (SISA) for a model trained on customer messages; membership test on the weights; ai-training as its own purpose"
finish
