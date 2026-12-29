#!/bin/bash
# ForgetOps Day 1 check. Double-click me in Finder.
# Starts the services, runs the tests, starts the app and proves crypto-shredding end to end.
# Everything is also written to logs/day01-verify.log (Claude reads that file).

cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:/usr/local/bin:/Applications/Docker.app/Contents/Resources/bin:$PATH"
export JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null)"
mkdir -p logs
LOG="$PWD/logs/day01-verify.log"
exec > >(tee "$LOG") 2>&1

APP=http://localhost:8085
BAO=http://localhost:8210
TOKEN=forgetops-dev-root
APP_PID=""

step() { printf '\n==== %s ====\n' "$*"; }
ok()   { printf '  OK  %s\n' "$*"; }
bad()  {
  printf '\n!!!! %s\n' "$*"
  [ -n "$APP_PID" ] && kill "$APP_PID" 2>/dev/null
  echo; echo "STATUS: FAILED"
  echo "Tell Claude it failed; the log is at $LOG"
  exit 1
}
expect() {  # expect "<label>" "<text that must appear>" "<actual>"
  case "$3" in *"$2"*) ok "$1" ;; *) echo "  got: $3"; bad "$1 (expected to see: $2)" ;; esac
}
refuse() {  # refuse "<label>" "<text that must NOT appear>" "<actual>"
  case "$3" in *"$2"*) echo "  got: $3"; bad "$1 (should not contain: $2)" ;; *) ok "$1" ;; esac
}
# Since the security day every API call needs a key: one fresh random key per run, only its hash goes to the app.
KEY=$(openssl rand -hex 32)
export FORGETOPS_API_KEYS="day1-admin:ADMIN+COMPANY+OPERATOR:$(printf %s "$KEY" | shasum -a 256 | cut -d' ' -f1)"
json() { curl -s -X "$1" "$APP$2" -H 'Content-Type: application/json' -H "X-API-Key: $KEY" ${3:+-d "$3"}; }
id_of() { sed -E 's/.*"id":"([0-9a-f-]{36})".*/\1/'; }

echo "Started: $(date)"

step "1/7 Checking your tools"
[ -n "$JAVA_HOME" ] || bad "Java 21 not found. Install it with: brew install openjdk@21"
ok "Java: $("$JAVA_HOME/bin/java" -version 2>&1 | head -1)"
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

step "2/7 Starting Postgres, OpenBao and Qdrant"
# The project used to be called "vismriti". Its old containers hold the same ports, so remove them
# (and their demo-only volumes) once. Does nothing if they are already gone.
docker compose -p vismriti down -v --remove-orphans >/dev/null 2>&1 && ok "Old vismriti containers removed (if any)"
source scripts/_secrets.sh
docker compose up -d || bad "docker compose up failed"
for i in $(seq 1 60); do docker compose exec -T postgres pg_isready -U forgetops -d forgetops >/dev/null 2>&1 && break; sleep 2; done
docker compose exec -T postgres pg_isready -U forgetops -d forgetops >/dev/null 2>&1 || bad "Postgres did not become ready"
ok "Postgres ready on 5435"
for i in $(seq 1 30); do curl -sf "$BAO/v1/sys/health" >/dev/null && break; sleep 2; done
curl -sf "$BAO/v1/sys/health" >/dev/null || bad "OpenBao did not become ready on 8210"
ok "OpenBao ready on 8210"
for i in $(seq 1 30); do curl -sf http://localhost:6343/readyz >/dev/null && break; sleep 2; done
curl -sf http://localhost:6343/readyz >/dev/null || bad "Qdrant did not become ready on 6343"
ok "Qdrant ready on 6343"

step "3/7 Running the unit tests"
./mvnw -B -ntp clean test || bad "Unit tests failed (scroll up for the first red FAILED line)"
ok "All unit tests passed"

step "4/7 Building and starting the app"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
"$JAVA_HOME/bin/java" -jar target/forgetops-0.0.1-SNAPSHOT.jar > logs/app.log 2>&1 &
APP_PID=$!
for i in $(seq 1 60); do curl -s "$APP/actuator/health" | grep -q '"UP"' && break; sleep 2; done
curl -s "$APP/actuator/health" | grep -q '"UP"' || { tail -40 logs/app.log; bad "App did not start (last 40 lines of logs/app.log above)"; }
ok "App is UP on 8085"

step "5/7 Storing data for Priya and Rahul"
RUN=$(date +%s)
PRIYA=$(json POST /api/v1/subjects "{\"externalRef\":\"cust-priya-$RUN\"}"); echo "  $PRIYA"
P=$(echo "$PRIYA" | id_of)
RAHUL=$(json POST /api/v1/subjects "{\"externalRef\":\"cust-rahul-$RUN\"}"); echo "  $RAHUL"
R=$(echo "$RAHUL" | id_of)
[ ${#P} -eq 36 ] && [ ${#R} -eq 36 ] || bad "Could not create the two subjects"
json POST "/api/v1/subjects/$P/records" '{"field":"name","value":"Priya Sharma","purpose":"support"}' >/dev/null
json POST "/api/v1/subjects/$P/records" '{"field":"phone","value":"+91 98765 43210","purpose":"support"}' >/dev/null
json POST "/api/v1/subjects/$P/records" '{"field":"address","value":"12 MG Road, Indore","purpose":"delivery"}' >/dev/null
json POST "/api/v1/subjects/$R/records" '{"field":"phone","value":"+91 91234 56789","purpose":"support"}' >/dev/null
BEFORE=$(json GET "/api/v1/subjects/$P/records"); echo "  Priya before: $BEFORE"
expect "Priya's data is readable before shredding" "Priya Sharma" "$BEFORE"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "X-Vault-Token: $TOKEN" "$BAO/v1/transit/keys/subject-$P")
expect "Priya's key exists in OpenBao" "200" "$CODE"
echo "  What Postgres actually stores (no plaintext anywhere):"
docker compose exec -T postgres psql -U forgetops -d forgetops -c \
  "select field, length(ciphertext) as bytes, left(encode(ciphertext,'base64'),24) as looks_like from personal_record where subject_id='$P';"

step "6/7 Priya asks to be forgotten: crypto-shredding"
SHRED=$(json POST "/api/v1/subjects/$P/shred"); echo "  $SHRED"
expect "Vault confirms the key is gone" '"keyStillExists":false' "$SHRED"
expect "All 3 of Priya's records became unreadable" '"recordsNowUnreadable":3' "$SHRED"
AFTER=$(json GET "/api/v1/subjects/$P/records"); echo "  Priya after: $AFTER"
refuse "Priya's name can no longer be read" "Priya Sharma" "$AFTER"
expect "Records report readable=false" '"readable":false' "$AFTER"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "X-Vault-Token: $TOKEN" "$BAO/v1/transit/keys/subject-$P")
expect "OpenBao itself says the key does not exist (404)" "404" "$CODE"
RAW=$(json GET "/api/v1/subjects/$P/records/raw"); echo "  Raw bytes still in the DB: $RAW"
expect "Encrypted bytes are still in the database, like in a backup" '"ciphertextBytes"' "$RAW"
RAHUL_AFTER=$(json GET "/api/v1/subjects/$R/records"); echo "  Rahul after: $RAHUL_AFTER"
expect "Rahul is untouched" "+91 91234 56789" "$RAHUL_AFTER"
LATE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$APP/api/v1/subjects/$P/records" -H 'Content-Type: application/json' -H "X-API-Key: $KEY" -d '{"field":"name","value":"x","purpose":"support"}')
expect "New data for a shredded person is refused (409)" "409" "$LATE"

step "7/7 Saving your first commit"
kill "$APP_PID" 2>/dev/null; APP_PID=""
ok "App stopped (Postgres, OpenBao and Qdrant keep running; use scripts/stop-services.command to stop them)"
if [ ! -d .git ]; then git init -q -b main && ok "Created a git repository"; fi
git add -A
if git diff --cached --quiet; then
  ok "Nothing new to commit"
else
  MSG="Rename project to ForgetOps (codename Vismriti)"
  git log -1 >/dev/null 2>&1 || MSG="Day 1: project setup and crypto-shredding core"
  git commit -q -m "$MSG" && ok "Committed: $MSG"
fi

echo
echo "Finished: $(date)"
echo "STATUS: VERIFIED"
echo; echo "Done. You can close this window."
