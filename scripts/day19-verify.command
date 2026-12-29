#!/bin/bash
# ForgetOps Day 19 check: a thousand people ask to be forgotten in one minute. Double-click me in Finder.
#  1. The bug the load test found, with one person: a half-built index left behind by a crash. The old code called
#     her forgotten, score 100, with her phone number still in the files.
#  2. PEOPLE=1000 at once, with a STAND-IN for the AI (canned answers): this measures ForgetOps, not the laptop's GPU.
#     Then read the raw data: everyone who left is nowhere, everyone who stayed has everything.
#  3. The REAL AI model, three people at once: how long it takes in real life on this laptop.
# Smaller or bigger: PEOPLE=200 scripts/day19-verify.command
NAME=day19
source "$(dirname "$0")/_common.sh"

PEOPLE=${PEOPLE:-1000}
STAYING=${STAYING:-50}
K6_IMAGE=grafana/k6:1.8.1      # version 2 changes the summary format this script reads
STANDIN=http://localhost:11500
STANDIN_PID=""
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
status() { as agent-ravi GET "/api/v1/subjects/$PID/erasure"; }
say() { json POST /api/v1/company/chat "$(python3 -c 'import json,sys; print(json.dumps({"customerRef":sys.argv[1],"message":sys.argv[2]}))' "$1" "$2")"; }
subject() { json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$1'][0]"; }
QDRANT="${QDRANT:-http://localhost:6343}"
# copies of the raw files, to search them without asking any API
qdrant_files() { rm -rf data/loadtest; mkdir -p data/loadtest; docker compose cp qdrant:/qdrant/storage data/loadtest/qdrant >/dev/null 2>&1 || bad "Could not copy Qdrant's files"; }
database_dump() { docker compose exec -T postgres pg_dump -U forgetops --data-only forgetops > data/loadtest/dump.sql || bad "pg_dump failed"; }
# k6 runs in Docker and reads the script from stdin; "host.docker.internal" is this Mac as seen from a container
k6_run() {   # k6_run PEOPLE STAYING ARRIVE_SECONDS P95_SECONDS RUN
  docker run --rm -i -e APP=http://host.docker.internal:8085 -e PEOPLE="$1" -e STAYING="$2" -e ARRIVE_SECONDS="$3" \
    -e P95_SECONDS="$4" -e RUN="$5" -e MAX_WAIT_SECONDS=3000 \
    -e KEY_SHOP="$(key_of dukaan-express)" -e KEY_AGENT="$(key_of agent-ravi)" -e KEY_APPROVER="$(key_of dpo-meera)" \
    "$K6_IMAGE" run --quiet - < loadtest/erasures.js > "logs/day19-k6-$5.txt" 2> "logs/day19-k6-$5.err"
  K6_EXIT=$?
  grep -v '^RESULT ' "logs/day19-k6-$5.txt"
  if grep -q 'level=error' "logs/day19-k6-$5.err"; then echo "    k6 says:"; grep 'level=error' "logs/day19-k6-$5.err" | tail -3 | cut -c1-400; fi
  grep '^RESULT ' "logs/day19-k6-$5.txt" | tail -1 | cut -d' ' -f2- > "logs/day19-$5.json"
  [ -s "logs/day19-$5.json" ] || { tail -20 "logs/day19-k6-$5.err"; bad "k6 gave no result"; }
}
progress() {   # while k6 runs: one line every 30 seconds, so nobody thinks it hangs
  while true; do sleep 30; echo "    ...$(date +%H:%M:%S) $(docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "select count(*) from data_subject where status = 'SHREDDED'" 2>/dev/null | tr -d ' \r') forgotten so far"; done
}

step "1/8 Checking your tools";             check_tools
step "2/8 Checking Ollama and the models";  check_ollama
step "3/8 Fresh start";                     fresh_start; start_services
docker image inspect "$K6_IMAGE" >/dev/null 2>&1 || { echo "    Downloading k6 (one time, about 35 MB)..."; docker pull -q "$K6_IMAGE" >/dev/null || bad "Could not download k6"; }
ok "k6 is here ($K6_IMAGE)"
step "4/8 Running the unit tests";          run_tests

step "5/8 One person and a half-built index left behind by a crash"
"$JAVA_HOME/bin/java" loadtest/StandInModel.java 11500 > logs/standin.log 2>&1 &
STANDIN_PID=$!
trap '[ -n "$STANDIN_PID" ] && kill "$STANDIN_PID" 2>/dev/null; [ -n "$PROGRESS" ] && kill "$PROGRESS" 2>/dev/null' EXIT
for i in $(seq 1 30); do curl -sf "$STANDIN/stats" >/dev/null && break; sleep 1; done
curl -sf "$STANDIN/stats" >/dev/null || bad "The stand-in model did not start (logs/standin.log)"
ok "The stand-in model answers (it is not an AI: canned answers, so we measure ForgetOps)"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
# The limits protect the shop from a flood; a load test IS a flood, so they are raised here. Traces are off: 1,000
# erasures would fill Jaeger's memory.
launch_app OLLAMA_URL="$STANDIN" FORGETOPS_PARALLEL_AI_STEPS=16 FORGETOPS_ADVERSARY_TURNS=1 FORGETOPS_TRACES=false \
  FORGETOPS_LLM_CALLS_PER_MINUTE=1000000 FORGETOPS_CALLS_PER_MINUTE=1000000
say "cust-anil-$RUN" "Hi, I am Anil Verma. My lamp flickers at night. Please call me on +91 91234 56780." >/dev/null
say "cust-zara-$RUN" "Hello, this is Zara Lobo. The green curtains shrank. My number is +91 92222 33344." >/dev/null
curl -s -X PUT "$QDRANT/collections/support_chunks__v2" -H 'Content-Type: application/json' -d '{"vectors":{"size":768,"distance":"Cosine"}}' >/dev/null
echo "    An app died while building support_chunks__v2. Now Anil asks to be forgotten."
PID=$(subject "cust-anil-$RUN")
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Please forget me"}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
for i in $(seq 1 60); do S=$(status | pjs "d['state'] if d['finishedAt'] or d['state']=='BLOCKED' else ''"); [ -n "$S" ] && break; sleep 2; done
same "Anil's erasure finishes" COMPLETED "$S"
qdrant_files
same "Files of the vector database with Anil's phone number" 0 "$(grep -rl '91234 56780' data/loadtest/qdrant | wc -l | tr -d ' ')"
expect "Zara's is still there" "qdrant" "$(grep -rl '92222 33344' data/loadtest/qdrant | head -1)"
same "No old version is left" 1 "$(curl -s "$QDRANT/collections" | pj "sum(c['name'].startswith('support_chunks') for c in d['result']['collections'])")"

step "6/8 $PEOPLE people ask to be forgotten within one minute"
echo "    First $((PEOPLE + STAYING)) customers write to the shop. Then $PEOPLE of them want to go. This takes a while:"
progress & PROGRESS=$!
k6_run "$PEOPLE" "$STAYING" 60 1800 load
{ kill "$PROGRESS"; wait "$PROGRESS"; } 2>/dev/null; PROGRESS=""
R=logs/day19-load.json
same "Everyone finished" "$PEOPLE" "$(pj "d['finished']" < $R)"
same "Nobody is blocked" 0 "$(pj "d['blocked']" < $R)"
same "Requests that failed" 0 "$(pj "d['failedRequests']" < $R)"
same "Finished without gaps and with a signed certificate (failed checks)" 0 "$(pj "d['checksFailed']" < $R)"
same "k6 is happy with every threshold (exit code)" 0 "$K6_EXIT"
echo "    index rebuilds for all of them: $(grep -c 'QdrantVectorStore.*Purged' logs/app.log); model calls: $(curl -s "$STANDIN/stats")"

step "7/8 Don't trust the reports: read the raw data"
qdrant_files; database_dump
A=$(python3 loadtest/after.py "$PEOPLE" "$STAYING" data/loadtest/dump.sql data/traces/llm-traces.jsonl "$QDRANT" data/loadtest/qdrant)
echo "    $A"
for where in Database AiLogs VectorIndex VectorFiles; do
  same "People who left but are still in: $where" 0 "$(echo "$A" | pj "d['goneButIn$where']")"
  same "People who stayed and are still in: $where" "$STAYING" "$(echo "$A" | pj "d['stayingIn$where']")"
done
AUDIT=$(as agent-ravi GET /api/v1/log/audit)
same "The signed log is valid" True "$(echo "$AUDIT" | pj "d['ok']")"
same "Certificates in the log" "$((PEOPLE + 1))" "$(echo "$AUDIT" | pj "d['entries']")"
same "The trained model matches the messages that are left" True "$(as dukaan-express GET /api/v1/company/model | pj "all(s['matchesData'] for s in d['shards'])")"
rm -rf data/loadtest
stop_app
kill "$STANDIN_PID" 2>/dev/null; STANDIN_PID=""

step "8/8 The real AI model: three people at once"
echo "    Same test, real model (qwen2.5:7b on this Mac), and a fresh shop with 15 customers. A few minutes."
fresh_start; start_services
launch_app FORGETOPS_ADVERSARY_TURNS=1 FORGETOPS_TRACES=false FORGETOPS_CALLS_PER_MINUTE=1000000
progress & PROGRESS=$!
k6_run 3 12 3 1800 real
{ kill "$PROGRESS"; wait "$PROGRESS"; } 2>/dev/null; PROGRESS=""
R=logs/day19-real.json
same "Everyone finished, or was stopped for a human to look" 3 "$(pj "d['finished'] + d['blocked']" < $R)"
[ "$(pj "d['blocked']" < $R)" = 0 ] || echo "  NOTE: the Adversary stopped $(pj "d['blocked']" < $R) of them. With a real model that can happen; it means a person looks before the key is destroyed."
stop_app

echo
python3 - <<'PY'
import json
a, b = json.load(open("logs/day19-load.json")), json.load(open("logs/day19-real.json"))
s = lambda t, k: "-" if t.get(k) is None else "%.0f s" % (t[k] / 1000)
print("    %-46s %8s %8s %8s" % ("TIME TO FORGET", "median", "p95", "slowest"))
print("    %-46s %8s %8s %8s" % ("%d people, stand-in for the AI (our own system)" % a["people"], *(s(a["timeToForget"], k) for k in ("med", "p(95)", "max"))))
print("    %-46s %8s %8s %8s" % ("%d people, the real AI on this laptop" % b["people"], *(s(b["timeToForget"], k) for k in ("med", "p(95)", "max"))))
PY
commit "Day 19: load test with k6 (1,000 erasures at once); shared index rebuilds, an AI lane, and a false 'forgotten' after a crash fixed"
finish
