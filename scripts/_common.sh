# Shared helpers for the dayNN-verify.command scripts. Not meant to be run on its own.
# Usage (inside a script):  NAME=day02; source "$(dirname "$0")/_common.sh"

cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:/usr/local/bin:/Applications/Docker.app/Contents/Resources/bin:$PATH"
export JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null)"
mkdir -p logs
source scripts/_secrets.sh
LOG="$PWD/logs/${NAME}-verify.log"
[ -f "$LOG" ] && mv -f "$LOG" "${LOG%.log}.previous.log" # a second run must not wipe out the first one's results
exec > >(tee "$LOG") 2>&1

APP=http://localhost:8085
BAO=http://localhost:8210
TOKEN=forgetops-dev-root
APP_PID=""
RUN=$(date +%s)

step() { printf '\n==== %s ====\n' "$*"; }
ok()   { printf '  OK  %s\n' "$*"; }
bad()  {
  printf '\n!!!! %s\n' "$*"
  [ -n "$APP_PID" ] && kill "$APP_PID" 2>/dev/null
  echo; echo "STATUS: FAILED"
  echo "Tell Claude it failed; the log is at $LOG"
  exit 1
}
expect() { case "$3" in *"$2"*) ok "$1" ;; *) echo "  got: $3"; bad "$1 (expected to see: $2)" ;; esac; }
refuse() { case "$3" in *"$2"*) echo "  got: $3"; bad "$1 (should not contain: $2)" ;; *) ok "$1" ;; esac; }
same()   { [ "$2" = "$3" ] && ok "$1 ($3)" || bad "$1 (expected $2, got $3)"; }

# Day S: every API call needs an API key. Each run makes fresh random keys (kept only in this shell),
# gives the app nothing but their SHA-256 (FORGETOPS_API_KEYS), and json/code pick the caller per route.
#   agent-ravi      OPERATOR + APPROVER  (may approve, but never his own request: four-eyes)
#   dpo-meera       APPROVER
#   legal-asha      LEGAL
#   dukaan-express  COMPANY              (the demo company's service account)
#   ops-admin       ADMIN                (break-glass tools)
#   intern-dev      OPERATOR             (for checks that an operator alone can't approve)
#   claude-agent    AGENT                (Day 11: an AI agent; the MCP endpoint only)
sha256_of() { printf %s "$1" | shasum -a 256 | cut -d' ' -f1; }
newkey() { openssl rand -hex 32; }
KEY_agent_ravi=$(newkey); KEY_dpo_meera=$(newkey); KEY_legal_asha=$(newkey)
KEY_dukaan_express=$(newkey); KEY_ops_admin=$(newkey); KEY_intern_dev=$(newkey); KEY_claude_agent=$(newkey)
export FORGETOPS_API_KEYS="agent-ravi:OPERATOR+APPROVER:$(sha256_of "$KEY_agent_ravi"),dpo-meera:APPROVER:$(sha256_of "$KEY_dpo_meera"),legal-asha:LEGAL:$(sha256_of "$KEY_legal_asha"),dukaan-express:COMPANY:$(sha256_of "$KEY_dukaan_express"),ops-admin:ADMIN:$(sha256_of "$KEY_ops_admin"),intern-dev:OPERATOR:$(sha256_of "$KEY_intern_dev"),claude-agent:AGENT:$(sha256_of "$KEY_claude_agent")"
# The verify scripts make many model calls in a row; the default budget (30 a minute) is for real use.
export FORGETOPS_LLM_CALLS_PER_MINUTE=${FORGETOPS_LLM_CALLS_PER_MINUTE:-300}
key_of() { local v="KEY_${1//-/_}"; printf %s "${!v}"; }

# caller_for METHOD PATH [BODY]: a body that names its caller ("by", "requestedBy", "placedBy") is sent
# with that caller's key; otherwise the route decides.
caller_for() {
  local named
  named=$(printf %s "${3:-}" | grep -oE '"(by|requestedBy|placedBy)" *: *"[^"]*"' | head -1 | sed -E 's/.*"([^"]*)"$/\1/')
  if [ -n "$named" ] && [ -n "$(key_of "$named")" ]; then echo "$named"; return; fi
  case "$1 $2" in
    "POST /api/v1/subjects/"*/erasure/approve*|"POST /api/v1/subjects/"*/erasure/reject*|"POST /api/v1/subjects/"*/erasure/retry*) echo dpo-meera ;;
    "POST /api/v1/subjects/"*/holds*|"POST /api/v1/holds/"*) echo legal-asha ;;
    "POST /api/v1/subjects/"*/shred*|"POST /api/v1/subjects/"*/erase/*|"POST /api/v1/forensics/"*) echo ops-admin ;;
    *" /api/v1/company/"*|"POST /api/v1/subjects"|"POST /api/v1/subjects/"*/records|"POST /api/v1/passports"*) echo dukaan-express ;;
    *) echo agent-ravi ;;
  esac
}
# json METHOD PATH [BODY]  -> response body
json() { curl -s -X "$1" "$APP$2" -H 'Content-Type: application/json' -H "X-API-Key: $(key_of "$(caller_for "$@")")" ${3:+-d "$3"}; }
# code METHOD PATH [BODY]  -> HTTP status only
code() { curl -s -o /dev/null -w '%{http_code}' -X "$1" "$APP$2" -H 'Content-Type: application/json' -H "X-API-Key: $(key_of "$(caller_for "$@")")" ${3:+-d "$3"}; }
# as CALLER METHOD PATH [BODY]  -> response body, sent with that caller's key ("" = no key at all)
as() { local who="$1"; shift; curl -s -X "$1" "$APP$2" -H 'Content-Type: application/json' ${who:+-H "X-API-Key: $(key_of "$who")"} ${3:+-d "$3"}; }
# as_code CALLER METHOD PATH [BODY]  -> HTTP status only
as_code() { local who="$1"; shift; curl -s -o /dev/null -w '%{http_code}' -X "$1" "$APP$2" -H 'Content-Type: application/json' ${who:+-H "X-API-Key: $(key_of "$who")"} ${3:+-d "$3"}; }
# pj 'python expression on d'  (reads JSON from stdin)
pj() { python3 -c "import sys,json; d=json.load(sys.stdin); print($1)"; }

check_tools() {
  [ -n "$JAVA_HOME" ] || bad "Java 21 not found. Install it with: brew install openjdk@21"
  ok "Java: $("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
  command -v python3 >/dev/null || bad "python3 not found (needed to read JSON in this script)"
  command -v docker >/dev/null || bad "Docker not found. Install Docker Desktop first."
  if ! docker info >/dev/null 2>&1; then
    echo "  Docker isn't running, starting Docker Desktop..."
    open -a Docker
    for i in $(seq 1 60); do docker info >/dev/null 2>&1 && break; sleep 2; done
    docker info >/dev/null 2>&1 || bad "Docker Desktop did not start within 2 minutes"
  fi
  ok "Docker is running"
  if lsof -nP -iTCP:8085 -sTCP:LISTEN >/dev/null 2>&1; then
    bad "Something is already using port 8085. Close it (or an older ForgetOps run) and try again."
  fi
  ok "Port 8085 is free"
}

start_services() {
  docker compose -p vismriti down -v --remove-orphans >/dev/null 2>&1
  docker compose up -d --quiet-pull || bad "docker compose up failed"
  for i in $(seq 1 60); do docker compose exec -T postgres pg_isready -U forgetops -d forgetops >/dev/null 2>&1 && break; sleep 2; done
  docker compose exec -T postgres pg_isready -U forgetops -d forgetops >/dev/null 2>&1 || bad "Postgres did not become ready"
  ok "Postgres ready on 5435"
  for i in $(seq 1 30); do curl -sf "$BAO/v1/sys/health" >/dev/null && break; sleep 2; done
  curl -sf "$BAO/v1/sys/health" >/dev/null || bad "OpenBao did not become ready on 8210"
  ok "OpenBao ready on 8210"
  for i in $(seq 1 30); do curl -sf http://localhost:6343/readyz >/dev/null && break; sleep 2; done
  curl -sf http://localhost:6343/readyz >/dev/null || bad "Qdrant did not become ready on 6343"
  ok "Qdrant ready on 6343"
  wait_for_temporal
  [ -z "$(docker compose config --services | grep redpanda)" ] || wait_for_kafka
  for i in $(seq 1 30); do curl -sf http://localhost:8236/ >/dev/null && break; sleep 2; done
  curl -sf http://localhost:8236/ >/dev/null || bad "Jaeger did not become ready on 8236"
  ok "Jaeger ready on 8236 (web UI: http://localhost:8236)"
}
wait_for_kafka() {
  for i in $(seq 1 60); do docker compose exec -T redpanda rpk cluster info -X brokers=redpanda:9092 >/dev/null 2>&1 && break; sleep 2; done
  docker compose exec -T redpanda rpk cluster info -X brokers=redpanda:9092 >/dev/null 2>&1 || bad "Redpanda (Kafka) did not become ready on 19292"
  ok "Redpanda (Kafka) ready on 19292"
}

temporal_ready() {
  docker compose exec -T temporal temporal operator cluster health 2>/dev/null | grep -q SERVING ||
    [ "$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8235/)" = "200" ]
}

wait_for_temporal() {
  for i in $(seq 1 60); do temporal_ready && break; sleep 2; done
  temporal_ready || bad "Temporal did not become ready on 7235"
  sleep 3   # give the dev server a moment to register the 'default' namespace
  ok "Temporal ready on 7235 (web UI: http://localhost:8235)"
}

# Wipe Docker volumes and local AI data so every run starts from the same empty company.
fresh_start() {
  docker compose down -v --remove-orphans >/dev/null 2>&1
  rm -rf data/traces
  ok "Started from a clean slate (fresh Postgres, Qdrant and OpenBao; empty trace log)"
}

# Make sure Ollama is running and has the models we need. Pulls the small embedding model once.
check_ollama() {
  OLLAMA=http://localhost:11434
  if ! curl -sf "$OLLAMA/api/tags" >/dev/null; then
    echo "  Ollama isn't running, starting it..."
    open -a Ollama 2>/dev/null || (command -v ollama >/dev/null && nohup ollama serve > logs/ollama.log 2>&1 &)
    for i in $(seq 1 30); do curl -sf "$OLLAMA/api/tags" >/dev/null && break; sleep 2; done
  fi
  curl -sf "$OLLAMA/api/tags" >/dev/null || bad "Ollama is not running. Open the Ollama app and try again."
  ok "Ollama is running"
  TAGS=$(curl -s "$OLLAMA/api/tags")
  case "$TAGS" in *'"qwen2.5:7b-instruct"'*) ok "Chat model qwen2.5:7b-instruct is installed" ;;
    *) bad "Chat model qwen2.5:7b-instruct is missing. Run: ollama pull qwen2.5:7b-instruct" ;; esac
  case "$TAGS" in *'"nomic-embed-text'*) ok "Embedding model nomic-embed-text is installed" ;;
    *) echo "  Downloading the embedding model nomic-embed-text (one time, about 270 MB)..."
       ollama pull nomic-embed-text || bad "Could not pull nomic-embed-text"
       ok "Embedding model nomic-embed-text downloaded" ;; esac
}

run_tests() {
  ./mvnw -B -ntp clean test || bad "Unit tests failed (scroll up for the first red FAILED line)"
  ok "All unit tests passed"
}

start_app() {
  ./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
  : > logs/app.log
  launch_app
}

# alive PID: true while the process runs (a finished-but-not-yet-reaped "zombie" counts as dead)
alive() { local st; st=$(ps -o stat= -p "$1" 2>/dev/null | tr -d ' '); [ -n "$st" ] && [ "${st#Z}" = "$st" ]; }

# launch_app [NAME=VALUE ...]: start the already-built jar (extra environment variables allowed).
# The log is appended to, so a crash and the restart after it end up in the same logs/app.log.
launch_app() {
  env "$@" "$JAVA_HOME/bin/java" -jar target/forgetops-0.0.1-SNAPSHOT.jar >> logs/app.log 2>&1 &
  APP_PID=$!
  for i in $(seq 1 60); do
    curl -s "$APP/actuator/health" | grep -q '"UP"' && break
    alive "$APP_PID" || break
    sleep 2
  done
  curl -s "$APP/actuator/health" | grep -q '"UP"' || { tail -40 logs/app.log; bad "App did not start (last 40 lines of logs/app.log above)"; }
  ok "App is UP on 8085"
}

stop_app() {
  if [ -n "$APP_PID" ]; then
    kill "$APP_PID" 2>/dev/null
    ( sleep 30; kill -9 "$APP_PID" ) >/dev/null 2>&1 & local killer=$!
    wait "$APP_PID" 2>/dev/null
    kill "$killer" 2>/dev/null
  fi
  APP_PID=""
  ok "App stopped (Docker services keep running; scripts/stop-services.command stops them)"
}

commit() {
  [ -d .git ] || git init -q -b main
  git add -A
  if git diff --cached --quiet; then ok "Nothing new to commit"; else git commit -q -m "$1" && ok "Committed: $1"; fi
}

finish() {
  echo; echo "Finished: $(date)"
  echo "STATUS: VERIFIED"
  echo; echo "Done. You can close this window."
}

echo "Started: $(date)"
