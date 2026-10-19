-- Sovereign V3: command-level idempotency.
--
-- The events table already carries a unique idempotency_key, which stops the same event being
-- appended twice. That is not enough for the API contract of §6, which also has to distinguish
-- "the same request again" from "a different request reusing a key". The second must be refused
-- with 409 rather than quietly returning someone else's answer, so the request's payload hash is
-- stored alongside the response.

create table idempotency_records (
    idempotency_key text primary key,
    endpoint        text not null,
    request_hash    text not null,
    status_code     int  not null,
    response_body   jsonb not null,
    created_at      timestamptz not null default now()
);

create index idempotency_records_created_idx on idempotency_records (created_at);

comment on column idempotency_records.request_hash is
    'sha256 of the canonical request body. A matching key with a different hash is a conflict.';
