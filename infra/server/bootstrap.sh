#!/bin/bash
# Turns an empty Ubuntu server into a hardened one-node Kubernetes (k3s). cloud-init runs it once at the first start;
# running it again changes nothing that is already right. Log: /var/log/cloud-init-output.log
set -euo pipefail

# Version and fingerprint of k3s, pinned in Git (infra/server/k3s.lock): "<version> <sha256 of k3s-arm64>"
LOCK=${LOCK:-/opt/forgetops/k3s.lock}
read -r K3S_VERSION K3S_SHA256 < "$LOCK"
DISK=${DISK:-/dev/oracleoci/oraclevdb}
DATA=${DATA:-/var/lib/rancher}
K3S=${K3S:-/usr/local/bin/k3s}
FSTAB=${FSTAB:-/etc/fstab}
ETC=${ETC:-/etc/rancher}
MANIFESTS=${MANIFESTS:-/opt/forgetops/manifests}
WAIT_SECONDS=${WAIT_SECONDS:-900}

say() { echo "[forgetops] $*"; }
stop() { say "STOPPED: $*"; exit 1; }

data_disk() {
  say "Waiting for the data disk"
  local waited=0
  until [ -e "$DISK" ]; do
    [ "$waited" -lt "$WAIT_SECONDS" ] || stop "the data disk never appeared"
    sleep 5; waited=$((waited + 5))
  done
  # Format it ONLY if there is really nothing on it. After Oracle took a server back, this disk holds everything.
  # "No file system found" is not enough: blkid says the same about a disk it can't read, or one with partitions.
  # A new disk is all zeros, so look at the first 16 MB. Anything else on it: hands off, a human has to look.
  if [ "$(blkid -p -s LABEL -o value "$DISK" || true)" = forgetops-data ]; then
    say "This is our data disk, with data on it; keeping it"
  elif cmp -s -n 16777216 "$DISK" /dev/zero; then
    say "The disk is empty; formatting it"
    mkfs.ext4 -q -L forgetops-data "$DISK"
  else
    stop "the data disk is neither empty nor ours; not touching it"
  fi
  mkdir -p "$DATA"
  grep -q "LABEL=forgetops-data" "$FSTAB" || echo "LABEL=forgetops-data $DATA ext4 defaults,noatime,nofail,_netdev 0 2" >> "$FSTAB"
  mountpoint -q "$DATA" || mount "$DATA"
  mountpoint -q "$DATA" || stop "the data disk is not mounted"
  # The cluster remembers this server's own password. It has to survive with the cluster, or a replacement server
  # would be refused by its own Kubernetes ("Node password rejected").
  mkdir -p -m 700 "$DATA/node" "$ETC"
  [ -L "$ETC/node" ] || ln -s "$DATA/node" "$ETC/node"
}

firewall() {
  # Oracle's Ubuntu rejects everything but SSH with its own rules, also between containers. Add what Kubernetes needs
  # above them, and don't touch the others: they keep ordinary users away from the disks. (Never use ufw here.)
  local pods=10.42.0.0/16 services=10.43.0.0/16 rule changed=""
  for rule in "INPUT -s $pods -j ACCEPT" "INPUT -s $services -j ACCEPT" \
              "INPUT -p tcp -m multiport --dports 80,443 -j ACCEPT" \
              "FORWARD -s $pods -j ACCEPT" "FORWARD -d $pods -j ACCEPT"; do
    # shellcheck disable=SC2086
    iptables -C $rule 2>/dev/null || { iptables -I $rule; changed=yes; }
  done
  # Save only our own additions, before k3s starts: its rules change all the time and must not be frozen into a file.
  [ -z "$changed" ] || netfilter-persistent save
}

kubernetes() {
  if ! echo "$K3S_SHA256  $K3S" | sha256sum -c --status 2>/dev/null; then
    say "Downloading k3s $K3S_VERSION"
    curl -fsSL --connect-timeout 20 --retry 10 --retry-delay 10 --retry-all-errors -o "$K3S.new" \
      "https://github.com/k3s-io/k3s/releases/download/${K3S_VERSION/+/%2B}/k3s-arm64"
    # The expected fingerprint is written above and came from the project's own list. Anything else is not run.
    echo "$K3S_SHA256  $K3S.new" | sha256sum -c --status || { rm -f "$K3S.new"; stop "k3s has the wrong fingerprint"; }
    chmod 0755 "$K3S.new"
    mv "$K3S.new" "$K3S"
  fi
  ln -sf "$K3S" "$(dirname "$K3S")/kubectl"
  mkdir -p -m 700 "$DATA/k3s/server/logs"
  mkdir -p -m 700 "$DATA/k3s/server/manifests"
  cp "$MANIFESTS"/*.yaml "$DATA/k3s/server/manifests/"
  sysctl -q -p /etc/sysctl.d/90-kubelet.conf
  systemctl daemon-reload
  systemctl enable k3s
  systemctl restart k3s
}

data_disk
firewall
kubernetes
say "READY"
