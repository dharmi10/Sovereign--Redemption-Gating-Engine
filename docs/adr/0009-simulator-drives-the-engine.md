# ADR 0009 — The simulator drives the real engine

Status: accepted · 2026-10-19

## Context

The question the multi-period simulator exists to answer is whether this fund can keep its liquidity
promise under sustained stress. The answer is only worth something if it is what the fund would
actually do.

The tempting shortcut is a separate model: a spreadsheet, or a simplified projection that
approximates the engine well enough to run six periods quickly.

## Decision

`SimulationRunner` calls `DealingPeriodEngine.run` — the same static method the live REST API calls
— once per period, in memory. There is no second model of the fund anywhere in this repository.

What the simulator contributes is only the part *between* periods: coupons and principal repayments
arriving in sleeve cash, marks moving on the loan book, subscriptions arriving, haircuts widening
under stress, and the carry-forward queue rolling into the next period's tier 1.

Scenarios are YAML with explicit per-period integers. No random numbers, no seeds, no Monte Carlo.

## Why not a separate model

Two sources of truth that are supposed to agree will not, and the divergence will be discovered at
the worst time — when someone compares a simulated projection with a real period and the numbers
differ by $40,000. Then there are two bugs to find and no way to tell which artefact is wrong.

Driving the real engine makes that structurally impossible. If the simulator says the fund gates in
period four, the engine gates in period four, because it is the same code deciding.

This is also why `sovereign-sim` depends on `sovereign-domain` and *not* on `sovereign-app`, which
an ArchUnit rule enforces: the simulator must never touch the live event store, because writing
simulated periods into the real ledger would be a far worse failure than a wrong projection.

## Why deterministic scenarios rather than Monte Carlo

Monte Carlo is the conventional answer for liquidity stress testing and it was rejected
deliberately.

A distribution over outcomes cannot be checked by hand. A scenario of explicit integers can: an
analyst reads `redemptionDemandPctNavBasisPoints: [1500, 2000, 2500, ...]` and knows exactly what
was assumed. More importantly, a deterministic scenario has a **committed golden output and a
digest**, so CI fails the moment behaviour changes — and a behavioural change then has to be
accepted in the same commit, where a reviewer sees it as numbers. A Monte Carlo result has a seed
and a confidence interval, and "the p95 moved" is not a reviewable diff.

Randomness would also undermine the project's central claim. It would be odd to build an engine
whose selling point is that it reads no random source, and then evaluate it with one.

## Consequences

**Good.** A simulated result is exactly what the engine would do. The three bundled scenarios each
have a frozen digest, and the baseline one makes the point worth making about this asset class:
private credit is cash-generative, so coupons and repayments refill the sleeve each period, and in
the baseline they refill it faster than 3% quarterly redemptions drain it — coverage *improves*
over six quarters. Whether a fund gates depends on demand outrunning the refill rate, not on one
bad quarter.

**Costly.** The scenario format has to express everything that moves between periods, which makes
it a wide record of integer series. Per-period fields are lists, and a list shorter than the period
count repeats its last value, so a condition held steady is stated once.

**A known limitation.** Demand is spread across holders by a fixed concentration rule and capped at
each investor's unreserved holding. Concentrating most of the demand on ten of two hundred
investors exhausts those holdings within about three periods, after which demand falls
mechanically and the scenario stops being stressful — an artefact of the roster, not a finding
about the fund. `adverse` keeps concentration broad for this reason; `severe` concentrates
deliberately, to show the effect. Both are documented in the scenario files themselves.
