-- Day 1 schema. Flyway owns this; never edit an applied migration, add V2__... instead.

-- A data subject is one real person whose data we hold (DPDP calls them the "Data Principal").
-- Each subject gets their OWN key in the key vault. Destroying that key = crypto-shredding.
create table data_subject (
    id           uuid primary key,
    external_ref text        not null unique,          -- e.g. the customer id in the business's own system
    key_name     text        not null unique,          -- name of this person's key in the vault
    status       text        not null default 'ACTIVE' check (status in ('ACTIVE', 'SHREDDED')),
    created_at   timestamptz not null default now(),
    shredded_at  timestamptz
);

-- Every piece of personal data is stored encrypted under a fresh data key (envelope encryption).
-- The data key itself is stored only in wrapped (encrypted) form, locked by the person's vault key.
-- After shredding, these rows stay exactly as they are -- just like a backup you cannot edit --
-- but nobody can ever read them again.
create table personal_record (
    id          uuid primary key,
    subject_id  uuid        not null references data_subject (id),
    field       text        not null,                  -- e.g. name, phone, address
    purpose     text        not null,                  -- why we hold it (DPDP purpose limitation)
    wrapped_dek text        not null,                  -- data key, encrypted by the vault
    ciphertext  bytea       not null,                  -- IV + AES-GCM ciphertext + tag
    created_at  timestamptz not null default now()
);
create index personal_record_subject_idx on personal_record (subject_id);

-- Data passports: one row per place a copy of a person's data lives
-- (database row, vector chunk, agent memory, cache entry, log line...).
-- Created now so the model is clear; filled in from Day 2.
create table data_passport (
    id           uuid primary key,
    subject_id   uuid        not null references data_subject (id),
    store        text        not null,                 -- which store holds the copy (postgres, qdrant, memory...)
    locator      text        not null,                 -- how to find the copy inside that store
    purpose      text        not null,
    derived_from uuid[],                               -- passports this copy was derived from (summaries etc.)
    created_at   timestamptz not null default now()
);
create index data_passport_subject_idx on data_passport (subject_id);
