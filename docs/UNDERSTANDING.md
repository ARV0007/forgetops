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
