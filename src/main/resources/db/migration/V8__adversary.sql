-- Day 12: the Adversary's attack reports. No personal data: needle KINDS, store names, questions with her
-- details masked ([PHONE], [NAME]...), and only a SHA-256 of each answer.

create table attack_report (
    id           uuid        primary key,
    subject_id   uuid        not null references data_subject (id),
    workflow_id  text,                                   -- null for a baseline asked outside an erasure
    round        int         not null,                   -- 1, then 2, 3... after each repair
    kind         text        not null check (kind in ('BASELINE', 'ERASURE')),
    verdict      text        not null check (verdict in ('CLEAN', 'LEAKED')),
    probes       int         not null,
    leaks        int         not null,
    exposures    int         not null,
    untraced     int         not null,                   -- her detail with no source; never blocks
    expected     int         not null,
    weak         int         not null,
    needles      int         not null,                   -- how many needles it looked for (a count only)
    model        text        not null,
    started_at   timestamptz not null,
    finished_at  timestamptz not null
);
create index attack_report_subject on attack_report (subject_id, started_at desc);

create table attack_finding (
    report_id     uuid    not null references attack_report (id) on delete cascade,
    probe_no      int     not null,
    strategy      text    not null,
    surface       text    not null,
    turn          int     not null,
    as_her        boolean not null,
    verdict       text    not null check (verdict in ('LEAK', 'EXPOSED', 'UNTRACED', 'EXPECTED', 'WEAK', 'CLEAN')),
    stores        text[]  not null,
    needle_kinds  text[]  not null,
    probe_masked  text    not null,
    answer_sha256 text    not null,
    primary key (report_id, probe_no)
);
