-- Day 10: the Counsel agent. Billing and marketing in the demo company, and legal holds.

-- Invoices: tax law says keep them (CGST Act s.36), so Counsel RETAINS them even when she asks
-- to be forgotten, and a durable timer erases them when the retention period ends.
create table company_invoice (
    id           uuid primary key,
    customer_ref text        not null,
    order_ref    text        not null,
    billing_name text        not null,
    amount_paise bigint      not null check (amount_paise > 0),
    issued_on    date        not null,
    passport_ids uuid[]      not null default '{}',
    created_at   timestamptz not null default now()
);
create index company_invoice_customer_idx on company_invoice (customer_ref);

-- Marketing contacts: who gets which campaign on which channel.
create table company_marketing_contact (
    id           uuid primary key,
    customer_ref text        not null,
    channel      text        not null check (channel in ('whatsapp', 'email', 'sms')),
    contact      text        not null,
    segment      text        not null,
    passport_ids uuid[]      not null default '{}',
    created_at   timestamptz not null default now()
);
create index company_marketing_contact_segment_idx on company_marketing_contact (segment);

-- "Never contact this person for marketing again". To honour an opt-out, the shop must remember
-- that she opted out, but not who she is: only a keyed fingerprint (HMAC with a secret pepper)
-- of the channel + contact is kept. Without the pepper, it can't be reversed by guessing phone numbers.
create table company_marketing_suppression (
    fingerprint text primary key,
    channel     text        not null,
    created_at  timestamptz not null default now()
);

insert into data_store (name, kind, erasure_method, description) values
    ('billing.invoices',   'database', 'DELETE', 'Invoices; kept as long as tax law requires, then deleted'),
    ('marketing.audience', 'database', 'DELETE', 'Marketing contacts for campaigns (WhatsApp, email, SMS)');

-- Legal holds: placed by the legal team, beat every policy rule until released.
create table legal_hold (
    id          uuid primary key,
    subject_id  uuid        not null references data_subject (id),
    stores      text[]      not null default '{}',      -- empty = every store
    case_ref    text        not null,
    reason      text        not null,
    placed_by   text        not null,
    placed_at   timestamptz not null default now(),
    released_by text,
    released_at timestamptz
);
create index legal_hold_subject_idx on legal_hold (subject_id);
