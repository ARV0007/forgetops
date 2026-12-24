#!/bin/bash
# ForgetOps security day check. Double-click me in Finder.
# Starts the app the normal way, then ATTACKS it. Every attack must fail:
#  1. From your Wi-Fi address: the app, Postgres, OpenBao, Qdrant and Temporal must not answer.
#  2. Without a key, with a wrong key, with the wrong role: refused (401 / 403), deny by default.
#  3. Impersonation: claiming to be someone else in the request body is refused; four-eyes still holds.
#  4. Oversized and invalid input: refused, and error messages never echo what was sent.
#  5. Floods: wrong keys and model calls are rate-limited (429), real callers still get in.
#  6. Browsers: strict headers, no cookies, no CORS permission for other websites.
#  7. Production guard: the prod profile refuses to start with dev secrets (and never prints them).
#  8. Secrets: no API key in the logs, no .env in git history, prompt logs readable by their owner only.
NAME=security
FORGETOPS_LLM_CALLS_PER_MINUTE=30          # the real default: this run checks the model-call budget
source "$(dirname "$0")/_common.sh"

# fresh_window: rate limits count per clock minute; start a flood test early in a minute so it isn't split
fresh_window() { while [ "$(date +%S | sed 's/^0//')" -gt 40 ]; do sleep 1; done; }
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
hdr() { curl -s -D - -o /dev/null "$@" | tr -d '\r'; }
NOBODY="00000000-0000-0000-0000-000000000000"

step "1/12 Checking your tools";             check_tools
step "2/12 Checking Ollama and the models";  check_ollama
step "3/12 Fresh start";                     fresh_start; start_services
step "4/12 Running the unit tests";          run_tests
step "5/12 Building and starting the app";   start_app

step "6/12 Is anything reachable from your network? (it must not be)"
LAN=$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null)
same "The app listens on this Mac only" "127.0.0.1" "$(lsof -nP -iTCP:8085 -sTCP:LISTEN 2>/dev/null | awk 'NR>1 {print $9}' | sed 's/:8085//' | sort -u | tr '\n' ' ' | sed 's/ $//')"
for svc in "postgres 5432" "openbao 8200" "qdrant 6333" "temporal 7233"; do
  same "Docker publishes ${svc% *} on this Mac only" "127.0.0.1" "$(docker compose port ${svc% *} ${svc#* } | cut -d: -f1)"
done
if [ -n "$LAN" ]; then
  echo "    Your Wi-Fi address is $LAN; trying every port from it:"
  for p in 8085 5435 8210 6343 7235 8235; do
    if nc -z -G 2 "$LAN" "$p" >/dev/null 2>&1; then bad "Port $p answers on $LAN: anyone on this network could reach it"; fi
  done
  ok "Nothing answers on $LAN (8085, 5435, 8210, 6343, 7235, 8235)"
else
  echo "  NOTE: no Wi-Fi/Ethernet address right now, so the from-the-network test was skipped (the bindings above are checked)"
fi
echo "    Pinned images:"; docker compose images --format '{{.Repository}}:{{.Tag}}' 2>/dev/null | sed 's/^/      /' \
  || docker compose images | sed 's/^/      /'
refuse "No :latest images" ":latest" "$(grep -E '^\s*image:' docker-compose.yml)"

step "7/12 Who may call what (deny by default)"
for r in "GET /api/v1/subjects" "POST /api/v1/subjects/$NOBODY/shred" "POST /api/v1/subjects/$NOBODY/erasure/approve" \
         "POST /api/v1/holds/$NOBODY/release" "GET /api/v1/subjects/$NOBODY/records" "POST /api/v1/company/chat"; do
  same "No key: ${r}" 401 "$(as_code "" ${r} '{}')"
done
same "A wrong key" 401 "$(curl -s -o /dev/null -w '%{http_code}' -H 'X-API-Key: 0000000000000000000000000000000000000000' "$APP/api/v1/subjects")"
same "Health stays open (it says only UP or DOWN)" '{"groups":["liveness","readiness"],"status":"UP"}' "$(curl -s "$APP/actuator/health")"
same "Actuator internals are closed, even to the admin" 403 "$(as_code ops-admin GET /actuator/env)"
same "A route nobody listed is closed, even to the admin" 403 "$(as_code ops-admin DELETE "/api/v1/subjects/$NOBODY")"
P="cust-priya-$RUN"
json POST /api/v1/company/chat "$(printf '{"customerRef":"%s","message":"Hi, I am Priya Sharma. Please call me on +91 98765 43210."}' "$P")" \
  | pj "'    agent -> Priya: ' + d['answer'][:90]"
json POST /api/v1/company/marketing/contacts "$(printf '{"customerRef":"%s","channel":"whatsapp","contact":"+91 98765 43210","segment":"festive"}' "$P")" >/dev/null
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
same "The company can't read decrypted records" 403 "$(as_code dukaan-express GET "/api/v1/subjects/$PID/records")"
same "An operator can read them" 200 "$(as_code agent-ravi GET "/api/v1/subjects/$PID/records")"
same "An operator can't shred a key directly (that bypasses the saga)" 403 "$(as_code agent-ravi POST "/api/v1/subjects/$PID/shred")"
same "An operator can't place a legal hold" 403 "$(as_code agent-ravi POST "/api/v1/subjects/$PID/holds" '{"caseRef":"X"}')"
same "Legal can't start an erasure" 403 "$(as_code legal-asha POST "/api/v1/subjects/$PID/erasure" '{"reason":"x"}')"
same "The company can't approve an erasure" 403 "$(as_code dukaan-express POST "/api/v1/subjects/$PID/erasure/approve" '{}')"
for path in "/api/v1/company/../subjects/$PID/records" "/api/v1/company/%2e%2e/subjects/$PID/records" "/api/v1/company/;x=/../subjects/$PID/records"; do
  CODE=$(curl -s -o /dev/null -w '%{http_code}' --path-as-is -H "X-API-Key: $(key_of dukaan-express)" "$APP$path")
  [ "$CODE" != "200" ] && ok "Path trick refused ($CODE): $path" || bad "Path trick reached decrypted records: $path"
done

step "8/12 Who did it comes from the key, and four-eyes holds"
same "Ravi starts a request claiming to be Meera" 403 \
  "$(as_code agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"requestedBy":"dpo-meera","kind":"WITHDRAW_PURPOSES","purposes":["marketing"]}')"
START=$(as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"stop offers","kind":"WITHDRAW_PURPOSES","purposes":["marketing"]}')
same "Ravi's request is recorded as his (from his key, the body named nobody)" agent-ravi "$(echo "$START" | pjs "d['requestedBy']")"
same "An operator without the approver role can't approve" 403 "$(as_code intern-dev POST "/api/v1/subjects/$PID/erasure/approve" '{}')"
same "Ravi may approve, but never his own request" 409 "$(as_code agent-ravi POST "/api/v1/subjects/$PID/erasure/approve" '{}')"
same "Meera approving 'as Ravi'" 403 "$(as_code dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{"by":"agent-ravi"}')"
same "Meera approves; the record says Meera" dpo-meera "$(as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' | pjs "d['decidedBy']")"
for i in $(seq 1 30); do ST=$(json GET "/api/v1/subjects/$PID/erasure" | pjs "d['state']"); [ "${ST#COMPLETED}" != "$ST" ] && break; sleep 1; done
same "The approved withdrawal finished" COMPLETED "$ST"

step "9/12 Oversized and invalid input"
python3 -c "import json; print(json.dumps({'customerRef':'c','message':'x'*70000}))" > logs/big-body.json
same "A 70 KB body" 413 "$(curl -s -o /dev/null -w '%{http_code}' -X POST "$APP/api/v1/company/chat" -H 'Content-Type: application/json' -H "X-API-Key: $(key_of dukaan-express)" --data-binary @logs/big-body.json)"
# Built on its own line: macOS's bash 3.2 brace-expands {...,...} inside double quotes two $( ) levels deep
LONG_BODY=$(python3 -c 'import json; print(json.dumps({"customerRef": "c", "message": "x" * 4001}))')
LONG=$(as dukaan-express POST /api/v1/company/chat "$LONG_BODY")
expect "A 4,001-character message is refused, naming the field" "message size must be between 0 and 4000" "$LONG"
BADINV=$(as dukaan-express POST /api/v1/company/invoices '{"customerRef":"c","orderRef":"o","billingName":"+91 98765 43210","amountPaise":-5}')
expect "A negative invoice amount is refused" "amountPaise must be greater than 0" "$BADINV"
refuse "...and the error does not echo what was sent" "98765" "$BADINV"
refuse "Not-JSON gets a plain message, no parser internals" "tools.jackson" "$(as dukaan-express POST /api/v1/company/chat '{"customerRef": nope')"

step "10/12 Floods"
fresh_window
CODES=""; for i in $(seq 1 12); do CODES="$CODES $(curl -s -o /dev/null -w '%{http_code}' -H "X-API-Key: guess-$i-0000000000000000000000000000000000" "$APP/api/v1/subjects")"; done
echo "    12 wrong keys:$CODES"
expect "After 10 wrong keys in a minute, this address is slowed down" "401 401 429 429" "$CODES"
same "...but a real key from the same address still gets in" 200 "$(as_code agent-ravi GET /api/v1/subjects)"
fresh_window
CODES=""; for i in $(seq 1 31); do CODES="$CODES $(as_code legal-asha POST /api/v1/counsel/interpret '{"text":""}')"; done
echo "    31 model-route calls by legal-asha (empty text, so no model actually runs):$CODES"
expect "The 31st model call in a minute is refused" " 400 429" "$CODES"
expect "...with a Retry-After" "Retry-After" "$(hdr -X POST "$APP/api/v1/counsel/interpret" -H 'Content-Type: application/json' -H "X-API-Key: $(key_of legal-asha)" -d '{"text":""}')"
same "Other routes still work for her" 200 "$(as_code legal-asha GET /api/v1/counsel/policy)"
same "...and other callers have their own budget" 400 "$(as_code agent-ravi POST /api/v1/counsel/interpret '{"text":""}')"

step "11/12 Browsers: headers, cookies, CORS"
H=$(hdr -H "X-API-Key: $(key_of agent-ravi)" "$APP/api/v1/stores")
for h in "X-Content-Type-Options: nosniff" "X-Frame-Options: DENY" "Content-Security-Policy: default-src 'none'; frame-ancestors 'none'" \
         "Referrer-Policy: no-referrer" "Cache-Control: no-cache, no-store"; do expect "Header $h" "$h" "$H"; done
refuse "No cookie is ever set (nothing for CSRF to ride on)" "Set-Cookie" "$H"
refuse "Another website gets no CORS permission" "Access-Control-Allow-Origin" \
  "$(hdr -X OPTIONS "$APP/api/v1/subjects" -H 'Origin: https://evil.example' -H 'Access-Control-Request-Method: GET')$(hdr -H 'Origin: https://evil.example' -H "X-API-Key: $(key_of agent-ravi)" "$APP/api/v1/subjects")"

step "12/12 The production guard, secrets, and commit"
stop_app
env SPRING_PROFILES_ACTIVE=prod OPENBAO_TOKEN=forgetops-dev-root DB_PASSWORD=forgetops \
  FORGETOPS_SUPPRESSION_PEPPER=dev-only-suppression-pepper-change-me FORGETOPS_API_KEYS= FORGETOPS_CRASH_AFTER_STEP=SHRED_KEY \
  "$JAVA_HOME/bin/java" -jar target/forgetops-0.0.1-SNAPSHOT.jar --server.port=8086 > logs/prod-guard.log 2>&1 &
GUARD_PID=$!
for i in $(seq 1 60); do alive "$GUARD_PID" || break; sleep 1; done
if alive "$GUARD_PID"; then kill "$GUARD_PID"; bad "The prod profile was still running after 60 s with dev secrets"; fi
wait "$GUARD_PID"; GUARD_EXIT=$?
echo "    What the prod profile said:"; grep -A7 "Refusing to start with the prod profile" logs/prod-guard.log | head -8 | sed 's/^/      /'
[ "$GUARD_EXIT" != "0" ] && ok "The prod profile refused to start (exit $GUARD_EXIT)" || bad "The prod profile started with dev secrets"
same "It refused before touching anything (no database migration ran)" 0 "$(grep -c 'Migrating schema\|Successfully validated' logs/prod-guard.log)"
same "Problems it listed" 5 "$(grep -A7 'Refusing to start with the prod profile' logs/prod-guard.log | grep -c '^  - ')"
same "The dev token value never appears in its log" 0 "$(grep -c 'forgetops-dev-root' logs/prod-guard.log)"
same "The suppression pepper value never appears in its log" 0 "$(grep -c 'dev-only-suppression-pepper-change-me' logs/prod-guard.log)"
LEAKED=0; for who in agent-ravi dpo-meera legal-asha dukaan-express ops-admin intern-dev; do
  n=$(grep -c "$(key_of $who)" logs/app.log logs/security-verify.log 2>/dev/null | awk -F: '{s+=$2} END {print s+0}'); LEAKED=$((LEAKED + n)); done
same "API keys written to any log" 0 "$LEAKED"
same "No generated default password in the app log" 0 "$(grep -c 'generated security password' logs/app.log)"
same "No .env file ever committed" "" "$(git log --all --name-only --format= 2>/dev/null | grep -E '(^|/)\.env$' | sort -u)"
same "Prompt log readable by its owner only" "-rw-------" "$(stat -f %Sp data/traces/llm-traces.jsonl 2>/dev/null)"
commit "Security day: API-key auth with roles (deny by default), identity from the caller, rate and size limits, security headers, prod guard, localhost-only ports, pinned images, Dependabot"
finish
