#!/bin/bash
# Runs server/bootstrap.sh against pretend servers: the "disk" is a file, and commands that would change this
# computer (mount, iptables, systemctl...) are small stand-ins that only write down what they were asked.
# Every pretend server gets a new folder, so nothing has to be deleted in between.
set -u
HERE="$(cd "$(dirname "$0")/.." && pwd)"
W=$(mktemp -d "${TMPDIR:-/tmp}/forgetops-bootstrap.XXXXXX") || exit 1
FAILED=0
check() { if eval "$2"; then echo "  OK  $1"; else echo "  FAIL $1"; FAILED=1; fi; }
stub() { printf '#!/bin/bash\n%s\n' "$2" > "$W/bin/$1"; chmod +x "$W/bin/$1"; }

mkdir "$W/bin" "$W/disks"
stub mountpoint '[ -e "$S/mounted" ]'
stub mount 'touch "$S/mounted"; echo "mount $*" >> "$S/calls"'
stub iptables 'a=$1; shift; if [ "$a" = -C ]; then grep -qxF -- "$*" "$S/rules"; else echo "$*" >> "$S/rules"; fi'
stub netfilter-persistent 'echo "netfilter $*" >> "$S/calls"'
stub systemctl 'echo "systemctl $*" >> "$S/calls"'
stub sysctl ':'
stub sleep ':'
stub curl 'while [ $# -gt 0 ]; do [ "$1" = -o ] && out=$2; url=$1; shift; done; echo "curl $url" >> "$S/calls"; cp "$W/download" "$out"'
export W S

new_server() { S=$(mktemp -d "$W/server.XXXXXX"); mkdir "$S/bin"; touch "$S/calls" "$S/rules" "$S/fstab"; }
new_disk() { DISK="$W/disks/$1"; truncate -s 60M "$DISK"; }
run() {
  PATH="$W/bin:$PATH" DISK="$DISK" DATA="$S/data" ETC="$S/etc" K3S="$S/bin/k3s" FSTAB="$S/fstab" LOCK="$W/lock" \
    MANIFESTS="$HERE/server" WAIT_SECONDS=10 bash "$HERE/server/bootstrap.sh" > "$S/out" 2>&1; CODE=$?
}
sum() { sha256sum "$1" | cut -d' ' -f1; }
line() { grep -n -- "$1" "$S/calls" | head -1 | cut -d: -f1; }
echo "pretend k3s" > "$W/download"
echo "v1.2.3+k3s1 $(sum "$W/download")" > "$W/lock"

echo "A new server with a new disk"
new_server; new_disk ours; run
check "finishes" '[ $CODE = 0 ] && grep -q READY "$S/out"'
check "formats the empty disk" '[ "$(blkid -p -s LABEL -o value "$DISK")" = forgetops-data ]'
check "mounts it at every start" '[ "$(grep -c forgetops-data "$S/fstab")" = 1 ]'
check "downloads the pinned version" 'grep -q "v1.2.3%2Bk3s1/k3s-arm64" "$S/calls"'
check "saves its firewall rules before k3s starts" '[ "$(line netfilter)" -lt "$(line "restart k3s")" ]'
check "keeps the server's own password on the data disk" '[ "$(readlink "$S/etc/node")" = "$S/data/node" ]'

echo "The same script again"
BEFORE=$(sum "$DISK"); : > "$S/calls"; run
check "changes nothing on the disk" '[ "$(sum "$DISK")" = "$BEFORE" ]'
check "downloads nothing, adds no rule twice" '! grep -q "curl\|netfilter" "$S/calls" && [ -z "$(sort "$S/rules" | uniq -d)" ]'
check "still has one line in fstab" '[ "$(wc -l < "$S/fstab")" -eq 1 ]'

echo "Oracle took the server away; a new one gets the old disk"
new_server; run
check "keeps every byte" '[ $CODE = 0 ] && [ "$(sum "$DISK")" = "$BEFORE" ] && grep -q "keeping it" "$S/out"'

refuses() {
  BEFORE=$(sum "$DISK"); new_server; run
  check "$1: stops and touches nothing" '[ $CODE != 0 ] && [ "$(sum "$DISK")" = "$BEFORE" ] && ! grep -q systemctl "$S/calls"'
}
echo "Disks it must not touch"
new_disk partitions; printf 'EFI PART' | dd of="$DISK" bs=1 seek=512 conv=notrunc 2>/dev/null;  refuses "A disk with partitions"
new_disk photos; mkfs.ext4 -q -L holiday-photos "$DISK";                                         refuses "Somebody else's disk"
new_disk one-byte; printf x | dd of="$DISK" bs=1 seek=9000000 conv=notrunc 2>/dev/null;          refuses "A disk with a single unknown byte"
DISK="$W/disks/unreadable"; mkdir "$DISK"; new_server; run
check "A disk that can't be read: stops" '[ $CODE != 0 ] && ! grep -q systemctl "$S/calls"'
DISK="$W/disks/none"; new_server; run
check "No disk at all: stops" '[ $CODE != 0 ] && grep -q "never appeared" "$S/out"'

echo "A k3s that isn't the pinned one"
new_disk ours2; echo "evil k3s" > "$W/download"; new_server; run
check "is thrown away and never started" '[ $CODE != 0 ] && [ -z "$(ls "$S/bin")" ] && ! grep -q "restart k3s" "$S/calls"'

if [ $FAILED = 0 ]; then echo "ALL OK"; else echo "SOMETHING FAILED (folder: $W)"; cat "$S/out"; exit 1; fi
