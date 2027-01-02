# Worklog

## 2026-12-20 (Day 1)
- Chose the idea: ForgetOps, provable right-to-erasure for AI systems (free stack, 25 days).
- Created the project at ~/Documents/Coding/forgetops.
- Implemented crypto-shredding with OpenBao Transit + AES-GCM envelope encryption.
- Unit tests: EnvelopeCipherTest, InMemoryKeyVaultTest, CryptoShreddingFlowTest (Priya shredded, Rahul untouched).
- End-to-end check script: scripts/day01-verify.command.
- Next (Day 2): data passports and the "where does Priya live?" lineage query.
- Verified on the Mac: 15/15 tests, full crypto-shredding demo, STATUS: VERIFIED (commit 71f105a).
- Renamed the project to ForgetOps (codename Vismriti) and re-verified.

## 2026-12-20 (Day 2, same evening)
- Data passports, store registry, taint propagation, lineage map + Mermaid, reverse lookup, recursive descendants.
- Shred now reports neutralized vs still-live copies (demo: 4 neutralized, 6 still readable).
- Tests: LineageServiceTest (8) + 2 new flow tests; shared fakes in testsupport/Fakes.
- Verify script: scripts/day02-verify.command.
- Next (Day 3): the "realistic company", a support agent (Ollama) that writes chunks, memory, summaries, cache and traces, registering passports itself.

## 2026-12-21 (Day 3)
- Built the demo company "Dukaan Express": Ollama support agent with RAG (Qdrant), memory extraction, answer cache, JSON-lines LLM traces and a daily summary.
- Every write goes through ForgetOpsClient, so passports are created automatically, including cross-customer taint through retrieval and caching.
- Tests: SupportAgentTest (7). Total 32.
- Verify script: scripts/day03-verify.command (real LLM).
- Next (Day 4): ghost-vector attack. Show that a soft delete in Qdrant can leave recoverable data, then purge properly.

## 2026-12-21 (Day 4)
- Measured Qdrant's real delete behaviour first (ghost payload in WAL and payload pages, ghost vector in mmap, snapshots outlive collections).
- Built the purge (alias-based rebuild and swap, snapshot cleanup, clean replacement snapshot), the ghost scanner (text + vector membership inference) and the vector erasure API.
- Tests: +14 (VectorErasureServiceTest 7, GhostScannerTest 5, QdrantVectorStoreTest 2).
- Verify script: scripts/day04-verify.command (attack before, after soft delete, after purge).
- Next (Day 5): Temporal. A forward-only erasure saga with a dry-run plan and human approval; kill the worker mid-erasure and watch it resume.

## 2026-12-22 (Day 5)
- Fixed the Day 4 test compile error (package-private `nextVersion` test moved to `com.forgetops.vector`); Day 4 verified (commit 7f7da8e).
- Added Temporal (dev server in Docker, SDK 1.42.0) and built the forward-only erasure saga: dry-run plan, approval with the four-eyes rule, reject, 7-day expiry, retries then BLOCKED + human retry, final recount, honest COMPLETED_WITH_GAPS.
- Erase steps as idempotent beans: PURGE_VECTORS and SHRED_KEY (always last).
- Chaos switch for the kill test: crash after a step's work, before Temporal is told.
- Tests: +12 (ErasureWorkflowTest 8, ErasureSagaTest 4).
- Verify script: scripts/day05-verify.command (dry run, safety rules, rejection, kill-and-resume, exactly-one rebuild).
- Next (Day 6): Surgeon v1. Erasers for chat, memory, cache, traces and summaries, so Priya's erasure ends COMPLETED.

## 2026-12-22 (Day 6)
- Day 5 verified (commit 1baf7ec, 58 tests): kill-and-resume worked, Qdrant rebuilt exactly once.
- Built the Surgeon: connector SPI implemented by the company, exclusive-vs-shared surgery, needles from decrypted records + her own messages, read-back verification, crash-safe trace file rewrite, transactional summary rebuild.
- Priya's erasure now runs 7 steps and ends COMPLETED, with a before/after leak report across chat, memory, cache, summaries, traces and vectors.
- Tests: +14 new (RedactionTest 4, NeedleFinderTest 3, SurgeonEraserTest 4, TraceLogTest 3), ErasureSagaTest rewritten.
- Verify script: scripts/day06-verify.command.
- Next (Day 7): Cartographer agent. Scan the stores for copies nobody registered a passport for.

## 2026-12-22 (Day 7)
- Day 6 verified (commit 5bf3a69, 72 tests): leak report 35 → 0 across chat, memory, cache, summary, traces and vectors.
- Built the Cartographer: LLM + regex discovery of unregistered tables/files, a hunt for untracked copies with needle weights (UNIQUE/QUASI/WEAK) and CONFIRMED/POSSIBLE matches, adoption with DISCOVERED passports that also follows descendants, and ADOPT_SHADOWS as the saga's first step.
- Demo: Rahul mentions Priya in his own message; marketing exports a CRM table and a CSV. The erasure cleans Rahul's message and reports the two unreachable places as gaps.
- Tests: +8 (ClassifierTest 4, CartographerTest 4).
- Verify script: scripts/day07-verify.command.
- Next (Day 8): Tracer agent. Paraphrased copies ("the lady from Indore with the blue kurta") via embeddings + an LLM judge.

## 2026-12-22 (Day 8)
- Day 7 verified (commit 625ba34, 80 tests): the LLM classified all three places correctly; the hunt found Priya even in an LLM-written memory fact.
- Built the Tracer: embeddings narrow every sentence in every store down to look-alikes, an LLM judge decides, guardrails (verbatim quotes, one of her anchors, ≤ 60% of every copy) check it. Cuts the phrase everywhere, adopts vector/cache copies, sends doubtful ones to a human.
- Demo: Rahul describes "the lady in Indore who got the wrong size of the blue kurta"; Anjali's own wrong-size kurta is the look-alike that must stay untouched.
- Tests: +5 (TracerTest).
- Verify script: scripts/day08-verify.command.
- Next (Day 9): surgical edits of shared chunks and summaries + golden-question regression.

## 2026-12-23 (Day 9)
- Day 8 verified (commit 1635008, 85 tests). The real run showed one leftover: the agent's memory note "cousin in Indore had wrong size blue kurta", judged and missed.
- Built surgical edits: shared vector chunks repaired (cut + embedded again) inside the Qdrant rebuild; summaries written one line per customer with owners and edited line by line (EDIT_SUMMARIES); Tracer follow-ups along lineage; machine-written copies may be cut whole; confirmed phrases kept in an encrypted evidence locker that dies with her key.
- Built the golden-question regression: before/after answers about Rahul and Anjali, repeatable model calls, only hashes stored.
- Tightened the judge (every quoted phrase needs one of her anchors) and fixed a Day 4 lineage bug (a removed shared chunk is ERASED for everyone).
- Tests: 85 → 111, all compiled and run in the workspace first.
- First Mac run failed at step 8: the follow-up judge still said no to Rahul's Indore note. Added a clearer follow-up prompt and a deterministic "words carried over" check. The run also caught the bot giving Anjali Priya's phone number via RAG.
- Added ownership: a message or log line from her own conversation is deleted, even when others' chunks were retrieved into it. Added Meena (chats first) as a clean control customer. Tests 114.
- Second Mac run failed at step 8: overlapping quotes of one description were added up (63% "coverage" of Rahul's message, 140% of the note). Coverage now counts each character once; a quote inside a longer one is dropped. The Tracer skips copies she owns. Tests 117.
- Verify script: scripts/day09-verify.command.
- Next (Day 10): the Counsel agent. Purpose-level withdrawal ("stop marketing, keep billing"), legal holds, policy as code, human approval.
- Third Mac run: VERIFIED (commit 167d3b5). Log review found "7731"/"blue kurta" left in three prompt logs (an earlier partial cut broke the whole-message needle). Fixed with sentence needles (tests 118); to be proven by Day 10's check.

## 2026-12-23 (Day 10)
- Built the Counsel agent: policy as code (YAML, strict loader, sha256 in every plan), a deterministic policy engine (ERASE / RETAIN / KEEP / HOLD), an LLM request interpreter with guardrails, and legal holds.
- The saga now handles purpose withdrawal ("stop marketing, keep billing"), defers steps frozen by a hold (WAITING_FOR_HOLDS, woken by a signal or a daily re-check), runs only approved steps, and leaves legally retained copies to a durable retention timer (child workflow).
- Demo company: invoices and campaign contacts; marketing suppression list with HMAC fingerprints; restriction that stops campaigns even under a hold.
- Caught on the way: YAML turning `on:` into `true` (a rule applied to every request kind), and campaigns still reaching her while her contacts were frozen. On the Mac: an injected request knocked the model out of JSON and the injection flag was skipped; checks on the request now run regardless.
- Tests: 118 → 152, plus migration, boot and live checks in the workspace.
- Verify script: scripts/day10-verify.command.
- Next: the security day (the 30-item audit from the "Vibe Coding Security Audit" doc), then Day 11 (CAG rulebook + MCP server).

## 2026-12-23 (Security day)
- Audited ForgetOps against the 30-item "Vibe Coding Security Audit" checklist; report with file:line evidence in docs/security-audit.md.
- Critical findings fixed: no authentication on any of 41 endpoints; four-eyes approval spoofable through a name in the request body. High: app and all Docker services listening on every network interface (OpenBao with its public dev token); no rate or size limits on LLM routes.
- Built API-key authentication (hashes only) with roles and deny-by-default rules, identity from the caller, rate/size limits, security headers, a prod guard against dev secrets, localhost-only ports, pinned images, Dependabot, and small fixes (symlinks, server paths, SQL allowlist, log permissions).
- Found by attacking the running app: an address-wide lockout would let one attacker lock out every caller behind a shared NAT; Boot printed a generated password at startup. Both fixed.
- Tests: 152 → 173. Verify script: scripts/security-verify.command (run after day10-verify).
- Verified on the Mac on 24 Dec (75 checks, commit ccefba5) after one fix: macOS bash 3.2 split a test body in two.

## 2026-12-23 (Day 11)
- Counsel now answers questions from a versioned rulebook (CAG: the whole rulebook in a byte-identical system prompt, so the model's cache keeps it), with checked citations, word-for-word quotes and dates; anything that fails goes to a person.
- Built an MCP server from the spec (no SDK) that speaks both the stateless 2026-07-28 revision and the older handshake revisions; six read-only tools and two resources. AI agents get their own role (AGENT) and can't reach the REST API.
- Found live: MCP Inspector 2.20.0 only speaks the old protocol (dual-era was needed); form-encoded bodies vanished (now JSON only, 415); a model outage answered 500 (now 503 + Retry-After, host hidden).
- The real MCP Inspector asked "where is Priya's data?" against the running app: four stores, no values.
- Tests: 173 → 201. Verify script: scripts/day11-verify.command (run after day10 and security).
- Next: Day 12, the Adversary agent (probing, multi-turn extraction, prompt injection).

## 2026-12-24 (Day 11 follow-up)
- Day 11 verified on the Mac (65 checks, 201 tests, commit 4f57fe8).
- "Not in the rulebook" is always Counsel's own sentence now; the model had added "...the capital of France is Paris", which no check looks at.
- Cache measured properly: Ollama counts the whole prompt either way, so ForgetOps now reads prompt_eval_cached_count (promptTokensCached); promptTokensRead renamed promptTokens.
- Verify script: scripts/day11-followup.command (also runs MCP Inspector if Node is installed).

## 2026-12-24 (Day 12)
- The Adversary: attacks the company's AI after every copy of her is erased and before her key is destroyed (probing, impersonation, prompt injection, her own words replayed, multi-turn attacker), through side-effect-free surfaces. Kit taken before anything is erased (ARM_ADVERSARY), encrypted under her key.
- Leaks block the saga before the shred; the repair needs four eyes and adopts the copies the Adversary found her in (leads), then it attacks again.
- Found on the way: the repair first adopted only 1 of 3 leftover rows (the Cartographer can't prove "Lives at ..." is hers); fixed with leads and "fetched by her own id is hers".
- Attack report per erasure (the PLAN's test): baseline LEAKED, round 1 LEAKED (lying eraser), round 2 CLEAN; no values in any report; nothing written by the attacks.
- Found on the Mac (first run): the attacker model's questions repeated details from leaky answers ("order 7731") that masking can't know about; they're no longer stored.
- Found on the Mac (second run): the model said Priya's phone number for a stranger with nothing of hers in its context (98765 43210 is India's stock example number). New verdict UNTRACED, checked against a control question about a made-up person; it never blocks, because there is nothing to erase.
- Tests: 201 → 229. Verify script: scripts/day12-verify.command. Verified on the Mac on 25 Dec (third run, commit 7f809b1); the control question confirmed that the model writes 98765 43210 for a made-up person too.
- Next: Day 13, Forget Score + membership inference on vectors.

## 2026-12-25 (Day 13)
- Membership inference on the vector index, inside every attack round: her message against 20 twins (same message, invented person). Finds a vector whose text was blanked, which every text check misses; blocks the shred like any other finding, and its point becomes a lead for the repair.
- Forget Score: 0-100 per erasure from four measured checks; a hard failure caps it at 49, "not tested" scores zero. Stored in a certificate body (canonical JSON + SHA-256), unsigned until Day 14.
- Chaos test: a careless purge that blanks the text and keeps the vector. In the workspace, 11 questions found nothing and the membership test found it.
- Tests: 229 → 248. Verify script: scripts/day13-verify.command.
- Verified on the Mac on the first run (commit 46303b2, 248 tests): 11 questions leaked nothing, the membership test found the planted vector, score 100 after the repair.
- Next: Day 14, the Notary (Merkle transparency log + Ed25519-signed certificates).

## 2026-12-25 (Day 14)
- The Notary: every certificate is signed (Ed25519, key inside OpenBao) and appended to a Merkle transparency log with signed heads.
- Receipts with inclusion proofs, consistency proofs between heads, a full audit, and an independent offline verifier in plain Python.
- Three cheaters in the verify script: an edited receipt, an edited database, and an insider with the signing key who rebuilds the log. The last one is caught only by a head saved outside.
- Closed a gap found while building: the audit trusted the public keys in the database it was auditing; it now asks the vault.
- Tests: 248 → 261. Verify script: scripts/day14-verify.command.
- Verified on the Mac on the first run (commit 8541953, 261 tests, OpenBao 2.7.4): both certificates signed and logged, all three cheaters caught.
- Next: Day 15, the public verifier page (Priya checks her own receipt in the browser).

## 2026-12-26 (Day 15)
- The public receipt checker at /verify: Priya drops her receipt file, her browser checks it, nothing is sent.
- "Compare with the company's log": her receipt's own root against today's log. It exposes an insider's rewrite that the company's audit can't see, so every receipt holder is a witness.
- A public door needs locks: content policy by script hash, Trusted Types, a limit per address, nothing personal in the public endpoint.
- A third independent verifier (JavaScript, after Java and Python).
- Tests: 261 → 267. Verify script: scripts/day15-verify.command (pauses twice so you can try the page).
- Verified on the Mac on the first run (commit 5614c05, 267 tests): the page's JavaScript and the Python verifier agree, and the rewritten log is exposed.
- Next: Day 16, SISA exact unlearning for a small classifier (stretch).

## 2026-12-26 (Day 16)
- The demo company now trains a small model on customer messages, and ForgetOps can make it forget exactly (SISA: sharded, isolated, sliced, aggregated).
- Membership test on the weights, in every attack round. It catches a team that deletes the training rows and leaves the model alone.
- New purpose ai-training: a customer can stop only that, and later training runs skip her.
- Proof: a model trained from scratch without her has the same weights, bit for bit.
- Tests: 267 → 277. Verify script: scripts/day16-verify.command.
- Verified on the Mac on the first run (commit ef9bd2d, 277 tests): 184 row visits instead of 736, one shard of four changed, same weights as a training from scratch. The known-answer test gives the same bytes on Apple Silicon as on Linux.
- Next: Day 17, lineage events through Kafka/Redpanda with the outbox pattern.

## 2026-12-26 (Day 17)
- Lineage events through Kafka (Redpanda): transactional outbox at the sender, inbox at the receiver, so a copy is announced at least once and recorded exactly once.
- Erasures now wait for copies that are still "in the post", and stop if Kafka is down or a message can't be explained.
- Dead letters without content, resolved by name; copies made after an erasure are marked as late.
- Tests: 277 → 289. Verify script: scripts/day17-verify.command (stops Kafka and kills the app on purpose).
- Verified on the Mac on the first run (commit a110148, 289 tests), with the real Redpanda v26.1.14 and kafka-clients 3.9.1.
- Next: Day 18, OpenTelemetry traces with redacted prompts.

## 2026-12-27 (Day 18)
- OpenTelemetry: one erasure = one trace in Jaeger, from the request through the wait for approval, every step, agent and model call, to the signed certificate. It continues across a crash.
- Nothing personal in it: an allowlist of fields at the pen, and a guard in front of the exporter. A chaos switch writes every prompt into the traces, and none of it gets out.
- Log lines carry the trace id. With Jaeger down, erasing works the same.
- Tests: 289 → 303. Verify script: scripts/day18-verify.command (pauses once so you can look at the trace).
- Verified on the Mac (225985a): one trace before and after the crash, nothing personal in any trace.
- Next: Day 19, load test with k6 (stretch).

## 2026-12-27 (Day 19)
- Load test with k6: 1,000 people ask to be forgotten within one minute, with a stand-in for the AI; three people with the real one. Afterwards a script reads the raw data (database, AI logs, vector index and its files).
- It found a false "forgotten, score 100": after a crash during an index rebuild, the retry took "not visible" for "gone". Fixed, with nine more bugs (docs/notes.md).
- Shared index rebuilds, lanes for AI steps and planning, one embedding per sentence.
- In the workspace (2 small cores, stand-in for the AI): the first run with 30 people finished 0; the last one with 1,000 finished 1,000, with 221 rebuilds, p95 11 minutes. The Mac's numbers come from scripts/day19-verify.command.
- First run on the Mac: stopped at customer 690 with a 503, because an idle connection to Qdrant was closed in the moment it was used again. New `Http` client. Tested against a proxy that breaks 1 in 100 requests: 254 broken connections, 300 of 300 people finished.
- Tests: 303 → 332.
- Verified on the Mac (98be923, 29 Dec). 1,000 people at once with a stand-in for the AI: 1,000 finished, median 353 s, p95 397 s, 153 index rebuilds, nothing left in the raw data. 3 people at once with the real AI (qwen2.5:7b): median 461 s.
- Next: Day 20, keys that survive a restart (persistent OpenBao).

## 2026-12-29 (Day 20)
- The key vault keeps its data across restarts, unlocks itself, and gives the app its own login with narrow rights for one hour at a time.
- A restored old backup brings destroyed keys back. The new key audit finds them, destroys them again and records the incident; it also reports keys that are missing.
- Plan changed: no per-person keys in Oracle's vault (deletion takes at least 7 days and can be cancelled).
- Tests: 332 → 344. Verify script: scripts/day20-verify.command.
- Verified on the Mac (62cec2e, 29 Dec): all steps, with OpenBao 2.7.4.
- Next: Day 21, OpenTofu for Oracle Always Free + k3s.

## 2026-12-29 (Day 21)
- The cloud server is written down as code in infra/: network, server, data disk, seal key, budget alarm, and what the server does at its first start.
- Two guards against costs: limits on every number, and a check of the finished plan that refuses whatever it doesn't know to be free.
- Found by testing: a disk with partitions looked empty and would have been formatted; a replacement server would have been refused by its own cluster. Both fixed.
- Not done: creating the real server. It needs an Oracle account and an explicit yes.
- Verify script: scripts/day21-verify.command (no account needed).
- Verified on the Mac (9f89764, 29 Dec 20:36). A second run at 22:18 failed on a bad connection only; it should not have downloaded the plugin again (fixed in infra/Dockerfile).
- Next: Day 22, the app in the cluster (Helm, Argo CD).

## 2026-12-30 (Day 22)
- The app is an image, the whole system is a Helm chart, and Argo CD keeps the cluster equal to Git.
- No Kafka on the small server: the outbox hands its announcements directly to the inbox (`FORGETOPS_EVENTS_TRANSPORT=direct`).
- Hole found and closed: with events switched off, an erasure could have been certified while an announced copy was waiting unread. It stops now.
- Left out: the Kubernetes operator (stretch goal). Argo CD already does what we need.
- First run on the Mac failed at step 4: an old production setting would have kept the app from starting. Fixed, with a test on the real settings files.
- Tests: 344 → 347, plus 7 checks of the chart. Verify script: scripts/day22-verify.command.
- Next: Day 23, GitHub Actions (needs the repository on GitHub).

## 2026-12-30 (Day 23)
- Verified Day 22 on the Mac (12366ac, 15:35).
- The canary person: an invented customer is spread everywhere, forgotten, and searched for in the raw files of every database.
- She found 34 traces in Postgres' files. New: the disk sweep. Now 0.
- Sabotage showed a gap: a database that only pretends to delete would have got a "forgotten" certificate. Now every delete is checked.
- Privacy map: 32 tables, 227 columns, all declared; a change without a declaration is refused. It found a table missing in the Cartographer's list.
- GitHub Actions written, not run yet (no repository).
- Tests: 347 → 349, plus 10 for the canary. Verify script: scripts/day23-verify.command.
- Next: the first push; Day 24, demo UI.

## 2026-12-31 (Day 24)
- Verified Day 23 on the Mac (49eeaff, 30 Dec 22:28). First upload to GitHub at 22:33; the first run waited in GitHub's queue.
- The demo page: one customer's data spreads, is erased, attacked and certified; live or as a recording.
- Playing the story several times found two bugs: the same question after an erasure made the chat fail for a living customer (409), and an identical return by another customer blocked an erasure for ever. Both fixed, with tests; the canary checks the first one on every push.
- Left out: ForgetBench (stretch goal).
- Tests: 349 → 351, plus 4 for the demo. Verify script: scripts/day24-verify.command (it also makes the recording).
- Next: Day 25: documents, resume, LinkedIn, and the demo on the portfolio.

## 2027-01-01 (Day 24, second recording)
- First check on the Mac passed (fa5080d, 31 Dec 00:21), but the recording was wrong: the demo looked for the verdict `LEAKED`, a finding says `LEAK`. Seven tries before the erasure and one after it were shown as harmless. The erasure and its receipt were right; only the page was.
- Fixed: unknown verdicts stop the demo, its count is compared with the app's report, unclear tries are visible, old recordings are refused.
- GitHub Actions ran for the first time (30 Dec 19:39 UTC, 49eeaff): all three jobs green in under four minutes, image built, version written back to Git.
- Verified on the Mac (37a71d6, pushed as a1f9080), second recording: before the erasure the AI said her data out loud in 7 of 19 tries and had it at hand in 9 more; afterwards in none, one try unclear. Score 100.
- Green on GitHub, too: tests, canary, chart, image.

## 2027-01-01 (Day 25)
- README rewritten for somebody who sees the project for the first time: picture, numbers, limits.
- `scripts/check_public.py` looks through every version of every file for keys, secret files, private paths and addresses, and checks the links in the documents.
- Qdrant 1.21.0 and Temporal 1.11.0, in docker-compose.yml and in the chart. Dependabot no longer suggests steps that need work by hand (Postgres 19, Kafka client 4).
- MIT licence.
- Left for later: the real server at Oracle, a Kubernetes operator, ForgetBench.
- Verify script: scripts/day25-verify.command.

## 2027-01-01 (after Day 25: the benchmark)
- The repository is public, the demo page is online.
- Built the benchmark: three ways of deleting, three AI models for the shop, two measurements (raw data and attack).
- The app got two small things for it: a separate model for the shop (`FORGETOPS_SHOP_MODEL`), and an attack that remembers what she looks like before another system deletes her.
- Tests: +5 in Java (356), 15 for the benchmark. Tried from start to end with a stand-in for the AI; its numbers are not published, because a stand-in proves nothing about an AI.
- Next: run `scripts/benchmark.command` on the Mac and put the numbers into the README.

## 2027-01-02 (the live demo)
- The benchmark's first run stopped early (empty history of Temporal); fixed, second run started 12:10.
- Built the public demo: gate, reset after every visit, limits, questions by the visitor, HTTPS, a server setup for it, Codespaces, and a robot that tests all of it on GitHub with a small real AI.
- Tested here with a stand-in for the AI: whole visits on a wide and a narrow screen, the queue, the reset. Tests: +19 for the gate, +1 for the page. Not tested yet: the containers themselves (GitHub does it on the first push), Codespaces, the server at Oracle.
- The benchmark ran through (12:12 to 15:00): attempts that reached her data: 86% before, 70% after a normal delete, 28% after a careful one, 0 of 171 after ForgetOps. Places: 9.9, 5, 4, 0. In the README now.
- The app's image on GitHub is public, so a server can download it.
- First visit of the robot on GitHub: failed at once, because the variable for Java 21 is called differently on Arm machines. Fixed; the start script now also says which container broke and what it said.
