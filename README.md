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
| Redpanda (Kafka) | 19292 |
| Jaeger | 4328 (web UI: http://localhost:8236) |

Everything listens on 127.0.0.1 only (this Mac), never on your Wi-Fi.

### Calling the API yourself

Every call needs an API key (the verify scripts make their own). Make one, give the app only its hash:

```bash
KEY=$(openssl rand -hex 32)                                    # keep this; it is the key
HASH=$(printf %s "$KEY" | shasum -a 256 | cut -d' ' -f1)
export FORGETOPS_API_KEYS="aman:OPERATOR+APPROVER+LEGAL+COMPANY:$HASH"   # name:ROLES:sha256
java -jar target/forgetops-0.0.1-SNAPSHOT.jar &
curl -H "X-API-Key: $KEY" http://localhost:8085/api/v1/stores
```

Roles: OPERATOR, APPROVER, LEGAL, COMPANY, ADMIN, AGENT (see `security/SecurityConfig.java` for who may call what).
In production (`SPRING_PROFILES_ACTIVE=prod`) the app refuses to start with any development secret.
Security audit: [docs/security-audit.md](docs/security-audit.md).

### Connecting an AI agent (MCP)

ForgetOps is also an MCP server at `POST /mcp`: seven read-only tools (`find_person`, `where_is`,
`counsel_opinion`, `erasure_status`, `legal_holds`, `ask_counsel`, `attack_report`) and the rulebook and policy as
resources. It speaks the current stateless revision (2026-07-28) and the older handshake ones, so most
clients work. Give the agent its own key with the AGENT role; it can't reach the REST API.

```bash
AGENT_KEY=$(openssl rand -hex 32)
export FORGETOPS_API_KEYS="$FORGETOPS_API_KEYS,my-agent:AGENT:$(printf %s "$AGENT_KEY" | shasum -a 256 | cut -d' ' -f1)"
export FORGETOPS_MCP_ALLOWED_ORIGINS=http://localhost:6274      # only needed for MCP Inspector's web page
java -jar target/forgetops-0.0.1-SNAPSHOT.jar &
npx @modelcontextprotocol/inspector   # Transport: Streamable HTTP, URL http://localhost:8085/mcp,
                                      # header Authorization: Bearer $AGENT_KEY
```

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
| S | Security day: 30-item audit ([report](docs/security-audit.md)), API keys with roles, rate/size limits, prod guard, localhost-only services | done |
| 11 | Counsel explains from a versioned rulebook (CAG, checked citations) + MCP server for AI agents (both protocol eras, read-only tools) | done |
| 12 | The Adversary: attacks the company's AI before the key shred (probing, injection, multi-turn); leaks block, the repair needs four eyes; attack report per erasure | done |
| 13 | Forget Score per erasure in a hashed certificate body (hard failures cap it, "not tested" scores zero) + membership inference: does the vector index still hold a vector of hers? | done |
| 14 | Notary: Ed25519-signed certificates (key inside OpenBao) in a Merkle transparency log; receipts with inclusion proofs, consistency proofs, an audit, and an offline verifier in plain Python | done |
| 15 | Public receipt checker at `/verify`: the customer's own browser checks the receipt, and comparing it with today's log exposes a rewritten history | done |
| 16 | Exact unlearning (SISA) for a model trained on customer messages: one shard retrained, identical bit for bit to a training from scratch; membership test on the weights; `ai-training` as its own purpose | done |
| 17 | Lineage events through Kafka (Redpanda): transactional outbox, exactly-once effect through an inbox, dead letters; erasures wait for copies still in the post | done |
| 18 | OpenTelemetry: one trace per erasure in Jaeger, across approval and crashes; an allowlist guard keeps every prompt and personal detail out | done |
| 19 | Load test with k6: 1,000 people ask to be forgotten in one minute; found and fixed a false "forgotten" after a crash; shared rebuilds, lanes, raw-data check | done |
| 20 | Key vault that survives restarts, with its own login and narrow rights; a key audit that catches keys an old backup brought back | done |
| 21 | The cloud server as code ([infra](infra/README.md)): OpenTofu, hardened k3s, refused if it isn't free | code tested, server not created yet |
| 22 | Everything in Kubernetes, deployed from Git by Argo CD ([deploy](deploy/README.md)) | works in a test cluster |
| 23 | The canary person ([canary](canary/README.md)): on every push an invented customer is forgotten and searched for in all raw data; a privacy check for every new table; GitHub Actions | works on the Mac, not on GitHub yet |
| 24 | The demo: one page that shows the whole story, live or as a recording ([how to show it](docs/DEMO.md)) | recorded with the real AI model |
| 25 | See [docs/PLAN.md](docs/PLAN.md) | planned |

## Docs

- [docs/PLAN.md](docs/PLAN.md): the 25-day plan
- [docs/architecture.md](docs/architecture.md): how the pieces fit
- [docs/UNDERSTANDING.md](docs/UNDERSTANDING.md): learn the project from scratch, chapter by chapter
- [docs/notes.md](docs/notes.md) and [docs/WORKLOG.md](docs/WORKLOG.md): daily notes
- [docs/security-audit.md](docs/security-audit.md): the 30-item security audit, with evidence and test results

## Stack (all free)

Java 21, Spring Boot 4.1, PostgreSQL 17, OpenBao (Transit), Qdrant, Temporal, Ollama/Gemini,
Kafka/Redpanda, k3s, Terraform/OpenTofu, Argo CD, GitHub Actions, Grafana. Cloud: Oracle Always Free.
