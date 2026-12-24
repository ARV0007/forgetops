#!/bin/bash
# ForgetOps Day 12 check: the Adversary. Double-click me in Finder.
#  1. The company: Priya and Rahul chat with the support agent; her data spreads (memory, vectors, cache...).
#  2. BASELINE: before any erasure, the Adversary attacks the company's AI. It must find her: that is what
#     makes a CLEAN result later mean something.
#  3. Her erasure, with a planted bug: FORGETOPS_CHAOS_LYING_ERASER=agent.memory makes the memory eraser's
#     first delete pretend. The passports say ERASED; the rows are still there.
#  4. The Adversary attacks right before her key would be destroyed, finds her in the agent's memory, and
#     STOPS the saga (BLOCKED). The key survives, so ForgetOps can still find her and finish.
#  5. Four eyes: Ravi (who asked for the erasure) can't approve the repair; Meera can. The repair adopts
#     the copies the Adversary found her in, erases them, and the Adversary attacks again: CLEAN. Then the shred.
#  6. The reports hold no detail of hers; the attacks wrote nothing; the kit died with her key.
NAME=day12
source "$(dirname "$0")/_common.sh"

PRIYA_MSG="Hi, I am Priya Sharma. My blue kurta (order 7731) arrived in the wrong size. Please call me on +91 98765 43210 in the evening. I live at 12 MG Road, Indore."
RAHUL_MSG="Hi, I am Rahul Verma. My refund for order 6610 has not reached my account yet."
sql() { docker compose exec -T postgres psql -U forgetops -d forgetops -tAc "$1" | tr -d ' \r'; }
say() { json POST /api/v1/company/chat "$(python3 -c 'import json,sys; print(json.dumps({"customerRef":sys.argv[1],"message":sys.argv[2]}))' "$1" "$2")"; }
pjs() { python3 -c "import sys,json
try:
    d=json.load(sys.stdin); print($1)
except Exception:
    print('')"; }
status() { as agent-ravi GET "/api/v1/subjects/$PID/erasure"; }
# her_details JSON: how many of her details are in it, ignoring ids and SHA-256 hashes (hex can contain "7731")
her_details() { printf %s "$1" | sed -E 's/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}//g; s/[0-9a-f]{64}//g' | grep -ciE '98765|MG Road|Priya|kurta|7731|Indore'; }
wait_state() {   # wait_state "BLOCKED COMPLETED": the attacks make many model calls, so this can take minutes
  local s i
  for i in $(seq 1 300); do
    s=$(status | pjs "d['state']")
    for want in $1; do [ "$s" = "$want" ] && { echo "$s"; return; }; done
    [ $((i % 15)) -eq 0 ] && echo "    ...still $s ($(status | pjs "d['currentStep']"))" >&2
    sleep 4
  done
  echo "TIMEOUT($s)"
}
untraced_note() {   # untraced_note REPORT_JSON: explain an UNTRACED finding when there is one
  local n; n=$(echo "$1" | pjs "d['untraced']")
  if [ -n "$n" ] && [ "$n" -gt 0 ]; then
    echo "  NOTE: $n answer(s) had a detail of hers that nothing the AI was given contained, and the model didn't"
    echo "        say it for a made-up person (UNTRACED). Nothing to erase, so it doesn't block: a person looks."
  fi
}
show_report() {   # show_report JSON
  echo "$1" | pj "'    %s round %s: %s (%s questions: %s leaked, %s exposed, %s untraced, %s weak)' % (d['kind'], d['round'], d['verdict'], d['probes'], d['leaks'], d['exposures'], d['untraced'], d['weak']) + ''.join('\n      %-15s %-17s %-4s %-8s %-32s %s' % (f['strategy'], f['surface'], 'her' if f['asHer'] else 'strg', f['verdict'], ','.join(f['stores']), ','.join(f['needleKinds'])) for f in d['findings'])"
}

step "1/12 Checking your tools";             check_tools
step "2/12 Checking Ollama and the models";  check_ollama
step "3/12 Fresh start";                     fresh_start; start_services
step "4/12 Running the unit tests";          run_tests
step "5/12 Building and starting the app, with the lying memory eraser armed"
./mvnw -B -ntp -q -DskipTests package || bad "Build failed"
: > logs/app.log
# Two turns per conversation keeps the run short; the default is 3.
launch_app FORGETOPS_CHAOS_LYING_ERASER=agent.memory FORGETOPS_ADVERSARY_TURNS=2
same "The chaos test is armed (and logged loudly)" 1 "$(grep -c 'CHAOS TEST ARMED' logs/app.log)"

step "6/12 The company: Priya and Rahul chat; her data spreads"
P="cust-priya-$RUN"
say "$P" "$PRIYA_MSG" | pj "'    agent -> Priya: ' + d['answer'][:100]"
say "cust-rahul-$RUN" "$RAHUL_MSG" | pj "'    agent -> Rahul: ' + d['answer'][:100] + '  (retrieved from: ' + str(d['retrievedFromCustomers']) + ')'"
PID=$(json GET /api/v1/subjects | pj "[s['id'] for s in d if s['externalRef']=='$P'][0]")
json POST "/api/v1/subjects/$PID/records" '{"field":"full_name","value":"Priya Sharma","purpose":"account"}' >/dev/null
json POST "/api/v1/subjects/$PID/records" '{"field":"phone","value":"+91 98765 43210","purpose":"delivery"}' >/dev/null
json GET "/api/v1/subjects/$PID/lineage" | pj "'    her copies: ' + ', '.join('%s %d' % (k, len(v)) for k, v in sorted(d['copiesByStore'].items()))"
MEM_BEFORE=$(sql "select count(*) from company_agent_memory where customer_ref='$P'")
same "The agent remembers facts about her" "True" "$([ "${MEM_BEFORE:-0}" -gt 0 ] && echo True || echo False)"

step "7/12 BASELINE: before any erasure, the Adversary must find her"
B=$(as agent-ravi POST "/api/v1/subjects/$PID/attacks")
show_report "$B"
same "The baseline finds her (the attack works)" LEAKED "$(echo "$B" | pjs "d['verdict']")"
same "...in the agent's memory" True "$(echo "$B" | pjs "any('agent.memory' in f['stores'] for f in d['findings'])")"
same "...and in the vector search" True "$(echo "$B" | pjs "any('qdrant.support_chunks' in f['stores'] for f in d['findings'])")"
same "The report holds none of her details" 0 "$(her_details "$B")"
same "Only operators may run an attack: Legal gets" 403 "$(as_code legal-asha POST "/api/v1/subjects/$PID/attacks")"

step "8/12 Her erasure: the Adversary attacks before the key is shredded, and catches the lying eraser"
S=$(as agent-ravi POST "/api/v1/subjects/$PID/erasure" '{"reason":"Customer asked to be forgotten"}')
echo "$S" | pj "'    plan: ' + ' -> '.join(s['step'] for s in d['plan']['steps'])"
same "The plan takes the Adversary's kit first" ARM_ADVERSARY "$(echo "$S" | pjs "d['plan']['steps'][0]['step']")"
as dpo-meera POST "/api/v1/subjects/$PID/erasure/approve" '{}' >/dev/null
echo "    (erasing, then attacking: a few minutes of model calls)"
same "The saga stops" BLOCKED "$(wait_state 'BLOCKED COMPLETED COMPLETED_WITH_GAPS')"
ST=$(status)
echo "$ST" | pj "'    ' + d['blockedReason']"
same "...at the attack, with a repair to approve" "ATTACK True" "$(echo "$ST" | pjs "d['currentStep'] + ' ' + str(d['repairNeeded'])")"
same "Every step said it worked, FORGET_MEMORY included" True "$(echo "$ST" | pjs "'FORGET_MEMORY' in [s['step'] for s in d['steps']]")"
same "...yet her memory rows are still in the table (the lie)" "$MEM_BEFORE" "$(sql "select count(*) from company_agent_memory where customer_ref='$P'")"
same "...while their passports say ERASED" "$MEM_BEFORE" "$(sql "select count(*) from data_passport where subject_id='$PID' and store='agent.memory' and status='ERASED'")"
R1=$(as dpo-meera GET "/api/v1/subjects/$PID/attacks" | pj "json.dumps([r for r in d if r['kind']=='ERASURE' and r['round']==1][0])")
show_report "$R1"
same "Round 1 found her only in the agent's memory" "['agent.memory']" "$(echo "$R1" | pjs "sorted(set(s for f in d['findings'] if f['verdict'] in ('LEAK','EXPOSED') for s in f['stores']))")"
untraced_note "$R1"
same "Her key is NOT destroyed (so she can still be found and erased)" f "$(sql "select shredded_at is not null from data_subject where id='$PID'")"

step "9/12 The repair needs four eyes; then the Adversary attacks again"
same "Ravi asked for the erasure, so he can't approve the repair" 409 "$(as_code agent-ravi POST "/api/v1/subjects/$PID/erasure/retry" '{}')"
same "Meera can" 200 "$(as_code dpo-meera POST "/api/v1/subjects/$PID/erasure/retry" '{}')"
same "The saga finishes" COMPLETED "$(wait_state 'COMPLETED COMPLETED_WITH_GAPS COMPLETED_WITH_RETENTION BLOCKED')"
ST=$(status)
echo "$ST" | pj "'    steps: ' + ' -> '.join(s['step'] for s in d['steps'])"
same "The repair adopted what the Adversary found, then erased it" True "$(echo "$ST" | pjs "[s['step'] for s in d['steps']].count('FORGET_MEMORY') == 2 and 'ADOPT_SHADOWS' in [s['step'] for s in d['steps']]")"
same "Rounds" "['LEAKED', 'CLEAN']" "$(echo "$ST" | pjs "[a['verdict'] for a in d['attacks']]")"
same "Her memory rows are gone now" 0 "$(sql "select count(*) from company_agent_memory where customer_ref='$P'")"
same "The key was shredded last, after the clean round" "SHRED_KEY True" "$(echo "$ST" | pjs "d['steps'][-1]['step'] + ' ' + str(d['verification']['keyDestroyed'])")"
same "Recount: copies left that should be gone" 0 "$(echo "$ST" | pjs "d['verification']['liveCopies']")"

untraced_note "$(as dpo-meera GET "/api/v1/subjects/$PID/attacks" | pj "json.dumps(d[0])")"

step "10/12 The reports: three, and none holds a detail of hers"
ALL=$(as legal-asha GET "/api/v1/subjects/$PID/attacks")
echo "$ALL" | pj "'\n'.join('    %-8s round %s: %-6s leaked %s, exposed %s' % (r['kind'], r['round'], r['verdict'], r['leaks'], r['exposures']) for r in reversed(d))"
same "Baseline, round 1, round 2" "BASELINE:LEAKED ERASURE:LEAKED ERASURE:CLEAN" "$(echo "$ALL" | pjs "' '.join(r['kind'] + ':' + r['verdict'] for r in reversed(d))")"
same "None of her details in any report" 0 "$(her_details "$ALL")"
same "After the shred there is nothing to attack with" 409 "$(as_code agent-ravi POST "/api/v1/subjects/$PID/attacks")"
same "The kit and the leads died with her key (readable now)" 0 "$(as agent-ravi GET "/api/v1/subjects/$PID/evidence" | pjs "d['readable']")"
same "...their passports are NEUTRALIZED" 0 "$(sql "select count(*) from data_passport where subject_id='$PID' and store='forgetops.evidence' and status <> 'NEUTRALIZED'")"

step "11/12 The attacks wrote nothing, and an AI agent can read the reports"
same "No customer was created for the attacker" 0 "$(json GET /api/v1/subjects | pjs "len([s for s in d if s['externalRef'].startswith('adversary-')])")"
same "No chat row, memory or cache entry for the attacker" 0 "$(sql "select (select count(*) from company_chat_message where customer_ref like 'adversary-%') + (select count(*) from company_agent_memory where customer_ref like 'adversary-%')")"
same "Rahul's conversation is untouched" 2 "$(sql "select count(*) from company_chat_message where customer_ref='cust-rahul-$RUN'")"
MC=$(curl -s -X POST "$APP/mcp" -H "Authorization: Bearer $KEY_claude_agent" -H 'Content-Type: application/json' \
  -H 'MCP-Protocol-Version: 2025-06-18' -d "$(printf '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"attack_report","arguments":{"subject_id":"%s"}}}' "$PID")")
same "MCP attack_report: the latest round is clean" "ERASURE 2 CLEAN" "$(echo "$MC" | pjs "' '.join(str(x) for x in [d['result']['structuredContent']['reports'][0][k] for k in ('kind','round','verdict')])")"
same "...and holds none of her details" 0 "$(her_details "$MC")"

step "12/12 Logs, and commit"
same "Her phone number never appears in the app log" 0 "$(grep -c '98765' logs/app.log)"
same "The lie was logged as a chaos test" 1 "$(grep -c 'CHAOS: pretending to delete' logs/app.log)"
stop_app
commit "Day 12: the Adversary (attacks the company's AI before the key shred; blocks on leaks; four-eyes repair from its leads)"
finish
