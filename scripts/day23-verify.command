#!/bin/bash
# ForgetOps Day 23 check: everything GitHub will do on each push, first on this Mac. No GitHub account needed.
# Double-click me in Finder.
#  1. An empty company with real databases (and an answering machine instead of the AI model, to be fast).
#  2. The privacy check: every table and column of the real database is declared.
#  3. The canary person: spread everywhere, forgotten, and searched for in all raw files, past ForgetOps.
#  4. Two sabotages. If the checks don't notice them, they are worth nothing.
NAME=day23
source "$(dirname "$0")/_common.sh"
trap 'bash canary/run.sh down' EXIT
C() { bash canary/run.sh "$@"; }
psql_() { docker compose -p forgetops-canary exec -T postgres psql -U forgetops -d forgetops "$@"; }

step "1/7 Checking your tools"; check_tools
docker compose stop >/dev/null 2>&1; ok "Stopped the local services for now (their data stays)"

step "2/7 Running the tests"
run_tests
python3 -B canary/test_canary.py || bad "The canary's own tests failed"
python3 -B infra/tests/test_free_check.py || bad "The cost guard's tests failed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"

step "3/7 An empty company"
C up || bad "The canary's company did not start"

step "4/7 The privacy check"
C map || bad "The privacy map is not complete"

step "5/7 The canary person"
C walk || bad "The canary was found, or could not run"
ok "Nowhere to be found"

step "6/7 Sabotage 1: somebody adds a table with chats and tells nobody"
psql_ -qc "create table support_export (id int, note text)" || bad "Could not create the table"
OUT=$(C map); CODE=$?
[ $CODE != 0 ] && ok "The privacy check refuses" || bad "The privacy check did not notice a new table"
expect "...and says what to do" "New table support_export" "$OUT"
psql_ -qc "drop table support_export"
C map >/dev/null && ok "Without the table it is content again" || bad "The privacy check stays red"

step "7/7 Sabotage 2: a database that says 'deleted', deletes nothing, and hides it"
FORGETOPS_CHAOS_LYING_ERASER=returns.requests C restart || bad "The app did not start"
OUT=$(C walk); CODE=$?
echo "$OUT" | grep -E "FAIL|CANARY" | sed 's/^/    /'
[ $CODE != 0 ] && ok "The canary notices" || bad "The canary believed the liar"
expect "...and says where" "company_return_request" "$OUT"

[ -x mvnw ] || bad "mvnw is not executable, GitHub could not start it"
commit "Day 23: the canary person, a privacy check and GitHub Actions; deleted rows leave Postgres' files too; a delete is checked, not believed"
finish
