#!/bin/bash
# ForgetOps Day 4 check: the ghost-vector attack. Double-click me in Finder.
#  1. Priya chats with the support agent; the company backs up its vector DB.
#  2. An attacker copies Qdrant's raw disk and finds her phone, address and embedding.
#  3. The company "deletes" her the normal way. The API says she's gone. The disk says otherwise.
#  4. ForgetOps purges her properly. The attacker finds nothing; Rahul and Anjali are untouched.
NAME=day04
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210, preferably in the evening. I live at 12 MG Road, Indore."
RAHUL_MSG="Hello, this is Rahul Verma from Pune. My refund for order 4521 has not arrived yet. You can email me at rahul.v@example.com."

say() {
  local body
  body=$(python3 -c 'import json,sys; a=sys.argv[1:]; print(json.dumps({"customerRef":a[0],"message":a[1]}))' "$@")
  json POST /api/v1/company/chat "$body"
}
# grab NAME: copy Qdrant's raw disk (storage + snapshots) out of the container, like an attacker would
grab() {
  sleep 6   # Qdrant flushes to disk every 5 seconds
  rm -rf "data/forensics/$1"; mkdir -p "data/forensics/$1"
  docker compose cp qdrant:/qdrant/storage "data/forensics/$1/" >/dev/null 2>&1 || bad "Could not copy Qdrant's storage"
  docker compose cp qdrant:/qdrant/snapshots "data/forensics/$1/" >/dev/null 2>&1
  ok "Copied Qdrant's raw disk to data/forensics/$1 ($(du -sh "data/forensics/$1" | cut -f1))"
}
# scan NAME [needle...]: run the ghost scanner on a disk copy (probe = Priya's exact message)
scan() {
  local body
  body=$(python3 -c 'import json,sys; a=sys.argv[1:]; print(json.dumps({"evidence":a[0],"needles":a[2:],"probeText":a[1]}))' "$1" "$PRIYA_MSG" "${@:2}")
  json POST /api/v1/forensics/ghost-scan "$body"
}
report() {  # report SCAN_JSON
  echo "$1" | pj "'    scanned %d files (%.1f MB): %d text hit(s), %d vector hit(s)' % (d['filesScanned'], d['bytesScanned']/1e6, d['textFindings'], d['vectorFindings'])"
  echo "$1" | pj "'\n'.join('      %-6s %-16s in %s' % (f['kind'], f['what'][:16], f['file']) for f in d['findings'][:12])"
}

step "1/10 Checking your tools";               check_tools
step "2/10 Checking Ollama and the models";    check_ollama
step "3/10 Fresh start";                        fresh_start; rm -rf data/forensics; start_services
step "4/10 Running the unit tests";            run_tests
step "5/10 Building and starting the app";     start_app

step "6/10 Customers chat; the company backs up its vector database"
P="cust-priya-$RUN"; R="cust-rahul-$RUN"; A="cust-anjali-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:120]"
say "$R" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:120]"
say "$A" "Hi, my kurta also came in the wrong size. What should I do?" | pj "'    agent -> Anjali: ' + d['answer'][:120]"
BK=$(json POST /api/v1/company/backups); echo "  backup: $BK"
same "Nightly snapshot holds all three customers" 3 "$(echo "$BK" | pj "d['customersInside']")"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")

step "7/10 ATTACK #1: before any deletion"
grab before
S1=$(scan before "98765 43210" "12 MG Road"); report "$S1"
[ "$(echo "$S1" | pj "d['textFindings']")" -ge 1 ] && ok "Attacker finds Priya's phone/address on disk" || bad "Expected text findings before deletion"
[ "$(echo "$S1" | pj "d['vectorFindings']")" -ge 1 ] && ok "Attacker finds the embedding of Priya's message on disk" || bad "Expected a vector finding before deletion"

step "8/10 The usual way: delete through the API"
SOFT=$(json POST "/api/v1/subjects/$PID/erase/vectors" '{"mode":"SOFT_DELETE"}'); echo "  $SOFT" | cut -c1-260
same "Points still visible through the API" 0 "$(echo "$SOFT" | pj "d['pointsStillVisibleInApi']")"
QD=$(curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' \
  -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10,"with_payload":true}' "$P")")
same "Qdrant search for Priya returns" 0 "$(echo "$QD" | pj "len(d['result']['points'])")"
echo "  ...so the API says she is gone. Let's look at the disk."
echo "  ATTACK #2: after the API delete"
grab after-soft-delete
S2=$(scan after-soft-delete "98765 43210" "12 MG Road"); report "$S2"
[ "$(echo "$S2" | pj "d['textFindings']")" -ge 1 ] && ok "GHOST DATA: Priya's phone/address are STILL on disk" || bad "Expected ghost text after soft delete"
[ "$(echo "$S2" | pj "d['vectorFindings']")" -ge 1 ] && ok "GHOST VECTOR: Priya's embedding is STILL on disk" || bad "Expected a ghost vector after soft delete"

step "9/10 The ForgetOps way: purge"
PURGE=$(json POST "/api/v1/subjects/$PID/erase/vectors" '{"mode":"PURGE"}')
echo "$PURGE" | pj "'    rebuilt %s -> %s, copied %d other point(s), deleted %d snapshot(s), new clean snapshot %s' % (d['purge']['oldPhysical'], d['purge']['newPhysical'], d['purge']['pointsCopied'], len(d['purge']['snapshotsDeleted']), d['purge']['replacementSnapshot'])"
same "Passports marked ERASED (her chunk + everyone's old snapshot copy)" 4 "$(echo "$PURGE" | pj "d['passportsErased']")"
echo "  ATTACK #3: after the purge"
grab after-purge
S3=$(scan after-purge "98765 43210" "12 MG Road"); report "$S3"
same "Text findings for Priya" 0 "$(echo "$S3" | pj "d['textFindings']")"
same "Vector findings for Priya" 0 "$(echo "$S3" | pj "d['vectorFindings']")"
CTRL=$(python3 -c 'import json; print(json.dumps({"evidence":"after-purge","needles":["rahul.v@example.com"]}))')
CTRL=$(json POST /api/v1/forensics/ghost-scan "$CTRL")
[ "$(echo "$CTRL" | pj "d['textFindings']")" -ge 1 ] && ok "Control: Rahul's data is still on disk (he never asked to be forgotten)" || bad "Rahul's data should still be there"
same "Points left in the collection (Rahul + Anjali)" 2 "$(json GET /api/v1/company/state | pj "d['vectorPoints']")"
same "Rahul is still searchable" 1 "$(curl -s -X POST http://localhost:6343/collections/support_chunks/points/scroll -H 'Content-Type: application/json' -d "$(printf '{"filter":{"must":[{"key":"customer_ref","match":{"value":"%s"}}]},"limit":10,"with_payload":true}' "$R")" | pj "len(d['result']['points'])")"

step "10/10 Lineage and commit"
LIN=$(json GET "/api/v1/subjects/$PID/lineage")
echo "$LIN" | pj "'\n'.join('    %-24s %s' % (k, ', '.join(p['status'] for p in v)) for k, v in d['copiesByStore'].items() if k in ('qdrant.support_chunks','backups.qdrant'))"
same "Priya's vector copies still LIVE" 0 "$(echo "$LIN" | pj "len([p for k in ('qdrant.support_chunks','backups.qdrant') for p in d['copiesByStore'].get(k,[]) if p['status']=='LIVE'])")"
echo "  Her other copies (chat, memory, cache, traces) are still LIVE: that's Days 5-6."
stop_app
commit "Day 4: ghost-vector attack and Qdrant purge (rebuild, alias swap, snapshot cleanup)"
finish
