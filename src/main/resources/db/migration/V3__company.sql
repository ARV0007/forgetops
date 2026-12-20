-- Day 3: the demo company ForgetOps protects ("Dukaan Express", a fictional online clothing store).
-- These tables are deliberately ordinary: plain text, no encryption, the way most teams build them.
-- Each row remembers the passport ids ForgetOps gave it, so later copies can name their sources.

create table company_chat_message (
    id              uuid primary key,
    conversation_id text        not null,
    customer_ref    text        not null,
    role            text        not null check (role in ('customer', 'agent')),
    content         text        not null,
    passport_ids    uuid[]      not null,
    created_at      timestamptz not null default now()
);
create index company_chat_message_customer_idx on company_chat_message (customer_ref);

create table company_agent_memory (
    id           uuid primary key,
    customer_ref text        not null,
    fact         text        not null,
    passport_ids uuid[]      not null,
    created_at   timestamptz not null default now()
);
create index company_agent_memory_customer_idx on company_agent_memory (customer_ref);

create table company_summary (
    id           uuid primary key,
    period       text        not null,
    content      text        not null,
    passport_ids uuid[]      not null,
    created_at   timestamptz not null default now()
);

create table company_answer_cache (
    question_key text primary key,                      -- sha-256 of the normalised question
    question     text        not null,
    answer       text        not null,
    passport_ids uuid[]      not null,
    created_at   timestamptz not null default now()
);
