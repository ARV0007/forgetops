-- Day 2: data passports and lineage.

-- Registry of every place a company keeps data. Each store says HOW data is forgotten there.
-- The Cartographer agent (Day 7) will compare this list with what it actually finds.
create table data_store (
    name           text primary key,
    kind           text not null,
    erasure_method text not null check (erasure_method in ('CRYPTO_SHRED', 'DELETE', 'PURGE_VECTOR', 'REDACT', 'REGENERATE')),
    description    text not null
);

insert into data_store (name, kind, erasure_method, description) values
    ('postgres.personal_record', 'database',      'CRYPTO_SHRED', 'Encrypted personal fields, one key per person'),
    ('backups.postgres',         'backup',        'CRYPTO_SHRED', 'Nightly database backups; cannot be edited, only made unreadable'),
    ('chat.transcripts',         'database',      'DELETE',       'Raw support-chat messages'),
    ('qdrant.support_chunks',    'vector-db',     'PURGE_VECTOR', 'RAG chunks of support chats with their embeddings'),
    ('agent.memory',             'agent-memory',  'DELETE',       'Long-term facts the support agent remembers'),
    ('agent.summaries',          'llm-output',    'REGENERATE',   'Weekly summaries that mix many customers'),
    ('cache.answers',            'cache',         'DELETE',       'Cached LLM answers'),
    ('logs.llm_traces',          'logs',          'REDACT',       'Prompt/response traces of every LLM call');

-- Passports get a kind (original vs derived) and a status.
--   LIVE         the copy exists and can be read
--   NEUTRALIZED  the bytes still exist but can never be read (crypto-shredded)
--   ERASED       the copy has been physically removed (Day 6)
alter table data_passport
    add column kind              text not null default 'ORIGINAL' check (kind in ('ORIGINAL', 'DERIVED')),
    add column status            text not null default 'LIVE' check (status in ('LIVE', 'NEUTRALIZED', 'ERASED')),
    add column status_changed_at timestamptz,
    add constraint data_passport_store_fk foreign key (store) references data_store (name);

-- One passport per person per copy.
create unique index data_passport_copy_per_subject on data_passport (subject_id, store, locator);
-- "Who is inside this copy?" (breach mode, reverse lookup)
create index data_passport_copy_idx on data_passport (store, locator);
-- "What was made from this copy?" (recursive lineage walk)
create index data_passport_derived_from_idx on data_passport using gin (derived_from);
