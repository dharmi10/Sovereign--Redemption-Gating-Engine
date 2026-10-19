# ADR 0005 — Capacity is computed before allocation

Status: accepted · 2026-10-19

## Context

A dealing period has two independent constraints on what it can pay: the policy cap, a percentage
of NAV, and the fundable amount, which is cash above the buffer plus what the non-cash sleeve would
raise after haircuts. Allocation has to respect both.

There are two ways to arrange that. Compute the binding constraint first and divide it up. Or
allocate against the cap, work out what funding that would need, and trim if the sleeve cannot
raise it.

## Decision

Capacity is `min(capAmount, fundable)`, computed **before** allocation. The engine then runs in a
single deterministic pass: cap, then fundability, then allocation, then funding. It never allocates
and then discovers it cannot fund what it allocated.

## Why this and not allocate-then-trim

Allocate-then-trim needs iteration, and the iteration does not obviously converge. Trimming
allocations reduces the payout, which reduces how much has to be sold, which changes the realised
haircut, which changes the fundable amount — so the trim has to be recomputed. Each round is
exact, but the fixed point is a loop with a termination argument that has to be made rather than
seen.

That matters for two reasons beyond elegance. The first is that an invariant over a loop is
genuinely harder to prove, and `I1` (allocated value never exceeds capacity, which never exceeds
the cap) is one this project asserts over a thousand generated books per run. The second is that a
board or an auditor has to be able to follow it. "Capacity was $500,000, demand was $800,010, so
everyone got 62.4992%" is a sentence. "Capacity converged to $499,987.14 after four iterations" is
a conversation nobody wants to have.

## Consequences

**Good.** One pass, no iteration, no convergence argument. Capacity is a number struck before any
investor is considered, which also means the gate state is a fact about the fund rather than an
outcome of the allocation: `PRORATED_BY_CAP` means the fund chose to limit redemptions,
`LIMITED_BY_LIQUIDITY` means it could not reach its own cap. That distinction is what a board
actually wants, and allocate-then-trim blurs it.

**Costly, and the known limitation of this ADR.** Under the `DEFER_TO_FULL_EXIT` policy, an
allocation that would leave an investor below the minimum holding is reversed and carried forward
whole — and the capacity it released goes unused for the period. Redistributing it would require a
second allocation pass, which is precisely what this decision rules out. The engine reports the
unused capacity honestly rather than hiding it, and the behaviour is asserted in
`DealingPeriodScenarioTest.t08b_deferToFullExit`. If this ever became material in practice, the
right fix is a second, explicitly bounded pass — not an unbounded fixed point.
