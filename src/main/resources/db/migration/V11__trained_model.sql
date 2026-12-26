-- Day 16: a model the company trains on customers' messages (SISA: sharded, isolated, sliced, aggregated).

alter table data_store drop constraint data_store_erasure_method_check;
alter table data_store add constraint data_store_erasure_method_check
    check (erasure_method in ('CRYPTO_SHRED', 'DELETE', 'PURGE_VECTOR', 'REDACT', 'REGENERATE', 'RETRAIN'));

insert into data_store (name, kind, erasure_method, description) values
    ('ml.training_set', 'database', 'DELETE',  'Customer messages copied and labelled to train the intent model'),
    ('ml.intent_model', 'ml-model', 'RETRAIN', 'Intent classifier trained on customer messages; the weights themselves are derived data');

create table company_training_example (
    id             uuid primary key,
    source_message uuid        not null unique,
    customer_ref   text        not null,
    text           text        not null,
    label          text        not null,
    shard          int         not null,
    slice          int         not null,
    passport_ids   uuid[]      not null,
    created_at     timestamptz not null default now()
);
create index company_training_example_customer_idx on company_training_example (customer_ref);

-- Customers whose messages must not be used for training again (a keyed fingerprint, never the customer id).
create table company_training_optout (
    fingerprint text primary key,
    created_at  timestamptz not null default now()
);

-- Every checkpoint of every shard. data_sha256 says exactly which rows it learned from.
create table company_model_checkpoint (
    shard          int         not null,
    slice          int         not null,
    weights        bytea       not null,
    weights_sha256 text        not null,
    data_sha256    text        not null,
    examples       int         not null,
    trained_at     timestamptz not null default now(),
    primary key (shard, slice)
);
