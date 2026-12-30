#!/bin/bash
# ForgetOps Day 22 check: the whole system in a real Kubernetes, deployed from Git. Everything runs on this Mac;
# no GitHub and no Oracle account needed. Double-click me in Finder.
#  1. The app becomes an image: not root, no secrets inside, refuses to start with development settings.
#  2. The chart is checked before it touches a cluster (rights, memory of the free server, versions).
#  3. Argo CD deploys it from a small Git server on this Mac.
#  4. A commit becomes a deployment. A change by hand is undone. A commit that wants more rights is refused.
#  5. Every program is killed: the data is still there. Then Priya is forgotten, inside the cluster, with the real AI.
NAME=day22
source "$(dirname "$0")/_common.sh"
source scripts/_cluster.sh
GIT_PID=""; WORK=""
cleanup() {
  [ -n "$GIT_PID" ] && kill "$GIT_PID" 2>/dev/null
  cluster_down
  case "$WORK" in "$PWD"/data/day22.??????) rm -rf "$WORK" ;; esac
}
export COPYFILE_DISABLE=1 # otherwise the Mac's tar adds hidden files, and Helm would read them as templates
trap cleanup EXIT
oops() { cluster_report; bad "$1"; }
mkdir -p data/cache

step "1/9 Checking your tools"; check_tools; check_ollama
MEM=$(docker info --format '{{.MemTotal}}')
[ "$MEM" -gt 5000000000 ] || bad "Docker has only $((MEM / 1000000000)) GB of memory; this needs 6 (Docker Desktop > Settings > Resources > Memory)"
docker compose stop >/dev/null 2>&1; ok "Stopped the local services for now (their data stays), to have enough memory"

step "2/9 The toolbox (Day 21's repairs)"
echo "    (downloads Oracle's plugin one last time: a few minutes)"
again docker build -q -t forgetops-tools infra >/dev/null || { docker build --progress plain -t forgetops-tools infra 2>&1 | tail -30; bad "Could not build the toolbox"; }
docker run --rm --network none forgetops-tools tofu test >/dev/null || bad "The server's plan does not keep its promises any more"
ok "The toolbox is built, and the server's plan still keeps its promises"

step "3/9 Running the unit tests"; run_tests

step "4/9 The app as an image"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
for v in one two; do
  again docker build -q --provenance=false --label version=$v -t forgetops:$v . >/dev/null || { docker build --progress plain -t forgetops:$v . 2>&1 | tail -30; bad "Could not build the image"; }
done
ok "Image built ($(docker image inspect forgetops:one --format '{{.Size}}' | awk '{ printf "%d MB", $1 / 1000000 }'))"
same "It doesn't run as root" 10001 "$(docker run --rm --entrypoint id forgetops:one -u)"
same "Secrets or project files inside" 0 "$(docker run --rm --entrypoint find forgetops:one /app -name '.env*' -o -name '*.md' -o -name '.git' | wc -l | tr -d ' ')"
OUT=$(docker run --rm --read-only --tmpfs /tmp -e SPRING_PROFILES_ACTIVE=prod forgetops:one 2>&1)
expect "Without real secrets it refuses to start" "Refusing to start with the prod profile" "$OUT"

step "5/9 The chart, before it touches a cluster"
have alpine/helm:4.3.3
HOST_IP=$(docker run --rm --entrypoint getent forgetops:one ahostsv4 host.docker.internal | awk 'NR==1 { print $1 }')
[ -n "$HOST_IP" ] || bad "Containers can't find this Mac"
# On this Mac: our own image, and the AI model outside the cluster (Ollama), as the only outside address allowed.
VALUES="{\"app\":{\"image\":\"forgetops\",\"settings\":{\"FORGETOPS_ADVERSARY_TURNS\":\"1\",\"FORGETOPS_LLM_CALLS_PER_MINUTE\":\"300\"}},\"ai\":{\"inCluster\":false,\"url\":\"http://$HOST_IP:11434\",\"address\":\"$HOST_IP/32\"}}"
echo '{}' > data/cache/values-server.json; printf '%s' "$VALUES" > data/cache/values-mac.json
for kind in server mac; do
  tar cf - deploy "data/cache/values-$kind.json" | docker run --rm -i --network none --entrypoint sh alpine/helm:4.3.3 -c "
    mkdir /tmp/p && cd /tmp/p && tar xf - && V=data/cache/values-$kind.json
    helm lint deploy/chart -f \$V >&2 && helm template forgetops deploy/chart -f \$V" > "data/cache/$kind.yaml" || bad "Helm can't read the chart ($kind)"
  tar cf - deploy/tests docker-compose.yml "data/cache/$kind.yaml" | docker run --rm -i --network none --entrypoint sh forgetops-tools -c "
    mkdir /tmp/p && cd /tmp/p && tar xf - && python3 -B deploy/tests/test_chart.py data/cache/$kind.yaml" || bad "The chart breaks a rule ($kind)"
done
ok "The chart keeps the rules, for the server and for this Mac"

step "6/9 A cluster, and Argo CD"
LOCK=deploy/argocd/version.lock
ARGO=v3.6.7
CACHED=data/cache/argocd-$ARGO.yaml
if [ ! -f "$LOCK" ]; then
  [ -s "$CACHED" ] || curl -fsSL --connect-timeout 20 --retry 8 --retry-delay 5 --retry-all-errors -o "$CACHED" \
    "https://raw.githubusercontent.com/argoproj/argo-cd/$ARGO/manifests/core-install.yaml" || bad "Could not download Argo CD's file. Try another network, for example your phone's hotspot."
  grep -q "quay.io/argoproj/argocd:$ARGO" "$CACHED" || bad "That isn't Argo CD $ARGO"
  echo "$ARGO $(shasum -a 256 "$CACHED" | cut -d' ' -f1)" > "$LOCK"; ok "Pinned Argo CD $ARGO in $LOCK"
fi
OTHERS=$(docker compose config --images | grep -E 'postgres|qdrant|temporal|openbao')
[ -s "$CACHED" ] && OTHERS="$OTHERS $(grep -oE 'image: .*' "$CACHED" | awk '{ print $2 }' | tr -d '"' | sort -u)"
for i in $OTHERS; do have "$i"; done
cluster_up
for i in forgetops:one forgetops:two; do into_cluster $i || bad "Could not hand the image to the cluster"; done
for i in $OTHERS; do into_cluster "$i" || echo "    (the cluster downloads $i itself)"; done

# The "GitHub" of this test: a repository with only deploy/ in it, served from this Mac.
WORK=$(mktemp -d "$PWD/data/day22.XXXXXX")
gitw() { git -C "$WORK/shop" -c user.name=day22 -c user.email=day22@localhost "$@"; }
set_tag() { python3 - "$WORK/shop/deploy/chart/values.yaml" "$1" <<'P'
import re, sys
s = open(sys.argv[1]).read()
new = re.sub(r'(?m)^  tag: .*$', f'  tag: "{sys.argv[2]}"', s, count=1)
open(sys.argv[1], "w").write(new)
P
}
push() { gitw add -A && gitw commit -qm "$1" && gitw push -q "$WORK/shop.git" main && REV=$(gitw rev-parse HEAD) || bad "Could not commit"; }
git init -q -b main "$WORK/shop" && git init -q --bare -b main "$WORK/shop.git" && cp -R deploy "$WORK/shop/" && set_tag one && push "version one"
python3 -B deploy/tests/git_server.py "$WORK/shop.git" 8099 & GIT_PID=$!
sleep 1; git ls-remote http://127.0.0.1:8099/shop.git >/dev/null || bad "The little Git server doesn't answer"

REPO="http://$HOST_IP:8099/shop.git" BRANCH=main VALUES="$VALUES" CACHE="$PWD/data/cache" deploy/install.sh || oops "The installation failed"
argo() { k get application forgetops -n argocd -o "jsonpath={$1}" 2>/dev/null; }
# Without the nudge Argo CD looks every 3 minutes by itself.
nudge() { k annotate application forgetops -n argocd argocd.argoproj.io/refresh=normal --overwrite >/dev/null 2>&1; }
deployed() { # the newest commit is running and everything is healthy
  local i s; nudge
  for i in $(seq 1 180); do
    s=$(argo '.status.sync.status} {.status.health.status} {.status.sync.revision')
    [ "$s" = "Synced Healthy $REV" ] && k rollout status deploy/forgetops -n forgetops --timeout=300s >/dev/null && return 0; [ $((i % 20)) = 0 ] && { echo "    ... $s"; nudge; }; sleep 5
  done
  oops "Not deployed after 15 minutes: $s"
}
echo "    (the first deployment takes a few minutes)"
deployed; ok "Argo CD deployed the commit ${REV:0:7}, and everything is healthy"
docker exec -d "$C" sh -c 'while true; do kubectl port-forward --address 0.0.0.0 -n forgetops svc/forgetops 18085:8085; sleep 1; done'
reach() { for i in $(seq 1 60); do curl -s -m 5 "$APP/actuator/health" | grep -q '"UP"' && return 0; sleep 2; done; oops "The app in the cluster doesn't answer"; }
reach; ok "The app answers"

step "7/9 Using it"
say() { json POST /api/v1/company/chat "$(python3 -c 'import json,sys; print(json.dumps({"customerRef":sys.argv[1],"message":sys.argv[2]}))' "$1" "$2")" >/dev/null; }
subject() { json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$1'][0]"; }
readable() { json GET "/api/v1/subjects/$1/records" | pj "sum(r['readable'] for r in d)"; }
say "cust-priya-$RUN" "Hi, I am Priya Sharma. My blue kurta arrived in the wrong size. Please call me on +91 98765 43210."
say "cust-rahul-$RUN" "Hello, this is Rahul Mehta. The parcel never came. My number is +91 90000 11111."
PID=$(subject "cust-priya-$RUN"); RID=$(subject "cust-rahul-$RUN")
[ -n "$PID" ] && [ -n "$RID" ] || oops "The shop in the cluster doesn't work"
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"support"}' >/dev/null
json POST "/api/v1/subjects/$RID/records" '{"field":"phone","value":"+91 90000 11111","purpose":"support"}' >/dev/null
json POST /api/v1/company/returns "{\"customerRef\":\"cust-priya-$RUN\",\"orderRef\":\"7731\",\"reason\":\"Wrong size\",\"pickupAddress\":\"14 MG Road, Indore\"}" >/dev/null
BEFORE_P=$(readable "$PID"); BEFORE_R=$(readable "$RID")
[ "$BEFORE_P" -ge 1 ] && [ "$BEFORE_R" -ge 1 ] || oops "No readable records to test with"
ok "Priya and Rahul are customers (the answers came from the AI model)"
same "Without a key nobody gets in" 401 "$(as_code "" GET /api/v1/subjects)"
LEAK=$(k get deploy,cm,pvc,svc -A -o yaml; cat "$WORK/shop/deploy/chart/values.yaml")
SECRET=$(k get secret forgetops -n forgetops -o 'jsonpath={.data.DB_PASSWORD}' | python3 -c 'import base64,sys; print(base64.b64decode(sys.stdin.read()).decode())')
[ ${#SECRET} = 64 ] || oops "Could not read the test cluster's password"
same "The database password outside its secret" 0 "$(printf %s "$LEAK" | grep -c "$SECRET")"

step "8/9 Git decides"
set_tag two; push "version two"; deployed
same "The commit is running" "forgetops:two" "$(k get pods -n forgetops -l app=forgetops --field-selector=status.phase=Running -o 'jsonpath={.items[0].spec.containers[0].image}')"
k scale deploy/qdrant -n forgetops --replicas=0 >/dev/null
for i in $(seq 1 60); do [ "$(k get deploy qdrant -n forgetops -o 'jsonpath={.spec.replicas}')" = 1 ] && break; sleep 2; done
same "Somebody switched Qdrant off by hand: it's back" 1 "$(k get deploy qdrant -n forgetops -o 'jsonpath={.spec.replicas}')"
cat > "$WORK/shop/deploy/chart/templates/evil.yaml" <<'Y'
apiVersion: rbac.authorization.k8s.io/v1
kind: ClusterRoleBinding
metadata: { name: evil }
roleRef: { apiGroup: rbac.authorization.k8s.io, kind: ClusterRole, name: cluster-admin }
subjects: [{ kind: ServiceAccount, name: default, namespace: forgetops }]
Y
push "a commit that wants to be admin"
for i in $(seq 1 60); do [ $((i % 10)) = 1 ] && nudge; S=$(k get application forgetops -n argocd -o yaml); case "$S" in *"not permitted in project"*) break ;; esac; sleep 3; done
case "$S" in *"not permitted in project"*) ok "A commit that wants more rights is refused" ;; *) oops "Argo CD did not refuse a commit that wants more rights" ;; esac
same "...and nothing was created" "" "$(k get clusterrolebinding evil --ignore-not-found -o name)"
rm "$WORK/shop/deploy/chart/templates/evil.yaml"; push "taken back"; deployed; ok "Taken back: everything is in order again"

step "9/9 Every program is killed, then Priya is forgotten"
k delete pods --all -n forgetops --wait=false >/dev/null; k delete pods --all -n forgetops-vault --wait=false >/dev/null; sleep 15
for n in "forgetops-vault openbao" "forgetops postgres" "forgetops qdrant" "forgetops temporal" "forgetops forgetops"; do
  set -- $n; k rollout status "deploy/$2" -n "$1" --timeout=300s >/dev/null || oops "$2 did not come back"
done
reach
same "Priya's records are still readable" "$BEFORE_P" "$(readable "$PID")"
same "Rahul's too" "$BEFORE_R" "$(readable "$RID")"
status() { as agent-ravi GET "/api/v1/subjects/$PID/erasure"; }
as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Please forget me"}' >/dev/null
for i in $(seq 1 30); do P=$(status); case "$P" in *DELETE_RETURNS*) break ;; esac; sleep 2; done
case "$P" in *DELETE_RETURNS*) ok "The plan knows her return, announced without Kafka" ;; *) oops "The plan misses her return" ;; esac
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (the erasure and the attack: a few minutes of model calls)"
S=""; for i in $(seq 1 240); do S=$(status | pj "d['state'] if d['finishedAt'] or d['state']=='BLOCKED' else ''" 2>/dev/null); [ -n "$S" ] && break; sleep 5; done
[ "$S" = COMPLETED ] || { status | cut -c1-1500; oops "Her erasure did not finish: ${S:-no answer after 20 minutes}"; }
ok "Her erasure finishes (COMPLETED)"
same "Her records can't be read any more" 0 "$(readable "$PID")"
same "Rahul's can" "$BEFORE_R" "$(readable "$RID")"
DUMP=$(k exec -n forgetops deploy/postgres -- pg_dump -U forgetops --data-only forgetops 2>/dev/null)
[ "$(printf %s "$DUMP" | grep -c "cust-rahul-$RUN")" -gt 0 ] && ok "(The search looks at the right place: it finds Rahul's customer number)" || bad "The search finds nothing at all, so it proves nothing"
same "Her phone number in the database" 0 "$(printf %s "$DUMP" | grep -c "98765 43210")"
same "Her address" 0 "$(printf %s "$DUMP" | grep -c "14 MG Road")"

commit "Day 22: the whole system in Kubernetes, deployed from Git by Argo CD; a small server needs no Kafka"
finish
