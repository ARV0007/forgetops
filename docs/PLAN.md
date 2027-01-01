# ForgetOps: 25-day plan

Day 1 = Sun 20 Dec 2026. Day 25 = Wed 13 Jan 2027.
Build mode: Claude writes the code; Aman learns from UNDERSTANDING.md and quizzes.
Stretch items are marked (stretch) and get cut first if a day runs long.

## Phase 1: Foundation (Days 1–6)

| Day | Date | Goal | Proof it works |
|----|------|------|----------------|
| 1 | 20 Dec ✅ | Project setup, OpenBao, envelope encryption, crypto-shredding | Priya shredded, Rahul untouched, OpenBao returns 404 for her key |
| 2 | 20 Dec ✅ | Data passports: every copy gets a tag; "where does Priya live?" query | Lineage query lists every copy with its store and purpose |
| 3 | 21 Dec ✅ | The "realistic company": support agent (Ollama) writing to Qdrant chunks, agent memory, summaries, cache and logs, all passport-tagged | One chat spreads Priya to 7 places, all visible in the lineage map |
| 4 | 21 Dec ✅ | Ghost-vector attack: soft-delete in Qdrant vs physical purge | Attack recovers soft-deleted data; recovers nothing after purge |
| 5 | 22 Dec ✅ | Temporal: forward-only erasure saga, dry-run plan, approval signal | Kill the worker mid-erasure; it resumes at the same step |
| 6 | 22 Dec ✅ | Surgeon v1: idempotent erase step per store + crypto-shred step | Full erasure of Priya across all 7 stores |

## Phase 2: Agents (Days 7–13)

| Day | Date | Goal | Proof it works |
|----|------|------|----------------|
| 7 | 22 Dec ✅ | Cartographer agent: scans stores, finds unregistered copies | Finds a copy we "forgot" to tag |
| 8 | 22 Dec ✅ | Tracer agent: paraphrased and derived copies (embeddings + LLM judge) | Finds "the lady from Indore with the blue kurta" |
| 9 | 23 Dec ✅ | Surgical edits of shared chunks and summaries + golden-question regression | Priya removed, Rahul's answers byte-for-byte unchanged |
| 10 | 23 Dec ✅ | Counsel agent: purpose-level withdrawal, legal holds, policy as code, human approval | "Stop marketing, keep billing" handled correctly |
| S | 23 Dec ✅ | Security day: audit against the 30-item "Vibe Coding Security Audit" checklist, fix what applies, regression test per fix (uses the Day 25 buffer) | Audit report with evidence per item ([security-audit.md](security-audit.md)); every attack in security-verify fails |
| 11 | 23 Dec ✅ | CAG rulebook for Counsel + MCP server exposing ForgetOps tools | MCP Inspector can ask "where is Priya's data?" |
| 12 | 24 Dec ✅ | Adversary agent: probing, multi-turn extraction, prompt injection | Attack report per erasure |
| 13 | 25 Dec ✅ | Forget Score + membership inference on vectors | One score per erasure, stored with the certificate |

## Phase 3: Proof (Days 14–19)

| Day | Date | Goal | Proof it works |
|----|------|------|----------------|
| 14 | 25 Dec ✅ | Notary: Merkle transparency log + Ed25519-signed certificates | Inclusion proof verifies; tampering is detected |
| 15 | 26 Dec ✅ | Public verifier page for receipts | Priya checks her own receipt |
| 16 | 26 Dec ✅ | SISA exact unlearning for a small classifier (stretch) | Retrain one shard only; membership test passes |
| 17 | 26 Dec ✅ | Kafka/Redpanda lineage events + outbox pattern | Passports created from events, exactly once |
| 18 | 27 Dec ✅ | OpenTelemetry traces for every agent and saga step | Full erasure visible in Jaeger/Grafana |
| 19 | 27 Dec ✅ | Load test with k6 (stretch) | p95 time-to-forget for 1,000 requests |

## Phase 4: Cloud and DevOps (Days 20–25)

| Day | Date | Goal | Proof it works |
|----|------|------|----------------|
| 20 | 29 Dec ✅ | Persistent OpenBao, app login, key audit (OCI Vault as the seal instead of an adapter) | Keys survive restarts; a restored backup is caught |
| 21 | 29 Dec (code) | OpenTofu for Oracle Always Free + hardened k3s, with a cost guard | Tested without an account; the real `apply` waits for the Oracle account |
| 22 | 30 Dec (on the Mac) | Image, Helm chart, Argo CD (the operator was left out) | A commit is deployed, a change by hand is undone; on the real server: waits for GitHub and Oracle |
| 23 | 30 Dec ✅ | GitHub Actions; the canary person and a privacy check on every push | A forgotten detail anywhere turns the push red; green on GitHub since the first run |
| 24 | 1 Jan ✅ | Demo page (live and as a recording), script for the video (ForgetBench was left out) | The story runs from start to end; the video is recorded by Aman |
| 25 | 1 Jan | README, licence, check of the whole history, demo on the portfolio | Strangers may see everything; the demo has a link |
