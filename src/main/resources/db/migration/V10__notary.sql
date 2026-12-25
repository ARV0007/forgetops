-- Day 14: the Notary. Public keys, an append-only Merkle log of certificates, and its signed heads.

alter table erasure_certificate add column key_id text;

create table notary_key (
    key_id        text        primary key,          -- fingerprint of the public key
    algorithm     text        not null,
    public_key    text        not null,             -- raw 32 bytes, Base64
    first_used_at timestamptz not null
);

create table notary_log (
    leaf_index     bigint primary key check (leaf_index >= 0),
    certificate_id uuid   not null unique references erasure_certificate (id),
    leaf_input     text   not null,                 -- "{body sha256}.{signature}"
    leaf_hash      text   not null
);

create table notary_head (
    tree_size bigint      primary key check (tree_size > 0),
    root_hash text        not null,
    signed_at timestamptz not null,
    note      text        not null,                 -- the exact text that was signed
    signature text        not null,
    key_id    text        not null references notary_key (key_id)
);

-- Append-only. This stops mistakes and ordinary SQL, not someone who owns the database: they can drop a
-- trigger. Catching THEM is the job of the signatures, the Merkle roots and the heads saved elsewhere.
create function forgetops_append_only() returns trigger language plpgsql as $$
begin
    raise exception '% is append-only', tg_table_name;
end $$;

create trigger notary_key_append_only  before update or delete or truncate on notary_key
    for each statement execute function forgetops_append_only();
create trigger notary_log_append_only  before update or delete or truncate on notary_log
    for each statement execute function forgetops_append_only();
create trigger notary_head_append_only before update or delete or truncate on notary_head
    for each statement execute function forgetops_append_only();

-- A certificate may change exactly once: when it gets its signature.
create function forgetops_certificate_sign_once() returns trigger language plpgsql as $$
begin
    if old.signature is null and new.signature is not null
       and (new.id, new.subject_id, new.workflow_id, new.run_id, new.score, new.grade, new.body, new.body_sha256, new.issued_at)
           is not distinct from
           (old.id, old.subject_id, old.workflow_id, old.run_id, old.score, old.grade, old.body, old.body_sha256, old.issued_at)
    then
        return new;
    end if;
    raise exception 'A certificate can only be signed once, never changed';
end $$;
create trigger erasure_certificate_sign_once before update on erasure_certificate
    for each row execute function forgetops_certificate_sign_once();
create trigger erasure_certificate_keep before delete or truncate on erasure_certificate
    for each statement execute function forgetops_append_only();
