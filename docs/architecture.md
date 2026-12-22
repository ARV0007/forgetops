# ForgetOps architecture

_Last updated: Day 4 (21 Dec 2026). Codename: Vismriti._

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

## What exists after Day 8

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
├── vector                    (Day 3–4)
│   ├── VectorStore           interface incl. delete / purge / snapshot
│   └── QdrantVectorStore     REST; logical names are aliases (support_chunks -> support_chunks__vN);
│                             purge = rebuild without the person + atomic alias swap + drop + snapshot cleanup
├── company                   (Day 3) the demo company ForgetOps protects: "Dukaan Express"
│   ├── SupportAgent          cache → RAG + memory → LLM → trace → reply → embed → memory extraction
│   ├── SummaryService        daily ops summary (purpose changes support → analytics)
│   ├── CompanyController     /api/v1/company/chat, /summaries, /state
│   ├── CompanyRepository     its own plain-text tables (each row keeps its passport ids)
│   ├── CompanyBackupService  nightly Qdrant snapshot (Day 4), one passport per customer inside
│   ├── CompanyConnectors     (Day 6) the company's CopyConnectors: chat, memory, cache, traces, summaries
│   ├── ForgetOpsClient       the narrow SDK boundary: ensureSubject / registerOriginal / derive
│   └── InProcessForgetOpsClient
├── erasure                   (Day 4)
│   ├── VectorErasureService  SOFT_DELETE (what most teams do; passports stay LIVE) vs PURGE (passports ERASED)
│   └── ErasureController     POST /api/v1/subjects/{id}/erase/vectors
├── saga                      (Day 5) the erasure saga on Temporal
│   ├── ErasureWorkflow(Impl) forward-only: plan → wait for approval → steps in order → recount
│   ├── ErasureActivities(Impl) plan / runStep / verify; heartbeats; chaos crash switch
│   ├── ErasurePlanner        LIVE copies per store → steps + gaps; final recount
│   ├── StoreEraser           one bean per erase step (must be idempotent)
│   ├── VectorPurgeEraser     PURGE_VECTORS (order 20): Day 4's purge as a step
│   ├── KeyShredEraser        SHRED_KEY (order 1000, always last): Day 1's crypto-shredding as a step
│   ├── ErasureService        Temporal client: start / status / approve / reject / retry
│   ├── ErasureRequestController /api/v1/subjects/{id}/erasure
│   └── TemporalConfig, SagaProperties, SagaExceptions, ErasureModel
├── surgeon                   (Day 6) per-store surgery, through the company's connectors
│   ├── CopyScanner           read-only half (Day 7): scanAll + locations, for the Cartographer
│   ├── CopyConnector         SPI the company implements per store: read / delete / redact / regenerate
│   ├── SurgeonEraser         one saga step per store: exclusive copy → delete; shared → redact + re-check
│   │                         (or delete if it's a cache, or rebuild if it's a summary)
│   ├── NeedleFinder          what she looks like: decrypted records, customer id, her own messages,
│   │                         phone/e-mail spellings, name words (never logged, never sent to Temporal)
│   ├── Redaction             case-insensitive, longest-needle-first replacement with [forgotten]
│   └── SurgeonConfig         SCRUB_TRACES 10, DROP_CACHE 30, FORGET_MEMORY 40, ERASE_CHAT 50, REGENERATE_SUMMARIES 60
├── cartographer              (Day 7) finds copies nobody registered
│   ├── Cartographer          discover (LLM + regex) / hunt (strong needles only) / adopt (+ descendants)
│   ├── Classifier            LLM verdict in a JSON schema; regex can only add; no made-up columns
│   ├── CompanyDataSources    read-only look at Postgres tables + data/ files (skips ForgetOps' own and known ones)
│   ├── VectorScanner         lets the hunt read every chunk's text in Qdrant
│   ├── ShadowAdopter         saga step ADOPT_SHADOWS (order 5, first)
│   ├── DiscoveredLocationRepository, CartographerController, CartographerModel
├── tracer                    (Day 8) finds rephrased mentions ("the lady in Indore with the blue kurta")
│   ├── Tracer                meaning search (embeddings, cosine) → at most 12 judge calls → cut / adopt
│   ├── ParaphraseJudge       LLM verdict in a JSON schema; quotes must be verbatim, contain her anchor, cover ≤ 60%
│   ├── TracerStep            saga step TRACE_PARAPHRASES (order 7, while her data still exists)
│   └── TracerController, TracerModel
├── forensics                 (Day 4) the attacker
│   ├── GhostScanner          raw-disk scan: text needles + vector membership inference
│   └── ForensicsController   POST /api/v1/forensics/ghost-scan
└── web
    └── ApiExceptionHandler   400 / 404 / 409 as problem details
```

## The vector purge (Day 4)

```mermaid
sequenceDiagram
    participant E as VectorErasureService
    participant Q as Qdrant
    participant L as Lineage
    E->>Q: delete points (search stops finding them)
    E->>Q: create support_chunks__v(N+1)
    E->>Q: scroll old with vectors, upsert into new (paged)
    E->>Q: count old == count new? (else abort, drop new)
    E->>Q: delete old snapshots (must be before the drop)
    E->>Q: alias support_chunks -> v(N+1) (one atomic call)
    E->>Q: drop v(N): WAL, payload pages, vector files gone
    E->>Q: fresh snapshot
    E->>L: chunk passports ERASED, old snapshot passports ERASED, new snapshot passports for the rest
```

## The erasure saga (Day 5)

```mermaid
stateDiagram-v2
    [*] --> PLANNING: POST /erasure (requestedBy)
    PLANNING --> AWAITING_APPROVAL: dry-run plan ready (steps + gaps)
    AWAITING_APPROVAL --> REJECTED: reject (nothing touched)
    AWAITING_APPROVAL --> EXPIRED: 7 days, no decision (nothing touched)
    AWAITING_APPROVAL --> ERASING: approve (a different person: four-eyes)
    ERASING --> BLOCKED: a step failed 5 times
    BLOCKED --> ERASING: retry (after a human fixed the cause)
    ERASING --> VERIFYING: every planned step done, in order
    VERIFYING --> COMPLETED: 0 LIVE copies and key gone
    VERIFYING --> COMPLETED_WITH_GAPS: LIVE copies left in stores without an eraser
```

- One workflow per person: id `erasure-{subjectId}`, task queue `forgetops-erasure`.
- Activity options: heartbeat timeout 15 s, start-to-close 10 min, retries 1 s → ×2 → max 20 s, 5 attempts;
  `IllegalArgumentException` is never retried.
- Steps run in `order`: PURGE_VECTORS (20) ... SHRED_KEY (1000, last, because later steps may need the key
  to recognise the person).
- Workflow history holds only ids, store names and counts, never personal data.
- Steps (Day 8): ADOPT_SHADOWS 5 → TRACE_PARAPHRASES 7 → SCRUB_TRACES 10 → PURGE_VECTORS 20 → DROP_CACHE 30 → FORGET_MEMORY 40 → ERASE_CHAT 50
  → REGENERATE_SUMMARIES 60 → SHRED_KEY 1000.
- Chaos switch: `FORGETOPS_CRASH_AFTER_STEP=PURGE_VECTORS` halts the JVM right after that step's work,
  before Temporal hears about it (attempt 1 only). Used by the Day 5 kill test.

## The surgeon (Day 6)

| Store | Erasure method | Only her in the copy | Shared with others |
|---|---|---|---|
| logs.llm_traces | REDACT | delete the line | redact her needles inside the JSON, re-check |
| cache.answers | DELETE | delete | delete (caches refill on demand) |
| agent.memory | DELETE | delete | redact, re-check |
| chat.transcripts | DELETE | delete | redact, re-check (redact BEFORE deleting her own messages) |
| agent.summaries | REGENERATE | rebuild from what's left | rebuild from what's left (one DB transaction) |

Passports follow the physical truth: a deleted or rebuilt copy is ERASED for everyone in it; a
redacted copy is ERASED only for her. The trace file is rewritten to a temp file and swapped in
with an atomic rename.

## The Cartographer (Day 7)

```mermaid
flowchart LR
    D[discover<br/>tables + data files<br/>not covered by a store] --> C{Classifier<br/>LLM verdict<br/>+ regex guardrail}
    C -->|personal| L[(discovered_location)]
    H[hunt: one person<br/>strong needles only] --> K[known stores<br/>via CopyScanners]
    H --> L
    K --> S[shadows<br/>no LIVE passport of hers]
    L --> S
    S -->|CONFIRMED, or POSSIBLE in a<br/>shared copy that is only redacted| A[adopt: DISCOVERED passport<br/>+ every descendant]
    S -->|other POSSIBLE| Hu[listed for a human]
    A --> E[the normal saga steps<br/>erase / report as gap]
```

- Needle weights: UNIQUE (phone, e-mail, customer id, her message) / QUASI (full name, address) / WEAK (one name word, never used to hunt).
- CONFIRMED = one UNIQUE or two different QUASI; POSSIBLE = one QUASI.
- Unknown places become stores `table:<name>` / `file:<path under data/>` (kind discovered-table/file, method DELETE) with no connector: the saga reports them as gaps.

## The Tracer (Day 8)

```mermaid
flowchart LR
    P[her profile<br/>records, messages,<br/>remembered facts] --> E[embed her sentences]
    S[every sentence in every store<br/>except copies only she is in<br/>and her own exact words] --> E2[embed]
    E --> M{cosine ≥ 0.5<br/>top 12 excerpts}
    E2 --> M
    M --> J[LLM judge<br/>is this HER? quote the phrases]
    J --> G{guardrails<br/>verbatim · contains her anchor ·<br/>≤ 60% of every copy}
    G -->|passes| A[CUT_OUT in chat/memory/traces<br/>ADOPT in vectors/cache/summaries]
    G -->|stopped| H[NEEDS_HUMAN]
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
| Temporal | 7235 gRPC, 8235 web UI | 7233/8233 are Temporal's defaults; kept free for other projects |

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
| POST | /api/v1/company/backups | demo company: nightly Qdrant snapshot | 4 |
| POST | /api/v1/subjects/{id}/erase/vectors | erase a person from a vector store: SOFT_DELETE or PURGE | 4 |
| POST | /api/v1/forensics/ghost-scan | attack a raw disk copy: text needles + embedding membership | 4 |
| POST | /api/v1/subjects/{id}/erasure | start the saga `{requestedBy, reason}`; returns the dry-run plan (202) | 5 |
| POST | /api/v1/cartographer/discover | look at every unregistered table/file (LLM + regex) | 7 |
| GET | /api/v1/cartographer/locations | the verdicts so far | 7 |
| GET | /api/v1/subjects/{id}/shadows | copies of this person no passport tracks (read-only) | 7 |
| POST | /api/v1/subjects/{id}/shadows/adopt | give them DISCOVERED passports (the saga does this too) | 7 |
| GET | /api/v1/subjects/{id}/paraphrases | Tracer dry run: candidates, verdicts, phrases, actions (changes nothing) | 8 |
| GET | /api/v1/subjects/{id}/erasure | saga status (a Temporal query): state, plan, steps, verification | 5 |
| POST | /api/v1/subjects/{id}/erasure/approve | `{by}`; must be a different person from the requester | 5 |
| POST | /api/v1/subjects/{id}/erasure/reject | `{by, reason}`; nothing is touched | 5 |
| POST | /api/v1/subjects/{id}/erasure/retry | `{by}`; only when BLOCKED | 5 |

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
- `data_store` gains `backups.qdrant` (Day 4).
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
| Vector purge = rebuild + alias swap + drop | Measured: the delete API leaves text and vectors on disk; vacuum has a 100-vector minimum and skips the WAL |
| Snapshots deleted before the drop | After a drop, Qdrant can no longer list or delete them, so they'd be orphaned |
| Soft delete keeps passports LIVE | A passport describes a physical copy; ghost data is still a copy |
| Ghost scanner reads only data/forensics/<evidence> | The attacker tool must not become a path-traversal hole |
| Temporal for the erasure saga | Progress must survive crashes and multi-day approval waits; a half-erased person is the worst outcome |
| Forward-only saga, no compensation | Erasure can't and shouldn't be undone; a failing step retries, then BLOCKS for a human |
| Every eraser idempotent | Temporal is at-least-once; idempotent steps make the result effectively-once |
| Dry run + human approval + four-eyes | Erasure is irreversible; the requester alone can't trigger it |
| SHRED_KEY last | Later steps may need the key to recognise the person's data |
| Final recount instead of trusting step reports | COMPLETED only when the passports and the key vault agree |
| No personal data in workflow history | Otherwise the erasure creates a new copy in Temporal |
| Plain temporal-sdk, no Spring Boot starter | Fewer moving parts on Spring Boot 4; the wiring is 3 beans |
| CopyConnector per store, implemented by the company | ForgetOps decides what to erase; the data owner performs it. ForgetOps never needs write access to a customer's database |
| Shared copies are redacted, not deleted (except caches) | Forgetting Priya must never destroy Rahul's data |
| Read back after redaction before marking ERASED | "We tried" becomes "we checked"; a connector bug can't produce a false receipt |
| Needles from decrypted records + her own messages | Exact details are what leaks; paraphrases are left to the Tracer (Day 8) |
| Cartographer: LLM judges meaning, regex can only add | A 7B model is useful but fallible; obvious identifiers must never be missed |
| Hunt with strong needles only; POSSIBLE matches never adopted where a row could be deleted | Entity resolution: two Priya Sharmas must not be merged |
| Adoption walks descendants | Taint flows forward even when the source is found late (catches first-name-only facts) |
| Discovered places become stores without a connector | Tracked and reported as gaps instead of silently ignored |
| Tracer: embeddings filter, LLM judges | Similar ≠ about her (Anjali vs Priya); judge calls are slow, so only the top 12 |
| Judge must quote verbatim phrases containing one of her anchors, ≤ 60% of every copy | A model mistake becomes "a human checks this", never "Anjali's sentence disappeared" |
| Summary rebuild: LLM call outside, swap inside one transaction | Crash-safe without holding a DB transaction open for an LLM call |

## Known limitations

- OpenBao runs in **dev mode**: keys live in memory and vanish on container restart, which shreds everyone. Fixed on Day 20.
- RAG retrieval has no similarity threshold yet (always top 3), which over-taints on purpose.
- Redaction is exact matching. LLM paraphrases of a person survive until the Tracer (Day 8); summaries are rebuilt, not surgically edited, until Day 9.
- The Tracer judges at most 12 texts per person and only rephrasings that contain one of her anchors; vaguer mentions are left for the Adversary (Day 11).
- Copies in discovered tables/files are found and tracked but not erased: there is no connector for them.
- A shared vector chunk that mentions her is purged whole (Rahul loses that chunk) until Day 9 re-embeds a redacted copy.
- Needle redaction can over-redact: a shared copy that mentions a different "Priya" would lose that word too. Conservative on purpose.
- Temporal runs as a dev server (history in memory). Restarting the container loses in-flight erasures. The cloud setup uses a real database.
- New data arriving for a person during their erasure isn't blocked yet; the final recount would catch it as LIVE.
- The purge doesn't yet guard against writes that land on the old collection during the copy (pause writes or double-write in production).
- Freed disk blocks aren't overwritten; the answer is encryption at rest with a destroyable key.
