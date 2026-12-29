#!/bin/bash
# Starts the pinned k3s with exactly our settings in Docker and tries to break the rules.
# Not the same as the real server: the kernel settings, the data disk and Oracle's firewall are not tested here.
set -u
cd "$(dirname "$0")/.." || exit 1
read -r VERSION _ < server/k3s.lock
C=forgetops-k3s-check
FAILED=0
ok()  { echo "  OK  $1"; }
bad() { echo "  FAIL $1"; [ -z "${2:-}" ] || echo "       got: $2"; FAILED=1; }
end() { docker rm -f -v "$C" >/dev/null 2>&1; }
k()   { docker exec -i "$C" kubectl "$@" 2>&1; }
has() { case "$3" in *"$2"*) ok "$1" ;; *) bad "$1" "$3" ;; esac; }
trap end EXIT; end

docker create --name "$C" --privileged --tmpfs /run --tmpfs /var/run --hostname forgetops --entrypoint sh \
  "rancher/k3s:${VERSION/+/-}" -c '
    S=/var/lib/rancher/k3s/server
    mkdir -p /etc/rancher/k3s $S/manifests $S/logs
    cp /staging/config.yaml /staging/admission.yaml /staging/audit.yaml /etc/rancher/k3s/
    cp /staging/baseline.yaml $S/manifests/
    exec k3s server --protect-kernel-defaults=false --disable=traefik,metrics-server' >/dev/null || exit 1
docker cp -q server "$C:/staging" && docker start "$C" >/dev/null || exit 1

for i in $(seq 1 90); do k get nodes | grep -q " Ready" && k get networkpolicy -n forgetops-vault | grep -q app-in && break; sleep 2; done
if ! k get nodes | grep -q " Ready"; then docker logs "$C" 2>&1 | tail -30; echo "k3s did not start"; exit 1; fi
ok "k3s ${VERSION} runs with our settings"
has "Secrets are encrypted" "Encryption Status: Enabled" "$(docker exec "$C" k3s secrets-encrypt status 2>&1)"

k create secret generic s -n forgetops --from-literal=v=NEEDLE-SECRET >/dev/null
k create configmap c -n forgetops --from-literal=v=NEEDLE-OPEN >/dev/null
sleep 2
disk() { docker exec "$C" sh -c "cat /var/lib/rancher/k3s/server/db/state.db* | grep -c -a $1"; }
[ "$(disk NEEDLE-OPEN)" -gt 0 ] && ok "(An ordinary setting can be read straight from the disk...)" || bad "The search on the disk finds nothing at all, so it proves nothing"
[ "$(disk NEEDLE-SECRET)" = 0 ] && ok "...a secret can't" || bad "A secret lies readable on the disk"
AUDIT=$(docker exec "$C" cat /var/lib/rancher/k3s/server/logs/audit.log)
has "The audit log knows who made the secret" '"resource":"secrets","namespace":"forgetops","name":"s"' "$AUDIT"
case "$AUDIT" in *NEEDLE-SECRET*) bad "The audit log holds the secret itself" ;; *) ok "...but not what is in it" ;; esac

for ns in default forgetops forgetops-vault; do
  has "A program that wants to be root is refused ($ns)" "violates PodSecurity" "$(k run root -n $ns --image=alpine:3.22 --dry-run=server)"
done

pod() { # namespace name
  cat <<Y
apiVersion: v1
kind: Pod
metadata: { name: $2, namespace: $1 }
spec:
  automountServiceAccountToken: false
  securityContext: { runAsNonRoot: true, runAsUser: 1000, seccompProfile: { type: RuntimeDefault } }
  containers:
    - name: c
      image: alpine:3.22
      command: [sh, -c, "nc -lk -p 8200 -e /bin/true & nc -lk -p 9999 -e /bin/true & sleep 3600"]
      securityContext: { allowPrivilegeEscalation: false, capabilities: { drop: [ALL] } }
Y
}
{ pod forgetops app; echo ---; pod forgetops-vault vault; } | k apply -f - >/dev/null
for p in "forgetops app" "forgetops-vault vault"; do
  set -- $p; k wait -n "$1" --for=condition=Ready "pod/$2" --timeout=180s >/dev/null
done
APP=$(k get pod app -n forgetops -o 'jsonpath={.status.podIP}'); VAULT=$(k get pod vault -n forgetops-vault -o 'jsonpath={.status.podIP}')
case "$APP$VAULT" in *.*.*.*.*) ;; *) bad "The two test programs did not start" "$(k get pods -A)"; k describe pods -n forgetops | tail -15; exit 1 ;; esac
sleep 10 # the rules are applied a moment after a program starts

from() { k exec -n "$1" "$2" -- nc -z -w 4 "$3" "$4" >/dev/null 2>&1; }
may()  { local t; for t in 1 2 3; do from "$2" "$3" "$4" "$5" && { ok "$1"; return; }; sleep 3; done; bad "$1"; }
not()  { if from "$2" "$3" "$4" "$5"; then bad "$1"; else ok "$1"; fi; }
may "The app reaches the vault"                        forgetops app "$VAULT" 8200
not "...but only its one door"                         forgetops app "$VAULT" 9999
not "The app can't reach the internet"                 forgetops app 1.1.1.1 443
may "The vault can (Oracle's key service is there)"    forgetops-vault vault 1.1.1.1 443
not "The vault can't walk into the app's room"         forgetops-vault vault "$APP" 8200
k exec -n forgetops app -- nslookup kubernetes.default.svc.cluster.local >/dev/null 2>&1 && ok "The app can look up names" || bad "The app can't look up names"

[ $FAILED = 0 ] && echo "ALL OK" || { echo "SOMETHING FAILED"; exit 1; }
