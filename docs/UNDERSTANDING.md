# Understanding ForgetOps, from scratch

One chapter per build step, in the order things were built.
Each chapter ends with counter-questions. Try to answer each one out loud
before you open the answer. If you can explain it to a friend, you own it.

---

## Chapter 0: The problem in one story

Priya chats with a company's AI support bot. She gives her name, phone number
and address, and complains about a wrong delivery. Without anyone noticing,
her data spreads to several places:

1. the customer database
2. the vector database the bot searches (RAG)
3. the bot's long-term memory ("Priya prefers evening calls")
4. a weekly summary that mixes her with other customers
5. a cache of recent answers
6. the LLM's trace logs
7. backups of all of the above

Priya then says: "Delete my data." Most companies delete #1 and stop there.
The AI still remembers her. ForgetOps's job is to make the AI forget her in all
seven places, without breaking anyone else's data, and to **prove** it.

---

## Chapter 1: Crypto-shredding (Day 1)

### 1.1 The bank-locker idea

Imagine a bank with a locker room (that is **OpenBao**, our key vault).

- Every customer gets **their own locker key**. The key never leaves the bank.
  In code this is the person's **master key**, named `subject-<uuid>`.
- Each piece of Priya's data goes into its **own sealed envelope**, locked with a
  small **envelope key** (the **data key**).
- The envelope key itself is locked using Priya's locker key, then stapled
  to the envelope. That's the **wrapped data key**.
- We store the envelope and the locked envelope key together in Postgres.

To read Priya's phone number, we ask the bank to unlock the envelope key with her
locker key, then open the envelope ourselves.

**To forget Priya, the bank burns her locker key.** Every envelope she ever had,
in the database, in every backup, in every copy, can never be opened again.
Nobody had to find and delete them one by one. That's **crypto-shredding**.

This is the trick for backups. You can't edit last week's backup to remove
one person, but you can make that person's part of it permanent gibberish.

### 1.2 Why this shape and not a simpler one

- **Why not one key for everyone?** Burning it would forget *everyone*.
- **Why not send the data to OpenBao to encrypt?** OpenBao would see every
  phone number, and every read would be a network call. With envelopes, OpenBao
  only ever sees keys, never data.
- **Why a new envelope key for every record?** If one envelope key ever leaked,
  it would open one field, not all of Priya's data.

### 1.3 AES-GCM in plain words

`EnvelopeCipher` uses **AES-256-GCM**:

- **AES-256** is the lock. 256-bit keys, the standard everyone trusts.
- **IV** (12 random bytes) makes the same text encrypt differently every time,
  so nobody can spot that two customers have the same city.
- **GCM tag** (16 bytes) is a wax seal. If even one bit is changed, opening fails.

Stored layout: `[IV][ciphertext][tag]`.

### 1.4 AAD: the name tag inside the wax seal

We also seal in a label: `recordId|subjectId|field`. It isn't secret, but it's
part of the seal. If a malicious admin copies Priya's encrypted phone number onto
Rahul's row, opening it fails, because the label no longer matches. Without AAD, the
system would happily show Priya's number as Rahul's.

### 1.5 Walking the code in build order

Same restaurant as Transakt: Controller = waiter, Service = chef, Repository = stock-keeper,
PostgreSQL = the fridge. New today: **OpenBao = the bank's locker room next door.**

1. `crypto/EnvelopeCipher`: the lock and seal (encrypt / decrypt with AAD).
2. `keyvault/KeyVault`: the contract every locker room must follow.
3. `keyvault/InMemoryKeyVault`: a pretend locker room inside the app, for tests.
4. `keyvault/OpenBaoKeyVault`: the real one, over HTTP:
   - `createKey` makes Priya's key **and sets `deletion_allowed: true`**,
     because Transit refuses to delete keys otherwise.
   - `generateDataKey` asks for a fresh envelope key (plain + wrapped).
   - `unwrapDataKey` unlocks a stored envelope key.
   - `destroyKey` burns the locker key.
5. `subject/SubjectService`:
   - `register` creates the person and their key.
   - `addRecord` gets a data key, encrypts, stores, then **wipes** the plain key from memory.
   - `readRecords` unwraps and decrypts, or reports `readable=false` if the key is gone.
   - `shred` burns the key, marks the person SHREDDED, then **checks the vault** to prove the key is gone.
6. `subject/SubjectController`: the HTTP doors, including `/records/raw`,
   which shows that the bytes are still in the database after shredding.

### 1.6 What crypto-shredding cannot do

It only protects data that was encrypted under Priya's key. Her name in
a vector embedding, a cached answer, a log line or the bot's memory was never in an
envelope. Burning the key does nothing to those copies. **That gap is the
rest of this project.**

### 1.7 Known limitation

OpenBao runs in **dev mode**: all keys live in memory. Restarting the container forgets
every key, so every person becomes unreadable. Scary in production, but a nice live demo
of crypto-shredding. We switch to persistent storage on Day 20.

### Counter-questions

<details><summary>1. An attacker steals a full copy of the Postgres database. What do they get?</summary>

Encrypted bytes and wrapped data keys. Without OpenBao's master keys, neither
opens. They'd also need to break into OpenBao, which is a separate system with its own access control.
</details>

<details><summary>2. Why does every record get its own data key instead of using Priya's master key directly?</summary>

The master key never leaves OpenBao, so the app can't encrypt with it locally.
Data keys let the app encrypt quickly by itself. Also, one leaked data key only exposes one record.
</details>

<details><summary>3. What would happen if we forgot <code>deletion_allowed: true</code>?</summary>

OpenBao would refuse to delete the key, so shredding would fail. The person
could never be forgotten. That's why `createKey` sets it immediately.
</details>

<details><summary>4. Why do we wipe the plaintext data key after using it?</summary>

So the raw key doesn't sit in memory, where a heap dump or crash report
could leak it. It's a small habit that security reviewers look for.
</details>

<details><summary>5. A DBA moves Priya's ciphertext onto Rahul's row. What happens?</summary>

Decryption fails with "belongs to a different record", because the AAD
(record|subject|field) no longer matches the seal. No wrong data is shown.
</details>

<details><summary>6. We restart OpenBao (dev mode). What happens, and why is it both scary and useful?</summary>

Every key vanishes, so every person is crypto-shredded at once. Scary for production
(hence persistent storage later), but it's a live demo of how powerful key destruction is.
</details>

<details><summary>7. After shredding, name two places Priya's data could still be readable.</summary>

Anywhere it was copied in plaintext: vector embeddings and chunks, the bot's memory,
summaries, caches, logs. Crypto-shredding can't touch those, and ForgetOps's agents
exist to find and fix them.
</details>

<details><summary>8. Why is KeyVault an interface?</summary>

So the same code runs with a fake vault in tests, OpenBao on the laptop, and OCI Vault
in the cloud, swapping only configuration. It's the same idea as `LlmClient` and
`SandboxProvider` in ForgeFlow.
</details>

---

## Chapter 2: Data passports (Day 2)

### 2.1 The airport idea

Chapter 1 left us with a problem. Burning Priya's key only helps for data that was
locked in her envelopes. Copies of her data in other places, like a vector chunk, a log line
or the bot's memory, were never in an envelope. To forget her there, we first have to **know where those copies are**.

So every copy of a person's data gets a **passport**, like at an airport:

| Passport field | Meaning |
|---|---|
| `subject_id` | whose data this is (Priya) |
| `store` | which system holds the copy (`qdrant.support_chunks`) |
| `locator` | how to find it inside that system (`chunk-17`) |
| `purpose` | why we hold it (`support`, `analytics`). DPDP cares about this |
| `kind` | ORIGINAL (she gave it to us) or DERIVED (we made it from other copies) |
| `derived_from` | which passports it was made from (its parents) |
| `status` | LIVE, NEUTRALIZED or ERASED |

"Where does Priya live?" then becomes a simple question: show every passport with her name on it.

### 2.2 The store registry

`data_store` lists every place the company keeps data, and **how forgetting works there**:

| Store | How it forgets |
|---|---|
| `postgres.personal_record` | CRYPTO_SHRED: burn her key |
| `backups.postgres` | CRYPTO_SHRED: you can't edit a backup, but you can make her part unreadable |
| `chat.transcripts` | DELETE |
| `qdrant.support_chunks` | PURGE_VECTOR: delete AND make the index physically drop it (ghost vectors, Day 4) |
| `agent.memory` | DELETE |
| `agent.summaries` | REGENERATE: rebuild the summary without her |
| `cache.answers` | DELETE |
| `logs.llm_traces` | REDACT: cut her out of text that also belongs to others |

A passport can only point at a registered store. If someone tries to tag a copy in
"s3.mystery-bucket", the API refuses. Unknown stores are exactly how data gets forgotten
about, and the Cartographer agent (Day 7) will go hunting for them.

### 2.3 Taint propagation: the dye in the water

Think of Priya's data as red dye and Rahul's as blue.

- A RAG chunk cut from Priya's chat is **red**, so it gets a Priya passport.
- A weekly summary written from Priya's AND Rahul's chats is **purple**, so it gets
  **two** passports, one for each of them.
- A cached answer built from that summary is still purple, so it gets two passports again,
  even though it is two steps away from the original chats.

That's **taint propagation**: whatever is made from a person's data carries that person's tag,
no matter how many hops away it is.

The detail that matters most: Priya's summary passport points **only at Priya's chat**, and
Rahul's points only at Rahul's. If we mixed them, erasing Priya would wrongly drag
Rahul's history into her erasure. `LineageService.derive` groups the sources by person
for exactly this reason.

### 2.4 Walking the family tree (recursive SQL)

"What was made from Priya's chat message?" means: find everything that lists the chat as a
parent, then everything that lists *those* as a parent, and keep going until nothing new turns up.
In SQL that's a **recursive CTE** (`WITH RECURSIVE`, in `PassportRepository.descendants`).

To make "which rows list X as a parent?" fast, `derived_from` has a **GIN index**. Picture
the index at the back of a book, which lists every page a word appears on. Postgres can jump
straight to the rows that contain X instead of reading every row.

### 2.5 The rule that must never break: no copy without a passport

`SubjectService.addRecord` writes the encrypted row **and** its passport in **one database
transaction** (`@Transactional`). Either both are saved or neither is.

Why does this matter so much? A copy without a passport is **invisible to erasure**. It's the
single worst bug this system can have, because Priya would be told she's forgotten while
a copy of her data quietly survives.

### 2.6 Passport lifecycle

```
LIVE ──(burn the key)──> NEUTRALIZED ──(Day 6: physically remove)──> ERASED
LIVE ──(Day 6: delete / purge / redact / regenerate)───────────────> ERASED
```

- **NEUTRALIZED** means the bytes still exist (in a backup, say) but can never be read.
- **ERASED** means the copy is physically gone.

Nothing new may ever be derived from a copy that isn't LIVE. The API returns 409.

### 2.7 The honest number

The Day 2 script spreads Priya to 10 copies across all 8 stores, then crypto-shreds her:

- **4 copies NEUTRALIZED**: her 3 encrypted fields and her slice of the backup.
- **6 copies STILL READABLE**: the chat, RAG chunk, memory fact, LLM trace, summary and cached answer.

The shred response now says this out loud (`copiesStillLive: 6`) instead of pretending
the job is done. Closing that gap is the rest of the project.

### 2.8 Reverse lookup (breach mode)

`GET /api/v1/copies?store=agent.summaries&locator=weekly-...` answers "**whose** data is in
this copy?" If a log file or a summary ever leaks, this tells you within seconds exactly
which people were affected. That's the question a breach notification has to answer.

### Counter-questions

<details><summary>1. A summary is built from Priya's and Rahul's chats. How many passports does it get, and why not just one?</summary>

Two, one per person. A single passport can only name one person. If the summary had only one,
erasing the other person would miss it completely.
</details>

<details><summary>2. Why does Priya's summary passport point only at her own chat, not Rahul's?</summary>

So each person's family tree contains only their own data. If Priya's tree included Rahul's chat,
erasing Priya would wrongly start erasing Rahul's data too.
</details>

<details><summary>3. Why are the encrypted record and its passport saved in the same transaction?</summary>

If the record were saved but the passport write failed, we'd have a copy nobody knows about.
Erasure would skip it, and we'd issue a false "you're forgotten" receipt. One transaction
makes that impossible.
</details>

<details><summary>4. Why can't anything be derived from a NEUTRALIZED passport?</summary>

That data is supposed to be gone. Making something new out of it would bring the person
back to life in a new copy. So the API refuses with 409.
</details>

<details><summary>5. What's the difference between NEUTRALIZED and ERASED?</summary>

NEUTRALIZED: the bytes still exist but can never be read (crypto-shredded, e.g. inside a backup).
ERASED: the copy has been physically removed from its store.
</details>

<details><summary>6. Why does crypto-shredding cover the backup but not the RAG chunk?</summary>

The backup holds the *encrypted* record, so burning the key makes it unreadable. The RAG chunk
holds Priya's words in plain text plus an embedding. There's no key protecting it, so it has
to be found and purged separately.
</details>

<details><summary>7. What does the GIN index on <code>derived_from</code> speed up?</summary>

The question "which passports list X as a parent?", which the recursive lineage walk asks
at every step. Without the index, Postgres would scan every passport at every step.
</details>

<details><summary>8. A log file <code>trace-123</code> leaks. How do you find out whose data was in it?</summary>

Reverse lookup: `GET /api/v1/copies?store=logs.llm_traces&locator=trace-123` lists every person
with a passport for that copy.
</details>

<details><summary>9. An engineer copies customer data into a new spreadsheet and never registers a passport. What happens?</summary>

That copy is invisible to ForgetOps, which is the worst case. Two defences come later: the
Cartographer agent (Day 7) scans stores for unregistered personal data, and a CI check
(Day 23) flags pull requests that add new data stores.
</details>

---

## Chapter 3: The realistic company (Day 3)

### 3.1 Why build a fake company?

ForgetOps needs something to protect. So we built **Dukaan Express**, a made-up online
clothing store with an AI support agent. The agent is **ordinary on purpose**: it's built
the way most teams build one, with RAG, memory, a cache, logs and daily summaries. Nobody in this
story is careless. The data spreads anyway, because that's simply how these systems work.

### 3.2 The agent as a waiter

Think of the support agent as a waiter at a busy restaurant who:

| The waiter... | In code | Store |
|---|---|---|
| writes down every order slip | saves each message | `chat.transcripts` |
| keeps a filing cabinet of past complaints to look things up | embeds messages into Qdrant (RAG) | `qdrant.support_chunks` |
| keeps a notebook about regulars ("Priya likes evening calls") | memory extraction | `agent.memory` |
| keeps a whiteboard of ready answers to common questions | answer cache | `cache.answers` |
| has CCTV recording every conversation in full | JSON-lines trace log of every LLM call | `logs.llm_traces` |
| writes the manager a daily report | daily summary | `agent.summaries` |

One message from Priya lands in **six places** within seconds.

### 3.3 Embeddings in plain words

An embedding model (`nomic-embed-text`) turns a sentence into a list of 768 numbers, which you can
think of as a point on a giant map of meanings. Sentences with similar meaning land close together:
"my kurta came in the wrong size" lands near "my blue kurta arrived in the wrong size".
Qdrant stores those points and finds the nearest ones fast. That's all RAG retrieval is:
"find past messages near this one and show them to the LLM as context."

### 3.4 The two sneaky leaks

**Leak 1: retrieval.** Anjali writes "my kurta also came in the wrong size". The agent
retrieves similar past messages, and Priya's message (with her phone number and address) goes
into **Anjali's prompt**. Whatever the LLM answers was shaped by Priya's data, so Anjali's reply
gets **a passport for Priya too**. Anjali never mentioned Priya, and Priya never talked to Anjali,
but Priya is now inside Anjali's conversation history.

**Leak 2: caching.** Priya asks "What is your return policy?" and the answer is cached.
Anjali asks the same question and gets **Priya's cached answer**. That answer was built from
Priya's message and context, so Anjali's reply carries Priya's passport again.

And a quieter one: the daily summary turns data given for **support** into a report for
**analytics**. DPDP cares about that change of purpose. The Counsel agent (Day 10) will flag it.

### 3.5 Conservative taint: "may contain", not "definitely contains"

A passport on Anjali's reply means **Priya's data may be in here**, not that it definitely is.
Maybe the LLM didn't repeat any of Priya's details. We tag it anyway, because in privacy
**missing a copy is far worse than checking one too many**. A missed copy means a false "you're forgotten"
receipt. An extra copy just means a little extra work during erasure.

The cost is **over-tainting**: lots of copies get flagged. The Tracer agent (Day 8) reads
the actual content and decides which flagged copies really contain the person.

### 3.6 Structured output

Memory extraction asks the LLM for JSON that matches a schema: `{"facts": [...]}`. Ollama's
`format` option forces the model to stick to that shape. We still treat the answer as
**untrusted input**: if it doesn't parse, we save no facts rather than crash. Small models
sometimes return an empty list, so the verify script only warns about missing memory facts.

### 3.7 The SDK boundary

The company talks to ForgetOps through **one small interface**, `ForgetOpsClient`, with three
methods: `ensureSubject`, `registerOriginal` and `derive`. Today it's called in-process. In a real
deployment it would be a tiny SDK making HTTP calls. Keeping the boundary this narrow means any
company could adopt ForgetOps by adding a handful of lines around their existing writes.

### 3.8 And crypto-shredding?

On Day 3 Priya has **no** encrypted fields at all: everything lives in ordinary AI stores.
Shredding her neutralizes **0** copies, and **every** copy stays readable. Qdrant still returns her
address after shredding. That's the honest starting point for Days 4–6.

### Counter-questions

<details><summary>1. Anjali never mentioned Priya. Why does Anjali's reply carry Priya's passport?</summary>

Priya's message was retrieved from Qdrant and put into Anjali's prompt. The reply was shaped by
Priya's data, so taint propagation gives it Priya's passport.
</details>

<details><summary>2. Why is the trace log one of the most dangerous stores?</summary>

It stores full prompts and answers in plain text: retrieved messages from other customers, memory
facts, phone numbers, addresses. It's also usually kept a long time, copied to log tools and
read by many engineers.
</details>

<details><summary>3. Why must a cached answer carry the passport of the first person who asked?</summary>

The cached answer was built from that person's message and context. Every time it's served to
someone else, that data goes along with it. Without the passport, erasing the first person would leave
the cached answer, and everything served from it, untouched.
</details>

<details><summary>4. What does "conservative taint" mean, and what's the trade-off?</summary>

A passport means "may contain", so anything shaped by a person's data is tagged. The trade-off:
no missed copies (false negatives), but more flagged copies than strictly needed (false positives).
The Tracer agent prunes those later.
</details>

<details><summary>5. Why does the agent search Qdrant before adding the new message?</summary>

Otherwise the message would retrieve itself as "the most similar past message", which is useless
context and adds a pointless self-reference.
</details>

<details><summary>6. Why do memory-fact passports point only at the customer's own message, not at retrieved chunks?</summary>

The extraction prompt contains only the customer's own message, so the facts can only come
from that message. Tagging retrieved customers too would be over-tainting with no reason.
</details>

<details><summary>7. The summary's purpose is "analytics" but the data was given for "support". Why is that a problem?</summary>

DPDP limits personal data to the purpose it was collected for. Reusing support chats for analytics
is a new purpose, which needs consent or a legal basis. The passport records that change, so it can be checked.
</details>

<details><summary>8. Why does crypto-shredding neutralize 0 copies on Day 3?</summary>

None of Priya's Day 3 data was encrypted under her key. Chats, vectors, memory, cache, logs and
summaries are all plain text in ordinary stores. A key can only protect what it encrypted.
</details>

---

## Chapter 4: Ghost vectors (Day 4)

### 4.1 "Deleted" is a word the API uses, not the disk

When you call Qdrant's delete API, the point disappears from search straight away. Any
engineer testing it would say "done". But a database's API and its disk are two different
things. To answer quickly, most databases **mark** a record as deleted and clean up later,
or sometimes never.

We measured this on the real Qdrant 1.20.4 before writing any code:

| Where | After the delete API |
|---|---|
| Search / scroll / count | Priya is gone |
| Write-ahead log (`wal/open-1`) | her full message, phone and address, in plain text |
| Payload pages (`payload_storage/page_0.dat`) | the same text, in plain text |
| Vector file (`vector_storage/vectors/chunk_0.mmap`) | her embedding, as normalised float32 values |
| Snapshots (backups) | everything, untouched |

Leftover data like this is called **ghost data**. Anyone who gets a copy of that disk can read it:
a stolen backup, a decommissioned laptop, or an insider with server access.

### 4.2 Why Qdrant doesn't clean up on its own

Qdrant runs a background **vacuum** that rewrites segments without deleted points, but only
when at least **20%** of a segment is deleted **and** it holds at least **100** vectors (Qdrant
won't let you set that lower). A small or quiet collection can keep ghosts forever. And the
write-ahead log is never rewritten by a vacuum at all.

### 4.3 Two attacks in one scanner

`GhostScanner` plays the attacker. It gets a raw copy of the disk (`docker compose cp`)
and looks for Priya in two ways:

1. **Text:** the exact bytes of her phone number and address.
2. **Vector (membership inference):** the attacker suspects Priya wrote a certain message.
   They embed it with the same model, normalise it to length 1 (Qdrant does this for cosine
   distance), and search the raw files for those float values. A match proves her message was
   stored, even if no readable text survived.

### 4.4 The purge: rebuild and swap

Since Qdrant won't scrub its own files on demand, ForgetOps makes it throw the whole
files away:

```
support_chunks (alias) ──> support_chunks__v1 (physical)

1. delete Priya's points through the API (instant effect on search)
2. create support_chunks__v2 with the same settings
3. copy every remaining point, with its vector, page by page
4. check the counts match; if not, abort and change nothing
5. delete v1's snapshots (once v1 is dropped, the API can't even list them!)
6. swap the alias to v2 in ONE call
7. drop v1, so its WAL, payload pages and vector files are deleted
8. take a fresh snapshot, so the company still has a backup (a clean one)

support_chunks (alias) ──> support_chunks__v2
```

The app always talks to the **alias**, so it never notices the swap. This is the same
blue-green trick teams use for zero-downtime reindexing.

### 4.5 Honest passports

- After **SOFT_DELETE**, Priya's passports stay **LIVE**: the copy still physically exists, and
  ForgetOps refuses to pretend otherwise.
- After **PURGE**, her chunk passport is **ERASED**. The old snapshot passports are ERASED for
  **everyone** (the file is gone), and the new snapshot gets passports for everyone who's
  left. Priya isn't one of them.

### 4.6 What this doesn't cover (yet)

- **Concurrent writes during a rebuild.** A point written to v1 after the copy step would be lost.
  In production you'd pause writes for those seconds or double-write to both. Noted for later.
- **The physical drive.** Deleting a file frees its blocks but doesn't overwrite them. On SSDs
  you can't reliably overwrite anyway. The real answer is **encryption at rest** with a key
  you control. That's crypto-shredding again (Chapter 1), one level down.

### Counter-questions

<details><summary>1. The delete API returned "completed" and search no longer finds Priya. Why isn't that enough?</summary>

Qdrant only marks the point as deleted. Its text stays in the write-ahead log and payload pages,
and its vector stays in the vector file, until a vacuum (which may never run) or a rebuild.
</details>

<details><summary>2. How can an attacker prove Priya's message was in the database without finding any text?</summary>

Embed a message they suspect she wrote, normalise it, and search the raw files for those float
values. A near-exact match means that exact message was stored. This is membership inference on vectors.
</details>

<details><summary>3. Why not just lower Qdrant's vacuum thresholds to zero?</summary>

Qdrant refuses values under 100 vectors, and a vacuum still wouldn't rewrite the write-ahead
log or remove snapshots. Dropping the whole physical collection is what actually removes the files.
</details>

<details><summary>4. Why does the app talk to an alias instead of the real collection?</summary>

So the purge can build a new physical collection and switch the alias in one atomic step.
The app never sees a gap or a half-built collection.
</details>

<details><summary>5. Why delete snapshots BEFORE dropping the old collection?</summary>

Once the collection is dropped, Qdrant's API can no longer list or delete its snapshots, but
the files are still on disk. They'd become orphaned backups full of personal data.
</details>

<details><summary>6. Why does soft delete leave the passports LIVE?</summary>

A passport describes a physical copy. After a soft delete the copy is still physically there
(ghost data), so calling it ERASED would be a lie, and a receipt built on it would be false.
</details>

<details><summary>7. After the purge, Rahul's old-snapshot passport is ERASED too. Is that a problem?</summary>

No. That snapshot file really is gone, so the passport is accurate. Rahul gets a new LIVE
passport on the replacement snapshot, which is where his backed-up data lives now.
</details>

<details><summary>8. After a purge, could Priya still be recovered from the physical SSD?</summary>

Possibly, because freed blocks aren't guaranteed to be overwritten. The defence is encryption at
rest with a key you can destroy: crypto-shredding at the disk level.
</details>
