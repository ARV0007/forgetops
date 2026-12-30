-- Day 23: deleting a row in Postgres doesn't remove it from the disk. Each line here says: whatever was erased before
-- "covers_until" is gone from the files of Postgres too (tables, statistics and journal).
create table disk_sweep (
    id           uuid primary key,
    covers_until timestamptz not null,
    started_at   timestamptz not null,
    finished_at  timestamptz not null
);
create index disk_sweep_covers on disk_sweep (covers_until desc);
