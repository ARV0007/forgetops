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
