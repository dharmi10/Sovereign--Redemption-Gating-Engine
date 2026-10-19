# ADR 0001 — An event-sourced core: one append-only table and a fold

Status: accepted · 2026-10-19

## Context

Sovereign has to answer three questions about any dealing period, possibly years later: what did it
decide, why, and can that be re-derived. A fund administrator, a transfer agent and an auditor will
all ask, and "the row in the database says so" is not an answer when the row has been updated
eleven times since.

## Decision

Current state is a fold over an append-only `events` table. Every state change is an event; the
projections (`holdings`, `period_results`, `payments`) are disposable caches recomputed from those
events, and the projection rebuild is a reconciliation check rather than an operational nicety.

One table, one fold. Not CQRS with a message bus.

## Why this and not the alternatives

**A message bus between a write and a read side** was rejected. At one service and one bounded
context it buys nothing: the read model would be eventually consistent with the write model for no
reason other than that the pattern says so, and "eventually consistent" is a hard thing to explain
to someone reconciling a register. Appending events and updating projections in the same
transaction gives a read model that is never stale and never half-applied.

**Mutable state with an audit table** was rejected because the audit table is then a second,
optional source of truth that nothing forces to agree with the first. The moment a migration or a
stray `psql` session updates the real table without writing the audit row, the audit is fiction and
nobody finds out.

## Consequences

**Good.** Replay, crash recovery and audit all take the same code path, so they cannot drift apart.
A period can be re-run from recorded inputs and compared by digest. The opening fund of a period
survives on its `NavStruck` event, which is what lets a period that closed three quarters ago still
replay — reading the live fund projection would give the fund as it is now, not as it was then.

**Costly.** Every query against current state is either a fold or a projection read, so projections
have to exist for anything on a hot path. Events are append-only, which means a mistake is
corrected by appending a correcting event, never by editing. That is correct, and it takes some
getting used to.

**Load-bearing.** The idempotency key on each event is what makes `run` resumable: a step
re-executed after a crash produces byte-identical events, and the unique constraint collapses them
onto the rows already there. See ADR 0008 for what the digests do and do not prove.
