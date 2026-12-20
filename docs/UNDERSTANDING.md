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
