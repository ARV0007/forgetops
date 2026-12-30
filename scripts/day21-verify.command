#!/bin/bash
# ForgetOps Day 21 check: the cloud server as code. No Oracle account needed, and nothing is created in any cloud.
# Double-click me in Finder. The first run downloads several hundred MB (OpenTofu, the Oracle plugin, k3s).
#  1. The version of k3s is pinned by its fingerprint.
#  2. The whole server is planned against a pretend Oracle. Anything that costs money is refused.
#  3. The first-start script runs on pretend servers, also with disks it must not touch.
#  4. The real k3s runs here with our settings, and we try to break its rules.
NAME=day21
source "$(dirname "$0")/_common.sh"
# Downloads break now and then (a reset connection, slow Wi-Fi): try again instead of giving up.
fetch() { curl -fsSL --connect-timeout 20 --retry 8 --retry-delay 5 --retry-all-errors "$1" -o "$2"; }
again() { local t; for t in 1 2 3 4; do "$@" && return 0; [ $t = 4 ] || { echo "    (attempt $t failed, trying again in 10 seconds)"; sleep 10; }; done; return 1; }
in_tools() { docker run --rm --network none forgetops-tools "$@"; }

step "1/6 Checking your tools"
command -v docker >/dev/null || bad "Docker not found"
if ! docker info >/dev/null 2>&1; then
  echo "  Docker isn't running, starting Docker Desktop..."; open -a Docker
  for i in $(seq 1 60); do docker info >/dev/null 2>&1 && break; sleep 2; done
fi
docker info >/dev/null 2>&1 || bad "Docker Desktop did not start within 2 minutes"
ok "Docker is running"

step "2/6 The pinned k3s"
VERSION="v1.36.8+k3s1"
FROM="https://github.com/k3s-io/k3s/releases/download/$(echo "$VERSION" | sed 's/+/%2B/')"
LOCK=infra/server/k3s.lock
fetch "$FROM/sha256sum-arm64.txt" logs/k3s-sums.txt || bad "Could not download the project's list of fingerprints. Is github.com reachable? (Try another network, for example your phone's hotspot.)"
SUM=$(awk '$2 == "k3s-arm64" { print $1 }' logs/k3s-sums.txt)
[ ${#SUM} = 64 ] || bad "The list has no fingerprint for k3s-arm64"
if [ -f "$LOCK" ]; then
  same "The fingerprint in Git is still the official one" "$VERSION $SUM" "$(cat "$LOCK")"
else
  fetch "$FROM/k3s-arm64" logs/k3s-arm64 || bad "Could not download k3s"
  same "The program has the official fingerprint" "$SUM" "$(shasum -a 256 logs/k3s-arm64 | cut -d' ' -f1)"
  rm -f logs/k3s-arm64
  echo "$VERSION $SUM" > "$LOCK"; ok "Pinned in $LOCK"
fi

step "3/6 The toolbox"
echo "    (the first time this takes a few minutes)"
again docker build -q -t forgetops-tools infra >/dev/null || { docker build --progress plain -t forgetops-tools infra 2>&1 | tail -30; bad "Could not build the toolbox"; }
if [ ! -f infra/.terraform.lock.hcl ]; then
  docker run --rm forgetops-tools cat .terraform.lock.hcl > infra/.terraform.lock.hcl && ok "Pinned Oracle's plugin by its fingerprints"
fi
expect "OpenTofu is the pinned version" "v1.13.11" "$(in_tools tofu version | head -1)"

step "4/6 The server, planned against a pretend Oracle"
in_tools tofu validate || bad "The configuration is not valid"
in_tools tofu fmt -check -diff -recursive || echo "  NOTE: formatting differs (harmless)"
in_tools tofu test || bad "The plan does not keep its promises"
ok "The plan keeps its promises"
in_tools python3 -B tests/test_free_check.py || bad "The cost guard has a hole"
ok "The cost guard refuses what isn't free"

step "5/6 The first start of the server"
in_tools bash tests/setup_test.sh || bad "The first-start text is wrong"
in_tools bash tests/bootstrap_test.sh || bad "The first-start script did something it must not do"

step "6/6 The real k3s with our settings"
IMAGE="rancher/k3s:$(echo "$VERSION" | tr + -)"
docker image inspect "$IMAGE" >/dev/null 2>&1 || again docker pull -q "$IMAGE" >/dev/null || bad "Could not download $IMAGE"
bash infra/tests/k3s_test.sh || bad "The cluster does not keep its rules"

[ -z "$(git ls-files infra | grep -E 'tfvars$|tfstate|\.out$')" ] || bad "Private files of the server are in Git"
if git log --format=%s | grep -q "^Day 21: the cloud server"; then
  commit "Day 21: downloads survive a bad connection and happen only once"
else
  commit "Day 21: the cloud server as code (OpenTofu, hardened k3s), refused if it isn't free"
fi
finish
