-- Day 9: surgical edits, the evidence locker, and golden questions.

-- The Tracer's confirmed phrases ("the lady in Indore who got the wrong size of the blue kurta"),
-- kept for the later erase steps. Encrypted exactly like personal_record: under the person's own key.
-- When SHRED_KEY destroys the key, ForgetOps' own notes about her die with everything else.
create table tracer_evidence (
    id          uuid primary key,
    subject_id  uuid        not null references data_subject (id),
    found_in    text        not null,      -- "store locator" where the judge confirmed it (no personal data)
    wrapped_dek text        not null,
    ciphertext  bytea       not null,
    created_at  timestamptz not null default now()
);
create index tracer_evidence_subject_idx on tracer_evidence (subject_id);

insert into data_store (name, kind, erasure_method, description) values
    ('forgetops.evidence', 'database', 'CRYPTO_SHRED',
     'Phrases the Tracer confirmed, encrypted under the person''s own key (ForgetOps'' own notes)');

-- Summaries are now edited line by line instead of being rewritten by the LLM.
update data_store
   set erasure_method = 'REDACT',
       description    = 'Daily summaries that mix many customers; one line per customer, edited line by line'
 where name = 'agent.summaries';

-- Whose line is whose: line_owners[i] is the customer of line i. Empty = an old, unstructured summary.
alter table company_summary add column line_owners text[] not null default '{}';

-- Golden questions: what the company's assistant answered, before and after an erasure.
-- Only hashes are stored: comparing answers needs no copy of anyone's data.
create table golden_result (
    suite           text        not null,
    label           text        not null,      -- e.g. "before", "after"
    question_id     text        not null,
    evidence_sha256 text        not null,      -- hash of everything the answer was built from
    answer_sha256   text        not null,
    repeatable      boolean,                   -- asked twice, same answer? (null = asked once)
    missing         text[]      not null default '{}',
    created_at      timestamptz not null default now(),
    primary key (suite, label, question_id)
);
