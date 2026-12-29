#!/bin/bash
# Stops ForgetOps's Docker services. All data is kept, since Day 20 the keys too.
cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:/usr/local/bin:/Applications/Docker.app/Contents/Resources/bin:$PATH"
docker compose stop
echo; echo "Services stopped. You can close this window."
