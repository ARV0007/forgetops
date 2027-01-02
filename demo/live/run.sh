#!/bin/bash
# The public demo on one machine: starts it, and after every visit throws the whole shop away and builds an empty one.
# Needs Docker, openssl and nothing else.
#   demo/live/run.sh              run until Ctrl+C, then clean up       http://localhost:8090
#   demo/live/run.sh down         remove everything except the downloaded AI models
# Settings (environment):
#   LIVE_SITE=name.example.org    HTTPS for this name on ports 80 and 443. The name must already point to this machine
#   LIVE_MODEL=qwen2.5:1.5b       which AI model
#   LIVE_IMAGE=forgetops:local    another image of the app. Without it: the one that deploy/chart/values.yaml names
set -uo pipefail
cd "$(dirname "$0")" || exit 1
umask 077
[ "$(id -u)" != 0 ] || { echo "Please not as root: the part that strangers reach would run as root, too."; exit 1; }
export LIVE_MODEL="${LIVE_MODEL:-qwen2.5:1.5b}" LIVE_SITE="${LIVE_SITE:-}" LIVE_USER="$(id -u):$(id -g)"
TAG=$(sed -n 's/^  tag: "\([0-9a-f]*\)".*/\1/p' ../../deploy/chart/values.yaml)
export LIVE_IMAGE="${LIVE_IMAGE:-ghcr.io/arv0007/forgetops:$TAG}"
[ -z "$LIVE_SITE" ] || export LIVE_PROXY=--behind-proxy
SHOP="postgres openbao qdrant temporal app"
dc() { docker compose -f compose.yml ${LIVE_SITE:+--profile site} "$@"; }
say() { echo "$(date '+%H:%M:%S')  $*"; }
random() { openssl rand -hex 32; }
hash() { printf %s "$1" | openssl dgst -sha256 -r | cut -d' ' -f1; }
ROUND=""
mkdir -p state/gate

secrets() { # new ones for every visitor; they exist only in this program, in the containers, and for the gate in state/
  DB_PASSWORD=$(random) OPENBAO_SEAL_KEY=$(random) OPENBAO_SECRET_ID=$(random) PEPPER=$(random)
  COMPANY=$(random) OPERATOR=$(random) APPROVER=$(random)
  API_KEYS="shop:COMPANY:$(hash "$COMPANY"),desk:OPERATOR:$(hash "$OPERATOR"),dpo:APPROVER:$(hash "$APPROVER")"
  export DB_PASSWORD OPENBAO_SEAL_KEY OPENBAO_SECRET_ID PEPPER API_KEYS
}

healthy() { dc exec -T gate python3 -c 'import urllib.request as u; exit(b"\"UP\"" not in u.urlopen("http://app:8085/actuator/health", timeout=20).read())' >/dev/null 2>&1; }

# Start some containers and wait until they are healthy. If not: say which one, and what it said itself.
start() {
  dc up -d --no-deps --wait --wait-timeout 180 "$@" >state/up.log 2>&1 && return 0
  say "Did not start: $*"
  tail -8 state/up.log
  dc ps -a --format '{{.Service}}: {{.Status}}' "$@"
  dc logs --tail 12 "$@"
  return 1
}

fresh_shop() {
  local began=$SECONDS
  rm -f state/gate/round.json
  secrets
  # shellcheck disable=SC2086
  dc rm -sfv $SHOP >/dev/null 2>&1
  # shellcheck disable=SC2086
  start postgres openbao qdrant temporal || return 1
  start app || return 1
  until healthy; do
    [ $((SECONDS - began)) -lt 400 ] || { say "The app did not become ready:"; dc logs --no-log-prefix --tail 15 app; return 1; }
    sleep 2
  done
  ROUND=$(openssl rand -hex 8)
  printf '{"round":"%s","keys":{"COMPANY":"%s","OPERATOR":"%s","APPROVER":"%s"}}' "$ROUND" "$COMPANY" "$OPERATOR" "$APPROVER" > state/round.new
  mv state/round.new state/gate/round.json            # there or not there, never half
  say "An empty shop is ready after $((SECONDS - began)) s"
}

used() { [ "$(head -c 64 state/gate/used 2>/dev/null)" = "$ROUND" ]; }   # only compared, never run

down() { secrets; docker compose -f compose.yml --profile site down --remove-orphans >/dev/null 2>&1; rm -f state/gate/round.json state/gate/used; }

up() {
  secrets
  rm -f state/gate/*
  say "Getting the images and the AI model $LIVE_MODEL (only the first time)"
  # shellcheck disable=SC2086
  dc pull -q --ignore-pull-failures $SHOP gate ollama ${LIVE_SITE:+web} >/dev/null 2>&1
  docker image inspect "$LIVE_IMAGE" >/dev/null 2>&1 || { say "No image $LIVE_IMAGE"; return 1; }
  dc run --rm --no-deps -T models || { say "Could not download the AI model"; return 1; }
  start ollama || return 1
  # shellcheck disable=SC2086
  start gate ${LIVE_SITE:+web} || return 1
  if [ -n "$LIVE_SITE" ]; then say "The address: https://$LIVE_SITE"; else say "The address: http://localhost:8090"; fi
}

if [ "${1:-}" = down ]; then down; exit; fi
trap 'echo; say "Cleaning up"; down; exit' INT TERM
up || { down; exit 1; }
failures=0
until fresh_shop; do failures=$((failures + 1)); [ $failures -lt 3 ] || { down; exit 1; }; done
sick=0 turn=0
while sleep 2; do
  if used; then say "A visit is over"; else
    # Does it still work? Only four bad answers in a row count: a busy shop must not be taken away from its visitor.
    turn=$((turn + 1)); [ $((turn % 8)) = 0 ] || continue
    if healthy; then sick=0; continue; fi
    sick=$((sick + 1)); [ $sick -ge 4 ] || continue
    say "The shop doesn't answer any more"
  fi
  sick=0
  until fresh_shop; do say "Trying again in 30 s"; sleep 30; done
done
