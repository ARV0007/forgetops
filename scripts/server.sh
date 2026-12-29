#!/bin/bash
# The real server in Oracle's cloud. Needs your Oracle account; see infra/README.md.
#   scripts/server.sh plan     show what would be created, and check that it is free (creates nothing)
#   scripts/server.sh apply    the same, then ask you, then create it
#   scripts/server.sh output   address and tunnel command of the running server
cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:/usr/local/bin:/Applications/Docker.app/Contents/Resources/bin:$PATH"
stop() { echo "$*"; exit 1; }
[ -f infra/terraform.tfvars ] || stop "infra/terraform.tfvars is missing. infra/README.md explains it step by step."
[ -f "$HOME/.oci/config" ]    || stop "$HOME/.oci/config is missing. infra/README.md explains it step by step."
docker info >/dev/null 2>&1   || stop "Docker isn't running."
docker build -q -t forgetops-tools infra >/dev/null || stop "Could not build the toolbox."
# Your key for Oracle is only lent to the container, read-only, under the same path as on your computer.
tools() { docker run --rm -i -v "$PWD/infra:/infra" -v "$HOME/.oci:$HOME/.oci:ro" -e HOME="$HOME" forgetops-tools "$@"; }

make_plan() {
  tools tofu plan -input=false -out=plan.out || stop "No plan."
  echo; tools sh -c 'tofu show -json plan.out | python3 -B free_check.py' || stop "Nothing was created."
}
case "${1:-}" in
  plan)  make_plan ;;
  apply) make_plan
         echo; printf 'Create exactly this in your Oracle account? Type yes: '; read -r answer
         [ "$answer" = yes ] || stop "Nothing was created."
         tools tofu apply -input=false plan.out ;; # the checked plan, not a new one
  output) tools tofu output ;;
  *) stop "Usage: scripts/server.sh plan | apply | output" ;;
esac
