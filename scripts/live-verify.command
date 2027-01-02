#!/bin/bash
# The public demo: checks everything that can be checked without a server, and commits. Double-click me in Finder.
# The containers themselves are tried by a robot on GitHub, after scripts/push.command.
NAME=live
source "$(dirname "$0")/_common.sh"
step "1/3 The demo's own tests"
check_tools
python3 -B demo/test_demo.py || bad "The demo's tests failed"
python3 -B demo/live/test_gate.py || bad "The gate's tests failed"
python3 -B benchmark/test_benchmark.py || bad "The benchmark's tests failed"
bash -n demo/live/run.sh infra/server/demo.sh || bad "A script has a mistake"
env DB_PASSWORD=x OPENBAO_SEAL_KEY=x OPENBAO_SECRET_ID=x PEPPER=x API_KEYS=x LIVE_IMAGE=x LIVE_MODEL=x LIVE_USER=x \
  docker compose -f demo/live/compose.yml config -q || bad "Docker doesn't understand compose.yml"
ok "Queue, limits, reset and words"
step "2/3 The server's plan, with and without the demo"
docker build -q -t forgetops-tools infra >/dev/null || bad "Could not build the toolbox"
docker run --rm --network none forgetops-tools sh -c 'tofu validate && tofu test && python3 -B tests/test_free_check.py && bash tests/setup_test.sh' || bad "The server's plan is wrong"
ok "Still free, and only 80 and 443 are open"
step "3/3 Nothing secret in it"
python3 -B scripts/check_public.py || bad "Something must not be published"
commit "A live demo for everybody: one visitor at a time, and a new shop after each"
finish
