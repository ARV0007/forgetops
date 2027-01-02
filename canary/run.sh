#!/bin/bash
# The canary person, with everything she needs. The same on your computer and on GitHub. Needs Docker, Java 21, Python 3
# and the built jar (./mvnw package).
#   canary/run.sh all       everything below, in this order
#   canary/run.sh up        an empty company: databases, an answering machine instead of the AI model, the app
#   canary/run.sh map       does privacy-map.json describe the real database?
#   canary/run.sh walk      the canary walks through, is forgotten, and is searched for in the raw data
#   canary/run.sh restart   start the app again (with other environment variables, for sabotage)
#   canary/run.sh down      remove all of it
# CANARY_AI=real: the real AI model (Ollama on this computer) instead of the answering machine. For the demo.
# It has its own Docker project with its own disks; your normal ForgetOps data is not touched. Both use the same ports,
# so only one of them can run at a time.
set -u
cd "$(dirname "$0")/.." || exit 1
P=forgetops-canary
APP=http://localhost:8085
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
STATE=logs/canary; mkdir -p "$STATE"
dc() { docker compose -p "$P" "$@"; }
id_of() { dc ps -q "$1"; }
stop() { echo "  FAIL $*"; echo "CANARY: could not run"; exit 1; }
wait_for() { # SECONDS NAME COMMAND...
  local end=$((SECONDS + $1)) name=$2; shift 2
  until "$@" >/dev/null 2>&1; do [ $SECONDS -lt $end ] || stop "$name did not become ready"; sleep 2; done
}

app_stop() {
  [ -f "$STATE/app.pid" ] || return 0
  local pid; pid=$(cat "$STATE/app.pid")
  kill "$pid" 2>/dev/null
  for i in $(seq 1 40); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
  kill -9 "$pid" 2>/dev/null; rm -f "$STATE/app.pid"
}

app_start() {
  source "$STATE/keys"
  # Somebody else on this port would answer our questions, and we would test the wrong program.
  curl -s -m 2 "$APP/actuator/health" >/dev/null && stop "port 8085 is in use"
  local ai=http://127.0.0.1:11500; [ "${CANARY_AI:-}" = real ] && ai=http://localhost:11434
  FORGETOPS_TRACES=false FORGETOPS_ADVERSARY_TURNS=1 FORGETOPS_LLM_CALLS_PER_MINUTE=100000 FORGETOPS_CALLS_PER_MINUTE=100000 \
    FORGETOPS_SWEEP_EVERY=0 OLLAMA_URL="$ai" nohup "$JAVA" -jar target/forgetops-0.0.1-SNAPSHOT.jar >> "$STATE/app.log" 2>&1 &
  echo $! > "$STATE/app.pid"
  wait_for 180 "The app (see $STATE/app.log)" sh -c "curl -s $APP/actuator/health | grep -q '\"UP\"'"
  kill -0 "$(cat "$STATE/app.pid")" 2>/dev/null || stop "the app died (see $STATE/app.log)"
}

up() {
  [ -f target/forgetops-0.0.1-SNAPSHOT.jar ] || stop "build it first: ./mvnw package"
  down
  source scripts/_secrets.sh
  rm -rf data/traces; : > "$STATE/app.log"
  dc up -d --quiet-pull postgres openbao qdrant temporal redpanda || stop "Docker could not start the databases"
  wait_for 120 Postgres dc exec -T postgres pg_isready -U forgetops -d forgetops -h 127.0.0.1
  wait_for 120 OpenBao curl -sf http://localhost:8210/v1/sys/health
  wait_for 120 Qdrant curl -sf http://localhost:6343/readyz
  wait_for 120 Temporal dc exec -T temporal temporal operator cluster health
  wait_for 120 Kafka dc exec -T redpanda rpk cluster info -X brokers=redpanda:9092
  if [ "${CANARY_AI:-}" != real ]; then
    nohup "$JAVA" loadtest/StandInModel.java > "$STATE/model.log" 2>&1 &
    echo $! > "$STATE/model.pid"
    wait_for 60 "The answering machine" curl -sf http://127.0.0.1:11500/api/tags
  fi
  local company operator approver admin
  company=$(openssl rand -hex 32); operator=$(openssl rand -hex 32); approver=$(openssl rand -hex 32); admin=$(openssl rand -hex 32)
  hash() { printf %s "$1" | openssl dgst -sha256 -r | cut -d' ' -f1; }
  ( umask 077; cat > "$STATE/keys" <<K
export CANARY_KEY_COMPANY=$company CANARY_KEY_OPERATOR=$operator CANARY_KEY_APPROVER=$approver CANARY_KEY_ADMIN=$admin
export FORGETOPS_API_KEYS=shop:COMPANY:$(hash "$company"),agent:OPERATOR:$(hash "$operator"),dpo:APPROVER:$(hash "$approver"),ops:ADMIN:$(hash "$admin")
K
  )
  app_start
  echo "  OK  An empty company is running"
}

map() {
  dc exec -T postgres psql -U forgetops -d forgetops -tAc "$(python3 -B canary/check_map.py --sql)" | python3 -B canary/check_map.py
}

workflows() ( # an error must not look like an empty list
  set -o pipefail
  dc exec -T temporal temporal workflow list --limit 200 --output json |
    python3 -c 'import json, sys; [print(w["execution"]["workflowId"]) for w in json.loads(sys.stdin.read() or "[]") or []]'
)

raw() { # prints raw bytes, past ForgetOps
  case "$1" in
    dump)     dc exec -T postgres pg_dump -U forgetops forgetops ;;
    postgres) dc exec -T postgres psql -U forgetops -qc checkpoint >/dev/null && docker cp "$(id_of postgres):/var/lib/postgresql/data" - ;;
    qdrant)   raw vectors && raw backups ;;
    vectors)  docker cp "$(id_of qdrant):/qdrant/storage" - ;;
    backups)  docker cp "$(id_of qdrant):/qdrant/snapshots" - ;;
    vault)    docker cp "$(id_of openbao):/openbao/file" - && docker cp "$(id_of openbao):/openbao/logs" - ;;
    kafka)    docker cp "$(id_of redpanda):/var/lib/redpanda/data" - ;;
    ailogs)   tar cf - data/traces ;;
    logs)     cat "$STATE/app.log" && dc logs --no-color 2>&1 ;;
    temporal) # every erasure with its whole history, inputs and results decoded from Base64 by the search
      workflows | while read -r id; do dc exec -T temporal temporal workflow show --workflow-id "$id" --output json </dev/null || exit 1; done ;;
    history)  # the same, for somebody who looks before the first erasure
      local ids; ids=$(workflows) || return 1
      if [ -n "$ids" ]; then raw temporal; else echo "no erasure has run yet"; fi ;;
    *) return 1 ;;
  esac
}

walk() {
  source "$STATE/keys"
  local me="bash canary/run.sh raw"
  python3 -B canary/canary.py --app "$APP" --database "$me dump" --report "$STATE/report.json" \
    --look "the files of the vector database!=$me qdrant" --look "the AI logs!=$me ailogs" \
    --look "the files of Postgres!=$me postgres" --look "the files of Kafka=$me kafka" \
    --look "the history of Temporal=$me temporal" --look "the files of the key vault=$me vault" \
    --look "all program logs=$me logs"
}

down() {
  app_stop
  [ -f "$STATE/model.pid" ] && kill "$(cat "$STATE/model.pid")" 2>/dev/null; rm -f "$STATE/model.pid" "$STATE/keys"
  dc down -v --remove-orphans >/dev/null 2>&1
}

case "${1:-}" in
  all)     trap down EXIT; up && map && walk ;;
  up|map|walk|down) "$1" ;;
  restart) app_stop; app_start ;;
  raw)     raw "${2:-}" ;;
  *)       echo "Usage: canary/run.sh all | up | map | walk | restart | down"; exit 1 ;;
esac
