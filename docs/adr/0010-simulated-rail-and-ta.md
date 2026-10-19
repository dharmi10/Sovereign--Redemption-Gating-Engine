# ADR 0010 — A simulated payment rail and transfer agent, behind interfaces

Status: accepted · 2026-10-19

## Context

A dealing period ends by instructing payments through a bank and reconciling the register against
the transfer agent's position file. Neither counterparty is available to this project. Both are
load-bearing for the behaviour that matters most: what happens when a payment fails, when
settlement is delayed, when the rail confirms the same payment twice, and when the agent's file
disagrees with the fund's own register.

## Decision

`PaymentRail` and `TransferAgent` are interfaces. `SimulatedPaymentRail` and
`SimulatedTransferAgent` are the implementations, and they are **production beans**, not test
doubles — Sovereign has no real integration by design, so the simulator *is* the rail.

The rail deduplicates on the instruction id, exactly as a real rail deduplicates on an end-to-end
reference, and can be told to reject a given instruction a set number of times before accepting it.
The agent receives position files through the API, as a real agent delivers them, and is
deliberately allowed to disagree with the fund's register.

## Why interfaces rather than inlining the simulation

Not for the usual reason. The point is not that a real integration might arrive later — it probably
would not, and designing for a hypothetical future integration is how abstractions get built that
nobody needs.

The point is that the interface names what Sovereign assumes about its counterparties, and those
assumptions are the whole basis of the no-double-payment argument. The rail interface says: *this
system deduplicates on the instruction id*. That single assumption, plus deterministic id
generation, is why a crash between instructing a payment and recording that it was instructed
cannot pay twice. Writing it as an interface makes the assumption reviewable instead of buried in a
method body, and it makes the fault injection the tests need possible without touching the
orchestrator.

## Why simulate the failure paths at all

Because they are where the money goes wrong, and the happy path is the easy part.

The scenarios this makes testable, and which are tested:

- **T05** — a loan sale settles three business days after the payment date. The period stays in
  `FUNDING`, nothing is instructed, and the requests stay `ALLOCATED`. The fund pays investors out
  of cash it has received, never out of a sale it expects to settle.
- **T09** — the rail rejects a payment twice, then accepts it. The same instruction id throughout,
  the retry count increments, the payout settles once. A second payment is rejected four times and
  moves to `HELD`, with the liability unchanged, because a failed payment never flows back into NAV.
- **T16** — the rail confirms the same payment twice. The conditional update matches no row, the
  state machine reports the event as already applied, and exactly one `PaymentSettled` event exists
  however many times the callback arrives.
- **Break classification** — the agent's file is short an investor, or over by one micro-unit, or a
  payment is instructed but not yet confirmed. Each produces a differently typed break:
  `MISSING_AT_TA`, `QUANTITY_BREAK`, `TIMING`. The last clears itself when settlement lands.

A real integration would make none of these testable on demand.

## Consequences

**Good.** Every failure path in §9 is exercised by an ordinary integration test, in seconds, with no
external dependency. The rail's `submissionCount` lets a test prove a retry reused its id rather
than inferring it.

**Costly, and worth stating plainly.** Sovereign has never spoken to a bank. A real rail has
timeouts, partial failures, asynchronous callbacks arriving out of order, and reference-field length
limits that a 64-character SHA-256 hex id would very likely violate. The id scheme would need a
shorter encoding, and the callback handling would need to tolerate reordering, which the current
state machine mostly does but has not been tested for. These are known gaps, not oversights.

**Deliberately not built.** Kafka and an outbox relay. The `PaymentInstructed` events already *are*
an outbox — they are durable, ordered per stream, and carry everything a relay would need. Adding
the relay now would cost days and change nothing about correctness, so it is designed for and not
built.
