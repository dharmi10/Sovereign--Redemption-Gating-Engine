-- Sovereign V1: the event store.
--
-- One append-only table is the entire source of truth. Current state is a fold over these rows,
-- so replay, crash recovery and audit all take the same code path and cannot drift apart.
--
-- Append-only is enforced here rather than in the application, because a rule the database does
-- not hold is a rule a future migration or a stray psql session will break.

create table events (
    seq             bigserial    primary key,
    stream_id       text         not null,
    stream_version  int          not null,
    event_type      text         not null,
    payload         jsonb        not null,
    policy_version  int          not null,
    causation_id    text,
    idempotency_key text         unique,
    recorded_at     timestamptz  not null default now(),

    -- Optimistic concurrency: a command appends at expected_version + 1, and a concurrent writer
    -- loses this constraint rather than silently interleaving.
    constraint events_stream_version_unique unique (stream_id, stream_version),
    constraint events_stream_version_positive check (stream_version > 0)
);

comment on column events.recorded_at is
    'Metadata only. Never part of any digest, so a replay on a different day still matches.';
comment on column events.payload is
    'Canonical JSON: keys sorted, integers only, no floating point.';

create index events_stream_id_version_idx on events (stream_id, stream_version);
create index events_type_idx on events (event_type);
create index events_recorded_at_idx on events (recorded_at);

-- The honest version of tamper resistance: the rows cannot be changed, and the application role
-- has no grant that would let it try. An auditor relies on this plus an external copy, not on a
-- hash chain whose threat model nobody can state.
create or replace function events_are_append_only() returns trigger as $$
begin
    raise exception 'events is append-only: % on seq % is not permitted', tg_op, old.seq
        using errcode = 'restrict_violation';
end;
$$ language plpgsql;

create trigger events_no_update
    before update on events
    for each row execute function events_are_append_only();

create trigger events_no_delete
    before delete on events
    for each row execute function events_are_append_only();
