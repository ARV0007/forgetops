-- Day 17: lineage events through Kafka, with an outbox (sender) and an inbox (receiver).

insert into data_store (name, kind, erasure_method, description) values
    ('returns.requests', 'database', 'DELETE', 'Return requests with pick-up addresses; announced through Kafka');

-- ---- the shop's side
create table company_return_request (
    id             uuid primary key,
    customer_ref   text        not null,
    order_ref      text        not null,
    reason         text        not null,
    pickup_address text        not null,
    created_at     timestamptz not null default now()
);

-- "Tell ForgetOps about this." Written in the same transaction as the change itself. Ids only.
create table company_outbox (
    id          bigint generated always as identity primary key,
    event_id    uuid        not null unique,
    message_key text        not null,
    payload     text        not null,
    created_at  timestamptz not null default now(),
    sent_at     timestamptz
);
create index company_outbox_unsent_idx on company_outbox (id) where sent_at is null;

-- ---- ForgetOps' side
-- Every event that was applied, written in the same transaction as its effect. The primary key is what
-- turns "delivered at least once" into "applied exactly once".
create table lineage_inbox (
    event_id        uuid primary key,
    type            text        not null,
    subject_id      uuid        not null,
    late            boolean     not null,           -- she was already forgotten when the copy was made
    kafka_partition int         not null,
    kafka_offset    bigint      not null,
    applied_at      timestamptz not null default now()
);

-- Messages that can never be applied. Not their content: it could be anything.
create table lineage_dead_letter (
    id              uuid primary key,
    topic           text        not null,
    kafka_partition int         not null,
    kafka_offset    bigint      not null,
    subject_id      uuid,
    reason          text        not null,
    received_at     timestamptz not null default now(),
    resolved_by     text,
    resolved_at     timestamptz,
    unique (topic, kafka_partition, kafka_offset)
);
