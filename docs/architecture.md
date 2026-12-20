# ForgetOps architecture

_Last updated: Day 1 (20 Dec 2026)_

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

Purple-ish steps (agents) only **propose**. Deterministic code **executes**, inside a Temporal saga.

## What exists after Day 1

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
│   ├── DataKey               plaintext + wrapped form, wipe()
│   ├── KeyShreddedException
│   ├── KeyVaultProperties    forgetops.keyvault.*
│   └── KeyVaultConfig        picks the implementation
├── subject
│   ├── SubjectController     /api/v1/subjects
│   ├── SubjectService        register, addRecord, readRecords, rawRecords, shred
│   ├── SubjectRepository     plain SQL with JdbcClient
│   └── Subject, SubjectStatus, PersonalRecordRow, SubjectViews, SubjectExceptions
└── web
    └── ApiExceptionHandler   404 / 409 as problem details
```

## Ports

| Service  | Host port | Why this number |
|----------|-----------|-----------------|
| App      | 8085 | 8080 = Transakt, 8081 = ForgeFlow |
| Postgres | 5435 | 5432 = Postgres.app, 5433 = ForgeFlow |
| OpenBao  | 8210 | — |
| Qdrant   | 6343 REST, 6344 gRPC | 6333/6334 = TriRAG |

## API (Day 1)

| Method | Path | What it does |
|--------|------|--------------|
| POST | /api/v1/subjects | register a person; creates their key in OpenBao |
| GET | /api/v1/subjects | list people |
| GET | /api/v1/subjects/{id} | one person |
| POST | /api/v1/subjects/{id}/records | store one encrypted field |
| GET | /api/v1/subjects/{id}/records | read (decrypts, or readable=false after shredding) |
| GET | /api/v1/subjects/{id}/records/raw | the "backup view": raw bytes still present |
| POST | /api/v1/subjects/{id}/shred | destroy the key; returns proof |

## Storing one field (envelope encryption)

```mermaid
sequenceDiagram
    participant API as SubjectService
    participant Bao as OpenBao (Transit)
    participant DB as Postgres
    API->>Bao: datakey/plaintext/subject-{id}
    Bao-->>API: plaintext data key + wrapped data key
    API->>API: AES-GCM encrypt value (AAD = record|subject|field)
    API->>DB: insert wrapped key + ciphertext (no plaintext)
    API->>API: wipe plaintext data key from memory
```

## Shredding (crypto-shredding)

```mermaid
sequenceDiagram
    participant API as SubjectService
    participant Bao as OpenBao (Transit)
    participant DB as Postgres
    API->>Bao: DELETE transit/keys/subject-{id}
    API->>DB: status = SHREDDED, shredded_at = now
    API->>Bao: GET transit/keys/subject-{id}
    Bao-->>API: 404 (proof the key is gone)
    API->>DB: read records -> unwrap fails -> readable=false for every row
```

## Data model (Day 1)

- `data_subject`: one row per person, with the name of their key in the vault.
- `personal_record`: one encrypted field per row: wrapped data key + ciphertext. Never plaintext.
- `data_passport`: one row per copy of a person's data in any store (filled from Day 2).

## Decisions

| Decision | Why |
|----------|-----|
| Envelope encryption, one master key per person | Destroying one key forgets exactly one person, including in backups we cannot edit |
| A fresh data key per record | A leaked data key exposes one field, not a whole person |
| AAD = record id, subject id, field | Ciphertext moved to another row fails to decrypt instead of leaking |
| OpenBao Transit over HTTP, no SDK | Fewer dependencies; the same API works against HashiCorp Vault |
| Plain JDBC (JdbcClient), not JPA | We need to see exactly which bytes are stored |
| Spring Boot 4.1.1, no Lombok | Same as ForgeFlow; Lombok caused build differences there |
| KeyVault is an interface | In-memory for tests, OpenBao locally, OCI Vault in the cloud |

## Known limitations

- OpenBao runs in **dev mode**: keys live in memory and vanish on container restart, which shreds everyone. Fixed on Day 20 with persistent storage.
- Crypto-shredding only protects data that was encrypted under the person's key. Plaintext copies (vectors, caches, logs, LLM memory) need the rest of ForgetOps.
