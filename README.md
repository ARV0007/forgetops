# ForgetOps: provable erasure for AI systems

_Codename: Vismriti (विस्मृति, "forgetting")._ Your AI forgot. Here's the receipt.

When a customer says "delete my data", most companies delete one database row.
Their AI still remembers: in vector databases, agent memory, summaries, caches,
logs and backups. ForgetOps makes an AI system **provably forget one person**
everywhere, without hurting anyone else's data, and issues a receipt that
nobody can fake.

India's DPDP Act becomes fully enforceable in May 2027. This is the problem it creates.

## How it works (target design)

1. **Data passports**: every copy of personal data is tagged at entry, even after an LLM summarises it.
2. **Cartographer agent**: maps every store and copy.
3. **Tracer agent**: finds the person, even in paraphrased copies.
4. **Counsel agent**: decides erase vs. must-retain; a human approves the plan.
5. **Surgeon**: deterministic code removes the person, re-embeds shared chunks, and destroys their key (crypto-shredding).
6. **Adversary agent**: attacks the system to find anything left over, producing a Forget Score.
7. **Notary**: a Merkle transparency log and a signed erasure certificate the person can verify.

Rule: **agents propose, code executes.** No LLM ever deletes anything directly.

## Run it (Mac)

Double-click the latest `scripts/dayNN-verify.command` in Finder. It starts Postgres, OpenBao, Qdrant and Temporal
in Docker, runs the tests, starts the app on http://localhost:8085 and proves crypto-shredding end to end.

| Service  | Port      |
|----------|-----------|
| App      | 8085      |
| Postgres | 5435      |
| OpenBao  | 8210      |
| Qdrant   | 6343/6344 |
| Temporal | 7235 (web UI: http://localhost:8235) |

## Status

| Day | What | State |
|-----|------|-------|
| 1 | Setup + crypto-shredding core (OpenBao, envelope encryption) | done |
| 2 | Data passports, taint propagation, lineage map, reverse lookup | done |
| 3 | Realistic AI support company (Ollama, RAG, memory, cache, traces, summary) with automatic passports | done |
| 4 | Ghost-vector attack (text + embedding on raw disk) and a real Qdrant purge | done |
| 5 | Temporal erasure saga: dry run, approval (four-eyes), forward-only retries, kill-and-resume | done |
| 6 | Surgeon v1: every store erased through company connectors (delete / redact shared copies / rebuild summaries) | done |
| 7 | Cartographer: LLM + regex discovery, hunting untracked copies, adoption before erasure | done |
| 8 | Tracer: rephrased mentions via embeddings + LLM judge with evidence guardrails | done |
| 9 | Surgical edits: vector chunks repaired inside the rebuild, summaries edited line by line, follow-up judging, encrypted evidence locker, golden-question regression | done |
| 10 | Counsel agent: policy as code, purpose withdrawal, legal holds, retention timers, marketing suppression | done |
| S | Security day: 30-item audit and production hardening | next |
| 11+ | See [docs/PLAN.md](docs/PLAN.md) | planned |

## Docs

- [docs/PLAN.md](docs/PLAN.md): the 25-day plan
- [docs/architecture.md](docs/architecture.md): how the pieces fit
- [docs/UNDERSTANDING.md](docs/UNDERSTANDING.md): learn the project from scratch, chapter by chapter
- [docs/notes.md](docs/notes.md) and [docs/WORKLOG.md](docs/WORKLOG.md): daily notes

## Stack (all free)

Java 21, Spring Boot 4.1, PostgreSQL 17, OpenBao (Transit), Qdrant, Temporal, Ollama/Gemini,
Kafka/Redpanda, k3s, Terraform/OpenTofu, Argo CD, GitHub Actions, Grafana. Cloud: Oracle Always Free.
