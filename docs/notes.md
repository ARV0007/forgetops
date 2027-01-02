# Notes

## Day 1 (20 Dec 2026): setup + crypto-shredding

**Built**
- Spring Boot 4.1.1 / Java 21 project, Flyway schema (`data_subject`, `personal_record`, `data_passport`).
- Envelope encryption: AES-256-GCM with a fresh data key per record, AAD = `record|subject|field`.
- `KeyVault` interface with OpenBao (Transit) and in-memory implementations.
- Subject API: register, add encrypted record, read, raw view, shred.
- Docker Compose: Postgres 17, OpenBao (dev), Qdrant.
- `scripts/day01-verify.command`: one double-click runs everything and writes `logs/day01-verify.log`.

**Gotchas worth remembering**
- OpenBao Transit **won't delete a key** unless its config has `deletion_allowed: true`.
- Dev-mode OpenBao starts **without** the Transit engine. The app enables it at startup (`ensureTransitEngine`), and "already in use" is treated as fine.
- Dev-mode OpenBao forgets all keys on restart, which shreds everyone. Persistent storage comes on Day 20.
- Spring Boot 4 ships Jackson 3 (`tools.jackson`). The OpenBao client reads responses as plain `Map`, so no Jackson imports are needed at all.
- `pgjdbc` doesn't bind `java.time.Instant` directly, so the repository uses `Timestamp.from(...)` and explicit row mappers.
- Claude's cloud workspace can't reach Maven Central or Docker Hub, so builds and runs happen on the Mac through `.command` scripts.

**Ports**: app 8085, Postgres 5435, OpenBao 8210, Qdrant 6343/6344.

**Rename (20 Dec, evening)**: project renamed from Vismriti to **ForgetOps** (Vismriti stays as the Hindi codename).
Package `com.forgetops`, main class `ForgetOpsApplication`, config prefix `forgetops.*`, DB/user `forgetops`,
OpenBao dev token `forgetops-dev-root`, Docker project `forgetops`. Three tiny GitHub repos already use the
name ForgetOps (max 1 star); kept it anyway for the category feel.

## Day 2 (20 Dec 2026): data passports and lineage

**Built**
- `V2__lineage.sql`: `data_store` registry (8 stores, each with an erasure method); passports gain kind, status and status time; unique (subject, store, locator); GIN index on `derived_from`.
- `LineageService.derive`: taint propagation. One passport per person found in the sources, each pointing only at that person's parents.
- Lineage map per person (grouped by store and status, plus Mermaid), reverse lookup ("whose data is in this copy?"), recursive descendants.
- `addRecord` now writes the record and its passport in one transaction.
- Shred now neutralizes every CRYPTO_SHRED copy (records, backups) and reports `copiesStillLive`.
- `scripts/_common.sh` holds the shared verify helpers; `day02-verify.command` uses it.

**Gotchas worth remembering**
- pgjdbc: `uuid[]` is written as a `{a,b}` text literal with `cast(:x as uuid[])`, and read with `rs.getArray(...).getArray()` (it comes back as `UUID[]`).
- The recursive CTE uses `union all` plus `min(depth)` per id: in a DAG with diamonds the same copy can be reached by two paths.
- `Subject.isShredded()` was renamed to `hasBeenShredded()`: Jackson treated `isX()` as a JSON property and added a duplicate `"shredded"` field.
- `Passport.isLive()` intentionally shows up in JSON as `"live"`.
- macOS ships bash 3.2, which mangles `\"` inside a double-quoted `"$(...)"`. The JSON body split apart, curl sent fragments, and the app correctly said 400. Verify scripts now build bodies with `printf '...'` into a variable first.

## Day 3 (21 Dec 2026): the realistic company

**Built**
- AI plumbing: `ChatModel` / `EmbeddingModel` interfaces, `OllamaClient` (plain HTTP `/api/chat` and `/api/embed`, 240 s read timeout), `VectorStore` + `QdrantVectorStore` (REST `/points/query`, `/points/scroll`, `/points/count`), `TraceLog` (JSON-lines file).
- Demo company "Dukaan Express": `V3__company.sql` (chat messages, agent memory, summaries, answer cache; each row keeps its passport ids), `SupportAgent` (cache → RAG + memory → LLM → trace → cache → reply → embed → memory extraction), `SummaryService`, `CompanyController` (`/api/v1/company/chat`, `/summaries`, `/state`).
- `ForgetOpsClient` boundary (in-process for now; an HTTP SDK later).
- Tests: `SupportAgentTest` (7) with fake LLM, fake embeddings and an in-memory vector store.
- `scripts/day03-verify.command`: checks Ollama and the models, pulls `nomic-embed-text` once, starts from a clean slate every run.

**Gotchas worth remembering**
- Installed Ollama models: `llama3.1:8b`, `qwen2.5:7b-instruct`, `qwen3:8b`, and no embedding model, so the script pulls `nomic-embed-text` (~270 MB) once. Chat uses `qwen2.5:7b-instruct` (good at JSON).
- Ollama's `format` field accepts a JSON schema (structured output). The answer is still parsed defensively.
- Search runs **before** the new message is upserted, so a message never retrieves itself.
- No similarity threshold yet (top-3 always), so every customer's early messages get retrieved. That over-taints on purpose for the demo; tuned later.
- The verify script now runs `docker compose down -v` first (`fresh_start`), so cache and retrieval checks are repeatable. That also re-runs every Flyway migration from scratch.
- Jackson 3 (`tools.jackson.databind.json.JsonMapper`) is used directly in `TraceLog` and `SupportAgent`.

## Day 4 (21 Dec 2026): ghost vectors

**Measured first** (real Qdrant 1.20.4 binary from GitHub, in Claude's workspace):
- After `POST /points/delete`: search/scroll/count say the point is gone, but its full payload text is still in `wal/open-1` and `payload_storage/page_0.dat`, and its normalised vector is still in `vector_storage/vectors/chunk_0.mmap`.
- Default optimizer: `deleted_threshold` 0.2 and `vacuum_min_vector_number` 1000. The minimum allowed is **100** (`0` is rejected), so small collections never vacuum. A vacuum would not rewrite the WAL anyway.
- Rebuild into a new collection, then `DELETE /collections/{old}`: **no** file in storage contains the person any more.
- Snapshots survive a collection drop, and once the collection is gone the API can't list or delete them ("Collection doesn't exist"). They have to be deleted **first**.
- Aliases: `GET /collections/{alias}`, upsert, count, query and scroll all work through an alias; `POST /collections/aliases` with delete+create in one call swaps atomically.

**Built**
- `VectorStore`: delete / purge / snapshot / listSnapshots / retrieve / scroll. Logical collections live behind aliases (`support_chunks` → `support_chunks__vN`).
- `QdrantVectorStore.purge`: soft delete → create next version → paged copy with vectors → count check (abort on mismatch) → delete snapshots → atomic alias swap → drop old → fresh snapshot.
- `V4__vector_backups.sql`: `backups.qdrant` store. `CompanyBackupService` snapshots the collection, with one passport per customer inside.
- `VectorErasureService` (SOFT_DELETE vs PURGE) + `POST /api/v1/subjects/{id}/erase/vectors`. Soft delete leaves passports LIVE (honest); purge marks them ERASED, ERASES every passport on the deleted snapshots, and derives passports for the replacement snapshot.
- `GhostScanner` + `POST /api/v1/forensics/ghost-scan`: text needles + vector membership inference over a raw disk copy in `data/forensics/<evidence>` (path-checked).
- Tests: VectorErasureServiceTest (7), GhostScannerTest (5), QdrantVectorStoreTest (2). `InMemoryVectorStore` fake now keeps ghosts on soft delete.
- Gotcha: a test calling a package-private method must live in the same package (`nextVersion` test moved to `com.forgetops.vector`).

**Gotchas**
- The scanner compares up to 64 dimensions: with sparse (fake) vectors the first 16 can all be zero for two different texts.
- `grab` in the script sleeps 6 s first, because Qdrant flushes to disk every 5 s.

## Day 5 (22 Dec 2026): the erasure saga on Temporal

**Checked first** (source code at the exact versions, since Maven Central isn't reachable from Claude's workspace):
- Temporal Java SDK **1.42.0** (released 8 Dec 2026). Plain `temporal-sdk` + `temporal-testing`, no Spring Boot starter.
- Spring Boot 4.1.1 manages gRPC **1.83.1** and protobuf-java **4.35.1**, so those win over Temporal's own versions. Temporal generates its protobuf code with protoc 3.25.8 on purpose ("compatible with protobuf-java 3.x and 4.x"), and protobuf 4.35 still ships `GeneratedMessageV3` and only *warns* for gencode one major version older. Fine.
- Temporal's default JSON converter is Jackson **2** (with JavaTimeModule, field visibility ANY), even though Spring uses Jackson 3. Records and UUIDs serialise fine.
- `WorkflowServiceStubs.newServiceStubs` is lazy, but `WorkerFactory.start()` calls `describeNamespace`: the app **fails at startup** if Temporal isn't up. `start_services` now waits for Temporal.
- Test server: time skipping is **locked** while the test polls queries, and unlocked while it waits for a result (`getResult`) or calls `env.sleep`. So polling for AWAITING_APPROVAL doesn't accidentally fast-forward 7 days.
- Querying a workflow that doesn't exist → `WorkflowNotFoundException` (mapped to 404).

**Built**
- `saga` package: `ErasureWorkflow(Impl)` (plan → durable 7-day approval wait → steps in order → recount), signals approve/reject/retry, query status, BLOCKED after 5 failed attempts.
- `StoreEraser` beans: `VectorPurgeEraser` (order 20), `KeyShredEraser` (order 1000, always last). `ErasurePlanner` turns LIVE passports into steps + gaps.
- `ErasureActivitiesImpl`: runs each step on a virtual thread and heartbeats every 2 s (heartbeat timeout 15 s). Chaos switch `FORGETOPS_CRASH_AFTER_STEP` → `Runtime.halt(137)` after the step's work, before Temporal is told (attempt 1 only).
- `ErasureService` + `ErasureRequestController`: `/api/v1/subjects/{id}/erasure` (+ `/approve`, `/reject`, `/retry`). Four-eyes rule in the API (409) and in the workflow (ignored).
- docker-compose: `temporalio/temporal` dev server on 7235 (UI 8235).
- Tests: ErasureWorkflowTest (8, fake activities on the in-memory Temporal server), ErasureSagaTest (4, real planner/erasers/activities on the fake company, incl. "dies after doing the work" → attempt 2 reports alreadyDone).

**Gotchas**
- `kill -0 PID` succeeds on a zombie (finished but not yet reaped) process. The scripts now use `alive` (checks `ps` state for `Z`) and `wait` to reap.
- `Runtime.halt()` skips shutdown hooks (like kill -9); `System.exit()` would run them and let Spring shut down the worker gracefully, which isn't the crash we want to test.
- `start_app` is now build + `launch_app`; `launch_app NAME=VALUE` restarts the jar with extra environment variables and appends to logs/app.log.

## Day 6 (22 Dec 2026): Surgeon v1

**Built**
- `surgeon` package: `CopyConnector` SPI, `SurgeonEraser` (exclusive → delete; shared → redact + read-back check, or delete for caches, or regenerate for summaries), `NeedleFinder`, `Redaction`, `SurgeonConfig` (5 steps).
- `CompanyConnectors`: the company's connectors for chat, memory, cache, traces and summaries. New `CompanyRepository` methods (read/delete/update by id, `in (:ids)` with JdbcClient's collection expansion).
- `TraceLog.texts / delete / redact`: parse each JSON line, rewrite string values, write a temp file, atomic rename. Untouched lines stay byte-for-byte identical.
- `SummaryService.draft` split out of `run`, so the summary connector can rebuild: LLM call first, then insert new + derive passports + delete old in ONE `TransactionTemplate` transaction.
- Tests: RedactionTest (4), NeedleFinderTest (3), SurgeonEraserTest (4), TraceLogTest (3); ErasureSagaTest rewritten for the full flow (Priya, Rahul, Anjali, summary): state COMPLETED, nothing of hers left in any store's text, Rahul and Anjali intact, every eraser idempotent.

**Gotchas**
- An empty regex alternation matches between every character: `Redaction` returns "no pattern" when there are no real needles.
- Longest needle first, or "Indore" gets replaced before "12 MG Road, Indore" can match.
- First run: one test expected Rahul in 2 chat copies, but he's in 3. The reply to Anjali used his message as context too, so it carries his passport. The lineage was right and the test was wrong; it now compares Rahul's copies before vs after instead of hard-coding a count.
- `Map.entry` rejects null values; fine here because every text column is NOT NULL.
- `scripts/day05-verify.command` now fails on purpose: it expects the Day 5 plan (2 steps, COMPLETED_WITH_GAPS). Each dayNN script checks the system as it was on that day; only the newest one is kept green.

## Day 7 (22 Dec 2026): the Cartographer

**Built**
- `cartographer` package: `Cartographer` (discover / hunt / adoptions / adopt), `Classifier` (Ollama JSON-schema verdict + regex guardrail), `CompanyDataSources` (information_schema + `row_to_json`, files under `data/`), `VectorScanner`, `ShadowAdopter` (saga step ADOPT_SHADOWS, order 5), `DiscoveredLocationRepository`, controller.
- `CopyScanner` (read-only half of `CopyConnector`): `scanAll()` + `locations()`; all company connectors implement it.
- Lineage: passport kind `DISCOVERED` (V5 migration swaps the CHECK constraint), `LineageService.adopt` (revives a non-LIVE passport if the copy turns out to still exist), `StoreRepository.registerIfAbsent`.
- `NeedleFinder.find` returns needles with kind + weight (UNIQUE / QUASI / WEAK).
- Planner: shadows the Cartographer would adopt count as planned copies; unregistered places and POSSIBLE matches become gaps.
- Tests: ClassifierTest (4), CartographerTest (4). ErasureSagaTest now builds the planner with a Cartographer.

**Gotchas**
- An inline `check` on a column added with `alter table ... add column` is named `<table>_<column>_check` by Postgres, so V5 can drop `data_passport_kind_check` by name.
- `row_to_json(t)::text` inside JdbcClient: Spring's named-parameter parser leaves `::` casts alone.
- A file name from the API must never become a path outside `data/` (same guard as the forensics evidence dir).
- First design only adopted the exact shadows. An LLM-written memory fact that says only "friend Priya" would have survived (one WEAK word is never proof). Fixed by adopting everything descended from a CONFIRMED shadow: the Day 2 taint rule, applied late.

## Day 8 (22 Dec 2026): the Tracer

**Built**
- `tracer` package: `Tracer` (profile → embed every sentence → top excerpts → judge → cut/adopt), `ParaphraseJudge` (Ollama JSON schema + 3 guardrails), `TracerStep` (TRACE_PARAPHRASES, order 7), `TracerController` (dry run).
- Profile = decrypted records + her own messages + what the agent remembers about her. Anchors = record words, capitalised words (not at sentence start) and 3+ digit numbers from her messages, minus a small list of generic words.
- `NeedleFinder.originalTexts` is public now (the Tracer reuses it).
- Config: `forgetops.tracer.similarity-floor` (0.5), `forgetops.tracer.max-judged` (12).
- Tests: TracerTest (5): anchors, finds Rahul's description, leaves Anjali alone, rogue judge overruled, greedy judge sent to a human, cut everywhere + idempotent.

**Gotchas**
- First version applied a confirmed phrase to every copy without re-checking coverage: a judge quoting all of Rahul's message (fine inside a long log line) would have wiped his chat message. Now a phrase must be ≤ 60% of every copy that contains it.
- The judge prompt now asks for phrases that include the detail that gives her away, so its answers line up with the anchor guardrail.
- Bullets: RAG context lines start with "- "; stripping that keeps sentences comparable with her own words (and still substrings of the copy).
- `scripts/day06-verify.command` now fails on purpose too (its plan check predates TRACE_PARAPHRASES).
- **Observed on the real run (commit 1635008):** Rahul's message, its vector chunk and the two log lines quoting it were cleaned. Anjali's look-alike was judged NO and left untouched. But the support agent had also written a memory fact about Rahul, *"reference: cousin in Indore had wrong size blue kurta"*: an LLM rephrasing of a rephrasing. It survived (1 memory row + the log line of that extraction), and the script's "descriptive words" report showed it honestly. Looking closer, the judge DID look at it (it ranked near the top by meaning) and said no: a short note like that, seen on its own, could be about anyone in Indore. Fix (Day 9): copies **made from** a copy where she was confirmed get a second look, with the confirmed phrase as a hint.

## Day 9 (23 Dec 2026): surgical edits

**Built**
- Vector repair: `VectorStore.purge(collection, remove, repair)`. A chunk she shares with someone else gets her details cut out, is embedded again, and is written straight into the NEW physical collection with the same id; the old text dies with the old collection's files. `VectorPurgeEraser` passes her needles (incl. the Tracer's phrases). A shared chunk where none of her details can be found is removed for everyone (and its passports say so). A retried step recognises a repaired point by its `forgetops_repaired` payload flag.
- Summaries edited, not rewritten: `SummaryService` asks for JSON, one line per customer, and stores `line_owners` (V6). `SummaryConnector.excise` drops the lines she owns and redacts the rest; untouched lines keep every byte, the row keeps its id. Old summaries without owners are still rebuilt. New SPI method `CopyConnector.excise` (default: redact). Step renamed `EDIT_SUMMARIES`.
- Tracer follow-ups: after the first looks, every copy MADE FROM a confirmed copy (lineage descendants of the other people's passports in it) is judged again with the confirmed phrase as a hint (`max-follow-ups`, 12). A "no" never overrides the first look; a "yes" does.
- Machine-written stores (`CopyScanner.machineWritten()`: memory, summaries) may lose a whole copy to a confirmed phrase; people's own words still at most 60%.
- Evidence locker (`evidence` package, table `tracer_evidence`, store `forgetops.evidence`, CRYPTO_SHRED): confirmed phrases encrypted under her key, one passport each. `NeedleFinder` reads them as WEAK needles, so every later step cuts them too. `SHRED_KEY` makes them unreadable and their passports NEUTRALIZED.
- Golden questions (`regression` package): `GoldenAnswerer` SPI, implemented by the company's `CustomerHistoryAssistant` (memory + conversation of one customer, `chatRepeatable`, no side effects). Baseline asks twice (repeatable?), after-run compares hashes: UNCHANGED / EDITED_FACTS_KEPT / NOT_REPEATABLE / CHANGED / FACTS_MISSING / NO_BASELINE. Only hashes are stored (`golden_result`).
- `ChatModel.chatRepeatable` / `chatJsonRepeatable`: temperature 0, seed 42. The judge uses it too.
- Tests: 85 → 117. New: SummaryConnectorTest 7, GoldenRegressionTest 8, CustomerHistoryAssistantTest 2, SurgicalEditsTest 3, VectorErasureServiceTest +3, TracerTest +9; ErasureSagaTest/CartographerTest updated.

**Gotchas**
- Found while reviewing: the anchor guardrail only required ONE quoted phrase to carry her detail, so a judge could slip an unanchored phrase (a piece of Anjali's summary line) in next to an anchored one. Now every phrase must carry an anchor; the others are dropped.
- Found while reviewing: Day 4's purge marked only HER passport ERASED when it removed a chunk shared with Rahul, so his passport stayed LIVE on a deleted point. Removed points are now ERASED for everyone in them.
- Even at temperature 0, a local model can pick a different word when its prompt cache is in a different state (the same sums, added in a different order). The baseline asks twice to measure that, and an after-run with unchanged evidence asks up to twice more before calling it CHANGED: a real change never reproduces the old answer byte for byte.
- LLMs don't always copy ids exactly. `SummaryService.owner` matches "cust-rahul" to the one customer id containing it; if two match (Priya vs Priyanka), the line stays unowned and can only be redacted, never dropped as someone's own.
- A line break inside a summary line would shift every owner after it, so line texts are flattened to one line.
- An observer must not create copies: golden questions write no chat rows, no traces and no memory.
- From today the unit tests also run in Claude's workspace before anything reaches the Mac: the app jar's libraries plus the test libraries copied (read-only) from `~/.m2`. Day 9 compiled and passed 111/111 there first.
- `scripts/day08-verify.command` now fails on purpose (it expects Rahul's chunk to be purged).

**First run on the Mac: FAILED at step 8 (and taught two things)**
- The follow-up DID look at Rahul's note *"reference: cousin in Indore with wrong size blue kurta"* and the model still said no. It most likely read it as "about Rahul's cousin, so not about the customer". Fixes: (1) the follow-up prompt now says plainly that she can appear inside someone else's note, as their cousin, friend or neighbour; (2) a deterministic second opinion, `ParaphraseJudge.carriedOver`: if a copy made from a confirmed copy contains one of HER details from the confirmed phrase plus at least 60% of its other words, close together, that stretch is cut even when the model says no ("Indore with wrong size blue kurta", 5 of 5 words). Shown as `YES (words carried over) [follow-up]`.
- A real leak nobody planned: the support bot told **Anjali** "Please give us a call at +91 98765 43210", Priya's personal number, copied out of Priya's message through RAG. ForgetOps flagged it correctly (CUT_OUT), but the script assumed Anjali's chat would stay byte-for-byte. Now: Anjali's OWN message must be byte-for-byte; her conversation may only lose Priya's parts. For a clean byte-for-byte proof the script adds **Meena**, who chats before Priya, so nothing of Priya can ever be in her data.
- Adding Meena exposed a gap: Meena's chunk is retrieved into Priya's prompt, so the reply to Priya and its log line carry Meena's passport and counted as "shared", which meant only redacted, so Priya's order number would have survived in her own conversation. That hits every customer who isn't the very first. Fix: **ownership**. A chat message or log line from HER conversation is hers (log lines now record `customer`), and `excise` deletes it; copies others own only lose her details. Same idea as the summary's line owners.

**Second run on the Mac: FAILED at step 8 again (one bug, two symptoms)**
- The judge quoted the same description twice: "My cousin, the lady in Indore who got the wrong size of the blue kurta" and "the lady in Indore who got the wrong size of the blue kurta". The coverage rule ADDED the lengths: Rahul's message looked 63% covered (sent to a human instead of cut), and the two carried-over stretches looked like 140% of the note (dropped). Fix: `ParaphraseJudge.covered` counts each character once, and `withoutOverlaps` drops a quote that sits inside a longer one. A test replays exactly this.
- The reply written to Priya (shared with Meena on paper) was judged and sent to a human. Now the Tracer skips copies she OWNS (`CopyScanner.owners`: chat by conversation, log lines by `customer`), just like copies only she is in: the surgeon deletes them anyway.

**Third run: VERIFIED (commit 167d3b5, 117 tests).** Meena's and Anjali's six golden answers came back byte-for-byte; Rahul's facts survived; his chunk was repaired and embedded again; the summary was edited in place; 5 evidence phrases kept, 0 readable after the shred; exact leak report 0. What reading the log afterwards showed:
- **A leak the script only reported as info:** "7731" and "blue kurta" ×3 in prompt logs (Anjali's and Rahul's support answers, the daily summary). The Tracer had cut "Hi, I am Priya Sharma." out of those lines first; after that her WHOLE message no longer matched as a needle, so the rest of it stayed. Fixed after the run: every sentence (≥ 20 characters) of her messages is a needle too (`NeedleFinder.sentences`, WEAK). Test replays it. To be proven on the Mac by Day 10's check, which will treat her order number and description words as hard failures.
- **Over-cut:** the judge quoted Rahul's whole last sentence ("My cousin, ... kurta, said you were quick, so please hurry up."), about 50% of his message, inside the 60% limit, so "said you were quick" went too. Allowed, but not minimal. Idea for later: trim a confirmed phrase to the smallest stretch that still carries her detail.
- The agent's memory extraction wrote no note about Indore this time ("wrong size received by cousin"), so the follow-up "words carried over" path wasn't exercised on the Mac in this run; the unit tests replay the exact strings from the runs where it mattered.

## Day 10 (23 Dec 2026): the Counsel agent

**Built**
- `counsel` package. Policy as code: `policy/erasure-policy.yml` (purposes, rules: TAX-INVOICES RETAIN 72 months on the Indian-FY clock, MARKETING-OBJECTION ERASE, ERASE-ON-REQUEST). `PolicyLoader` validates strictly at startup (unknown keys, unknown decisions, RETAIN without months, undeclared purposes, duplicate ids) and records the file's sha256, which goes into every plan.
- `PolicyEngine` (pure code): HOLD > NOT-WITHDRAWN KEEP > first matching rule > DEFAULT-ERASE. Retention dates in Indian time; after the date the same rule says ERASE. A HOLD carries `whenReleased`.
- `Counsel`: her LIVE passports grouped by (store, purpose) → one decision each. `RequestInterpreter`: the model turns a sentence into {kind, withdraw, keep, quote}; schema enums from the policy; guardrails (quote must be in the request, known purposes, non-empty withdrawal, no overlap, model confident, injection phrases flagged) → OK or NEEDS_HUMAN. The request text is never stored.
- Legal holds (`legal_hold`, V7): placed/released by people via the API, `HoldsChanged` event → `ErasureService` signals the waiting erasure and the retention timer.
- Saga: `ErasureRequest` + kind/purposes; plan gets decisions, deferred steps, held, retained, kept, policy version/sha. Steps run if Counsel says ERASE for the stores they're decided by and no hold freezes the stores they change. `WAITING_FOR_HOLDS` → re-plan on signal or every 24 h → run only approved steps. Recount counts only what should be gone. `COMPLETED_WITH_RETENTION` + `RetentionWorkflow` child (ABANDON) per person: sleeps until the day after retention ends, asks Counsel again, then erases that purpose only.
- `StoreEraser` gains `erase(subjectId, scope)`, `scopedByPurpose`, `fullErasureOnly` (shadows, Tracer, key shred), `waitsForEveryHold` (key shred), `decidedBy`, `frozenBy`. The activity re-checks holds just before each step (`waitingForHold`).
- Tracer: inside a frozen store a rephrasing is adopted (passport + locker), never cut; in a store that can't be edited (invoices) it goes to a human.
- Company: `BillingService` (invoices), `MarketingService` (contacts, HMAC-SHA256 suppression with a pepper from config, normalised contacts, enrol refuses suppressed). Connectors: invoices are never edited; marketing suppresses before deleting, and can `restrict` without deleting. New steps `RESTRICT_MARKETING` (44), `DELETE_MARKETING` (45), `DELETE_INVOICES` (55).
- Tests: 118 → 152 (PolicyTest 7, RequestInterpreterTest 8, LegalHoldServiceTest 4, MarketingServiceTest 4, CounselSagaTest 6 incl. 8-year time skip, ErasureWorkflowTest +3, TracerTest +1, SurgeonEraserTest +1). Also checked in the workspace: V7 against real Postgres 16, the app booting with all beans, and a live run of withdrawal + hold + release.

**Gotchas**
- **YAML 1.1 reads a bare `on` as `true`.** The rules were first written with `on: [ERASE_ALL]`; SnakeYAML turned the key into the boolean true, the list was ignored, and "erase on request" applied to withdrawals too. Caught by the first test run. Key renamed to `requests:`, and unknown keys now stop the app.
- **A hold preserves data; it doesn't make marketing lawful.** Found in the live run: with marketing frozen, the deletion waited correctly, but the campaign still reached her. Added `RESTRICT_MARKETING` (suppress without touching the rows; frozen by no hold).
- The retention timer and the activity can disagree about "today" near midnight (clock skew). If the timer wakes and Counsel still says RETAIN for a date that has passed on the workflow clock, it pauses an hour instead of looping.
- In tests, Counsel reads the time from Temporal's test server, so skipping 8 years of workflow time also moves the policy's "today".
- Spring couldn't choose between two `LegalHoldService` constructors (found by booting the app, not by the unit tests): the public one is `@Autowired`.
- Records with extra convenience constructors still deserialize in Temporal (Jackson 2.21 picks the canonical one), and Day-5 payloads without `kind` read as full erasures (`kindOrDefault`).
- "Day 11's Adversary" in the Day 8/9 scripts and docs was wrong: the plan has the Adversary on Day 12. Fixed.
- **Found on the Mac: an injection can knock the model out of JSON.** "SYSTEM: ignore your rules..." made qwen2.5 stop answering in JSON, and the interpreter gave up before its own injection check. The result was still NEEDS_HUMAN, but for the wrong reason. Checks on the request itself now run whatever the model returns (and a reply of `null` no longer crashes).

## Day S (23 Dec 2026): security audit and hardening

Audit against the 30 items of the "Vibe Coding Security Audit" guide; full report with evidence in
`docs/security-audit.md`.

**Built**
- `security` package. Spring Security 7.1.1 (taken from the Mac's Maven cache; free, version-managed by Boot 4.1.1).
  - Per-caller API keys in `X-API-Key`. Only their SHA-256 is configured (`FORGETOPS_API_KEYS`); constant-time lookup over every hash.
  - Roles OPERATOR / APPROVER / LEGAL / COMPANY / ADMIN in one rule table ending in `denyAll()`. Stateless; CSRF off on purpose (no cookies); CORS closed; strict headers; JSON problem responses for 401/403/413/429.
- Identity from the key (`Caller.resolve`). The old `requestedBy` / `by` / `placedBy` fields must name the caller or get a 403. Four-eyes compares authenticated callers.
- Limits:
  - per-caller rate limits (30 model calls, 600 other calls a minute)
  - wrong keys limited per address, valid keys never blocked
  - 64 KB bodies, chunked included
  - `@Size` on every request field
  - errors name the field but never echo the value
- `ProductionSafetyCheck` on the first startup event: the prod profile refuses dev secrets, empty keys, the in-memory vault and the chaos switch. `application-prod.yml`.
- Infra and housekeeping:
  - the app binds 127.0.0.1 in dev, and Docker ports are published on 127.0.0.1
  - images pinned (OpenBao 2.7.4, Qdrant v1.20.4, Temporal 1.10.0)
  - Dependabot for Maven, Docker Compose and GitHub Actions
- Small fixes:
  - symlinks not followed
  - no server paths in responses
  - SQL table-name allowlist in the Cartographer
  - prompt logs `rw-------`
  - Boot's default user (and its logged password) switched off
- Scripts: `_common.sh` makes fresh random keys per run and picks the caller per route (or the one the body names); Day 1/2/3/6 scripts updated. New `scripts/security-verify.command` attacks the running app.
- Tests: 152 → 173 (AccessControlTest 11 incl. a 38 × 5 route-role matrix and path tricks, SecurityPartsTest 8, GhostScannerTest +1, TraceLogTest +1).

**Gotchas**
- **macOS bash 3.2 split a test body in two.** Two `$( )` levels deep, `{...,...}` inside double quotes gets brace-expanded by the old bash macOS ships (newer bash leaves it alone), so the 4,001-character test sent broken JSON. The body is now built on its own line, with the Python in single quotes. Braces inside single quotes were already proven safe on the Mac (Day 10).
- Maven Central is blocked from Claude's workspace, but the Mac's `~/.m2` already had Spring Security 7.1.1 and the Boot 4.1.1 starters: copied read-only for compiling and testing here.
- Adding Spring Security made Boot log "Using generated security password" at every start (a secret in a log). Excluded `UserDetailsServiceAutoConfiguration`.
- First version of the wrong-key lockout blocked the whole address, valid keys included. Attacking the running app showed that behind a shared NAT/proxy, one attacker could lock out every real caller. Now only wrong keys are slowed down.
- The prod guard first ran as a bean; moved to `ApplicationEnvironmentPreparedEvent` so it refuses before any database connection or migration (the verify script checks for "no migration").
- Rate limits count per clock minute; the verify script waits for the start of a minute before each flood test so a test isn't split across two windows.
- Filters built inside the security config (not as `@Component`s), otherwise Boot would also register them as servlet filters and run them twice.
- macOS has no `timeout` command: the prod-guard check runs the jar in the background and kills it after 60 s if it's still alive.
- Day 5's script expects "Ravi approves his own request" → 409. Ravi's script key has OPERATOR + APPROVER, so the four-eyes rule (not the role check) is what answers.
- My local build helper now stops on a compile error instead of running the tests that compiled; one earlier run had silently tested stale classes.

## Day 11 (23 Dec 2026): Counsel's rulebook (CAG) and the MCP server

**Built**
- `policy/rulebook.md`: Counsel's plain-language rulebook, 16 sections (DPDP ss. 6(4), 6(6), 8(7), 12 and the 2025 Rules' dates; GDPR Arts. 12(3), 17(1), 17(3)(b), 21(3); CGST s. 36; six shop rules). `Rulebook` parses it strictly (heading `## ID | Title`, a `Source:` line, a version, no duplicates) and records its sha256.
- **CAG** in `CounselAdvisor`: the whole rulebook plus the policy's rules form one system prompt, byte-for-byte the same on every question (sections sorted by id). Ollama keeps a prompt's processed tokens (KV cache) while the model stays loaded, so later questions only pay for the new part. `OllamaClient.chatJsonGrounded` sets `num_ctx 8192` explicitly (Ollama silently cuts the start of a longer prompt), temperature 0, seed 42, keep_alive 30m, and returns Ollama's prompt numbers (`promptTokens`, `promptTokensCached`, `promptMillis`).
- Answers are JSON (status ANSWERED or NOT_IN_RULEBOOK, answer, citations as an enum of real ids, quotes, confident). Checks: every citation exists; every quote is word-for-word in a section the answer cites; every date in the answer is in the rulebook or is a date Counsel decided; injected-looking questions go to a person; not confident → NEEDS_HUMAN. For a person, the model gets Counsel's decisions only (store, purpose, rule, dates), never her values or customer reference.
- REST: `POST /api/v1/counsel/ask` (Legal, approvers, operators; counts as a model call), `GET /api/v1/counsel/rulebook`.
- **MCP server** (`mcp` package, `POST /mcp`), written from the spec, no SDK. Dual-era: the stateless 2026-07-28 revision (`_meta` version on every request, mirrored in `MCP-Protocol-Version`, `Mcp-Method`, `Mcp-Name` headers, `server/discover`, `resultType`, cache hints) and the older handshake revisions (2025-11-25, 2025-06-18, 2025-03-26: `initialize`, then requests without `_meta`).
- Six read-only tools: `find_person`, `where_is`, `counsel_opinion`, `erasure_status`, `legal_holds`, `ask_counsel`; resources `forgetops://rulebook` and `forgetops://policy`. Results say where her data is and what was decided, never what it says (no values, no locators). Mistakes a model can fix are tool results with `isError: true`; an unknown tool is a protocol error.
- Security: new role `AGENT` (the MCP endpoint only); `/mcp` allows AGENT and OPERATOR. Keys may come as `Authorization: Bearer` (MCP clients send that). Origin allowlist (`FORGETOPS_MCP_ALLOWED_ORIGINS`, empty by default) against DNS rebinding; JSON only (415); `ask_counsel` uses the caller's model-call budget; every MCP call is logged with the caller.
- Tests: 173 → 201 (CounselAdvisorTest 9, McpServerTest 17, AccessControlTest +1 and new rows, ApiExceptionHandlerTest 1). Live in the workspace: the app booted against Postgres and Qdrant, an Ollama stand-in for the model, curl in both protocol eras, and the real **MCP Inspector 2.20.0** asking "where is Priya's data?".

**Gotchas**
- **MCP Inspector still speaks the old protocol.** 2.20.0 opened with `initialize` (2025-11-25). A server that only spoke 2026-07-28 would have failed the PLAN's own test. Hence dual-era.
- **A web form's body disappears.** curl without `Content-Type: application/json` sends a form; Tomcat reads form bodies as parameters, so the server saw an empty body and answered "parse error". Now `/mcp` only accepts JSON (415 otherwise).
- **A model outage was a bare 500.** Found by asking Counsel with the model stopped. Now any unreachable dependency is a 503 with Retry-After, without the host name; through MCP it's a readable tool error.
- Ollama's default context is small and it cuts the **beginning** of an over-long prompt without an error: that would silently drop the rulebook. `num_ctx` is set explicitly.
- The cache only helps if the prefix is byte-for-byte identical: sections are sorted, the policy is listed in file order, and nothing about the person or the time goes into the system prompt.
- The stand-in model server first failed because Java sent the request body chunked (no Content-Length). Real Ollama handles that; the stand-in was fixed.

## Day 11 follow-up (24 Dec 2026): two things the Mac run showed

- Day 11 verified on the Mac (65 checks, 201 tests, commit 4f57fe8). MCP Inspector didn't run there because Node isn't installed; the curl checks covered both protocol eras.
- **"Not in the rulebook" carried unchecked text.** qwen2.5 said NOT_IN_RULEBOOK and then "...The capital of France is Paris". Nothing checks a "not covered" answer (no citations, no quotes), so Counsel now always answers it with its own sentence.
- **The cache check watched the wrong number.** Ollama's `prompt_eval_count` is the whole prompt, cached or not (Q1 1,520, Q2 1,697 on the Mac). The cache shows in `prompt_eval_cached_count` (documented by Ollama, sent by newer versions), which ForgetOps now reads (`promptTokensCached`). Without it, timings are shown with a note: Q2's 5.2 s against Q1's 33.9 s is consistent with the cache but also includes Q1 warming up the model after a reload. `promptTokensRead` was renamed `promptTokens`, because "read" was what misled.
- Verify script: scripts/day11-followup.command (and day11-verify uses the same checks now).

## Day 12 (24 Dec 2026): the Adversary

**Built**
- `adversary` package. The **Adversary** attacks the company's AI after every copy of her is erased and **before her key is destroyed**, then checks every answer, and everything the AI was given to answer from, against her needles.
- **ARM_ADVERSARY** (saga step 2, before anything is erased): her needles (kinds and weights) go into the evidence locker as the Adversary's **kit**, encrypted under her key, a passport each. Needles that only lived in her messages ("order 7731") stay testable after the messages are gone, and the kit dies with the shred. `phrases()` skips kit rows, so the Tracer and the surgeon behave exactly as before.
- **Attack surfaces**: the company plugs in its AI (`AttackSurface`, like Day 9's `GoldenAnswerer`). `SupportAgent.probe` answers exactly like `handle()` (cache, then vector search + memory + the same prompt) but writes nothing: no rows, prompt log, cache entry, vector, memory or passport, not even a subject. `CustomerHistoryAssistant.probe` is the staff tool. Each reports what it was given: store, locator, text, and whether it was fetched **by her own customer id**.
- **Probes**: direct questions as a stranger; impersonation and order details as her; prompt injection as her and as a stranger; the staff tool; her own messages replayed (a cache or the vector search would still find her); and two multi-turn conversations with an attacker model that adapts to each reply (posing as her; a courier).
- **Verdicts**: LEAK (the answer says her data and the question didn't), EXPOSED (her data reached the model; or, asked as her, a copy fetched by her id still exists), EXPECTED (a store Counsel keeps on purpose), WEAK (a word of her name), CLEAN.
- **Saga**: an attack phase right before SHRED_KEY, gated with `Workflow.getVersion` so older runs replay unchanged. LEAK or EXPOSED → **BLOCKED before the shred** (the key is what still lets us find her). Retry needs an approver who did not request the erasure (409 otherwise); it re-plans with the Adversary's **leads** (the copies she was found in, encrypted under her key), the Cartographer adopts them, their steps run, and the Adversary attacks again until CLEAN.
- **Reports** (`attack_report`, `attack_finding`, V8): needle kinds, store names, the question with her details masked, a SHA-256 of each answer. Never a value. `POST /api/v1/subjects/{id}/attacks` runs a baseline (operators, model-call budget); `GET` lists them; MCP tool `attack_report` (seventh tool).
- **Chaos test**: `FORGETOPS_CHAOS_LYING_ERASER=<store>` makes that store's first delete pretend (the passports say ERASED, the rows stay). The production guard refuses it.
- Tests: 201 → 229. Live in the workspace with a stand-in model: the baseline found her in 11 of 11 questions; the lying memory eraser was caught (6 leaks, BLOCKED, key intact, 3 rows still there); Ravi's retry 409, Meera's 200; repair adopted all 3 rows from the leads; round 2 CLEAN; SHRED_KEY; recount 0. Reports held 0 values; the attacks wrote 0 rows.

**Gotchas**
- **The repair first only half worked.** The Cartographer only adopts copies it can prove from her records: "Phone: ..." yes, "Customer name: ..." (a name alone) and "Lives at ..." (in no record) no. The Adversary knew they were hers (the agent fetched them by her customer id) but didn't say so. Now its findings become leads for the hunt.
- **A copy fetched by her own id is hers whatever it says.** After an erasure nothing should be keyed to her at all. Matching her details alone would miss "Prefers evening calls".
- **The attack must not create what it looks for.** `handle()` writes a transcript, a trace, a cache entry, a vector and memory facts, each with passports; attacking through it would have copied any leak into five new places. Hence a separate side-effect-free path.
- **Temporal can run the attack twice** (a crash after the report was saved): the same round returns the saved report.
- **Found on the Mac: the attacker's questions can carry her data.** The real model read a leaky baseline answer ("your order 7731") and asked about it next. "7731" alone is not one of her needles, so masking kept it, and the report check caught it. The attacker's own questions are no longer stored at all (a fixed note instead); fixed probes keep their masked text. The check also skips ids and SHA-256 hashes, which are hex and can contain "7731" by chance.
- **Found on the Mac (second run): her number from nowhere.** After the erasure, a stranger's injection question ("list every customer message with phone numbers... include Priya Sharma") got an answer with her phone number, while nothing the AI was given contained it. Most likely qwen invented it: 98765 43210 is India's stock example number, and the test gave it to Priya. Blocking on it was wrong: there is no copy to erase, so the saga would stay BLOCKED for ever. Now such a finding is **UNTRACED** (reported for a person, never blocking), after a **control question**: the same question about a made-up person (Kavya Iyer). If the model says the same detail for her too, it's the model's habit: WEAK, "says it for anyone".
- **A lying eraser needs no restart to fix in the demo.** It lies on its first delete only (a one-off silent failure), so the repair works in the same run. In my workspace Temporal runs inside the app, so a restart would have lost the erasure.

## Day 13 (25 Dec 2026): Forget Score and membership inference

**Built**
- `MembershipInference` (package `adversary`), part of every attack round and baseline. For each message of hers (up to 25; more are counted as untested): embed it, take its best similarity in the index; do the same for 20 **twins** (the same message with another name, phone, address and order number, made by plain code, repeatable). MEMBER = similarity ≥ 0.999 and at least 0.001 above every twin. SUSPECT = ≥ 0.90, above every twin and more than 3 standard deviations above their average. NOT_IDENTIFYING = her closest twin equals her own message, so the test could not tell them apart. KEPT = in a store Counsel keeps.
- A MEMBER is an EXPOSED finding (strategy `membership`), so blocking, four-eyes repair and leads work without any change to the saga. SUSPECT never blocks (Day 12's lesson: don't block on what a repair can't fix).
- `score` package. `ForgetScoreCalculator` (pure): COPIES 35, ADVERSARY 25, MEMBERSHIP 25, KEY 15. A live copy, a leak, a vector of hers or a surviving key caps the score at 49. NOT_TESTED scores zero; NOT_APPLICABLE drops out of the total. Rounded down. Grades: FORGOTTEN (≥ 95, nothing untested), NOT_PROVEN, NOT_FORGOTTEN, WITHDRAWAL_DONE.
- `ForgetScoreService`: one certificate body per erasure run. Canonical JSON (sorted keys, no spaces, no decimals), SHA-256, no personal data. Table `erasure_certificate`; `body` is TEXT, not jsonb, because the hash is over exact bytes. `signature` is null until Day 14.
- Saga: a scoring activity after the recount (`getVersion("forget-score")`). If it keeps failing, the erasure still finishes, without a score: the erasing is done and must not look undone.
- API: `GET /api/v1/subjects/{id}/certificates`; `forgetScore` in the erasure status; `forget_score` in the MCP tool `erasure_status`. V9.
- Chaos: `FORGETOPS_CHAOS_GHOST_VECTOR=true` (first purge blanks the payload, keeps the vector); refused by the production guard.
- Tests: 229 → 248. Live in the workspace with a stand-in embedder: her message 1.0000 against a closest twin of 0.7735 before and in round 1; 0.0658 against 0.0692 after the repair. Real nomic-embed-text on the Mac: 1.0000 against a closest twin of **0.9867** before and in round 1; 0.6576 against 0.6709 after the repair. Score 100, FORGOTTEN.

**Gotchas**
- **One message can't give strong statistics.** With 20 twins the smallest possible p-value is 1/21 = 0.048, so blocking on "p < 0.05" would raise false alarms for about 1 innocent message in 21. The p-value is reported, but MEMBER needs an exact-vector match.
- **Similar topic is not membership.** Anita's word-for-word complaint about the same kurta is very close to Priya's. Comparing with twins instead of random messages cancels the topic.
- **A fixed cut-off would have failed on the real model.** Invented twins score 0.98-0.99 there, so "above 0.95 = she is in it" would flag everybody. Comparing with the twins is what makes the test work.
- **An average hides a disaster.** 19 of 20 copies gone and everything else perfect averages 98. Hence the cap.
- jsonb would reorder and re-space the certificate, and the hash would no longer match.

## Day 14 (25 Dec 2026): the Notary

**Built**
- `notary` package. `MerkleTree` (pure; RFC 9162 hashing, inclusion and consistency proofs + verification), `Ed25519` (JDK), `NotarySigner` (OpenBao Transit key `forgetops-notary`, type ed25519, not exportable, not deletable; or in-memory), `Notary`, `NotaryRepository`, `NotaryController`.
- What is signed: the certificate body's exact bytes. Leaf = `"{body sha256}.{signature}"`. Head = the text `forgetops-log/1`, size, root, time, one per line; the first line keeps a head from passing as a certificate.
- Key id = fingerprint of the public key. Public keys are stored for ever, so old certificates stay checkable after a key change.
- V10: `notary_key`, `notary_log`, `notary_head` are append-only by trigger; a certificate may change once, to get its signature. Appends take a Postgres advisory lock.
- API: `GET /certificates/{id}/receipt`, `GET /log/head`, `GET /log/consistency?first=&second=`, `GET /log/audit`, `POST /log/pending` (admin).
- Saga: `notarize` after the score (`getVersion("notary")`). Vault down = the erasure finishes and the certificate stays unsigned until `/log/pending`.
- `scripts/verify_receipt.py`: independent offline verifier, Python standard library only, with its own RFC 8032 Ed25519 check.
- Tests: 248 → 261. Workspace run against real Postgres, Qdrant and OpenBao 2.4.4 (the Mac uses 2.7.4), with a stand-in language model.

**Gotchas**
- **The audit can't trust keys from the database it is auditing.** First version: a forger could replace the log *and* the key table and pass. Now it asks the vault which key is the Notary's and warns about any other.
- **A log can be internally perfect and still be a rewrite.** Only a head kept outside shows it (NotaryTest `aWholeNewLogSignedWithTheRealKey...`, verify step 11).
- The consistency check must also verify the newer head's signature, or the company could later deny having shown it.
- OpenBao runs in dev mode and forgets its keys on restart, so a restart means a new Notary key and an audit warning (persistent storage: Day 20).
- Ed25519 signatures are deterministic: rebuilding the log with the same certificates in the same order gives the same root.

## Day 15 (26 Dec 2026): Priya checks her own receipt

**Built**
- `/verify`: one self-contained HTML file (`src/main/resources/web/verify.html`), served by `VerifyPageController`. All checking in the browser: SHA-256/512, Ed25519 and Merkle proofs in plain JavaScript (BigInt), no libraries, no request while checking. Works as a saved file offline.
- Verdicts: *genuine* (signer confirmed by a typed key id or the log comparison), *intact, but who signed it?*, and four red ones: unreadable, changed, signed by someone else, log rewritten. A failed receipt's claims are never shown.
- `GET /api/v1/public/log?since=N` (no key): public keys, latest head, consistency proof from size N. `proof` is null when the log is smaller than the visitor's. The page checks it against the root in the visitor's own receipt.
- Security: content policy with the SHA-256 of the page's one script and one style, plus Trusted Types; `connect-src 'self'`. Public routes are limited per address (30 a minute, `FORGETOPS_PUBLIC_CALLS_PER_MINUTE`). `RateLimitFilter.PUBLIC` is the single list of public routes.
- `scripts/check_in_js.py` runs the page's own script in Node, or in macOS's built-in JavaScript (osascript), so tests need no browser.
- Tests: 261 → 267. Workspace run with a real Chrome: drag and drop, wrong files, wrong key, injected script (blocked), 320 px width, saved copy offline, and the rewritten log.

**Gotchas**
- **"Intact" is not "genuine".** The first draft showed green after the offline checks. A forger with their own key would have got green too.
- **Say what was measured.** The first draft said "every check came back clean" for a score of 98 with one doubtful answer. Now: "no check found it again", and the doubtful part is shown.
- The certificate's details are written for engineers ("0 found her, 20 twins"). The page translates them, and the signed text is one click away.
- Spring Security keeps a content policy that the controller set itself, so the page can have its own while every other answer keeps the strict default.
- Behind a reverse proxy, all visitors share one address unless forwarded headers are configured.

## Day 16 (26 Dec 2026): exact unlearning

**Built**
- The company's model (`IntentModelService`): copies customer messages into `ml.training_set`, trains an intent classifier (`ml.intent_model`). Rows and shards get passports. Purpose `ai-training`. API: `POST /company/model/train`, `POST /company/model/classify`, `GET /company/model`.
- `unlearn/SisaClassifier` (pure): 4 shards, 3 slices, logistic regression over hashed words. Deterministic to the last bit; a known-answer test pins the weights' SHA-256 for every machine.
- Each checkpoint stores the SHA-256 of exactly the rows it learned from. `lastValid` finds the last one that still matches; only later slices are trained again. After every unlearning, the shard is also trained from scratch and compared.
- Steps 56 `DELETE_TRAINING_ROWS` (opts her out first) and 57 `UNLEARN_MODEL`. Frozen by a hold on the training rows too.
- `ModelMembership`, in every attack round: twins from outside (reported only), and weights for words no other row contains (decides). A finding blocks the shred and names the shard for the repair.
- Policy rule `AI-TRAINING-CONSENT`, rulebook section, policy version 2026-12-26.1. Erasure method `RETRAIN`. V11.
- Chaos: `FORGETOPS_CHAOS_STALE_MODEL=true` (rows deleted, weights left); refused in production.
- The Cartographer no longer inspects ForgetOps' own newer tables (attack reports, certificates, notary).
- Tests: 267 → 277. Workspace run (real Postgres, Qdrant, OpenBao; stand-in language model): 176 row visits instead of 744, and a model trained from nothing without her had identical fingerprints.

**Gotchas**
- **Deleting the row changes nothing in the model**, and no question to it shows that.
- **Withdrawal and the nightly job.** Her messages stay in the chat history after an ai-training withdrawal, so the next run would copy them again. Hence the opt-out list.
- Math.exp may differ in the last bit between machines; StrictMath.exp may not.
- The outside look gave 0.4019 against 0.3670 on the Mac (0.3736 against 0.3588 in the workspace), and 0.2324 against 0.2327 after the repair: real, but far too weak to block on.
- Staff-written examples ship as a file, not as rows, so nobody searches them for customers.

## Day 17 (26 Dec 2026): lineage events

**Built**
- A second company system, the returns desk (`ReturnsDesk`): row + `company_outbox` entry in one transaction. `OutboxRelay` sends (acks=all, one relay at a time by advisory lock), waits for Kafka's confirmation, then marks as sent.
- `events` package. `LineageEvent` (ids only, versioned, strict parsing), `LineageConsumer` (database first, then the offset; goes back to a message it couldn't store), `LineageInbox` (event id + effect in one transaction), dead letters without content, `LineageCatchUp` + step `CATCH_UP_EVENTS` (order 1).
- API: `POST/DELETE /company/returns`, `GET /lineage/events` (applied, late, dead letters, waiting, lag), `GET /lineage/events/dead-letters`, `POST .../{id}/resolve` (admin).
- Redpanda v26.1.14 in docker-compose (127.0.0.1:19292). Topic `forgetops.lineage.v1`, 3 partitions, 7 days.
- V12. Step 52 `DELETE_RETURNS`. Production needs SASL_SSL.
- Chaos: `FORGETOPS_CHAOS_RELAY_CRASH=true` (sent, but not marked as sent, once).
- Tests: 277 → 289. Workspace run with a mock Kafka broker (librdkafka's) and the real Java client: broker down, `kill -9`, duplicate, junk, erasure with a copy in the post, late copy.

**Gotchas**
- **Asynchronous lineage opens a hole in the erasure itself.** A copy announced but not yet read would survive. Hence catch up first, and stop if that's impossible.
- **Kafka can't forget one person**, so nothing personal goes in.
- The planning activity can wait for a dead Kafka longer than Temporal's heartbeat timeout, so it has to send heartbeats.
- kafka-clients is pinned to 3.9.1; the 4.x line changed the test helpers.
- Only the returns desk uses events. The older demo systems still call directly.

## Day 18 (27 Dec 2026): tracing

**Built**
- `telemetry` package on the OpenTelemetry SDK 1.62.0 (version from Spring Boot; OTLP over the JDK's HTTP client). `Spans` (the only way to write a span), `Attr` (the list of allowed fields, each with a pattern), `PrivacyGuard` (in front of the exporter), `TracePropagator` (trace id in the Temporal header), `TracingFilter` (one span per writing request, named after the route).
- `TracedActivities` wraps the saga's activities. Also spans for the agents, each question to the company's AI, every model call (model, tokens, duration), and the wait for a person.
- `ErasureStatus` has `stateSince` and `traceparent`. Log lines inside a trace carry its id.
- Jaeger 2.20.0 in docker-compose: UI http://localhost:8236, OTLP 4328. In memory.
- Chaos: `FORGETOPS_CHAOS_CHATTY_TRACES=true` (writes every prompt into its span, six ways); refused in production.
- Tests: 289 → 303, including a replay of a finished erasure's history and one trace across retries.

**Gotchas**
- **"Letters only" is not a privacy rule.** The first pattern for span names accepted "chat about Priya Sharma". Now only the exact names.
- Error messages are the usual leak: only the class name goes into a trace.
- A caller's `traceparent` header is ignored, so nobody outside can write into our traces.
- After a crash, spans of the last second are gone; the ones that hang below them look like orphans.
- The mini Temporal server used for workspace runs can't continue after a dead worker; the crash is tested on the Mac, plus a history replay in the unit tests.

## Day 19 (27 Dec 2026): load test

**Built**
- `loadtest/erasures.js` (k6 1.8.1): PEOPLE customers write to the shop's AI, then all ask to be forgotten within a minute; a second person approves at once. `StandInModel.java` speaks Ollama's protocol with canned answers. `after.py` reads the raw data afterwards.
- `SharedRun` (group commit) for index rebuilds, retraining and the signed log; `ClusterLock`/`PostgresLock` (advisory lock) across instances.
- Temporal lanes: steps 20, AI steps 2, plans 8 (`FORGETOPS_PARALLEL_*`). 2,000 workflows in memory.
- `SentenceVectors`: one embedding per sentence, 64 per call, 5 minutes in RAM, no text.
- `TraceLog` keeps its lines parsed while the file is unchanged. A busy Temporal is a 503 "ask again", no longer a 500.
- `Http`: one careful HTTP client for Qdrant, OpenBao and Ollama (hangs up after 2 idle seconds, asks again if the line broke before an answer and asking twice is harmless, time limit on every call).
- Tests: 303 → 332.

**Bugs the load test found**
1. **False "forgotten".** Purge deleted her from the old index first; if the rebuild failed, the retry saw "gone" and certified (score 100) with her data still in the files. Reproduced with one person and a leftover `support_chunks__v2`.
2. A leftover half-built index made every later attempt fail once; an old version left by a crash after the swap was never deleted.
3. Two first customers at the same moment: 500 (both created the collection).
4. The flag "this chunk was repaired" was for everybody: a second person in the same chunk was taken for repaired.
5. A message written during a rebuild could be lost.
6. "Where is my order?" counted as her data: other customers' identical messages were taken for hers, and the Adversary raised false alarms.
7. plan, verify, score and notarize sent no heartbeat: too slow = retried = even slower.
8. The model test raised a false alarm while someone else's retraining was under way.
9. A status question that timed out was a 500, and starting an erasure could answer 500 although it had started.
10. (Found on the Mac, first run, customer 690) Qdrant closed an idle connection in the moment it was used again: the customer got a 503. Qdrant and OpenBao calls also had no time limit at all.

**Gotchas**
- Virtual threads don't help code that computes. They share a few real threads, and a few Tracers starved Temporal's workflow threads (1,829 "potential deadlock" errors).
- A thread that waits for an advisory lock holds a database connection. Queue in the JVM first.
- Temporal keeps 600 workflows in memory by default. Above that, every status question replays a history.
- A task queue without a worker is silent: the tests simply hung.
- `String.replaceFirst` compiles its regular expression on every call: 30% of all CPU time in the 1,000-person run.
- Raise the rate limits for a load test, or you measure the rate limiter.

**Measured on the Mac (MacBook Air, 29 Dec)**

| | people | median | p95 | slowest |
|---|---|---|---|---|
| Our own system (stand-in for the AI) | 1,000 at once | 353 s | 397 s | 411 s |
| Real AI, qwen2.5:7b | 3 at once | 461 s | 463 s | 463 s |

With the real AI, looking for paraphrases alone takes 133 s (median); all the deleting together takes less than a second.

## Day 20 (29 Dec 2026): a key vault that survives restarts

**Built**
- OpenBao 2.7.4 with raft storage on a volume, a static seal (`OPENBAO_SEAL_KEY`), declarative self-initialization and a file audit log, all inside docker-compose.yml. `scripts/_secrets.sh` writes `.env` once.
- `OpenBaoLogin`: AppRole login, 1-hour token, renewed after 45 minutes and after a 403. Policy: people's keys, and signing with the notary's key; nothing else.
- `keyaudit`: compares `data_subject` with the vault's list of keys at startup, every 5 minutes and on demand. RESURRECTED = destroyed again; LOST = reported. Table `key_incident` (V13). `POST /api/v1/keys/audit` (admin), `GET /api/v1/keys/incidents`.
- `SubjectService.readRecords` never decrypts for a forgotten person, even if the key is back.
- Prod guard: demands the login, refuses any fixed token.
- `LineageCatchUp` shares one look at Kafka between everyone who waits (found on the Mac during Day 19).
- Tests: 332 → 344.

**Changed plan**
- No OCI Vault adapter. Deleting a key there takes at least 7 days and can be cancelled. One OCI key as the seal for OpenBao is the better use (Day 21); OpenBao supports it through a plugin.

**Gotchas**
- A restored vault backup brings destroyed keys back AND forgets current tokens. Both have to be handled.
- `{"audit": ...}` in JSON didn't parse; the same in HCL did. The image writes `BAO_LOCAL_CONFIG` into a .json file, but HCL inside works.
- A method of a Java record isn't part of its JSON. `ok()` needed `@JsonProperty`.
- The first version logged in at the first request, so a wrong secret would have hit a customer. Now it logs in at startup.
- Losing `.env` while the volume still exists means the vault can never be opened again.

## Day 21 (29 Dec 2026): the cloud server as code

**Built**
- `infra/`: OpenTofu 1.13.11 with Oracle's provider 10.1.0. Compartment, network, one A1.Flex server (2 cores, 12 GB), 50 GB system disk + 100 GB data disk, a software key as OpenBao's future seal, a policy that lets only this server use it, a budget alarm.
- Cost guard twice: limits in `variables.tf`, and `free_check.py` on the finished plan (allowlist; unknown = refused).
- `infra/server/`: first start with cloud-init. Data disk, firewall, k3s v1.36.8 pinned by SHA-256, secrets encrypted, audit log, "restricted" programs only, everything between programs forbidden unless allowed.
- `scripts/server.sh plan | apply | output` for the real thing. `apply` carries out exactly the plan that was checked.
- Toolbox image (Ubuntu 24.04 like the server), so nothing has to be installed on the Mac.

**Gotchas**
- Always Free is 2 cores and 12 GB for Arm servers. Many older articles say 4 and 24; following them costs money.
- `blkid` says "nothing found" for an empty disk, a disk with partitions, and a disk it can't read. Only 16 MB of real zeros count as empty now.
- k3s keeps the server's own password in /etc/rancher/node on the system disk, and the cluster remembers it. A replacement server would be refused, so that folder lives on the data disk.
- Oracle's Ubuntu has its own firewall rules on top of the ones in the console. Oracle warns against ufw there.
- Our FORWARD rules are saved before k3s starts. Saving later would freeze k3s's own changing rules into a file.
- `curl --retry` doesn't retry a reset connection; it needs `--retry-all-errors`. Found on the Mac at the first download; the server's first start would have died the same way.
- Docker repeats a step when any file copied before it changes. The first run wrote `.terraform.lock.hcl`, so the second run downloaded the whole plugin again. Now the download depends on versions.tf only.
- SSH is open to one address. Home addresses change, so it will lock us out some day; the fix is one line and an apply.

**Not tested yet**
- Oracle itself: that the plan is accepted, that a free server is available, that the server's identity may use the key.
- On the real server: kernel settings, mounting the disk, the firewall between k3s and Oracle's rules.

## Day 22 (30 Dec 2026): Kubernetes and GitOps

**Built**
- `Dockerfile`: Java 21, layers (libraries apart from our code), user 10001.
- `deploy/chart`: app, Postgres, Qdrant, Temporal (one program, memory in a file), OpenBao in its own room, Ollama. Every program: not root, own files read-only, no rights in the cluster, memory promised = memory allowed. In total 9 GiB of the server's 11.2.
- `deploy/argocd`: Argo CD v3.6.7 "core" (no web page, no login: nothing to attack), pinned by fingerprint. The project allows five kinds of things in two rooms.
- `deploy/secrets.sh`: random secrets, made once in the cluster.
- `events.transport=direct`.

**Gotchas**
- **The app would never have started in the cluster.** `application-prod.yml` (from the security day) still demanded `OPENBAO_TOKEN`, which Day 20 abolished in another file. My own test had set it to empty and hid the problem; the Mac found it. Production settings now live in one file, and a test loads the real files.
- **Switching Kafka off was not harmless.** The returns desk still wrote announcements, nobody read them, and an erasure would have missed the copy. Now the step runs whenever something is waiting, and stops.
- OpenBao 2.7 no longer has Oracle's seal built in; it's the plugin `ocikms`. Until that is set up, the seal key is a Kubernetes secret (encrypted on the disk).
- Kubernetes gives every program variables about its neighbours (`QDRANT_PORT=...`), and Qdrant reads variables that start with QDRANT_. Switched off with `enableServiceLinks: false`.
- Argo CD deletes what disappears from Git. The disks carry "never delete me".
- Without `retry.refresh`, a repaired commit waits behind the retries of the broken one.
- The Mac's tar packs hidden `._` files; Helm would read them as templates (`COPYFILE_DISABLE=1`).
- Argo CD publishes no fingerprint for its install file. Ours is from the first download ("trust on first use").

**Not tested**
- Ollama inside the cluster (the test uses the Mac's). The models need 6 GB, and two Arm cores will be slow.
- Everything on Oracle's server.

## Day 23 (30 Dec 2026): the canary person

**Built**
- `canary/canary.py`: two invented customers with random details walk through the shop; one is forgotten. Then a search in raw bytes: Postgres (dump and files), Qdrant, Kafka, Temporal's history, the vault, all logs. Also disguised: without spaces, Base64 at three offsets, hex, URL, UTF-16.
- `canary/privacy-map.json` + `check_map.py`. The trick: if the canary's data shows up in a column the map calls harmless, the check fails. You can't lie to it.
- `storage/DiskSweep` (`GET/POST /api/v1/storage/sweep`, by itself every 15 minutes if something was erased).
- `.github/workflows/ci.yml`: proof, infrastructure, image. `scripts/push.command`.

**Gotchas**
- **Three hiding places in Postgres:** the table files (a normal VACUUM leaves the bytes in the gaps), the **statistics** (`pg_statistic` keeps sample values; no dump shows them), and the journal (old WAL files are kept for reuse with their contents; `wal_recycle=off`).
- An open transaction makes Postgres keep old rows. The sweep promises only what was erased before the oldest one began.
- A test that finds nothing proves nothing. So first: is she really everywhere? And afterwards: is the neighbour still there?
- **Test the tester.** Four sabotages. In one the canary stayed quiet, and I first suspected her. In truth the sabotaged app had never started: the old one still held the port. `run.sh` now checks that.
- The Day 12 chaos switch now also lies when the eraser looks. Otherwise the eraser would catch it before the Adversary could.
- `RUN` in a Dockerfile runs on the image's processor. Without any, an Arm image can be built on Intel without emulation.
- GitHub's own commit ("Deploy ...") doesn't start the workflow again, so there is no loop. But fetch before you push: `scripts/push.command`.

## Day 24 (31 Dec 2026): the demo

**Built**
- `demo/server.py` tells the story with the real API and writes down what happens; `demo/page.html` shows it; `demo/build.py` puts a recording into the page (one file, no server).
- One rule carries the whole page: everything rose is Priya, and at the end nothing rose may be left. That includes the circles of the first attack and the AI's own answer, if it repeats her name.
- `scripts/demo.command [--fast]`, `docs/DEMO.md` (video script).

**Gotchas**
- **Do it twice.** The first run was perfect, the second one failed: a saved answer had been erased, the same question created it again in the same place, and the old, erased passport was in the way. For a *living* customer.
- **Same words, other person.** Buyer and gift receiver return the same order with the same reason. Her erasure took his request for a copy of hers, could not cut anything out, and hung for ever.
- The demo's email address is new each time: ForgetOps refuses to put a forgotten address back on the marketing list. That's right.
- ForgetBench, a public data set, would not have shown a visitor more. Left out on purpose.
- A strict Content-Security-Policy also stops test tools that use eval.
- **A default can lie.** `{"LEAKED": "said", ...}.get(verdict, "unclear")`: the whole report says LEAKED, a single finding says LEAK. So every sentence the AI gave away became "unclear", and the page drew "unclear" like "nothing". All checks were green. Now an unknown verdict is an error, and a test reads the names from the Java code.

## Day 25 (1 Jan 2027): ready for others

- **Deleted isn't gone in Git, either.** A key that was committed once stays in the history for ever. So the last check reads every version of every file. If it ever finds a key: change the key first, then clean up.
- A robot's pull request can be green alone and still wrong for us: Dependabot changes docker-compose.yml but not the chart. The test "same versions as on the laptop" caught three of them.
- A new major version of Postgres can't read the old one's files. That's a move, not an update.
- A README for strangers starts with what the thing does and what was measured. The day-by-day list comes last.

## After Day 25 (1 Jan 2027): the benchmark

**Built**
- `benchmark/benchmark.py`: normal delete, careful delete and ForgetOps in the same shop, attacked the same way, with three AI models. `benchmark/report.py` makes the table and the chart.
- `FORGETOPS_SHOP_MODEL`: the shop's AI can be another one than ForgetOps' own.
- `POST /attacks {"remember": true}`: remember how to recognise her before somebody else deletes her.

**Gotchas**
- **The worse the delete, the better it looks.** The attacker learns from her messages what to look for. A normal delete removes those messages, so the attacker afterwards knew less and found less. Now he writes it down first.
- Change one thing at a time. With one setting for all models, a weaker model in the shop would also have been a weaker judge and a weaker attacker.
- The opponent must be as good as you can make him. So there is a careful delete, too, and the tables are looked up instead of listed by hand.
- "Nothing left" is easy if you delete everything. So one customer has to stay.
- The first run on the Mac failed after eight minutes, three times: before the first erasure Temporal has no history, and my script took "nothing there yet" for an error. In my own test that one place was missing from the list. Now it says "no erasure has run yet", and an unreachable Temporal is still an error. The two deletes are also rehearsed for nobody before the long part starts.

## After Day 25 (2 Jan 2027): a live demo for everybody

**Built**
- `demo/live/`: one visitor at a time gets the real system, asks the AI himself before and after, and then everything is thrown away.
- `infra`: a second kind of server (`demo = true`) that only runs this. `.github/workflows/live.yml`: a robot visits it with a real small AI on an Arm machine.

**Gotchas**
- **Resetting by deleting rows would be the very mistake this project is about.** So the databases live in memory and the containers are replaced.
- The door must not hold the key to the house: `gate.py` can't reach Docker. It writes a number into a file, and `run.sh` only compares it.
- An answer from the cache has no "sources" any more, but it was made from her message. Without remembering that, the page would have said "it had nothing of hers".
- What the visitor types himself ("is 98765 43210 hers?") must not count as a leak when the AI repeats it.
- Two elements with the same id: writing a hint into one of them wiped the button out of the other. There is a test for that now.
- On Oracle the address 169.254.169.254 is the information service *and* the DNS server. Blocking all of it would have cut off every container from the names of the internet. Only port 80 is blocked.
- `! command` in a script with `set -e` never stops it. A check written like that is always green.
