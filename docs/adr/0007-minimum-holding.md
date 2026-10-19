# ADR 0007 — Minimum holding: reject at intake, flag after pro-ration

Status: accepted · 2026-10-19

## Context

The fund has a $25,000 minimum holding. Two different situations can breach it, and they are not
the same situation.

The first is an investor asking for a partial redemption that would, on its own terms, leave them
below the minimum. The second is an investor whose request was perfectly fine but who ends up below
the minimum because *other investors* created enough demand to trigger pro-ration — they asked to
exit fully, were filled at 62%, and the residue is worth $12,000.

## Decision

Two different answers, because they are two different problems.

**At intake:** a partial redemption that would leave the remaining holding below the minimum is
rejected with `MIN_HOLDING`. A full exit is always permitted, however small the holding.

**After pro-ration:** the fill stands, and the investor is flagged `COMPULSORY_REDEMPTION_CANDIDATE`
for priority in the next period's tier 1. The alternative policy,
`belowMinimumAfterProration = DEFER_TO_FULL_EXIT`, carries the whole request forward instead so the
investor exits in one piece later.

## Why not the obvious alternatives

**Force a full exit instead of pro-rating.** This breaks the cap. If an investor is entitled to 62%
of their request and the fund pays 100% to avoid a small residue, the fund has paid out more than
the policy allows, and someone else was pro-rated harder to fund it. The cap is the constraint; the
minimum holding is a housekeeping rule. Housekeeping does not override the constraint.

**Reject the request after pro-ration.** This punishes the investor for other investors' demand.
They submitted a valid request. The fund had a busy quarter. Refusing them entirely, and giving
them nothing, because the fill happened to land awkwardly is indefensible — and it would also mean
the amount a request receives depends on whether some *other* investor also asked to leave.

**Pay out the sub-minimum residue as a bonus.** Tempting, and wrong for the same reason as forcing
a full exit: it exceeds the cap, and unevenly.

## Consequences

**Good.** Intake refuses what it can refuse cleanly, with a stable reason code the client can act
on before the period runs. The post-pro-ration case is handled without breaching the cap and
without penalising the investor: they are first in the queue next period, which is the fund dealing
with its own housekeeping on its own time.

**Costly.** A flag that has to persist across periods, and a tier in the allocation ordering for it.
The flag is derived from the allocation rather than stored as free-standing state, so a replay
reproduces it rather than having to be told about it.

**Worth noting.** The minimum is measured at the struck NAV, but intake happens *before* the strike
— under forward pricing it has to. So the check at intake necessarily uses the last known NAV per
unit and is re-applied against the struck one after pro-ration. This is stated in
`RedemptionIntake` rather than left as a surprise; it is a property of forward pricing, not a bug.
