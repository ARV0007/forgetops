#!/bin/bash
# ForgetOps Day 2 check: data passports and lineage. Double-click me in Finder.
# Builds Priya's footprint across all 8 stores, asks "where does Priya live?",
# then shows that crypto-shredding alone leaves 6 of her 10 copies readable.
NAME=day02
source "$(dirname "$0")/_common.sh"

step "1/8 Checking your tools";            check_tools
step "2/8 Starting Postgres, OpenBao, Qdrant"; start_services
step "3/8 Running the unit tests";          run_tests
step "4/8 Building and starting the app";   start_app

step "5/8 Priya and Rahul use the company (data spreads)"
P=$(json POST /api/v1/subjects "{\"externalRef\":\"cust-priya-$RUN\"}" | pj "d['id']")
R=$(json POST /api/v1/subjects "{\"externalRef\":\"cust-rahul-$RUN\"}" | pj "d['id']")
[ ${#P} -eq 36 ] && [ ${#R} -eq 36 ] || bad "Could not create the two subjects"
json POST "/api/v1/subjects/$P/records" '{"field":"name","value":"Priya Sharma","purpose":"support"}' >/dev/null
json POST "/api/v1/subjects/$P/records" '{"field":"phone","value":"+91 98765 43210","purpose":"support"}' >/dev/null
json POST "/api/v1/subjects/$P/records" '{"field":"address","value":"12 MG Road, Indore","purpose":"delivery"}' >/dev/null
json POST "/api/v1/subjects/$R/records" '{"field":"phone","value":"+91 91234 56789","purpose":"support"}' >/dev/null
ok "4 encrypted fields stored (each got a passport automatically)"

P_RECS=$(json GET "/api/v1/subjects/$P/lineage" | pj "'\",\"'.join(p['id'] for p in d['copiesByStore']['postgres.personal_record'])")
R_RECS=$(json GET "/api/v1/subjects/$R/lineage" | pj "'\",\"'.join(p['id'] for p in d['copiesByStore']['postgres.personal_record'])")

P_CHAT=$(json POST /api/v1/passports "{\"subjectId\":\"$P\",\"store\":\"chat.transcripts\",\"locator\":\"chat-$RUN-priya/msg-1\",\"purpose\":\"support\"}" | pj "d['id']")
R_CHAT=$(json POST /api/v1/passports "{\"subjectId\":\"$R\",\"store\":\"chat.transcripts\",\"locator\":\"chat-$RUN-rahul/msg-1\",\"purpose\":\"support\"}" | pj "d['id']")
ok "Both chat messages registered"

derive() {  # derive STORE LOCATOR PURPOSE "id1","id2"
  json POST /api/v1/passports/derive "{\"store\":\"$1\",\"locator\":\"$2\",\"purpose\":\"$3\",\"sourcePassportIds\":[\"$4\"]}"
}
BACKUP=$(derive backups.postgres "backup-$RUN" backup "$P_RECS\",\"$R_RECS")
same "Nightly backup carries both people" 2 "$(echo "$BACKUP" | pj "len(d)")"
derive qdrant.support_chunks "chunk-$RUN-1" support "$P_CHAT" >/dev/null && ok "RAG chunk made from Priya's chat"
derive agent.memory "fact-$RUN-evening-calls" support "$P_CHAT" >/dev/null && ok "Agent memory fact made from Priya's chat"
derive logs.llm_traces "trace-$RUN-1" support "$P_CHAT" >/dev/null && ok "LLM trace log of Priya's chat"
SUMMARY=$(derive agent.summaries "weekly-$RUN" analytics "$P_CHAT\",\"$R_CHAT")
same "Weekly summary of both chats got one passport per person" 2 "$(echo "$SUMMARY" | pj "len(d)")"
S_IDS=$(echo "$SUMMARY" | pj "'\",\"'.join(p['id'] for p in d)")
CACHE=$(derive cache.answers "answer-$RUN-refund-status" support "$S_IDS")
same "Cached answer built from the summary carries both people" 2 "$(echo "$CACHE" | pj "len(d)")"

step "6/8 Where does Priya live?"
LIN=$(json GET "/api/v1/subjects/$P/lineage")
same "Priya's copies" 10 "$(echo "$LIN" | pj "d['totalCopies']")"
same "Stores holding Priya" 8 "$(echo "$LIN" | pj "len(d['copiesByStore'])")"
echo "$LIN" | pj "'\n'.join('    %-26s %d copy(ies)' % (k, len(v)) for k, v in d['copiesByStore'].items())"
curl -s "$APP/api/v1/subjects/$P/lineage.mmd" > logs/priya-lineage.mmd
expect "Mermaid map saved to logs/priya-lineage.mmd" "flowchart LR" "$(cat logs/priya-lineage.mmd)"

OCC=$(json GET "/api/v1/copies?store=agent.summaries&locator=weekly-$RUN")
expect "Reverse lookup: the summary holds Priya" "cust-priya-$RUN" "$OCC"
expect "Reverse lookup: the summary holds Rahul" "cust-rahul-$RUN" "$OCC"

DESC=$(json GET "/api/v1/passports/$P_CHAT/descendants")
same "Things made from Priya's chat message (any depth)" 5 "$(echo "$DESC" | pj "len(d)")"
same "The cached answer is 2 hops away" 2 "$(echo "$DESC" | pj "[x['depth'] for x in d if x['passport']['store']=='cache.answers'][0]")"

# Bodies are built with printf: macOS's bash 3.2 mangles \" inside "$(...)".
BODY=$(printf '{"subjectId":"%s","store":"s3.mystery","locator":"x","purpose":"support"}' "$P")
C=$(code POST /api/v1/passports "$BODY"); same "Unknown store is rejected" 400 "$C"
BODY='{"store":"cache.answers","locator":"x","purpose":"support","sourcePassportIds":["00000000-0000-0000-0000-000000000000"]}'
C=$(code POST /api/v1/passports/derive "$BODY"); same "Missing source passport is rejected" 404 "$C"
BODY=$(printf '{"subjectId":"%s","store":"chat.transcripts","locator":"chat-%s-priya/msg-1","purpose":"support"}' "$P" "$RUN")
C=$(code POST /api/v1/passports "$BODY"); same "Registering the same copy twice is rejected" 409 "$C"

step "7/8 Crypto-shred Priya: what can a key NOT reach?"
SHRED=$(json POST "/api/v1/subjects/$P/shred"); echo "  $SHRED"
same "Copies neutralized by destroying the key (3 records + backup)" 4 "$(echo "$SHRED" | pj "d['copiesNeutralized']")"
same "Copies STILL readable (chat, chunk, memory, trace, summary, cache)" 6 "$(echo "$SHRED" | pj "d['copiesStillLive']")"
echo "$(json GET "/api/v1/subjects/$P/lineage")" | pj "'\n'.join('    %-26s %s' % (k, ', '.join(p['status'] for p in v)) for k, v in d['copiesByStore'].items())"
FIRST_REC=$(echo "$P_RECS" | cut -d'"' -f1)
BODY=$(printf '{"store":"cache.answers","locator":"late-%s","purpose":"support","sourcePassportIds":["%s"]}' "$RUN" "$FIRST_REC")
C=$(code POST /api/v1/passports/derive "$BODY"); same "Nothing new can be derived from shredded data" 409 "$C"
same "Rahul's copies are all still LIVE" 5 "$(json GET "/api/v1/subjects/$R/lineage" | pj "d['copiesByStatus']['LIVE']")"
curl -s "$APP/api/v1/subjects/$P/lineage.mmd" > logs/priya-lineage-after-shred.mmd
ok "After-shred map saved to logs/priya-lineage-after-shred.mmd"

step "8/8 Saving the commit"
stop_app
commit "Day 2: data passports, taint propagation and lineage map"
finish
