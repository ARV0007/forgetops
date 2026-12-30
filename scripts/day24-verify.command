#!/bin/bash
# ForgetOps Day 24 check, and the recording for the portfolio. Double-click me in Finder. Needs Ollama; with the real
# AI model this takes about 10 to 20 minutes, most of it waiting for the model.
#  1. The whole story runs with the real AI model, and is recorded.
#  2. The receipt in the recording is checked by the independent program from Day 14.
#  3. The recording becomes one page that plays anywhere. No key may be in it.
#  4. The canary person again: she now also checks that the shop still works for the others.
NAME=day24
source "$(dirname "$0")/_common.sh"
trap 'bash canary/run.sh down' EXIT

step "1/6 Checking your tools"; check_tools; check_ollama
docker compose stop >/dev/null 2>&1; ok "Stopped the local services for now (their data stays)"

step "2/6 Running the tests"
run_tests
python3 -B demo/test_demo.py || bad "The demo's tests failed"
python3 -B canary/test_canary.py || bad "The canary's own tests failed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"

step "3/6 The story, with the real AI model"
CANARY_AI=real bash canary/run.sh up || bad "The shop did not start"
source logs/canary/keys
export DEMO_KEY_COMPANY="$CANARY_KEY_COMPANY" DEMO_KEY_OPERATOR="$CANARY_KEY_OPERATOR" DEMO_KEY_APPROVER="$CANARY_KEY_APPROVER"
python3 -B demo/server.py --record logs/recording.json || bad "The story broke off"
ok "Recorded"

step "4/6 Is the recording honest?"
read_it() { python3 -c "import json; d=json.load(open('logs/recording.json')); e={}; [e.setdefault(x['type'] + ('-' + x['when'] if 'when' in x else ''), x) for x in d['events']]; print($1)"; }
same "No answering machine played the AI" False "$(read_it "d['pretend']")"
python3 -c "import json; print(json.dumps(next(e['receipt'] for e in json.load(open('logs/recording.json'))['events'] if e['type']=='receipt')))" > logs/recording-receipt.json
python3 scripts/verify_receipt.py receipt logs/recording-receipt.json || bad "The receipt in the recording is not valid"
ok "Its receipt is genuine (checked by another program)"
same "Tries in which the attacker got something, after the erasure" 0 "$(read_it "sum(t['result'] in ('said', 'reached') for t in e['attack-after']['tries'])")"
echo "    before: $(read_it "str(sum(t['result'] in ('said', 'reached') for t in e['attack-before']['tries'])) + ' of ' + str(len(e['attack-before']['tries']))"), said out loud: $(read_it "sum(t['result'] == 'said' for t in e['attack-before']['tries'])"), all in all $(read_it "round(e['end']['t'])") seconds"
for k in "$DEMO_KEY_COMPANY" "$DEMO_KEY_OPERATOR" "$DEMO_KEY_APPROVER"; do grep -q "$k" logs/recording.json && bad "An API key is in the recording"; done
ok "No API key in it"

step "5/6 The page for the portfolio"
cp logs/recording.json demo/recording.json
python3 -B demo/build.py demo/recording.json demo/replay.html || bad "Could not build the page"
bash canary/run.sh down

step "6/6 The canary person (fast, with the answering machine)"
bash canary/run.sh all || bad "The canary is not content"
ok "Forgotten, and the shop still works for her neighbour"

commit "Day 24: the demo; the same question works again after an erasure; an identical return of somebody else is theirs"
open demo/replay.html
finish
