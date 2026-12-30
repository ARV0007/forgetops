#!/bin/bash
# The demo: Priya writes to a shop, her data spreads, she is forgotten, and it is proven. Double-click me in Finder.
#   scripts/demo.command          live, with the real AI model (some minutes of waiting in between)
#   scripts/demo.command --fast   live, with an answering machine instead of the AI model (about a minute)
# It uses databases of its own and removes them at the end. Stop: Ctrl+C.
NAME=demo
source "$(dirname "$0")/_common.sh"
trap 'echo; echo "Cleaning up..."; bash canary/run.sh down' EXIT
step "Getting ready"
check_tools
if [ "${1:-}" = --fast ]; then export DEMO_PRETEND=yes; else export CANARY_AI=real; check_ollama; fi
docker compose stop >/dev/null 2>&1
JAR=target/forgetops-0.0.1-SNAPSHOT.jar
if [ ! -f "$JAR" ] || [ -n "$(find src pom.xml -newer "$JAR" -print | head -1)" ]; then
  echo "    building the app..."; ./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
fi
bash canary/run.sh up || bad "The shop did not start"
source logs/canary/keys
export DEMO_KEY_COMPANY="$CANARY_KEY_COMPANY" DEMO_KEY_OPERATOR="$CANARY_KEY_OPERATOR" DEMO_KEY_APPROVER="$CANARY_KEY_APPROVER"
( sleep 2; open "http://127.0.0.1:8090" ) &
step "The demo is open in your browser. This window has to stay open"
python3 -B demo/server.py
