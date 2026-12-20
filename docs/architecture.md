# ForgetOps architecture

_Last updated: Day 3 (21 Dec 2026). Codename: Vismriti._

## Big picture (target)

```mermaid
flowchart TD
    A[Data passports<br/>tag every copy at entry] --> B[Cartographer agent<br/>maps stores and copies]
    B --> C[Tracer agent<br/>finds the person, even paraphrased]
    C --> D[Counsel agent<br/>erase or retain? human approves]
    D --> E[Surgeon workers<br/>redact, re-embed, shred keys]
    E --> F[Adversary agent<br/>attacks to find leftovers]
    F -->|leak found| E
    F --> G[Notary<br/>Merkle log + signed certificate]
```

Agents only **propose**. Deterministic code **executes**, inside a Temporal saga.

## What exists after Day 3

```
com.forgetops
├── ForgetOpsApplication
├── crypto
│   ├── EnvelopeCipher        AES-256-GCM, random IV, AAD binding
│   └── CryptoException
├── keyvault
│   ├── KeyVault              interface: create / dataKey / unwrap / destroy / exists
│   ├── OpenBaoKeyVault       real vault via OpenBao Transit (HTTP)
│   ├── InMemoryKeyVault      for unit tests
│   ├── DataKey, KeyShreddedException, KeyVaultProperties, KeyVaultConfig
├── subject
│   ├── SubjectController     /api/v1/subjects
│   ├── SubjectService        register, addRecord (+ passport, one transaction), read, raw, shred
│   ├── SubjectRepository     plain SQL with JdbcClient
│   └── Subject, SubjectStatus, PersonalRecordRow, SubjectViews, SubjectExceptions
├── lineage                   (Day 2)
│   ├── LineageController     /api/v1/stores, /passports, /passports/derive, /subjects/{id}/lineage, /copies
│   ├── LineageService        recordOriginal, derive (taint propagation), lineage, occupants, descendants, neutralize
│   ├── PassportRepository    recursive CTE for descendants, GIN-indexed derived_from
│   ├── StoreRepository       the data_store registry
│   └── LineageModel, LineageViews, LineageExceptions
├── common
│   └── SqlArrays             uuid[] helpers for plain JDBC
├── ai                        (Day 3)
│   ├── ChatModel, EmbeddingModel   interfaces (Ollama now, Gemini later)
│   ├── OllamaClient          /api/chat (with JSON-schema output) + /api/embed
│   ├── TraceLog              every LLM call, prompt and answer, as JSON lines
│   └── AiConfig              forgetops.ai / forgetops.qdrant / forgetops.company properties
├── vector                    (Day 3)
│   ├── VectorStore           interface
│   └── QdrantVectorStore     REST: query, scroll, count, upsert
├── company                   (Day 3) the demo company ForgetOps protects: "Dukaan Express"
│   ├── SupportAgent          cache → RAG + memory → LLM → trace → reply → embed → memory extraction
│   ├── SummaryService        daily ops summary (purpose changes support → analytics)
│   ├── CompanyController     /api/v1/company/chat, /summaries, /state
│   ├── CompanyRepository     its own plain-text tables (each row keeps its passport ids)
│   ├── ForgetOpsClient       the narrow SDK boundary: ensureSubject / registerOriginal / derive
│   └── InProcessForgetOpsClient
└── web
    └── ApiExceptionHandler   400 / 404 / 409 as problem details
```

## The demo company's data flow (one customer message)

```mermaid
flowchart LR
    M[customer message<br/>chat.transcripts] --> C{cache hit?}
    C -->|yes| R[agent reply<br/>chat.transcripts]
    C -->|no| Q[RAG search<br/>qdrant.support_chunks]
    Q --> L[LLM call<br/>logs.llm_traces]
    MEM[agent.memory] --> L
    L --> CA[cache.answers]
    L --> R
    M --> E[embed + upsert<br/>qdrant.support_chunks]
    M --> X[fact extraction<br/>agent.memory + trace]
```

Every arrow that creates a copy also calls `ForgetOpsClient`, so the copy gets passports for
**every person whose data went into it**. Retrieved chunks and cached answers carry other customers along.

## Ports

| Service  | Host port | Why this number |
|----------|-----------|-----------------|
| App      | 8085 | 8080 = Transakt, 8081 = ForgeFlow |
| Postgres | 5435 | 5432 = Postgres.app, 5433 = ForgeFlow |
| OpenBao  | 8210 | — |
| Qdrant   | 6343 REST, 6344 gRPC | 6333/6334 = TriRAG |
| Ollama   | 11434 (runs natively on the Mac) | chat: qwen2.5:7b-instruct, embeddings: nomic-embed-text |

## API

| Method | Path | What it does | Day |
|--------|------|--------------|-----|
| POST | /api/v1/subjects | register a person; creates their key in OpenBao | 1 |
| GET | /api/v1/subjects, /api/v1/subjects/{id} | list / get people | 1 |
| POST | /api/v1/subjects/{id}/records | store one encrypted field (+ its passport) | 1–2 |
| GET | /api/v1/subjects/{id}/records | read (readable=false after shredding) | 1 |
| GET | /api/v1/subjects/{id}/records/raw | the "backup view": raw bytes still present | 1 |
| POST | /api/v1/subjects/{id}/shred | destroy the key; reports neutralized vs still-live copies | 1–2 |
| GET | /api/v1/stores | the store registry and each store's erasure method | 2 |
| POST | /api/v1/passports | register an original copy (chat message, ...) | 2 |
| POST | /api/v1/passports/derive | register something made from copies; one passport per person in the sources | 2 |
| GET | /api/v1/passports/{id}/descendants | everything made from a copy, at any depth | 2 |
| GET | /api/v1/subjects/{id}/lineage | "where does this person live?", grouped by store and status | 2 |
| GET | /api/v1/subjects/{id}/lineage.mmd | the same map as a Mermaid flowchart | 2 |
| GET | /api/v1/copies?store=&locator= | whose data is inside one copy (breach mode) | 2 |
| POST | /api/v1/company/chat | demo company: one customer message through the support agent | 3 |
| POST | /api/v1/company/summaries | demo company: today's ops summary | 3 |
| GET | /api/v1/company/state | demo company: how much data each store holds | 3 |

## Taint propagation (derive)

```mermaid
flowchart LR
    PC[Priya chat<br/>passport: Priya] --> SP[summary<br/>passport: Priya]
    RC[Rahul chat<br/>passport: Rahul] --> SR[summary<br/>passport: Rahul]
    SP --> CP[cached answer<br/>passport: Priya]
    SR --> CR[cached answer<br/>passport: Rahul]
```

One physical summary, two passports. Each points only at its own person's parents.

## Data model

- `data_subject`: one row per person, with the name of their key in the vault.
- `personal_record`: one encrypted field per row (wrapped data key + ciphertext). Never plaintext.
- `data_store`: registry of every store and how it forgets (CRYPTO_SHRED, DELETE, PURGE_VECTOR, REDACT, REGENERATE).
- `company_chat_message`, `company_agent_memory`, `company_summary`, `company_answer_cache` (Day 3): the demo company's plain-text tables, each with a `passport_ids uuid[]` column.
- `data_passport`: one row per (person, copy).
  - Unique on (subject, store, locator).
  - Indexed on (store, locator) for reverse lookup.
  - GIN index on `derived_from` for the lineage walk.
  - Status: LIVE → NEUTRALIZED → ERASED.

## Decisions

| Decision | Why |
|----------|-----|
| Envelope encryption, one master key per person | Destroying one key forgets exactly one person, including in backups we cannot edit |
| A fresh data key per record | A leaked data key exposes one field, not a whole person |
| AAD = record id, subject id, field | Ciphertext moved to another row fails to decrypt instead of leaking |
| OpenBao Transit over HTTP, no SDK | Fewer dependencies; the same API works against HashiCorp Vault |
| Plain JDBC (JdbcClient), not JPA | We need to see exactly which bytes are stored; recursive CTEs and arrays are easier in SQL |
| One passport per (person, copy) | A shared summary must show up in every included person's erasure plan |
| Derived passports point only at the same person's parents | Erasing Priya must never drag Rahul's history along |
| Record + passport in one transaction | "No copy without a passport" is the invariant everything else depends on |
| Store registry with an erasure method per store | Each store forgets differently; unknown stores are refused |
| Shred reports copiesStillLive | Honest proof: crypto-shredding alone does not forget a person |
| Demo company talks to ForgetOps only through ForgetOpsClient | Shows adoption cost is a few lines per write; becomes an HTTP SDK later |
| Conservative taint ("may contain") | A missed copy means a false erasure receipt; an extra copy only means extra checking (Tracer prunes, Day 8) |
| Company rows keep their passport ids (Qdrant payload too) | Later copies can name their exact sources without a lookup |
| Ollama and Qdrant over plain HTTP, no SDKs | Small surface, easy to read, easy to swap (Gemini, OCI) |
| LLM traces as a JSON-lines file | That's how real teams log, and it makes REDACT a real problem to solve |

## Known limitations

- OpenBao runs in **dev mode**: keys live in memory and vanish on container restart, which shreds everyone. Fixed on Day 20.
- RAG retrieval has no similarity threshold yet (always top 3), which over-taints on purpose.
- Nothing is erased yet: Days 4–6 add vector purge, delete, redact and regenerate.
