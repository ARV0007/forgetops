-- Day 13: membership inference results (scores only, no text) and one certificate body per erasure.

create table attack_membership (
    report_id   uuid             not null references attack_report (id) on delete cascade,
    message_no  int              not null,
    store       text             not null,
    score       double precision not null,      -- best similarity of her message in the index
    best_twin   double precision not null,      -- ...and of the closest of its twins (same message, invented person)
    mean_twin   double precision not null,
    twins       int              not null,
    p_value     double precision not null,
    verdict     text             not null check (verdict in ('MEMBER', 'SUSPECT', 'KEPT', 'NOT_A_MEMBER', 'NOT_IDENTIFYING')),
    primary key (report_id, message_no, store)
);
alter table attack_report add column messages_untested int not null default 0;

-- One row per erasure run. body is stored as TEXT, byte for byte what was hashed: Day 14 signs this hash and
-- puts it in the transparency log, so the database must not reformat it (jsonb would).
create table erasure_certificate (
    id           uuid        primary key,
    subject_id   uuid        not null references data_subject (id),
    workflow_id  text        not null,
    run_id       text        not null unique,   -- Temporal may run the scoring twice: one certificate
    score        int         not null check (score between 0 and 100),
    grade        text        not null check (grade in ('FORGOTTEN', 'NOT_PROVEN', 'NOT_FORGOTTEN', 'WITHDRAWAL_DONE')),
    body         text        not null,
    body_sha256  text        not null,
    signature    text,                          -- null until the Notary (Day 14)
    issued_at    timestamptz not null
);
create index erasure_certificate_subject on erasure_certificate (subject_id, issued_at desc);
