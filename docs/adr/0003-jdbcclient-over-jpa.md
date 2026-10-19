# ADR 0003 — `JdbcClient` with explicit SQL, not JPA

Status: accepted · 2026-10-19

## Context

Persistence is one append-only table plus a handful of projections. The access patterns are:
append events to a stream at an expected version, read a stream in order, upsert projection rows,
and run a few aggregate queries for reconciliation.

## Decision

Spring's `JdbcClient` with hand-written SQL, confined to the repository packages. Flyway for
migrations, including the triggers and the grants.

## Why this and not JPA

The two headline features of JPA are both liabilities here.

**Dirty checking** exists to turn mutations of an object graph into `UPDATE` statements. The events
table takes no `UPDATE` at all — a trigger refuses it. An ORM whose central mechanism is forbidden
by the schema is not helping.

**Lazy loading** turns a field access into a query, at a moment the code did not choose, inside or
outside a transaction depending on where the object travelled. In a system whose point is that
every number derives from a stated set of inputs, "this field triggered a query, and the query saw
a different snapshot" is a bug with a release date on it.

There is also the plain reason: with explicit SQL, the query that runs is the query in the file.
Reviewing a reconciliation check means reading its SQL, not inferring what a criteria API will
generate.

## Consequences

**Good.** No lazy-loading surprises, no N+1 that only appears under load, no second mental model of
the schema. Optimistic concurrency is a unique constraint on `(stream_id, stream_version)`: the
database rejects a concurrent writer and the loser retries. There is no lock to forget to take.

**Costly.** Row mapping is written by hand. Adding a column to a projection means touching the
insert, the mapper and the record. That is a real cost and acceptable at this size; it would not be
at fifty tables.

**Enforced.** An ArchUnit rule confines `JdbcClient` and `JdbcTemplate` to the repository packages,
so no command handler or controller can reach the database directly and bypass the event store.
The narrower rule in the PRD — that only the event store writes the `events` table — is enforced
where it has to be to mean anything: by the append-only trigger and the role grants. A unit test
cannot stop a future migration, and the architecture suite does not pretend otherwise.
