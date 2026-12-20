#!/bin/bash
# Stops ForgetOps's Docker services. Data in Postgres and Qdrant is kept.
# Note: OpenBao runs in dev mode, so stopping it forgets every key (= everyone is shredded).
cd "$(dirname "$0")/.." || exit 1
export PATH="/opt/homebrew/bin:/usr/local/bin:/Applications/Docker.app/Contents/Resources/bin:$PATH"
docker compose stop
echo; echo "Services stopped. You can close this window."
