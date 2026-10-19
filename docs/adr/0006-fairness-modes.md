# ADR 0006 — Pro-rata cancel as the default, carry-forward as a policy

Status: accepted · 2026-10-19

## Context

When demand exceeds capacity, every request is filled by the same fraction. The open question is
what happens to the part that was not filled.

Cancel it, and the investor must resubmit next period. Or queue it, and fill it ahead of new
requests next period. Real funds do both, and the industry has not settled the argument.

## Decision

Both are implemented. `PRO_RATA_CANCEL` is the default; `PRO_RATA_CARRY_FORWARD` is a policy
setting, and because a policy version is immutable and every run is pinned to one, the two can be
compared on the same recorded inputs via counterfactual replay (ADR 0008).

Under carry-forward, requests form priority tiers: compulsory-redemption candidates first, then
carried-forward remainders, then new requests. Capacity fills a tier completely before the next
receives anything; whichever tier capacity runs out in is pro-rated within itself.

## Why not pick one and hard-code it

Hard-coding either one hides the trade-off, and the trade-off is the interesting part of the
problem.

**Pro-rata cancel rewards over-requesting.** If an investor knows they will be filled at some
fraction, the way to receive more is to ask for more than they want. Everyone doing this inflates
demand, lowers the fraction, and corrupts the one signal a manager needs — honest demand. The
`severe` scenario models this directly with `overRequestFactorPermille`.

**Carry-forward rewards patience, and can build a queue that never clears.** The `severe` scenario
shows this too: over eight periods of sustained stress the queue grows monotonically to about 1.78
million units and never clears, because each period's unfilled remainder joins the front of the
next period's book. Investors at the back are, in practice, in a fund with no liquidity at all,
while being told they are in a queue.

Having both means the question can be answered with numbers rather than opinion.

## Consequences

**Good.** The same scenario can be run under both modes and diffed. The tier mechanism is general,
so compulsory-redemption candidates get priority without a special case.

**Costly.** Two code paths in allocation, and the carry-forward queue is extra state to persist and
roll over. The queue also needs coalescing by investor: an investor can hold both a carried request
and a new one in the same period, and both can leave a remainder. Queued as two entries they would
become two requests with the same id next period, each capped against the whole holding — and
together they would redeem more units than the investor owns. One entry per investor, summed,
cannot. This was a real bug, caught by the `severe` golden scenario.

## The recommendation

**Carry-forward, with a published maximum queue age** that forces the board to choose explicitly
between suspending dealing and selling loans from the illiquid book.

The reasoning: pro-rata cancel's incentive to over-request is not a theoretical nuisance. It
destroys the manager's ability to tell a liquidity problem from a panic, and that is the single
measurement the gate depends on. Carry-forward's queue is a worse-looking problem but an honest
one, and a visible, ageing queue is something a board can act on. A fraction that has been gamed is
not.
