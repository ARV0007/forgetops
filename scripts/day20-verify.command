#!/bin/bash
# ForgetOps Day 20 check: keys that survive a restart, and a restored backup that must not undo a promise.
# Double-click me in Finder.
#  1. The vault restarts (and so does the app): everybody's data is still readable.
#  2. The app can do its own job in the vault and nothing else.
#  3. Priya is forgotten. Then someone restores last night's backup of the vault, and her key is BACK. ForgetOps
#     notices, destroys it again and writes it down.
#  4. The other way round: a backup from before Zara signed up. Her key is lost, and ForgetOps says so loudly.
NAME=day20
source "$(dirname "$0")/_common.sh"

status() { as agent-ravi GET "/api/v1/subjects/$PID/erasure"; }
say() { json POST /api/v1/company/chat "$(python3 -c 'import json,sys; print(json.dumps({"customerRef":sys.argv[1],"message":sys.argv[2]}))' "$1" "$2")" >/dev/null; }
subject() { json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$1'][0]"; }
readable() { json GET "/api/v1/subjects/$1/records" | pj "sum(r['readable'] for r in d)"; }
sql() { docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "$1" | tr -d '\r'; }
# Straight to the vault, behind the app's back, with the local root token
root() { curl -s -X "$1" -H "X-Vault-Token: $TOKEN" "$BAO/v1/$2"; }
root_code() { curl -s -o /dev/null -w '%{http_code}' -X "$1" -H "X-Vault-Token: $TOKEN" "$BAO/v1/$2"; }
vault_ready() { for i in $(seq 1 60); do curl -sf "$BAO/v1/sys/health" >/dev/null && return 0; sleep 1; done; bad "The vault did not come back (docker compose logs openbao)"; }
backup() { curl -sf -H "X-Vault-Token: $TOKEN" "$BAO/v1/sys/storage/raft/snapshot" -o "$1" && [ -s "$1" ] || bad "Could not make a backup of the vault"; }
restore() {
  local c; c=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "X-Vault-Token: $TOKEN" --data-binary "@$1" "$BAO/v1/sys/storage/raft/snapshot-force")
  same "The vault accepts the old backup" 204 "$c"; sleep 3; vault_ready
}
# Can the vault open this wrapped data key? (what a thief with the database and the vault would try)
opens() {
  local body; body=$(python3 -c 'import json,sys; print(json.dumps({"ciphertext":sys.argv[1]}))' "$2")
  curl -s -o /dev/null -w '%{http_code}' -X POST -H "X-Vault-Token: $TOKEN" "$BAO/v1/transit/decrypt/subject-$1" -d "$body"
}

step "1/9 Checking your tools";             check_tools
step "2/9 Checking Ollama and the models";  check_ollama
step "3/9 Fresh start";                     fresh_start; start_services
step "4/9 Running the unit tests";          run_tests

step "5/9 The app logs in to the vault"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
# FORGETOPS_KEY_AUDIT_EVERY=0: the audit runs only when this script asks, so we can look at the moment before.
launch_app FORGETOPS_ADVERSARY_TURNS=1 FORGETOPS_KEY_AUDIT_EVERY=0s
expect "It logged in with its own role, for an hour" "Logged in to the key vault as forgetops-app for 60 minutes" "$(cat logs/app.log)"
SECRET=$(grep '^OPENBAO_SECRET_ID=' .env | cut -d= -f2)
LOGIN=$(python3 -c 'import json,sys; print(json.dumps(dict(role_id="forgetops-app", secret_id=sys.argv[1])))' "$SECRET")
BADGE=$(curl -s "$BAO/v1/auth/approle/login" -d "$LOGIN" | pj "d['auth']['client_token']")
badge() { curl -s -o /dev/null -w '%{http_code}' -X "$1" -H "X-Vault-Token: $BADGE" "$BAO/v1/$2"; }
json POST /api/v1/subjects "{\"externalRef\":\"cust-test-$RUN\"}" >/dev/null
T=$(subject "cust-test-$RUN")
same "With this badge: look at a person's key"        200 "$(badge GET "transit/keys/subject-$T")"
same "...export it (steal it)"                        403 "$(badge GET "transit/export/encryption-key/subject-$T")"
same "...make a backup of the vault"                  403 "$(badge GET sys/storage/raft/snapshot)"
same "...delete the notary's key"                     403 "$(badge DELETE transit/keys/forgetops-notary)"
same "...change what the badge may do"                403 "$(badge PUT sys/policies/acl/forgetops-app)"

step "6/9 The vault and the app restart"
say "cust-priya-$RUN" "Hi, I am Priya Sharma. My blue kurta arrived in the wrong size. Please call me on +91 98765 43210."
say "cust-rahul-$RUN" "Hello, this is Rahul Mehta. The parcel never came. My number is +91 90000 11111."
PID=$(subject "cust-priya-$RUN"); RID=$(subject "cust-rahul-$RUN")
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"support"}' >/dev/null
json POST "/api/v1/subjects/$RID/records" '{"field":"phone","value":"+91 90000 11111","purpose":"support"}' >/dev/null
BEFORE_P=$(readable "$PID"); BEFORE_R=$(readable "$RID")
[ "$BEFORE_P" -ge 1 ] && [ "$BEFORE_R" -ge 1 ] || bad "Priya and Rahul have no readable records to test with"
docker compose restart openbao >/dev/null 2>&1; vault_ready
ok "The vault restarted and unlocked itself"
stop_app; launch_app FORGETOPS_ADVERSARY_TURNS=1 FORGETOPS_KEY_AUDIT_EVERY=0s
same "Priya's records are still readable" "$BEFORE_P" "$(readable "$PID")"
same "Rahul's too" "$BEFORE_R" "$(readable "$RID")"
R=$(as ops-admin POST /api/v1/keys/audit)
same "The key audit agrees: everything as promised" "True 0 0" "$(echo "$R" | pj "d['ok'], len(d['destroyedAgain']), len(d['lost'])" | tr -d "(),")"

step "7/9 Priya is forgotten, then someone restores last night's backup"
mkdir -p data/vault-backups; backup data/vault-backups/last-night.snap
ok "Backup of the vault made (Priya's key is in it)"
WRAPPED=$(sql "select wrapped_dek from personal_record where subject_id = '$PID' limit 1")
same "Her key opens her data" 200 "$(opens "$PID" "$WRAPPED")"
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Please forget me"}' >/dev/null
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (the erasure, then the attack: a few minutes of model calls)"
for i in $(seq 1 240); do S=$(status | pj "d['state'] if d['finishedAt'] or d['state']=='BLOCKED' else ''"); [ -n "$S" ] && break; sleep 5; done
same "Her erasure finishes" COMPLETED "$S"
same "Her key is gone from the vault" 404 "$(root_code GET "transit/keys/subject-$PID")"
WHO=$(docker compose exec -T openbao cat /openbao/logs/audit.log | grep '"operation":"delete"' | grep "transit/keys/subject-$PID" | head -1)
expect "The vault wrote down that the app deleted it" "forgetops-app" "$WHO"
restore data/vault-backups/last-night.snap
same "HER KEY IS BACK in the vault" 200 "$(root_code GET "transit/keys/subject-$PID")"
same "...and it opens the data we called unreadable for ever" 200 "$(opens "$PID" "$WRAPPED")"
same "But not through ForgetOps: readable records" 0 "$(readable "$PID")"
same "Rahul can still be read (the app logged in again by itself)" "$BEFORE_R" "$(readable "$RID")"

step "8/9 The key audit finds it"
R=$(as ops-admin POST /api/v1/keys/audit)
same "It destroyed Priya's key again" "$PID" "$(echo "$R" | pj "d['destroyedAgain'][0]")"
same "The vault can't open her data any more" 400 "$(opens "$PID" "$WRAPPED")"
expect "It is in the app's log, loudly" "KEY RESURRECTED: the key of $PID" "$(grep ERROR logs/app.log)"
same "And in the list of incidents, solved" "RESURRECTED True" "$(as agent-ravi GET /api/v1/keys/incidents | pj "d[0]['kind'] + ' ' + str(d[0]['resolvedAt'] is not None)")"
same "The next audit is quiet" True "$(as ops-admin POST /api/v1/keys/audit | pj "d['ok']")"
same "Only an admin may start it (operator)" 403 "$(as_code agent-ravi POST /api/v1/keys/audit)"
same "The signed log is still valid" True "$(as agent-ravi GET /api/v1/log/audit | pj "d['ok']")"

step "9/9 A backup from before Zara signed up, with the audit on its own schedule"
backup data/vault-backups/before-zara.snap
json POST /api/v1/subjects "{\"externalRef\":\"cust-zara-$RUN\"}" >/dev/null
ZID=$(subject "cust-zara-$RUN")
json POST "/api/v1/subjects/$ZID/records" '{"field":"phone","value":"+91 92222 33344","purpose":"support"}' >/dev/null
backup data/vault-backups/with-zara.snap
restore data/vault-backups/before-zara.snap
stop_app; launch_app FORGETOPS_KEY_AUDIT_EVERY=5s
for i in $(seq 1 20); do grep -q "KEY LOST: $ZID" logs/app.log && break; sleep 2; done
expect "At the start it reports Zara's lost key" "KEY LOST: $ZID" "$(grep ERROR logs/app.log)"
same "As an open incident" "LOST True" "$(as agent-ravi GET /api/v1/keys/incidents | pj "d[0]['kind'] + ' ' + str(d[0]['resolvedAt'] is None)")"
restore data/vault-backups/with-zara.snap
for i in $(seq 1 20); do [ "$(as agent-ravi GET /api/v1/keys/incidents | pj "d[0]['resolvedAt'] is not None")" = True ] && break; sleep 2; done
same "The right backup is restored: the incident closes by itself" True "$(as agent-ravi GET /api/v1/keys/incidents | pj "d[0]['resolvedAt'] is not None")"
same "And Zara can be read again" 1 "$(readable "$ZID")"
same "Priya's key stayed destroyed all the time" 404 "$(root_code GET "transit/keys/subject-$PID")"
SEAL=$(grep '^OPENBAO_SEAL_KEY=' .env | cut -d= -f2)
same "The vault's secrets in any log" 0 "$(cat logs/app.log logs/day20-verify.log | grep -c "$SEAL\|$SECRET")"
rm -rf data/vault-backups
stop_app
ok "App stopped (Docker services keep running; scripts/stop-services.command stops them)"

commit "Day 20: a key vault that survives restarts (own login, narrow rights, audit log); a restored backup can't bring forgotten people back"
finish
