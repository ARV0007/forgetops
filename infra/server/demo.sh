#!/bin/bash
# Runs once, as root, at the first start of a server that only shows the public demo.    demo.sh [NAME]
# Docker is installed already (see main.tf). Running it again repairs things and breaks nothing.
set -euo pipefail
HOME_DIR=/opt/forgetops/app
REPO=https://github.com/ARV0007/forgetops.git
SITE="${1:-}"

if [ -z "$SITE" ]; then
  # No name of our own: sslip.io answers 1-2-3-4.sslip.io with 1.2.3.4, so the address is its own name.
  IP=$(curl -fsS --retry 10 --retry-delay 5 --retry-all-errors https://checkip.amazonaws.com)
  [[ "$IP" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Could not find out the server's address"; exit 1; }
  SITE="${IP//./-}.sslip.io"
fi

# A user that may use Docker and nothing else. Nobody can log in as it.
id demo >/dev/null 2>&1 || useradd --system --create-home --shell /usr/sbin/nologin --groups docker demo
[ -d "$HOME_DIR/.git" ] || git clone -q --depth 1 "$REPO" "$HOME_DIR"
chown -R demo:demo "$HOME_DIR"
echo "LIVE_SITE=$SITE" > /opt/forgetops/demo.env
chmod 0755 /opt/forgetops
chmod 0644 /opt/forgetops/demo.env

systemctl daemon-reload
systemctl enable --now docker
systemctl enable forgetops-demo
systemctl restart --no-block forgetops-demo
echo "$(date -Is) READY. In some minutes: https://$SITE"
