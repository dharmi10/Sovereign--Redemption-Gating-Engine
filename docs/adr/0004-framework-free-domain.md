# ADR 0004 — A framework-free domain module

Status: accepted · 2026-10-19

## Context

All of the value in Sovereign is in its arithmetic: capacity, allocation, rounding, the funding
waterfall, the gate. That logic needs to be exercised exhaustively — a thousand generated request
books per invariant, every rounding edge, every state transition — and it needs to stay that way as
the application around it grows.

## Decision

`sovereign-domain` depends on the JDK and nothing else. No Spring, no JDBC, no Jackson, no
`jakarta`, not even SLF4J. Spring *hosts* the domain; it does not appear in it. Maven module
boundaries make that a compile-time fact, and eight ArchUnit rules keep it one.

The domain writes its own canonical JSON rather than using Jackson, because the exact byte layout
is what gets hashed, and a library upgrade must not be able to change a digest.

## Why this and not the alternatives

**Spring beans in the domain** was rejected because it makes the logic untestable without a
container. The practical consequence is not philosophical: a suite that needs an application
context takes tens of seconds to start, so it gets run less, so it gets trusted less, so the
property tests that need a thousand iterations each never get written at all. The domain suite here
is 165 tests including nine thousand generated cases, and it runs in about six seconds.

**One module with package-level discipline** was rejected because package discipline is a promise
and a module boundary is a compile error.

## Consequences

**Good.** The domain is a pure function library. `DealingPeriodEngine.run(inputs)` takes a record
and returns a record, which is what makes property-based testing, replay and counterfactual replay
cheap rather than architectural projects. The simulator calls exactly the same method the live API
does, so there is no second model of the fund to drift out of step (ADR 0009).

**Costly.** Some hand-written mapping at the boundary: the application reads the opening-fund
snapshot back with Jackson while the domain wrote it with its own writer. That asymmetry is
deliberate — bytes that enter a digest are produced by code the domain owns.

**Also costly.** No logging from inside the domain. Decisions are logged by the orchestrator that
called it, with `periodId` and `requestId` attached. In practice this is an improvement: the log
line then sits where the transaction boundary is, rather than scattered through the arithmetic.
