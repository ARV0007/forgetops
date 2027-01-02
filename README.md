# ForgetOps: make an AI forget a person, and prove it

[![ci](https://github.com/ARV0007/forgetops/actions/workflows/ci.yml/badge.svg)](https://github.com/ARV0007/forgetops/actions/workflows/ci.yml)

When a customer says "delete my data", most companies delete a row in a database. Their AI still knows her: from the
search index, its memory, saved answers, logs, backups and the model it was trained on.

ForgetOps finds every copy, erases it without hurting anybody else's data, attacks its own work, and signs a receipt
that anyone can check.

**[Watch the demo](https://arv0007.github.io/demos/forgetops/)** (two minutes, nothing to install)

![One message of a customer spreads into 12 places. After the erasure all of them are empty.](docs/demo.png)

## Why not just delete the row?

![What is left of a person after a delete: normal delete 5 places and 70% of the attempts, careful delete 4 and 28%, ForgetOps 0 and 0%](benchmark/chart.svg)

Three ways of deleting, in the same invented shop, with three AI models (Qwen 2.5, Llama 3.1, Gemma 2), attacked the
same way each time. After a normal delete her data is still in the saved answers, the summaries, the search index, its
backup and the AI's logs. Eighteen invented customers show where data stays behind, not how often that happens in real
companies. [All numbers](benchmark/RESULTS.md), [how it was measured, and its weak spots](benchmark/README.md).

## One erasure in detail

| | Before | After the erasure |
|---|---|---|
| Attacks in which the AI said her data out loud | 7 of 19 | 0 of 19 |
| Attacks in which it had her data at hand | 9 more | 0 |
| Copies of her data | 31 in 12 places | 0 |

One recorded run with a local model (qwen2.5:7b) and an invented customer, 1 January 2027. One of the 19 later attacks
was "unclear": a word of her name or a phrase, none of her details.

- **1,000 people at once** (with a stand-in for the AI): all 1,000 erased, half of them within 6 minutes, 95% within 7, nothing left in the raw data.
- **On every push**, an invented customer goes through the whole shop, is forgotten, and is then searched for in the
  raw files of Postgres, Qdrant, Kafka, Temporal and the key vault.
- 356 tests.

## How it works

```mermaid
flowchart LR
    R[She asks to<br/>be forgotten] --> P[Plan<br/>every copy, every place]
    P --> H{A second person<br/>approves}
    H --> E[Erase<br/>each place its own way]
    E --> A[Attack<br/>the company's AI]
    A -->|found something| P
    A -->|found nothing| K[Destroy<br/>her key]
    K --> N[Signed receipt<br/>in a public log]
```

- **Every copy has a passport.** It says whose data it is and what it was made from, even after an AI rewrote it.
- **Agents propose, code executes.** No language model ever deletes anything. Models find rephrased mentions and explain the law; checked code decides and erases.
- **Erasing isn't one thing.** The search index is rebuilt without her, shared texts are cut, the trained model goes back to a point before her and learns again, and what sits in backups becomes unreadable when her key is destroyed.
- **A crash in the middle is normal.** The erasure is a Temporal workflow: it goes on at the step where it stopped.
- **The law is code, too.** Invoices that must be kept are kept, a legal hold makes the erasure wait, and the certificate counts what was kept on purpose.

More: [docs/architecture.md](docs/architecture.md).

## Run it

You need a Mac, Docker and [Ollama](https://ollama.com) with `qwen2.5:7b-instruct` and `nomic-embed-text`.

```bash
scripts/demo.command          # the demo, live, with the real model (some minutes of waiting)
scripts/demo.command --fast   # about a minute, with a stand-in for the model
```

Everything listens on 127.0.0.1 only.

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

## What it doesn't do

- **The shop is invented**, and so are its customers. The databases, the erasure and the attacks are real.
- **It isn't in production.** It runs on a Mac, in GitHub Actions and in a test cluster. The cloud server is written as code, but not created yet.
- **It can't change another company's model.** If you send data to one, ForgetOps erases what you stored, not what they did.
- **Attacks prove leaks, not their absence.** That's why the score also counts copies, tests the index and the model, and searches the raw files.
- **It isn't legal advice.** The retention rules are an example of India's DPDP Act as code.

## How it was built, day by day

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
| 23 | The canary person ([canary](canary/README.md)): on every push an invented customer is forgotten and searched for in all raw data; a privacy check for every new table; GitHub Actions | runs on every push |
| 24 | The demo: one page that shows the whole story, live or as a recording ([how to show it](docs/DEMO.md)) | recorded with the real AI model |
| 25 | Ready for others: this README, a last look for secrets in the whole history, licence, newer Qdrant and Temporal | done |

## Read on

- [docs/UNDERSTANDING.md](docs/UNDERSTANDING.md): the whole project from scratch, in plain language
- [docs/architecture.md](docs/architecture.md): how the pieces fit
- [docs/security-audit.md](docs/security-audit.md): what could go wrong, and the test for each
- [docs/notes.md](docs/notes.md) and [docs/WORKLOG.md](docs/WORKLOG.md): what broke, and why
- [demo/live/](demo/live/README.md): the demo for real visitors, one at a time
- [benchmark/](benchmark/README.md): a normal delete, a careful one and ForgetOps in the same shop
- [canary/](canary/README.md), [deploy/](deploy/README.md), [infra/](infra/README.md), [docs/DEMO.md](docs/DEMO.md)

## Made with

Java 21, Spring Boot 4.1, PostgreSQL 17, Temporal, Qdrant, OpenBao, Kafka (Redpanda), Ollama, OpenTelemetry, Kubernetes (k3s),
Helm, Argo CD, OpenTofu, GitHub Actions. Everything free.

[MIT licence](LICENSE)
