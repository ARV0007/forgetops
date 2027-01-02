#!/bin/bash
# The benchmark: a normal delete, a careful delete and ForgetOps, in the same shop, attacked the same way.
# Double-click me in Finder, best in the evening, with the charger in: an hour or more for each of the three AI models.
#   scripts/benchmark.command              3 customers in each group
#   scripts/benchmark.command 2            fewer customers, faster
#   scripts/benchmark.command 3 --again    measure everything again, also what is already there
# Stopped in the middle? Run it again: finished models are kept, only the rest is measured.
NAME=benchmark
source "$(dirname "$0")/_common.sh"
trap 'echo "Cleaning up..."; bash canary/run.sh down' EXIT
PEOPLE=${1:-3}; case "$PEOPLE" in ''|*[!0-9]*|0) bad "How many customers in each group? For example: scripts/benchmark.command 3" ;; esac
AGAIN=${2:-}
MODELS="qwen2.5:7b-instruct llama3.1:8b gemma2:2b"     # three makers: Alibaba, Meta, Google. All free
OUT=benchmark/results; mkdir -p "$OUT"
file_of() { echo "$OUT/$(printf %s "$1" | tr -c 'a-zA-Z0-9.' '-').json"; }
caffeinate -i -w $$ &                                  # the Mac must not fall asleep in between

step "1/5 Checking your tools"; check_tools; check_ollama

step "2/5 The AI models for the shop"
for m in $MODELS; do
  if curl -s "$OLLAMA/api/tags" | grep -q "\"$m\""; then ok "$m is installed"; continue; fi
  free=$(df -g . | awk 'NR==2 {print $4}')
  size=2; [ "$m" = gemma2:2b ] || size=5               # GB, rounded up
  [ "$free" -ge $((size + 5)) ] || bad "Only $free GB free on this Mac, and $m needs $size (and Docker some air). Please make some room first"
  echo "  Downloading $m (one time, up to $size GB; $free GB are free)..."
  if command -v ollama >/dev/null; then ollama pull "$m"; else curl -s "$OLLAMA/api/pull" -d "{\"model\":\"$m\",\"stream\":false}" >/dev/null; fi
  curl -s "$OLLAMA/api/tags" | grep -q "\"$m\"" || bad "Could not download $m"
  ok "$m is installed"
done

step "3/5 Running the tests"
run_tests
python3 -B benchmark/test_benchmark.py || bad "The benchmark's own tests failed"
python3 -B canary/test_canary.py || bad "The canary's own tests failed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"

step "4/5 Measuring"
docker compose stop >/dev/null 2>&1
raw="bash canary/run.sh raw"; FAILED=""
MAC="$(sysctl -n machdep.cpu.brand_string), $(($(sysctl -n hw.memsize) / 1073741824)) GB"
for m in $MODELS; do
  out=$(file_of "$m")
  if [ -f "$out" ] && [ "$AGAIN" != --again ]; then ok "$m: already measured"; continue; fi
  echo; echo "  ---- The shop's AI is $m ----"
  if CANARY_AI=real FORGETOPS_SHOP_MODEL="$m" bash canary/run.sh up && ( source logs/canary/keys
      python3 -B benchmark/benchmark.py --app "$APP" --qdrant http://localhost:6343 --model "$m" --people "$PEOPLE" --out "$out" --note "On $MAC." \
        --sql "docker compose -p forgetops-canary exec -T postgres psql -U forgetops -d forgetops -qtA -v ON_ERROR_STOP=1" \
        --dump "$raw dump" --read "the backup of the vector database=$raw backups" --read "the logs of the AI=$raw ailogs" \
        --disk "the files of the vector database=$raw vectors" --disk "the files of Postgres=$raw postgres" \
        --disk "the files of Kafka=$raw kafka" --disk "the history of Temporal=$raw history" \
        --disk "the files of the key vault=$raw vault" --disk "the program logs=$raw logs" ); then ok "$m measured"
  else
    echo "  !!  $m could not be measured, see above"; FAILED="$FAILED $m"; cp logs/canary/app.log "logs/benchmark-app-$(basename "$out" .json).log"
  fi
  bash canary/run.sh down
done

step "5/5 The result"
[ -n "$(ls "$OUT"/*.json 2>/dev/null)" ] || bad "Nothing was measured"
python3 -B benchmark/report.py || bad "Could not make the report"
[ -z "$FAILED" ] || bad "Not measured:$FAILED. What is finished is kept. Tell Claude before you run it again"
commit "Benchmark: a normal delete, a careful delete and ForgetOps, with three AI models"
open benchmark/chart.svg
finish
