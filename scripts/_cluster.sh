# A real k3s in one Docker container, set up like the server (infra/server). For dayNN-verify scripts, after _common.sh.
C=forgetops-cluster
ARCH=$(uname -m | sed 's/x86_64/amd64/; s/aarch64/arm64/')
read -r K3S_VERSION _ < infra/server/k3s.lock
export KUBECTL="docker exec -i $C kubectl"
k() { docker exec -i "$C" kubectl "$@"; }
again() { local t; for t in 1 2 3 4; do "$@" && return 0; [ $t = 4 ] || { echo "    (attempt $t failed, trying again in 10 seconds)"; sleep 10; }; done; return 1; }
have() { docker image inspect "$1" >/dev/null 2>&1 || { echo "    downloading $1"; again docker pull -q "$1" >/dev/null; } || bad "Could not download $1"; }

cluster_down() { docker rm -f -v "$C" >/dev/null 2>&1; }

# Everything worth knowing when something goes wrong. Secrets are never printed.
cluster_report() {
  { echo "== argo"; k get application forgetops -n argocd -o yaml
    echo "== pods"; k get pods -A -o wide; k describe pods -n forgetops; k describe pods -n forgetops-vault
    echo "== events"; k get events -A --sort-by=.lastTimestamp | tail -60
    for p in "forgetops deploy/forgetops" "forgetops deploy/postgres" "forgetops deploy/qdrant" "forgetops deploy/temporal" "forgetops-vault deploy/openbao" "argocd deploy/argocd-repo-server" "argocd statefulset/argocd-application-controller"; do
      echo "== log $p"; k logs -n $p --tail=60; k logs -n $p --tail=30 --previous
    done
    echo "== k3s"; docker logs --tail 60 "$C"; } > "logs/${NAME}-cluster.log" 2>&1
  echo "  (details: logs/${NAME}-cluster.log)"
}

cluster_up() {
  have "rancher/k3s:${K3S_VERSION/+/-}"
  cluster_down
  docker create --name "$C" --privileged --tmpfs /run --tmpfs /var/run --hostname forgetops -p 127.0.0.1:8085:18085 \
    --entrypoint sh "rancher/k3s:${K3S_VERSION/+/-}" -c '
      S=/var/lib/rancher/k3s/server
      mkdir -p /etc/rancher/k3s $S/manifests $S/logs
      cp /staging/config.yaml /staging/admission.yaml /staging/audit.yaml /etc/rancher/k3s/
      cp /staging/baseline.yaml $S/manifests/
      exec k3s server --protect-kernel-defaults=false --disable=traefik,metrics-server' >/dev/null || bad "Could not create the cluster"
  docker cp -q infra/server "$C:/staging" && docker start "$C" >/dev/null || bad "Could not start the cluster"
  local i
  for i in $(seq 1 120); do
    k get nodes 2>/dev/null | grep -q " Ready" && k get networkpolicy -n forgetops-vault 2>/dev/null | grep -q app-in && break; sleep 2
  done
  k get nodes 2>/dev/null | grep -q " Ready" || { docker logs "$C" 2>&1 | tail -30; bad "The cluster did not start"; }
  local used; used=$(docker exec "$C" df -P /var/lib/rancher | awk 'NR==2 { sub("%", "", $5); print $5 }')
  [ "$used" -lt 85 ] || bad "Docker's disk is $used % full. Kubernetes stops working at 90. Free some space (docker system df shows what uses it)"
  ok "k3s $K3S_VERSION runs with the server's settings"
}

# Hand an image from this computer to the cluster, so it isn't downloaded twice.
into_cluster() {
  { docker save --platform "linux/$ARCH" "$1" 2>/dev/null || docker save "$1"; } |
    docker exec -i "$C" ctr -n k8s.io images import - >/dev/null 2>&1
}
