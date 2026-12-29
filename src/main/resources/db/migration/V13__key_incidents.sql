-- Day 20: what the key audit found when it compared the key vault with our own records.
create table key_incident (
    id          uuid primary key,
    kind        text        not null check (kind in ('RESURRECTED', 'LOST')),
    subject_id  uuid        not null references data_subject (id),
    found_at    timestamptz not null default now(),
    resolved_at timestamptz,
    note        text        not null
);
-- One open incident per person and kind, however often the audit runs.
create unique index key_incident_open on key_incident (subject_id, kind) where resolved_at is null;
