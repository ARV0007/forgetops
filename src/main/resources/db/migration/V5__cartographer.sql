-- Day 7: the Cartographer.

-- A third kind of passport: a copy nobody registered, found later by the Cartographer.
alter table data_passport drop constraint if exists data_passport_kind_check;
alter table data_passport add constraint data_passport_kind_check
    check (kind in ('ORIGINAL', 'DERIVED', 'DISCOVERED'));

-- Tables and files the Cartographer found that are NOT registered stores, and its verdict on each.
create table discovered_location (
    name             text primary key,        -- 'table:company_crm_export', 'file:exports/leads.csv'
    kind             text not null check (kind in ('TABLE', 'FILE')),
    personal         boolean not null,
    personal_columns text[] not null default '{}',
    decided_by       text not null,           -- llm | regex | llm+regex | none
    reason           text not null,
    model            text,
    discovered_at    timestamptz not null default now()
);
