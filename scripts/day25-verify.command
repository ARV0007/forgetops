#!/bin/bash
# ForgetOps Day 25 check: ready for others. Double-click me in Finder. About 10 minutes, more on a slow connection
# (it downloads the newer Qdrant and Temporal).
NAME=day25
source "$(dirname "$0")/_common.sh"
trap 'bash canary/run.sh down' EXIT

step "1/5 Checking your tools"; check_tools

step "2/5 Running the tests"
run_tests
python3 -B demo/test_demo.py || bad "The demo's tests failed"
python3 -B canary/test_canary.py || bad "The canary's own tests failed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"

step "3/5 The newer Qdrant and Temporal"
start_services
ok "They start with the data of the older versions"
docker compose stop >/dev/null 2>&1
bash canary/run.sh all || bad "The canary is not content with the newer versions"
bash canary/run.sh down
ok "An invented customer is forgotten completely with them, too"

step "4/5 The page for the portfolio"
python3 -B demo/build.py demo/recording.json demo/replay.html || bad "Could not build the page"
ok "Built from your recording"

step "5/5 May strangers see all this?"
git add -A
git diff --cached --name-only | grep -qE '(^|/)\.env$|\.pem$|\.tfvars$|\.tfstate' && bad "A secret file would be committed"
commit "Day 25: ready for others (README, licence, a check of the whole history, newer Qdrant and Temporal)"
python3 -B scripts/check_public.py || bad "Not ready yet, see above. Don't make the repository public"
ok "No key, no secret file, no private path, no dead link"
open demo/replay.html
finish
