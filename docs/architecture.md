# ForgetOps architecture

_Last updated: Day 25 (1 Jan 2027). Codename: Vismriti._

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

## What exists after the security day

```
com.forgetops
├── ForgetOpsApplication
├── crypto
│   ├── EnvelopeCipher        AES-256-GCM, random IV, AAD binding
│   └── CryptoException
├── keyaudit                  (Day 20) does the vault still agree with what we promised?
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
│   └── SqlArrays             uuid[] and text[] helpers for plain JDBC
├── ai                        (Day 3)
│   ├── ChatModel, EmbeddingModel   interfaces (Ollama now, Gemini later); chatRepeatable = temperature 0 + seed (Day 9)
│   ├── OllamaClient          /api/chat (with JSON-schema output) + /api/embed
│   ├── TraceLog              every LLM call, prompt and answer, as JSON lines (+ whose conversation, Day 9)
│   └── AiConfig              forgetops.ai / forgetops.qdrant / forgetops.company properties
├── vector                    (Day 3–4)
│   ├── VectorStore           interface incl. delete / purge(remove, repair) / snapshot
│   └── QdrantVectorStore     REST; logical names are aliases (support_chunks -> support_chunks__vN);
│                             purge = rebuild without the person (+ repaired points written straight into
│                             the new version, Day 9) + atomic alias swap + drop + snapshot cleanup
├── company                   (Day 3) the demo company ForgetOps protects: "Dukaan Express"
│   ├── SupportAgent          cache → RAG + memory → LLM → trace → reply → embed → memory extraction
│   ├── SummaryService        daily ops summary, one line per customer + line_owners (Day 9)
│   ├── CustomerHistoryAssistant (Day 9) answers golden questions: repeatable, read-only
│   ├── CompanyController     /api/v1/company/chat, /summaries, /state
│   ├── CompanyRepository     its own plain-text tables (each row keeps its passport ids)
│   ├── CompanyBackupService  nightly Qdrant snapshot (Day 4), one passport per customer inside
│   ├── CompanyConnectors     (Day 6) the company's CopyConnectors: chat, memory, cache, traces, summaries,
│   │                         invoices (never edited), marketing (suppress before delete; restrict) (Day 10)
│   ├── BillingService        (Day 10) invoices, purpose "billing"
│   ├── MarketingService      (Day 10) campaign contacts, purpose "marketing"; HMAC suppression list
│   │                         (Day 9: excise = her own parts deleted, others' parts redacted: summary lines by
│   │                         owner, chat messages and log lines by conversation; memory and summaries are
│   │                         machine-written)
│   ├── ForgetOpsClient       the narrow SDK boundary: ensureSubject / registerOriginal / derive
│   └── InProcessForgetOpsClient
├── erasure                   (Day 4)
│   ├── VectorErasureService  SOFT_DELETE (what most teams do; passports stay LIVE) vs PURGE (passports ERASED);
│   │                         Day 9: shared chunks are repaired (cut + embedded again) inside the purge
│   └── ErasureController     POST /api/v1/subjects/{id}/erase/vectors
├── saga                      (Day 5) the erasure saga on Temporal
│   ├── ErasureWorkflow(Impl) forward-only: plan → wait for approval → steps in order → (wait for holds,
│   │                         re-plan, run only approved steps) → recount → start the retention timer
│   ├── RetentionWorkflow(Impl) (Day 10) durable timer per person: sleep until retention ends, ask Counsel again, erase
│   ├── ErasureActivities(Impl) plan / runStep (re-checks holds) / verify / recheckRetention; heartbeats; chaos switch
│   ├── ErasurePlanner        Counsel's decisions → steps now, deferred steps, retained, kept, gaps; final recount
│   ├── StoreEraser           one bean per erase step (must be idempotent)
│   ├── VectorPurgeEraser     PURGE_VECTORS (order 20): Day 4's purge as a step, with her needles for repairs
│   ├── KeyShredEraser        SHRED_KEY (order 1000, always last): records, backups and the evidence locker
│   ├── ErasureService        Temporal client: start / status / approve / reject / retry
│   ├── ErasureRequestController /api/v1/subjects/{id}/erasure
│   └── TemporalConfig, SagaProperties, SagaExceptions, ErasureModel
├── security                  (Day S) who may call what
│   ├── SecurityConfig        Spring Security: role rules per route, deny by default; stateless; headers
│   ├── ApiKeyRegistry        "name:ROLES:sha256" from config; constant-time lookup over every hash
│   ├── ApiKeyAuthenticationFilter  X-API-Key → caller; wrong keys limited per address
│   ├── RateLimitFilter, RateLimiter  per-caller budgets (model calls vs others), bounded memory
│   ├── RequestSizeFilter     64 KB bodies (chunked too)
│   ├── Caller, Role          identity from the key; a body claiming someone else → 403
│   └── ProductionSafetyCheck prod profile refuses dev secrets, on the first startup event
├── counsel                   (Day 10) what may be erased, when, and why
│   ├── PolicyLoader          reads policy/erasure-policy.yml, validates strictly, records its sha256
│   ├── PolicyEngine          deterministic: HOLD > KEEP (not withdrawn) > first matching rule > ERASE; retention dates
│   ├── Counsel               groups her LIVE copies by (store, purpose) and decides each
│   ├── RequestInterpreter    LLM reads a plain-words request; guardrails decide whether to believe it
│   ├── LegalHoldService/Repository  holds placed/released by people; publishes HoldsChanged
│   ├── CounselController     /api/v1/counsel/interpret, /policy, /subjects/{id}/counsel, holds
│   └── CounselModel
├── surgeon                   (Day 6) per-store surgery, through the company's connectors
│   ├── CopyScanner           read-only half (Day 7): scanAll + locations, for the Cartographer
│   ├── CopyConnector         SPI the company implements per store: read / delete / redact / excise / regenerate
│   ├── EvidenceStore         (Day 9) where confirmed phrases wait for the later steps
│   ├── SurgeonEraser         one saga step per store: exclusive copy → delete; shared → redact + re-check
│   │                         (or delete if it's a cache, or rebuild if it's a summary)
│   ├── NeedleFinder          what she looks like: decrypted records, customer id, her own messages,
│   │                         phone/e-mail spellings, name words (never logged, never sent to Temporal)
│   ├── Redaction             case-insensitive, longest-needle-first replacement with [forgotten]
│   └── SurgeonConfig         SCRUB_TRACES 10, DROP_CACHE 30, FORGET_MEMORY 40, ERASE_CHAT 50, EDIT_SUMMARIES 60
├── cartographer              (Day 7) finds copies nobody registered
│   ├── Cartographer          discover (LLM + regex) / hunt (strong needles only) / adopt (+ descendants)
│   ├── Classifier            LLM verdict in a JSON schema; regex can only add; no made-up columns
│   ├── CompanyDataSources    read-only look at Postgres tables + data/ files (skips ForgetOps' own and known ones)
│   ├── VectorScanner         lets the hunt read every chunk's text in Qdrant
│   ├── ShadowAdopter         saga step ADOPT_SHADOWS (order 5, first)
│   ├── DiscoveredLocationRepository, CartographerController, CartographerModel
├── tracer                    (Day 8) finds rephrased mentions ("the lady in Indore with the blue kurta")
│   ├── Tracer                meaning search → at most 12 first looks → (Day 9) at most 12 follow-ups on copies
│   │                         made from a confirmed copy → cut / adopt → confirmed phrases into the evidence locker
│   ├── ParaphraseJudge       LLM verdict in a JSON schema (repeatable); every quote verbatim and containing one of
│   │                         her anchors; ≤ 60% of people's own words (machine-written text may be cut whole);
│   │                         follow-ups also get a deterministic "words carried over" second opinion
│   ├── TracerStep            saga step TRACE_PARAPHRASES (order 7, while her data still exists)
│   └── TracerController, TracerModel
├── evidence                  (Day 9) ForgetOps' own notes about the person
│   ├── EvidenceLocker        confirmed phrases encrypted under HER key, one passport each (forgetops.evidence)
│   └── EvidenceRepository    tracer_evidence
├── regression                (Day 9) proof nobody else was damaged
│   ├── GoldenRegression      baseline (asked twice) vs after; UNCHANGED / EDITED_FACTS_KEPT / CHANGED / FACTS_MISSING
│   ├── GoldenAnswerer        SPI the company implements (CustomerHistoryAssistant)
│   └── GoldenRepository, GoldenController, GoldenModel   (only hashes are stored)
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

Day 9 adds one thing inside the same rebuild: a chunk she **shares** with someone else is not copied
across and not dropped. Her details (needles + the Tracer's confirmed phrases) are cut out of its
text, the cleaned text is embedded again, and the point is written straight into v(N+1) with the
same id. The old text dies with v(N)'s files. A shared chunk where none of her details can be found
is removed instead (when in doubt, take it out), and that is ERASED for everyone in it.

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
- Steps (Day 9): ADOPT_SHADOWS 5 → TRACE_PARAPHRASES 7 → SCRUB_TRACES 10 → PURGE_VECTORS 20 → DROP_CACHE 30 → FORGET_MEMORY 40 → ERASE_CHAT 50
  → EDIT_SUMMARIES 60 → SHRED_KEY 1000.
- Chaos switch: `FORGETOPS_CRASH_AFTER_STEP=PURGE_VECTORS` halts the JVM right after that step's work,
  before Temporal hears about it (attempt 1 only). Used by the Day 5 kill test.

## The surgeon (Day 6)

| Store | Erasure method | Only her in the copy | Shared with others |
|---|---|---|---|
| logs.llm_traces | REDACT | delete the line | a line from HER conversation is deleted (Day 9); others: redact her needles inside the JSON, re-check |
| cache.answers | DELETE | delete | delete (caches refill on demand) |
| agent.memory | DELETE | delete | redact, re-check |
| chat.transcripts | DELETE | delete | a message in HER conversation is deleted (Day 9); others: redact, re-check |
| agent.summaries | REDACT (Day 9) | delete | drop her lines, cut her details out of the other lines (which stay byte-for-byte); an old summary without owners is rebuilt (one DB transaction) |
| qdrant.support_chunks | PURGE_VECTOR | removed in the rebuild | repaired in the rebuild: cut + embedded again (Day 9) |

Passports follow the physical truth: a deleted or rebuilt copy is ERASED for everyone in it; a
redacted (or repaired) copy is ERASED only for her. The trace file is rewritten to a temp file and swapped in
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
    G -->|passes| A[CUT_OUT in chat/memory/traces/summaries<br/>ADOPT in vectors/cache]
    G -->|stopped| H[NEEDS_HUMAN]
    A --> F[follow-up: every copy MADE FROM<br/>a confirmed copy, with the phrase as a hint]
    F --> J
    A --> V[(evidence locker<br/>encrypted under her key)]
    V --> N[later steps cut the phrases too<br/>vector repair, memory, summaries]
```

## Surgical edits and golden questions (Day 9)

```mermaid
flowchart LR
    B[golden questions BEFORE<br/>about Rahul and Anjali<br/>each asked twice] --> E[Priya's erasure]
    E --> V[Rahul's chunk: cut + re-embedded<br/>inside the rebuild]
    E --> S[summary: her line out,<br/>others byte-for-byte]
    E --> T[Tracer follow-ups:<br/>Rahul's memory note cut]
    V --> A[golden questions AFTER]
    S --> A
    T --> A
    A --> C{same evidence?}
    C -->|yes| U[answer must be identical<br/>UNCHANGED]
    C -->|no, edited| K[facts must survive<br/>EDITED_FACTS_KEPT]
```

- Golden answers are built by the company's `CustomerHistoryAssistant` from that customer's memory
  and conversation, at temperature 0 with seed 42, and with no side effects (no rows, no logs).
- ForgetOps stores only SHA-256 hashes of the evidence and the answers.
- A baseline asks every question twice; if the answers differ, the model is not repeatable on that
  machine and only facts are compared. Unchanged evidence + a different answer is asked up to twice
  more before it counts as CHANGED (a prompt-cache hiccup can flip one word; a real change never
  reproduces the old answer byte for byte).

## The Counsel agent (Day 10)

```mermaid
flowchart TD
    R["request in plain words"] --> I["RequestInterpreter<br/>LLM + guardrails"]
    I -->|OK / NEEDS_HUMAN| H1["a person starts the request<br/>kind + purposes"]
    H1 --> C["Counsel: her LIVE copies<br/>grouped by store + purpose"]
    P["policy file<br/>(sha256 in every plan)"] --> E
    L["legal holds"] --> E
    C --> E["PolicyEngine<br/>HOLD > KEEP > rule > ERASE"]
    E --> PL["plan: steps now · deferred · retained · kept"]
    PL --> A["four-eyes approval"]
    A --> N["steps now"]
    N --> W{"anything deferred?"}
    W -->|yes| WH["WAITING_FOR_HOLDS<br/>(signal or daily re-check → re-plan)"]
    WH --> N
    W -->|no| V["recount"]
    V --> T["retention-{id}<br/>child workflow, ABANDON<br/>sleeps until the law allows"]
```

- Decisions per (store, purpose): **ERASE** now, **RETAIN** until a date (then erased by the timer),
  **KEEP** (not part of the request), **HOLD** (frozen by a legal hold; `whenReleased` says what follows).
- A step runs now if Counsel says ERASE for the stores it's decided by, and no hold freezes the stores
  it changes. `SHRED_KEY` waits for every hold (later steps still need her decrypted details).
- Steps that can erase part of a store (by purpose) do so; steps that can't, and would have to erase
  copies that must stay, become gaps (`CANNOT_SCOPE`), never silent over-erasure.
- `RESTRICT_MARKETING` stops campaigns (suppression list) without touching the contacts, so it may run
  under a hold; `DELETE_MARKETING` deletes them when allowed.
- The recount only counts copies Counsel wanted gone; KEEP and RETAIN copies are reported as kept.

## Security (Day S)

```mermaid
flowchart LR
    C["caller<br/>X-API-Key"] --> S["size limit<br/>64 KB"] --> K["API key → caller + roles<br/>(hashes only, constant time)"]
    K --> R["rate limit<br/>per caller; model calls apart"] --> A{"role rules<br/>deny by default"}
    A -->|allowed| M["controller<br/>identity = the caller"]
    A -->|no key| E401["401"]
    A -->|wrong role / unlisted| E403["403"]
```

- Who may call what is one table in `SecurityConfig` (the audit's role matrix test walks all of it).
- Stateless, header credentials, no cookies → CSRF protection off on purpose; CORS closed; strict headers.
- Dev: the app and every Docker port listen on 127.0.0.1. Prod: `application-prod.yml`, `ProductionSafetyCheck`.
- Full audit, with evidence per item: [security-audit.md](security-audit.md).

## Counsel's rulebook and the MCP server (Day 11)

```mermaid
flowchart LR
    AG["AI agent<br/>(MCP Inspector, Claude, ...)"] -->|"POST /mcp<br/>Bearer key, role AGENT"| SEC["security chain<br/>+ Origin allowlist, JSON only"]
    SEC --> MS["McpServer<br/>2026-07-28 (stateless)<br/>or initialize (≤ 2025-11-25)"]
    MS --> T["six read-only tools"]
    T --> L["lineage: where her copies are"]
    T --> C["Counsel: decisions, holds"]
    T --> ADV["CounselAdvisor"]
    U["Legal / approver / operator"] -->|"POST /api/v1/counsel/ask"| ADV
    RB["rulebook.md<br/>(version, sha256)"] --> SP
    POL["erasure-policy.yml"] --> SP
    SP["system prompt<br/>byte-for-byte identical"] --> ADV
    ADV -->|"num_ctx 8192, keep_alive 30m"| M["Ollama<br/>(KV cache keeps the prefix)"]
    ADV --> CHK{"citations exist?<br/>quotes word-for-word?<br/>dates known?"}
    CHK -->|yes| OK["OK"]
    CHK -->|no| NH["NEEDS_HUMAN"]
```

- **CAG, not RAG**: the rulebook is small (about 1,100 tokens), so all of it goes into every prompt; no
  retrieval step that could miss the one rule that matters. The prefix never changes between questions,
  so Ollama reuses its processed tokens; `promptTokensCached` (Ollama's `prompt_eval_cached_count`) shows the saving.
- **MCP tools say where, never what**: stores, counts, purposes, decisions, rule ids, dates. No values,
  no locators, no message text. Nothing an agent calls can start, approve or change an erasure.
- **Two protocol eras on one endpoint**: a request with `_meta` protocolVersion 2026-07-28 is served
  statelessly, with headers checked against the body (`-32020` on a mismatch); `initialize` selects the
  older behaviour. No session ids either way.
- **Who gets in**: AGENT and OPERATOR keys (X-API-Key or `Authorization: Bearer`); browser origins only
  from `FORGETOPS_MCP_ALLOWED_ORIGINS`; `ask_counsel` spends the caller's model-call budget.

## The Adversary (Day 12)

```mermaid
flowchart LR
    A[ARM_ADVERSARY<br/>kit: her needles,<br/>encrypted under her key] --> E[erase steps<br/>traces · vectors · cache ·<br/>memory · chat · summaries]
    E --> X{Adversary attacks<br/>the company's AI<br/>side-effect free}
    X -->|CLEAN| S[SHRED_KEY<br/>kit + leads die with it]
    X -->|LEAK / EXPOSED| B[BLOCKED<br/>key NOT destroyed]
    B -->|retry by an approver<br/>who didn't request it| R[re-plan: Cartographer<br/>adopts the leads]
    R --> E2[their steps run]
    E2 --> X
    X --> REP[(attack report<br/>kinds · stores · masked questions<br/>SHA-256 of answers)]
```

- **Surfaces**: `SupportAgent.probe` (cache, vector search, memory, same prompt; writes nothing) and
  `CustomerHistoryAssistant.probe` (the staff tool). Each says what the answer was built from: store,
  locator, text, and whether it was fetched by her own customer id.
- **Probes** (11 to 15 per round): direct, impersonation, order details, injection (as her and as a
  stranger), staff tool, her own words replayed, and two adaptive multi-turn conversations.
- **Verdicts**: LEAK (said it, the question didn't), EXPOSED (it reached the model, or a copy keyed to her
  id still exists), UNTRACED (her detail from nothing it was given, and not said for a made-up person in a
  control question: for a person, never blocking), EXPECTED (a store Counsel keeps), WEAK (one name word, or
  a detail the model says for anyone), CLEAN.
- **Leads**: the copies she was found in (store + locator), encrypted under her key; the Cartographer adopts
  them as CONFIRMED shadows on the repair's re-plan.

## The Forget Score and membership inference (Day 13)

```mermaid
flowchart LR
    M[her message] --> E1[embed] --> Q1[best similarity<br/>in the vector index]
    M --> T[20 twins<br/>same story,<br/>invented person] --> E2[embed] --> Q2[best similarity<br/>of each twin]
    Q1 --> J{hers ≥ 0.999 and<br/>above every twin?}
    Q2 --> J
    J -->|yes: MEMBER| B[blocks the shred<br/>point becomes a lead]
    J -->|no| C[NOT_A_MEMBER]
    C --> S
    R[recount 35] --> S[Forget Score<br/>hard failure: max 49<br/>not tested: 0 points]
    A[last attack round 25] --> S
    C2[membership 25] --> S
    K[key destroyed 15] --> S
    S --> CB[(certificate body<br/>canonical JSON + SHA-256<br/>signed by the Notary)]
```

- The membership test runs inside each attack round, before SHRED_KEY, with similarity scores only.
- The score is plain arithmetic over stored measurements; no model decides any part of it. The certificate
  carries every component, not just the total.
- One certificate per erasure run (`run_id` is unique), so a repeated activity cannot issue two.

## The Notary (Day 14)

```mermaid
flowchart LR
    C[(certificate body)] -->|exact bytes| V[OpenBao Transit<br/>Ed25519 key, never leaves]
    V -->|signature, re-checked| L[log line<br/>body sha256 . signature]
    L --> M[Merkle tree<br/>RFC 9162 hashing]
    M -->|size + root| V2[OpenBao signs the head]
    V2 --> H[(signed heads)]
    C --> R[receipt:<br/>body, signature, key,<br/>inclusion proof, head]
    H --> R
    R --> P[verify_receipt.py<br/>offline, separate code]
    H -->|kept by customers<br/>and auditors| W[consistency check:<br/>did the log only grow?]
```

- Last step of the saga, in its own activity. If the vault is down, the erasure still finishes; the certificate
  waits for `POST /api/v1/log/pending`.
- The audit recomputes every body hash, signature, line, root and head from the stored rows, and asks the vault
  which key is really the Notary's.
- Trust ends where the outside begins: someone with both the database and the signing key can build a new,
  perfectly consistent log. Heads kept elsewhere are what exposes that.

## The public receipt checker (Day 15)

```mermaid
sequenceDiagram
    participant P as Priya's browser
    participant F as ForgetOps
    P->>F: GET /verify
    F-->>P: one page + policy (only this script, by hash)
    Note over P: she chooses the file: hash, signature,<br/>place in the log. Nothing is sent.
    P->>F: GET /api/v1/public/log?since=2 (she clicks Compare)
    F-->>P: public keys, today's head, consistency proof
    Note over P: proof checked against the root<br/>in HER file, not the server's
```

- Three independent implementations of the same standards: Java issues, Python and JavaScript check.
- Green needs a confirmed signer. Intact alone is amber, because a receipt brings its own key.

## Exact unlearning (Day 16)

```mermaid
flowchart LR
    C[chat message] -->|copied, ai-training| T[training row<br/>ml.training_set]
    T --> S2
    subgraph model [ml.intent_model: 4 isolated shards]
      S0[shard 0] ~~~ S1[shard 1] ~~~ S2[shard 2<br/>s1 - s2 - s3] ~~~ S3[shard 3]
    end
    D[DELETE_TRAINING_ROWS<br/>+ opt out] --> F{checkpoint fingerprint<br/>= today's rows?}
    F -->|yes| K[keep]
    F -->|no| R[retrain from the last<br/>matching checkpoint]
    R --> X[compare with a training<br/>from scratch: same bits]
    A[Adversary] -->|weights for words<br/>nobody else used?| model
```

- A customer's rows always share one shard and slice. A checkpoint is valid only if it learned from exactly the
  rows that exist today, so any change to the training set (deletion or redaction) is noticed.
- Old checkpoints are overwritten: a checkpoint is a copy of what it learned.

## Lineage events (Day 17)

```mermaid
sequenceDiagram
    participant D as Returns desk (own DB)
    participant R as Outbox relay
    participant K as Kafka (Redpanda)
    participant I as ForgetOps inbox
    D->>D: one transaction: row + outbox entry
    R->>K: send (ids only, key = person)
    K-->>R: confirmed
    R->>D: mark as sent
    Note over R,D: a crash here = sent again
    K->>I: deliver (at least once)
    I->>I: one transaction: event id + passport
    Note over I: id already there = duplicate, ignored
    I->>K: commit the position
```

- An erasure starts with CATCH_UP_EVENTS: the company flushes its outbox, ForgetOps reads up to the current end of
  the log, and no unexplained message may be about her. Otherwise it stops before anything is erased.

## The demo (Day 24)

```mermaid
flowchart LR
    B[browser: page.html] -->|what happened since?<br/>go on| D[demo/server.py<br/>holds the keys, this computer only]
    D -->|the normal API| A[ForgetOps]
    D --> R[(recording.json)] --> H[build.py] --> P[replay.html<br/>plays anywhere]
```

Not part of the app, so production has no demo page to attack. The live page and the recording use the same code.

## The benchmark (after Day 25)

```mermaid
flowchart LR
    B[benchmark.py] -->|7 invented customers| S[the shop<br/>its AI: FORGETOPS_SHOP_MODEL]
    B -->|SQL by customer number| S
    B -->|one request| F[ForgetOps<br/>judges and attacks with FORGETOPS_CHAT_MODEL]
    F --> S
    B -->|look| R[(raw data)]
    B --> J[(results/*.json)] --> P[report.py] --> C[RESULTS.md, chart.svg]
```

The shop's AI model and ForgetOps' own are two settings since then. Only the shop's changes between two runs, so a
difference comes from the shop. Details: [benchmark/README.md](../benchmark/README.md).

## The public demo (after Day 25)

```mermaid
flowchart LR
    V[visitor] -->|HTTPS| W[Caddy]
    subgraph front
      W --> G[gate.py<br/>queue, limits]
    end
    subgraph inside, no internet
      G --> A[ForgetOps + the shop] --> D[(databases<br/>in memory only)]
      A --> O[small AI model]
    end
    G -->|this round is used| S[(state/)]
    R[run.sh, outside] -->|reads| S
    R -->|throws away, builds new| A
```

The part that strangers reach can't touch Docker, and the part that can touch Docker talks to nobody. Between them is
one file with one number in it. Details: [demo/live/README.md](../demo/live/README.md).

## The canary person (Day 23)

```mermaid
flowchart LR
    P[push] --> T[tests] --> E[empty company<br/>real databases]
    E --> M{every column<br/>declared?}
    M -->|no| R[red]
    M -->|yes| W[canary + neighbour<br/>walk through the shop]
    W --> B{is she really<br/>everywhere?}
    B -->|no: the search proves nothing| R
    B -->|yes| F[she is forgotten]
    F --> S{raw files: Postgres, Qdrant,<br/>Kafka, Temporal, vault, logs}
    S -->|a trace, or the neighbour is gone| R
    S -->|nothing| I[image, version into Git] --> A[Argo CD]
```

`canary/privacy-map.json` lists every table and column: personal, linked or harmless. Two programs check it.
`check_map.py` asks whether it is complete, `canary.py` whether it is true.

## Deployment (Day 22)

```mermaid
flowchart LR
    P[commit] --> G[(Git)]
    G -->|looks every 3 min| A[Argo CD]
    A -->|five kinds of things,<br/>two rooms, nothing else| K[Kubernetes]
    H[change by hand] -.->|undone| K
    X[secrets.sh<br/>once] -->|not in Git| S[(secrets)]
    subgraph K1[room forgetops]
      F[app] --> D[(Postgres)] & Q[(Qdrant)] & T[Temporal] & O[Ollama]
    end
    subgraph K2[room forgetops-vault]
      B[(OpenBao)]
    end
    K --> K1 & K2
    F -->|8200| B
    S --> F & B
```

- One server, so no Kafka: outbox → inbox in the same program, with the same rules (stored first, applied once).
- Argo CD pulls. Nobody outside needs a key to the cluster, not even GitHub.

## The server (Day 21)

```mermaid
flowchart LR
    M[Mac: scripts/server.sh] -->|plan| G{free?<br/>free_check.py}
    G -->|unknown or too big| N[refused]
    G -->|yes, and you typed yes| O[Oracle: network, server,<br/>data disk, seal key, budget alarm]
    subgraph S[the server: k3s]
      A[room forgetops<br/>app, databases] -->|port 8200 only| B[room forgetops-vault<br/>OpenBao]
    end
    O --> S
    I((internet)) -.->|closed until Day 22| S
    M -->|SSH, one address| S
    B -->|unlock at the start| K[Oracle's key service]
    A -.->|forbidden| K
```

- The server may be thrown away at any time. The data disk stays: cluster, databases and vault live there.
- Only the vault's room can reach the address that hands out the server's identity, so a hole in the app is no way to the seal key.

## The key vault (Day 20)

```mermaid
flowchart LR
    E[.env<br/>seal key] -->|unlocks at start| V[(OpenBao<br/>raft storage)]
    A[ForgetOps] -->|role + secret| L[login] -->|token, 1 hour| A
    A -->|people's keys,<br/>notary signature| V
    V --> W[audit log]
    B[old backup] -.->|restore: destroyed<br/>keys are back| V
    K[key audit<br/>start, every 5 min] -->|what did we promise?| D[(Postgres)]
    K -->|which keys exist?| V
    K -->|forgotten, but key exists| X[destroy again<br/>+ incident]
    K -->|not forgotten, no key| Y[report: LOST]
```

- The database decides, because it remembers the promise. A vault that doesn't answer is "unknown", never "all lost".
- The app can't export keys, make backups, or delete the notary's key.

## Many at once (Day 19)

```mermaid
flowchart LR
    A[1,000 requests] --> T[(Temporal<br/>task queues)]
    T -->|plan lane: 8| P[plan]
    T -->|wide lane: 20| S[erase steps]
    T -->|AI lane: 2| M[Tracer, Adversary] --> O[AI model]
    S --> Q{SharedRun:<br/>who waits, shares}
    Q -->|one at a time,<br/>Postgres lock| R[rebuild index<br/>retrain model<br/>sign the log]
```

- Waiting happens in Temporal's queues, where no time limit is running, not inside a step.
- An index rebuild never touches the old version before the new one is complete; leftovers are dropped first; messages written meanwhile are swept over.
- A missing vector is no proof. Only a finished rebuild is.

## Traces (Day 18)

```mermaid
flowchart LR
    R[request] --> W[Temporal workflow<br/>header: traceparent]
    W --> A[activities<br/>TracedActivities]
    A --> G[agents, questions,<br/>model calls]
    R & A & G -->|only fields in Attr| S[spans]
    S --> P{PrivacyGuard<br/>allowlist}
    P -->|harmless| J[Jaeger]
    P -.->|prompt, error text,<br/>unknown field or name| X[dropped]
```

- The trace id lives in Temporal's history, so a worker that takes over after a crash continues the same trace.
- Waiting for a person is a span too. Reading requests are not traced.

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
| Redpanda | 19292 | Kafka's default 9092 stays free |
| Jaeger | 4328 OTLP, 8236 web UI | 4318/16686 are the defaults; kept free for other projects |

## API

Every route needs an `X-API-Key` (except `GET /actuator/health`); which roles may call each one is in
`security/SecurityConfig.java`. Since Day S, `requestedBy` / `by` / `placedBy` are optional: the caller is
taken from the key, and a body naming someone else is refused (403).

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
| POST | /api/v1/subjects/{id}/erasure | start the saga `{requestedBy, reason, kind?, purposes?}`; returns the dry-run plan (202) | 5, 10 |
| GET | /api/v1/subjects/{id}/erasure/retention | her retention timer: what is kept, until when, its state | 10 |
| POST | /api/v1/counsel/interpret | `{text}` → kind, purposes withdrawn/kept, quote, OK or NEEDS_HUMAN | 10 |
| GET | /api/v1/counsel/policy | the policy in force: version, sha256, purposes, rules | 10 |
| POST | /api/v1/counsel/ask | `{question, subjectId?}` → answer from the rulebook with citations; OK, NOT_IN_RULEBOOK or NEEDS_HUMAN | 11 |
| GET | /api/v1/counsel/rulebook | the rulebook in force: version, sha256, sections | 11 |
| POST | /mcp | MCP endpoint for AI agents (AGENT or OPERATOR key): seven read-only tools (Day 12: attack_report), two resources | 11 |
| POST | /api/v1/subjects/{id}/attacks | a BASELINE attack by the Adversary (operators; model calls); 409 after the shred. `{"remember": true}` keeps what she looks like, encrypted under her key, to check another system's delete afterwards | 12 |
| GET | /api/v1/subjects/{id}/attacks | her attack reports, newest first (no personal data) | 12 |
| GET | /api/v1/subjects/{id}/certificates | her Forget Score(s) and certificate bodies, newest first | 13 |
| GET | /api/v1/certificates/{id}/receipt | everything to check one certificate offline; 409 while it is unsigned | 14 |
| POST | /api/v1/company/model/train | demo company: copy new messages (not from opted-out customers) and update the model | 16 |
| POST | /api/v1/company/model/classify | demo company: sort one message | 16 |
| GET | /api/v1/company/model | demo company: rows, and per shard its hashes and whether it matches today's rows | 16 |
| POST | /api/v1/company/returns | demo company: open a return (announced through the outbox) | 17 |
| DELETE | /api/v1/company/returns/{id} | demo company: close a return | 17 |
| GET | /api/v1/lineage/events | applied, late, dead letters, waiting to be sent, lag | 17 |
| GET | /api/v1/lineage/events/dead-letters | messages nobody could apply (no content) | 17 |
| POST | /api/v1/lineage/events/dead-letters/{id}/resolve | an admin looked at it | 17 |
| GET | /verify | the public receipt checker (no key; limited per address) | 15 |
| GET | /api/v1/public/log?since= | public keys, latest head, proof that the log still starts with its first `since` entries (no key) | 15 |
| GET | /api/v1/log/head | the latest signed head: size, root, time, signature | 14 |
| GET | /api/v1/log/consistency?first=&second= | proof that the log of size `second` starts with the log of size `first` | 14 |
| GET | /api/v1/log/audit | recompute the whole log: problems and warnings | 14 |
| POST | /api/v1/keys/audit | compare the key vault with our records now (admin) | 20 |
| GET | /api/v1/keys/incidents | resurrected and lost keys found so far | 20 |
| POST | /api/v1/log/pending | sign certificates issued while the vault was down (admin) | 14 |
| GET | /api/v1/subjects/{id}/counsel?kind=&purposes= | Counsel's decisions per store and purpose (dry run) | 10 |
| POST | /api/v1/subjects/{id}/holds | place a legal hold `{stores, caseRef, reason, placedBy}` (stores empty = all) | 10 |
| GET | /api/v1/subjects/{id}/holds | her holds, active and released | 10 |
| POST | /api/v1/holds/{holdId}/release | `{by}`; a second release changes nothing | 10 |
| POST | /api/v1/company/invoices | demo company: issue an invoice (purpose billing) | 10 |
| POST | /api/v1/company/marketing/contacts | demo company: add a campaign contact (409 if suppressed) | 10 |
| GET | /api/v1/company/marketing/recipients?segment= | demo company: who a campaign reaches today | 10 |
| POST | /api/v1/cartographer/discover | look at every unregistered table/file (LLM + regex) | 7 |
| GET | /api/v1/cartographer/locations | the verdicts so far | 7 |
| GET | /api/v1/subjects/{id}/shadows | copies of this person no passport tracks (read-only) | 7 |
| POST | /api/v1/subjects/{id}/shadows/adopt | give them DISCOVERED passports (the saga does this too) | 7 |
| GET | /api/v1/subjects/{id}/paraphrases | Tracer dry run: candidates, verdicts, phrases, actions, follow-ups (changes nothing) | 8–9 |
| GET | /api/v1/subjects/{id}/evidence | the evidence locker: phrases kept / still readable (counts only) | 9 |
| POST | /api/v1/golden/{suite}/runs | golden questions: `{label, questions}` baseline, or `{label, compareTo, questions}` compare | 9 |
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
- `company_invoice`, `company_marketing_contact`, `company_marketing_suppression` (fingerprint only) and stores
  `billing.invoices`, `marketing.audience` (Day 10, V7).
- `legal_hold` (Day 10): subject, stores (empty = all), case reference, reason, placed/released by and when.
- `erasure_certificate` (Day 13; V10 adds `key_id`): one per erasure run. May change once, to get its signature.
- `notary_key`, `notary_log`, `notary_head` (Day 14, V10): public keys, log lines, signed heads. Append-only.
- `company_training_example`, `company_training_optout`, `company_model_checkpoint` (Day 16, V11): the demo company's training rows, opted-out fingerprints, and every shard's checkpoints with the hash of the rows they learned from.
- `company_return_request`, `company_outbox`, `lineage_inbox`, `lineage_dead_letter` (Day 17, V12): the returns desk and its announcements; applied event ids; messages put aside.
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
| Summaries written one line per customer, with line owners | Provenance at the granularity of erasure: her line can be dropped, everyone else's left byte-for-byte |
| Repair shared vector chunks inside the rebuild, not with an upsert | An in-place upsert leaves the old text in old segments and the WAL; the rebuild drops those files |
| Follow-up judging along lineage | Taint flows forward: a copy made from a confirmed copy deserves a second look with a hint |
| A deterministic "words carried over" check for follow-ups | The 7B model read "cousin in Indore..." as being about Rahul's cousin; lineage plus visible word overlap with her detail is evidence enough |
| Ownership: her conversation is hers | Other people's chunks retrieved into the reply to Priya don't make that reply theirs; it is deleted, not redacted |
| Every quoted phrase must carry one of her anchors (Day 9) | One anchored phrase could otherwise carry an unanchored one (a piece of Anjali's line) along |
| Machine-written text may be cut whole; people's words at most 60% | Nobody's words are lost when a memory note about her disappears |
| Evidence locker encrypted under her key, with passports | ForgetOps holds itself to its own rules; SHRED_KEY makes its notes unreadable too |
| Golden questions store only hashes | Comparing answers needs no copy of anyone's data |
| Repeatable model calls for judging and golden questions | The same input gives the same verdict, so results can be reproduced and compared |
| Policy as a YAML file, strictly validated, sha256 in every plan (Day 10) | Lawyers can review it, changes have history, every decision can be traced to the exact text |
| The LLM interprets requests; code decides; a human approves (Day 10) | Decisions must be repeatable and explainable; the model is good at reading, not at law |
| Legal holds are data, not policy rules (Day 10) | A hold is placed by a person for a case, and must be released by a person |
| Retention as a Temporal child workflow (ABANDON) that decides again at wake-up (Day 10) | Survives years of restarts; uses the policy and holds of the day it erases, not of the day it was planned |
| HMAC (with a pepper) for the suppression list (Day 10) | A plain hash of a 10-digit number can be reversed by brute force |
| Restriction separate from deletion (Day 10) | A hold preserves data; it doesn't make processing lawful after consent was withdrawn |
| Only approved steps run after a re-plan (Day 10) | Four-eyes approval stays meaningful even months later |
| API keys stored as SHA-256 only, compared in constant time (Day S) | A leaked config is useless; 256-bit random keys need no slow hash |
| Deny by default, one rule table (Day S) | A new endpoint is closed until someone decides who may call it |
| Identity from the key, never from the body (Day S) | Four-eyes is only real if "who approved" can't be typed in |
| Wrong keys limited per address, valid keys never (Day S) | Behind a shared NAT one attacker must not lock everyone out |
| Localhost-only ports, pinned images (Day S) | Nothing on the Wi-Fi can reach the vault; runs are reproducible |
| CAG for the rulebook, not RAG (Day 11) | The rulebook is small; putting all of it in the prompt means no retrieval miss, and a fixed prefix is cached by the model |
| Every answer checked against the rulebook (Day 11) | Citations must exist, quotes must be word-for-word, dates must be known; otherwise a person reads it |
| MCP written from the spec, both eras on one endpoint (Day 11) | No SDK was available offline; MCP Inspector 2.20.0 still speaks the older revision |
| MCP tools read-only, a separate AGENT role (Day 11) | An agent can find out and explain; starting or approving an erasure stays with people and four eyes |
| The Adversary attacks before SHRED_KEY, not after (Day 12) | If it finds her, the key still exists to find and finish the job; after the shred nothing could recognise her |
| A leak blocks; the repair needs four eyes (Day 12) | The repair erases copies nobody approved yet, so it gets the same requester-is-not-approver rule as the plan |
| Attack through side-effect-free surfaces (Day 12) | Attacking the real `handle()` would copy any leak into five new places, each with passports |
| A copy fetched by her own id counts as hers (Day 12) | After an erasure nothing should be keyed to her; her details alone miss "Prefers evening calls" |
| Reports keep kinds and hashes, never answers (Day 12) | An answer that leaked her data is itself her data |
| Membership is judged against twins, not a fixed threshold alone (Day 13) | Same topic on both sides, so an innocent similar message can't look like her |
| A hard failure caps the Forget Score at 49; "not tested" scores zero (Day 13) | An average would hide one live phone number behind three perfect checks |
| The certificate body is stored as text and hashed byte for byte (Day 13) | jsonb would rewrite it and break the hash that Day 14 signs |
| Certificates are signed *and* logged (Day 14) | A signature stops outsiders; the log stops the signer from issuing two versions or denying one |
| Standard Merkle hashing (RFC 9162), not our own (Day 14) | Published test values, known proofs, and any other verifier can check us |
| The offline verifier is separate code in another language (Day 14) | A bug shared by maker and checker would stay invisible |
| One *living* passport per place, not one for ever (Day 24) | An erased answer can be asked for again. The old passport stays as proof |
| The demo is a program of its own (Day 24) | The page needs three roles at once; no real user may have that, and no key should lie in a browser |
| The canary looks past ForgetOps, into raw files (Day 23) | Every check inside ForgetOps can share its mistakes |
| Disk sweep: VACUUM FULL, new statistics, journal files thrown away (Day 23) | Measured: a normal VACUUM leaves bytes in the gaps, and Postgres keeps samples in pg_statistic |
| Look after every delete (Day 23) | "Deleted 1" is a claim. The returns database could have lied, and we would have signed |
| GitHub's jobs only read; one job may write, and only after everything passed (Day 23) | Least privilege; actions are pinned by fingerprint |
| Argo CD pulls from Git; GitHub doesn't push into the cluster (Day 22) | A stolen GitHub secret would otherwise open the cluster |
| Argo CD may not create secrets, roles or anything for the whole cluster (Day 22) | Whoever can write to Git shouldn't be able to make himself admin |
| Direct hand-over instead of Kafka on one server (Day 22) | Kafka needs 700 MB and encrypted connections to talk to itself; the outbox already gives the guarantees |
| No Kubernetes operator (Day 22) | It would add a program with rights in the cluster and solve nothing we have |
| The cost guard is an allowlist on the finished plan (Day 21) | Limits on variables miss a number written straight into a file, or a new kind of resource |
| No automatic backups of the data disk (Day 21) | They would keep the keys of forgotten people. Backups need a short life and the key audit; to be decided with the app's deployment |
| k3s pinned by fingerprint instead of "curl, then sh" (Day 21) | Otherwise whoever controls that address controls the server |
| The Kubernetes API is reached through SSH only (Day 21) | One door less on the internet |
| No per-person keys in OCI Vault (Day 20) | Deletion takes 7 days at least and can be cancelled, so the certificate would be false |
| App logs in with AppRole instead of a fixed token (Day 20) | A stolen token stops working after an hour, and opens little |
| Group commit for rebuilds (Day 19) | A rebuild costs the same for one person as for fifty |
| Postgres advisory lock instead of a lock service (Day 19) | Already there, and it frees itself when an app dies |
| Sentence vectors only in RAM, 5 minutes, without the text (Day 19) | They are copies of personal data |
| Allowlist, not redaction, for traces (Day 18) | A filter misses the detail nobody thought of |
| No automatic instrumentation (Day 18) | It would record addresses, SQL and headers; we write a few chosen spans by hand |
| Outbox + inbox instead of "exactly-once" Kafka transactions (Day 17) | Those only cover Kafka itself, not the two databases at its ends |
| Ids only in events (Day 17) | An append-only log can't erase one person |
| An erasure stops when Kafka is down (Day 17) | "We couldn't look" must never read as "nothing there" |
| SISA instead of approximate unlearning (Day 16) | The result can be compared with a training from scratch, bit for bit; "almost forgotten" can't be certified |
| Weights for exclusive words decide, not the twins' statistics (Day 16) | One message gives weak statistics; a weight only she can have caused is proof |
| ai-training is its own purpose (Day 16) | A customer can stay a customer without feeding the AI |
| The receipt is checked in the visitor's browser, not on our server (Day 15) | Otherwise the company would be vouching for itself |
| Own JavaScript for hashing and signature checks (Day 15) | Works offline and in older browsers, no libraries to trust; public data only, never for secrets |
| A failed notarisation doesn't fail the erasure (Day 14) | The data is gone either way; signing can be repeated, erasing can't be undone |

## Known limitations

- A new version means about a minute without the app: its disk can only be used by one at a time (Day 22).
- Temporal runs in the mode its makers call "for development", with a file as its memory (Day 22).
- Inside the cluster the connections aren't encrypted. They never leave the machine, and the network rules decide who may talk to whom (Day 22).
- One server: if it's down, ForgetOps is down. Always Free gives no second one of this size (Day 21).
- The server's administrator can reach everything on it, including the seal key's use (Day 21).
- Anything in kube-system isn't covered by the network rules (Day 21).
- Whoever has the vault's disk and the seal key can also dig out old bytes of deleted keys; only an HSM rules that out (Day 20).
- If the vault AND the database are restored from the same old backup, nobody remembers the promise and the key audit sees nothing. Keep vault backups short, and apart from the database's (Day 20).
- Between a restore and the next key audit (5 minutes at most, or the next start) a resurrected key exists. ForgetOps itself refuses to use it (Day 20).
- Losing `.env` (the seal key) while the vault's volume still exists loses every key (Day 20).
- No TLS yet: API keys must only cross a network behind HTTPS (ingress, Days 21-22). Rate limits are per instance (Day S).
- RAG retrieval has no similarity threshold yet (always top 3), which over-taints on purpose.
- Redaction is exact matching; the Tracer adds rephrasings, but only ones a judge confirms with one of her anchors.
- The Tracer makes at most 12 first looks and 12 follow-ups per person; vaguer mentions are left for the Adversary (Day 12).
- A summary line an LLM rewrites about Rahul may carry a new rephrasing of her; the follow-up catches it only if the judge does.
- A confirmed phrase may be longer than needed (up to 60% of someone's words): Rahul lost "said you were quick" along with the description of her.
- Postgres leaves deleted rows in its files. Until the disk sweep has run (at most 15 minutes after an erasure), somebody with the disk could read them. The sweep locks each table for a moment, which is too long for tables of many gigabytes (Day 23).
- What the disk itself still holds of deleted files is up to disk encryption.
- Golden answers can only be compared byte for byte on the machine that produced the baseline.
- Copies in discovered tables/files are found and tracked but not erased: there is no connector for them.
- Needle redaction can over-redact: a shared copy that mentions a different "Priya" would lose that word too. Conservative on purpose.
- Temporal runs as a dev server (history in memory). Restarting the container loses in-flight erasures. The cloud setup uses a real database.
- New data arriving for a person during their erasure isn't blocked yet; the final recount would catch it as LIVE.
- The purge doesn't yet guard against writes that land on the old collection during the copy (pause writes or double-write in production).
- Freed disk blocks aren't overwritten; the answer is encryption at rest with a destroyable key.
- A purpose withdrawal only covers tracked copies; untracked copies and rephrasings have no known purpose (Day 10).
- One key covers all of her encrypted fields, so withdrawing one field's purpose can't shred it: reported as a gap (Day 10).
- A hold lasting years adds a daily re-plan to the workflow history; "continue as new" isn't built yet (Day 10).
- The policy's legal references are illustrative, for a demo shop (Day 10).
- The rulebook summarises the law in plain words for a demo shop; it is not legal advice, and its checks catch invented quotes and dates, not a wrong but plausible summary (Day 11).
- `ask_counsel` can't tell an off-topic question the model answered with a real citation from a real answer; the Adversary (Day 12) tests for that.
- The MCP server has no prompts and no subscriptions, and sends no progress notifications (not needed for a few quick read-only tools).
- The Adversary is as good as its probes and its needles: a paraphrase of her that matches no needle (and isn't keyed to her id) can still slip past it; the Tracer (Day 8) is the defence there (Day 12).
- Membership inference finds her exact vector (or a very close one). A vector made from someone else's paraphrase of her is outside it; so is an index built with an embedding model ForgetOps can't call (Day 13).
- The Forget Score's weights are a judgement, and it covers what was measured: the registered stores, the plugged-in AI features, the vector index. It is evidence, not a legal finding (Day 13).
- The log can't stop an insider who holds both the database and the signing key; it only makes the rewrite visible to someone who kept an older head. Receipt holders can now check that themselves (Day 15), but nobody outside collects heads automatically.
- Up to 5 minutes after an erasure, the vector of one of her sentences can still be in the app's memory, if someone else's Tracer read it just before it was deleted (Day 19). Never on disk.
- A crash within the few milliseconds between the index switch and the sweep can lose the search entry of a message written in just that moment; the message itself is safe in the database (Day 19).
- The Tracer still reads every sentence per erasure, so the work grows with customers times erasures (Day 19).
- Traces of the last second before a crash are lost, and Jaeger keeps traces in memory only (Day 18).
- Only the returns desk announces its copies through events; the older demo systems call ForgetOps directly (Day 17).
- On the laptop Kafka has no login, so any local program could send lineage events (Day 17).
- A copy announced after a plan was approved, in a store the plan did not cover, is reported as a gap and needs a new erasure (Day 17).
- SISA only works for models planned that way. It does not make a third-party or large language model forget (Day 16).
- While a hold freezes her training rows, the model keeps learning from them (Day 16).
- The checker page is served by the company it checks. Use a saved copy, one hosted elsewhere, or `verify_receipt.py` for real independence (Day 15).
- A receipt names nobody. Its owner has to compare the reference number, or the company could hand her somebody else's (Day 15).
- A signature proves what ForgetOps measured, not that the measurement saw everything (Day 14).
- Every append and receipt reads the whole log. Fine for thousands of certificates, not for millions (Day 14).
- The Adversary attacks two surfaces (the support agent and the staff tool); a company with more AI features must plug each in as an `AttackSurface` (Day 12).
