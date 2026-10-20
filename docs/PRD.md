# Sovereign — Product Requirements Document

`Sovereign--Redemption-Gating-Engine` · Oct 19, 2026 · @dharmi

## 1. Summary and context

Sovereign decides, each dealing period, how much of a semi-liquid private credit fund each investor can redeem, how the fund raises the cash, and whether the fund can survive the next period without gating. Same inputs and policy version always produce the same result, down to the last cent.

**The problem it sits on.** Large alternative managers are pushing private credit into the private wealth channel through evergreen, semi-liquid vehicles. These funds hold mostly illiquid loans but promise investors periodic liquidity, usually capped at a small percentage of NAV per period. The open question across the industry is whether that liquidity promise holds under stress. Sovereign is the operations engine that has to answer it every period, with arithmetic rather than opinion.

**Who uses it.** Fund operations (runs the dealing period), the transfer agent and reconciliations team (confirms registers match), treasury (raises cash from the liquid sleeve), and wealth-channel advisors (explain to a client why they received 62% of what they asked for).

**How it maps to the Apollo JD.** Reconciliations → three-way register, TA and cash reconciliation. Trade flow → funding trades raised from the liquid sleeve. Digital Distribution Intelligence → per-investor allocation statements for the wealth channel. Engineering bullets → Java 21, Spring Boot 3, SQL, JUnit, TDD, framework patterns, containerisation and a CI/CD pipeline that deploys.

**The fund modelled.** One fictional fund, *Northbank Private Credit Fund I*, single currency (USD), single share class. Roughly 85% of NAV in an illiquid loan book, 15% in a liquid sleeve of cash, T-bills and liquid syndicated loans. Quarterly dealing, redemption cap a configurable percentage of NAV.

## 2. Goals, non-goals and differentiators

Sovereign succeeds if every number it produces can be re-derived by hand, re-produced by replay, and survives the adversarial test suite in section 9.

**Goals (from the review feedback, A–E)**

| ID | Goal | Where specified | Priority |
| --- | --- | --- | --- |
| A | Deterministic dealing-period engine with explicit invariants and integer money | §4, §5, §9 | P0 |
| B | Multi-period liquidity simulator across baseline, adverse and severe scenarios | §8 | P1 |
| C | Settlement and reconciliation state machine; re-running a period never pays twice | §6, §7 | P0 |
| D | Replayable audit evidence and explicit reconciliation checks | §7 | P0 |
| E | Adversarial tests written before the implementation | §9 | P0 |

**Differentiators added on top (why each is worth it)**

| Addition | What it is | Why it stands out | Priority |
| --- | --- | --- | --- |
| Counterfactual policy replay | Re-run any closed period or scenario under a different policy version and diff the outcome per investor, without touching real state | Nearly free once the core is event-sourced, and answers the question a fund board actually asks: what if the cap had been 7%? | P0 |
| Property-based invariant tests | jqwik generates thousands of random request books and checks conservation, cap and fairness invariants hold | Moves testing from "I checked examples" to "I proved properties"; rare in student repos | P0 |
| Determinism digest in CI | Every golden scenario's canonical output is hashed; CI fails if the hash changes | Determinism becomes a regression test, not a claim | P0 |
| Architecture tests | Maven module split plus ArchUnit rules: the domain module cannot import Spring, JDBC or Jackson | Directly evidences the JD's "framework pattern" and "modularized code" bullets | P0 |
| Per-investor allocation statement | A plain-English explanation of every decision for one investor in one period | The wealth-channel artefact; also the best live demo | P1 |
| Dilution report | Shows the haircut cost of funding redemptions and that remaining investors bore it | Surfaces the real fairness problem of semi-liquid funds; strong interview talking point | P1 |
| Mutation testing | PIT runs in CI with a threshold on the domain module | Proves the tests actually catch bugs, not just execute lines | P1 |
| Anti-dilution levy | Optional policy charging redeemers their share of the liquidity cost | Natural extension of the dilution report | P2 |
| Read-only React console | Period result, statements, reconciliation and simulator trajectory | Covers the ReactJs bullet; strictly after the engine is done | P2 |

**Non-goals.** Multi-currency, multiple share classes, management or performance fees, tax, KYC or AML, authentication, real bank or TA integrations (both are simulated), stochastic or Monte Carlo simulation, Kafka, microservices. Each exclusion is deliberate and listed with its reason in §11.

## 3. Glossary

These terms are used exactly as defined here in code, API, logs and tests; class and field names follow them.

| Term | Meaning in Sovereign |
| --- | --- |
| Semi-liquid (evergreen) fund | An open-ended fund with no fixed end date that holds mostly illiquid assets but offers periodic, capped redemptions |
| Dealing period | One cycle in which requests are collected, priced, allocated, funded and settled. Quarterly by default |
| Cutoff | The moment the request window closes. Requests after cutoff roll to the next period |
| NAV | Net asset value of the whole fund, in cents |
| NAV per unit | NAV divided by units outstanding, struck by the fund administrator for the dealing date |
| Forward pricing | Requests are submitted before the NAV they deal at is known. Prevents investors trading on stale prices |
| Subscription | A request to buy units with cash |
| Redemption | A request to sell units back to the fund for cash. Always requested in units |
| Redemption cap | Maximum redemptions per period, as a percentage of NAV |
| Capacity | What the fund can actually pay this period: the smaller of the cap and the fundable amount |
| Pro-ration | Filling every redemption request by the same fraction when demand exceeds capacity |
| Carry-forward | Keeping the unfilled part of a request in a queue for the next period instead of cancelling it |
| Liquid sleeve | Cash, T-bills and liquid syndicated loans held to fund redemptions |
| Illiquid book | Private credit loans. Never sold to fund redemptions in Sovereign; they pay coupons and repay principal |
| Haircut | The discount realised when selling a sleeve asset quickly. Proceeds = market value × (1 − haircut) |
| Cash buffer | Minimum cash the fund must hold after funding, as a percentage of NAV |
| Funding waterfall | The fixed order in which sleeve assets are sold to raise redemption cash |
| Funding trade | A sale of a sleeve asset raised to fund redemptions (the trade-flow artefact) |
| Liquidity coverage ratio | Fundable amount after this period divided by next period's cap. Below 1.0 the fund cannot meet a full cap next period |
| Gate | A restriction on redemptions: pro-rated by cap, limited by liquidity, or suspended |
| Transfer agent (TA) | The external party keeping the official register of who owns which units. Simulated |
| Register | The record of units held per investor |
| Break | A difference found by reconciliation between two records that should agree |
| Tolerance | The difference a reconciliation accepts before raising a break. Zero by default |
| Minimum holding | The smallest position, in USD at the struck NAV, an investor may keep in the fund |
| Compulsory redemption | The fund redeeming a holding that has fallen below the minimum |
| Dilution | Remaining investors bearing a cost caused by others, here the haircut paid to fund redemptions |
| Policy version | An immutable, numbered set of rules (cap, buffer, waterfall, fairness mode, thresholds). Every run is pinned to one |

## 4. Domain model, money and rounding

No `double`, `float` or raw `long` appears in the domain API: every quantity is a typed value object backed by an integer, and every rounding step is named, directional and tested.

**Value objects (Java records, immutable)**

| Type | Backing | Scale | Example |
| --- | --- | --- | --- |
| `Money` | `long` | cents (USD, 2 dp) | $249,996.87 = 24,999,687 |
| `Units` | `long` | micro-units (6 dp) | 24,999.687504 units = 24,999,687,504 |
| `NavPerUnit` | `long` | micro-dollars per unit (6 dp) | $10.000000 = 10,000,000 |
| `Rate` | `long` | basis points ×100 (6 dp of a fraction) | 5% = 50,000 |

- All arithmetic on these types goes through methods on the types, never through raw operators in business code.
- Additions and subtractions use `Math.addExact` / `subtractExact`; overflow throws.
- Products and divisions (units × NAV, pro-rata ratios) use `BigInteger` intermediates and return to `long` only after an explicit rounding call.
- Negative `Units` or `Money` balances are unrepresentable for holdings and sleeve positions: constructors reject them.

**Core entities**

- `Fund` — id, currency, units outstanding, illiquid book value, sleeve positions.
- `SleevePosition` — asset class (`CASH`, `TBILL`, `LIQUID_LOAN`), market value, haircut.
- `Investor` — id, holding in `Units`.
- `DealingPeriod` — id, dealing date, cutoff, payment date, state, pinned policy version.
- `RedemptionRequest` / `SubscriptionRequest` — client request id (idempotency key), investor, quantity, received sequence, status.
- `Policy` — immutable, versioned (see below).
- `FundingTrade`, `PaymentInstruction` — produced by the engine, each with a deterministic id.

**Policy (immutable, versioned)**

| Field | Default | Meaning |
| --- | --- | --- |
| `redemptionCap` | 5% of strike NAV | Maximum gross redemptions per period |
| `cashBuffer` | 2% of strike NAV | Cash that must remain after funding |
| `waterfall` | CASH → TBILL → LIQUID\_LOAN | Sale order |
| `haircuts` | 0% / 0.5% / 3% | Per sleeve asset class |
| `fairnessMode` | `PRO_RATA_CANCEL` | Or `PRO_RATA_CARRY_FORWARD` |
| `minimumHolding` | $25,000 | At the struck NAV |
| `belowMinimumAfterProration` | `FLAG_COMPULSORY` | Or `DEFER_TO_FULL_EXIT` |
| `coverageWarn` | 1.00 | Warn below this liquidity coverage ratio |
| `coverageGate` | 0.50 | Gate next period below this ratio |
| `maxPaymentRetries` | 3 | Before a payment moves to HELD |
| `antiDilutionLevy` | 0% | Share of the realised haircut cost recharged to redeemers. Zero means the cost falls on the investors who stayed, as §7's dilution report shows |

Publishing a change creates a new version; old versions are never edited.

**Rounding conventions**

The rule behind every row: the fund never pays out more than it holds, and every residual is accounted for, never lost.

| Step | Direction | Residual goes to |
| --- | --- | --- |
| Redemption cap amount | Floor to the cent | — |
| Cash buffer amount | Ceiling to the cent | — |
| Capacity in units (capacity ÷ NAV per unit) | Floor to the micro-unit | — |
| Pro-rata allocation per investor | Floor to the micro-unit, then largest-remainder | Leftover micro-units go one each to the largest fractional remainders; ties broken by investor id ascending |
| Payout per investor (units × NAV per unit) | Floor to the cent | Fund-level rounding account |
| Subscription units issued (cash ÷ NAV per unit) | Floor to the micro-unit | Cash dust stays in the fund |
| Sleeve sale sizing (market value to sell) | Ceiling to the cent | Excess proceeds stay as cash |
| Sale proceeds (market value × (1 − haircut)) | Floor to the cent | — |

**Determinism rules**

- The engine never reads the system clock or a random source; business dates are inputs, and `recorded_at` is metadata excluded from every digest.
- No output depends on hash-map iteration order: collections in results are sorted by a stated key.
- Canonical JSON (sorted keys, no insignificant whitespace, integers only) is the basis of every digest.

## 5. Dealing-period engine

Capacity is computed before allocation, so the engine runs in a single deterministic pass with no iteration: cap, then fundability, then allocation, then funding.

**Steps of one period**

1. **Intake.** Requests arrive with a client request id. Validation (in order): investor exists; redemption units > 0 and ≤ holding minus units already reserved by other pending requests; a partial redemption that would leave the remaining holding below the minimum is rejected with `MIN_HOLDING`; a full redemption is always allowed. Accepted redemption units are reserved immediately.
2. **Cutoff.** The window closes. Requests received after cutoff are assigned to the next period, never this one.
3. **NAV strike.** The administrator's NAV per unit for the dealing date is recorded. A corrected NAV is accepted only before allocation; after allocation it is refused with `NAV_LOCKED`.
4. **Capacity.** `capAmount = floor(redemptionCap × strikeNAV)`. `fundable = max(0, cash − ceil(cashBuffer × strikeNAV)) + Σ floor(value × (1 − haircut))` over non-cash sleeve positions. `capacity = min(capAmount, fundable)`, converted to units by floor division by NAV per unit.
5. **Allocation.** If total requested units ≤ capacity units, every request fills completely. Otherwise the fairness mode applies (below).
6. **Minimum-holding check after pro-ration.** If a pro-rated fill leaves an investor below the minimum, the default policy fills as computed and flags the investor `COMPULSORY_REDEMPTION_CANDIDATE` for priority next period. The alternative policy, `DEFER_TO_FULL_EXIT`, carries the whole request forward instead.
7. **Payouts.** `payout = floor(allocatedUnits × navPerUnit)` per investor; the sum of the sub-cent remainders is booked to the fund rounding account.
8. **Funding.** The waterfall raises exactly the total payout. Cash above the buffer is used first, then each asset class in order: `sellValue = ceil(needed ÷ (1 − haircut))`, `proceeds = floor(sellValue × (1 − haircut))`. Each sale is a `FundingTrade` with a settlement date.
9. **Gate assessment.** After the period settles, compute the liquidity coverage ratio for next period and emit the gate state (below).

**Fairness modes**

- `PRO_RATA_CANCEL` (default). Every request is filled by the same fraction `capacity ÷ demand`, rounded per §4. The unfilled remainder is cancelled; the investor must resubmit. This mirrors tender-style structures and is the simplest to audit.
- `PRO_RATA_CARRY_FORWARD`. The unfilled remainder stays queued. Next period, requests form two tiers: carried-forward first, then new. Capacity fills tier 1 completely before tier 2 receives anything; whichever tier the capacity runs out in is pro-rated. Compulsory-redemption candidates sit at the front of tier 1.

The interview argument: pro-rata cancel is simple but rewards investors who over-request to game the fraction; carry-forward rewards patience but can build a queue that never clears in a prolonged stress. Have a view on which you would recommend and why.

**Gate states**

| State | Condition | Effect |
| --- | --- | --- |
| `OPEN` | Demand ≤ capacity | All requests fill |
| `PRORATED_BY_CAP` | Demand > capacity and capacity = cap | Pro-ration at the cap |
| `LIMITED_BY_LIQUIDITY` | capacity = fundable < cap | Pro-ration below the cap; buffer still respected |
| `WARN` (signal) | Coverage ratio for next period < 1.00 | Recorded on the period result; no effect on this period |
| `GATED_NEXT` (signal) | Coverage ratio for next period < 0.50 | Next period's capacity is limited to the fundable amount and the gate is flagged for board review |

Coverage ratio = next period's fundable amount (post-buffer, post-haircut) ÷ next period's cap amount, both computed on the post-period fund.

**Worked example (this is test T01; Claude Code must reproduce every number)**

Strike NAV $10,000,000.00; units outstanding 1,000,000.000000; NAV per unit $10.000000. Cap 5% → $500,000.00. Buffer 2% → $200,000.00. Sleeve: cash $200,000.00; T-bills $300,000.00 at 0.5% haircut; liquid loans $500,000.00 at 3% haircut.

Fundable = (200,000.00 − 200,000.00) + 298,500.00 + 485,000.00 = $783,500.00. Capacity = min(500,000.00, 783,500.00) = $500,000.00 = 50,000.000000 units. State `PRORATED_BY_CAP`.

Requests: A redeems 40,000 of 100,000 units held; B redeems 30,000 of 60,000; C redeems all 10,001. Demand 80,001 units.

| Investor | Requested units | Exact pro-rata share | Floor (micro) | Remainder | +1 residual | Allocated units | Payout |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A | 40,000.000000 | 24,999.687503906… | 24,999.687503 | .906 | yes | 24,999.687504 | $249,996.87 |
| B | 30,000.000000 | 18,749.765627929… | 18,749.765627 | .930 | yes | 18,749.765628 | $187,497.65 |
| C | 10,001.000000 | 6,250.546868164… | 6,250.546868 | .164 | no | 6,250.546868 | $62,505.46 |
| Total | 80,001.000000 | 50,000.000000 | 49,999.999998 | — | 2 micro-units | 50,000.000000 | $499,999.98 |

Exact value of allocated units is $500,000.00; payouts total $499,999.98; the $0.02 goes to the rounding account. Conservation holds: 499,999.98 + 0.02 = 500,000.00.

Funding $499,999.98: cash above buffer is $0, so sell all T-bills ($300,000.00 → proceeds $298,500.00), then loans for the remaining $201,499.98: sell ceil(201,499.98 ÷ 0.97) = $207,731.94, proceeds floor(207,731.94 × 0.97) = $201,499.98. Realised haircut cost $1,500.00 + $6,231.96 = $7,731.96, borne by remaining investors (the dilution report shows this).

C asked to leave entirely and received 62.5%; C keeps 3,750.453132 units (about $37,504), above the $25,000 minimum, so no flag. Under carry-forward, C's 3,750.453132 units would be first in line next period.

## 6. State machines, event store and idempotency

Every state change is an event appended to one Postgres table; current state is a fold over those events, so replay, recovery and audit all use the same code path.

**Redemption request states**

| From | Event | To | Notes |
| --- | --- | --- | --- |
| — | `RedemptionRequested` | `REQUESTED` | Carries client request id |
| `REQUESTED` | `RequestAccepted` | `ACCEPTED` | Units reserved against the holding |
| `REQUESTED` | `RequestRejected` | `REJECTED` (terminal) | Reason code: `INSUFFICIENT_UNITS`, `MIN_HOLDING`, `UNKNOWN_INVESTOR`, `AFTER_CUTOFF` |
| `ACCEPTED` | `AllocationComputed` | `ALLOCATED` | Allocated units cancelled on the register at the dealing date; the investor becomes a creditor for the payout. Unfilled remainder is `CANCELLED` or `CARRIED_FORWARD` per policy |
| `ACCEPTED` | `AllocationComputed` (zero units) | `UNFILLED` (terminal) | Whole request cancelled or carried forward |
| `ALLOCATED` | `PeriodFunded` | `FUNDED` | Issued only once every funding trade of the period has settled |
| `FUNDED` | `PaymentInstructed` | `PAYMENT_INSTRUCTED` | Instruction id is deterministic (below) |
| `PAYMENT_INSTRUCTED` | `PaymentSettled` | `SETTLED` (terminal) | A second settlement callback for the same id is ignored and logged |
| `PAYMENT_INSTRUCTED` | `PaymentFailed` | `FAILED` | The payout stays a liability; it never flows back into NAV |
| `FAILED` | `PaymentInstructed` (retry) | `PAYMENT_INSTRUCTED` | Same instruction id; retry count + 1 |
| `FAILED` | `PaymentHeld` | `HELD` | After `maxPaymentRetries`; needs manual resolution |

**Other state machines**

- Dealing period: `OPEN → CUT_OFF → PRICED → ALLOCATED → FUNDING → SETTLING → CLOSED`. Only `CLOSED` periods can be replayed or compared counterfactually.
- Subscription: `REQUESTED → ACCEPTED → CASH_RECEIVED → UNITS_ISSUED`; cash not received by the dealing date → `CANCELLED`.
- Funding trade: `PROPOSED → EXECUTED → SETTLED`, or `FAILED` → re-attempted with the same trade id. A period cannot reach `SETTLING` while any trade is unsettled.
- States are Java sealed interfaces; transitions are an exhaustive `switch` so the compiler rejects an unhandled state.

**Event store**

```
events(
  seq            bigserial primary key,
  stream_id      text      not null,   -- e.g. period:2026Q4, request:<id>
  stream_version int       not null,
  event_type     text      not null,
  payload        jsonb     not null,   -- canonical JSON
  policy_version int       not null,
  causation_id   text,                 -- command that caused it
  idempotency_key text     unique,
  recorded_at    timestamptz not null, -- metadata only, never in a digest
  unique (stream_id, stream_version)
)
```

- Append-only is enforced in the database, not the app: a trigger raises on `UPDATE` or `DELETE`, and the application role has no `UPDATE`/`DELETE` grant. This is the honest version of tamper resistance.
- Optimistic concurrency: a command appends at `expected_version + 1`; the unique constraint rejects a concurrent writer, which retries.
- Each command runs in one transaction: append its events and update its projections together, so there are no half-applied steps.
- Projections (`holdings`, `period_results`, `payments`) are disposable; a `rebuild` command recomputes them from events and must match byte for byte.

**Idempotency rules**

- Every external command carries an `Idempotency-Key`. Same key with the same payload returns the original result. Same key with a different payload returns `409 IDEMPOTENCY_CONFLICT`.
- Engine-generated ids are deterministic: `paymentInstructionId = sha256(periodId | requestId | "PAY")`, `fundingTradeId = sha256(periodId | assetClass | "SELL")`. The simulated payment rail and transfer agent deduplicate on these ids.
- `SETTLED` is terminal. No code path transitions out of it.
- `run` on a `CLOSED` period with an unchanged input digest is a no-op returning the stored result. With a changed input digest it is refused with `PERIOD_CLOSED_INPUTS_CHANGED`.

**Restart recovery**

- `run` is a sequence of steps keyed to the period state. On every invocation it reads the current state and resumes from the next step.
- Because each step commits atomically and every downstream id is deterministic, re-executing a step after a crash produces the same events, which the idempotency keys collapse to one.
- A `FaultInjector` bean, active only in the test profile, throws after a named step to prove this (T10).

**External simulators**

The payment rail and the transfer agent are in-process simulators behind interfaces (`PaymentRail`, `TransferAgent`). Tests configure them to succeed, fail N times, delay settlement by N business days, or send duplicate callbacks.

## 7. Audit evidence, replay and reconciliation

An auditor can take any closed period, replay it from its recorded inputs and policy version, and get the identical result digest; Sovereign proves this on every CI run.

**Run record (stored with every closed period)**

- `inputDigest` — sha256 of the canonical JSON of: opening fund state, accepted requests sorted by request id, struck NAV, sleeve positions, policy version contents.
- `resultDigest` — sha256 of the canonical JSON of: capacity, gate state, every allocation, every payout, rounding residual, every funding trade, closing balances.
- `policyVersion`, `engineVersion` (git commit), event sequence range.

The digest exists to prove replay equality, not to defend against tampering. Tampering is handled where it is in a real fund: database permissions, the append-only trigger and an external auditor. Be ready to say exactly this.

**Replay**

- `POST /periods/{id}/replay` rebuilds the period from its events in an isolated, in-memory context and compares both digests to the stored ones. Output: `MATCH`, or the first differing field.
- Replay never writes events or projections.

**Counterfactual policy replay (differentiator)**

- `POST /periods/{id}/replay?policyVersion=7` re-runs the same inputs under a different policy, in the same isolated context.
- Output: per-investor diff (allocated units, payout, remainder disposition), plus period-level diff (capacity, gate state, funding trades, haircut cost, coverage ratio).
- Example use: "Had the cap been 7% instead of 5% in 2026Q4, every fill would have risen from 62.5% to about 87.5%, the fund would have sold $X more loans, and next period's coverage would have fallen from 0.62 to Y." The numbers come from the run, never from estimation.

**Per-investor allocation statement (differentiator)**

`GET /periods/{id}/statements/{investorId}` returns structured data plus a rendered plain-English explanation, for example:

> You requested 10,001.000000 units. Demand this period was 80,001 units against capacity of 50,000 units (5% cap), so every request was filled at 62.4992%. You received 6,250.546868 units at $10.000000, a payment of $62,505.46. Your remaining 3,750.453132 units were cancelled from the request; you may resubmit next period.

The text is produced by a deterministic template from the period result, never by a language model.

**Dilution report (differentiator)**

Per period: total haircut cost of funding, the NAV per unit impact on remaining investors, and cost as a percentage of redemptions paid. In the worked example: $7,731.96 of cost, about 1.55% of the amount redeemed, borne entirely by investors who stayed.

**Anti-dilution levy (differentiator, P2)**

The levy is the policy answer to the report above: `antiDilutionLevy` recharges that cost to the investors who caused it, pro rata to what each was paid, floored with the leftover cents distributed by largest remainder like every other split in §4. It is charged *after* funding, never before — levying first would shrink the cash the waterfall must raise, which would shrink the haircut, which would shrink the levy, and ADR 0005 commits the engine to a single pass with no fixed point. The gross payout stays the value of the units cancelled, so the conservation identities are unchanged; the levy is withheld from the payment instruction and stays in the fund as cash.

On T01 at 100%: A is charged $3,865.93, B $2,899.45, C $966.58, summing to exactly the $7,731.96 realised, and the remaining investors bear nothing. Across a multi-period run the effect compounds — the retained levy leaves more cash in the sleeve, so later periods sell fewer loans and the fund's *cumulative* cost of funding falls, which the simulator shows directly ($350,810.17 levied against $366,015.18 unlevied over `adverse`).

**Reconciliation checks (run automatically at period close; a failure blocks `CLOSED`)**

| Check | Rule | Tolerance |
| --- | --- | --- |
| Unit conservation, fund | opening units + issued − redeemed = closing units | 0 micro-units |
| Unit conservation, investor | per investor: opening + issued − redeemed = closing | 0 |
| Cash conservation | opening sleeve cash + subscriptions + sale proceeds + coupons − payouts settled = closing cash | 0 cents |
| Payout conservation | Σ payouts + rounding residual = exact value of allocated units | 0 cents |
| Capacity | Σ allocated value ≤ capacity | 0 |
| Liability | Σ payouts not yet settled = redemption payable balance | 0 cents |
| Register vs TA | internal register equals the TA position file per investor | Configurable, default 0 |
| Cash ledger vs payment rail | settled payments match rail confirmations by instruction id | 0 cents |
| Projection rebuild | rebuilt projections equal stored projections | Exact |

**Break classification (register vs TA, cash vs rail)**

- `QUANTITY_BREAK` — both sides have the investor, values differ beyond tolerance.
- `MISSING_AT_TA` / `MISSING_INTERNAL` — one side has a record the other lacks.
- `TIMING` — the difference is explained by a payment or trade that is instructed but not yet settled; auto-clears when it settles and ages by business day until then.
- Breaks are stored with first-seen date, age and status (`OPEN`, `CLEARED`), and appear in `GET /reconciliations/{periodId}`.

## 8. Multi-period liquidity simulator

The simulator drives the real engine through six or more consecutive dealing periods per scenario and reports how the sleeve and coverage ratio evolve, plus the first period a gate signal fires.

**Principles**

- It calls the same domain code as live runs, period after period. There is no separate "model" of the fund, so a simulated result is exactly what the engine would do.
- Fully deterministic: scenarios are YAML files with explicit per-period numbers. No random numbers, no seeds, no Monte Carlo.
- Runs in memory; it never writes to the live event store.

**Scenario file (per period unless stated)**

Every field is an integer, for the reason §4 gives: a scale that lives in a field name cannot drift between call sites the way a `%` in a comment can. Shares of NAV are basis points, proportions are parts per thousand, and each name carries its own unit. Per-period fields are lists; a list shorter than `periods` repeats its last value, so a condition held steady for six periods is stated once.

| Field | Meaning |
| --- | --- |
| `periods` | Number of dealing periods (default 6) |
| `fund.investorCount` | Size of the roster (200). Holdings follow a fixed declining profile generated from this count rather than a separate file, so the roster is identical on every run without a second artefact to keep in step |
| `redemptionDemandPctNavBasisPoints` | Gross redemption demand as basis points of NAV |
| `demandConcentrationPermille` | Share of demand coming from the 10 largest holders; demand is split across holders by a fixed rule |
| `subscriptionInflowPctNavBasisPoints` | New money as basis points of NAV |
| `illiquidMarkChangeBasisPoints` | Change in value of the loan book (credit losses or recovery) |
| `couponYieldAnnualBasisPoints` | Interest the loan book pays into sleeve cash, pro-rated per period |
| `principalRepaymentBasisPoints` | Share of the loan book that repays into sleeve cash |
| `haircutMultiplierPermille` | Scales the policy haircuts (stress widens them); 1,000 leaves them as the policy states them |
| `settlementDelayDays` | Business days funding trades take to settle |
| `overRequestFactorPermille` | Multiplies demand to model investors over-requesting under pro-rata |
| `antiDilutionLevyPermille` | Share of the realised haircut cost recharged to redeemers (§2). Zero in every bundled scenario; set it to compare a levied fund against an unlevied one under the same stress |

**Bundled scenarios**

- `baseline.yaml` — demand below the cap, steady inflows and coupons. Expected: `OPEN` every period, coverage stable above 1.0.
- `adverse.yaml` — demand above the cap for several periods, inflows fall away, modest mark-downs. Expected: pro-ration from the first stressed period, coverage drifting below 1.0.
- `severe.yaml` — sustained demand at multiples of the cap, no inflows, wider haircuts, settlement delays. Expected: `LIMITED_BY_LIQUIDITY`, then `GATED_NEXT`.

The expected outcomes above are the hypothesis; the committed golden output is whatever the engine actually produces, reviewed by hand once and then frozen by digest.

**Output**

- Per period: strike NAV, NAV per unit, demand, capacity, fill %, gate state, sleeve by asset class, haircut cost, coupon and repayment inflows, coverage ratio, queue size (carry-forward mode).
- Summary: first period with `WARN`, first with `GATED_NEXT`, cumulative haircut cost, cumulative unmet demand.
- Formats: JSON (canonical, digested), CSV for charts.
- Run the same scenario under two policies to compare (counterfactual, §7): for example, pro-rata cancel against carry-forward in `severe.yaml`.

The interview point this enables: private credit is cash-generative, so coupons and repayments refill the sleeve each period. Whether a fund gates depends on demand outrunning that refill rate, not on a single bad quarter.

## 9. Invariants and adversarial tests

These tests are written first and fail first; the implementation exists to turn them green. Invariants run as jqwik property tests over generated request books; scenarios T01–T16 run as JUnit 5 tests, with Testcontainers Postgres where persistence matters.

**Invariants (property-based, at least 1,000 generated cases each)**

| ID | Invariant |
| --- | --- |
| I1 | Σ allocated value ≤ capacity ≤ cap amount |
| I2 | Every allocation ≤ its requested units; no allocation is negative |
| I3 | Under pro-rata, any two requests' fill fractions differ by less than 1 micro-unit ÷ the smaller request |
| I4 | Σ payouts + rounding residual = exact value of allocated units |
| I5 | Units and cash are conserved across the period (§7 checks) |
| I6 | No holding or sleeve position is ever negative |
| I7 | Funding never draws cash below the buffer; if cash starts below the buffer, funding draws none of it |
| I8 | Same inputs + same policy → same result digest, run twice |
| I9 | Shuffling the order of requests within a tier leaves every allocation unchanged |
| I10 | Under any sequence of replays, retries and restarts, each payment instruction settles at most once |
| I11 | With the anti-dilution levy at any rate: the levy never exceeds the realised haircut cost, no charge exceeds the payment it is withheld from, the charges sum exactly to the levy, what the levy did not recover is what the remaining investors bear, and no allocation changes |

**Adversarial scenarios**

| ID | Scenario | Given | Expected |
| --- | --- | --- | --- |
| T01 | Oversubscribed period | The §5 worked example | Exact allocations, payouts, $0.02 residual, funding trades and haircut cost as tabled in §5 |
| T02 | Undersubscribed period | Demand 30,000 units against capacity 50,000 | Every request fills; gate `OPEN`; no residual micro-units |
| T03 | Duplicate request | Same idempotency key submitted twice; then same key with different units | One request stored; second call returns the original; third returns 409 |
| T04 | Insufficient funding | Sleeve fundable $300,000 against cap $500,000 | Capacity $300,000; gate `LIMITED_BY_LIQUIDITY`; cash ≥ buffer after funding |
| T05 | Settlement delay | A loan sale settles 3 business days after payment date | Requests stay `ALLOCATED`; no payment instructed; period stays `FUNDING`; then pays once on settlement |
| T06 | NAV change | NAV corrected before allocation; then again after | First correction used for all requests; second refused `NAV_LOCKED` |
| T07 | Rounding | Request book engineered to leave residual micro-units and sub-cent payouts | Largest-remainder allocation with investor-id tie-break; residual cents in rounding account; I4 holds |
| T08 | Minimum holding | (a) Partial request that would leave $10,000; (b) pro-ration that leaves an investor at $20,000 | (a) Rejected `MIN_HOLDING`; (b) filled, flagged `COMPULSORY_REDEMPTION_CANDIDATE`, first in tier 1 next period |
| T09 | Failed payment | Rail fails a payment twice, then succeeds; another fails 4 times | First settles once, same instruction id throughout; second moves to `HELD`; payable liability unchanged until settled |
| T10 | Restart recovery | Fault injected after `AllocationComputed`, and separately after `PaymentInstructed` | Re-invoking `run` completes; result digest equals an uninterrupted run; zero duplicate payments |
| T11 | Re-running a closed period | `run` on a `CLOSED` period, unchanged; then with an altered request | No-op with identical result; then refused `PERIOD_CLOSED_INPUTS_CHANGED` |
| T12 | Replay and rebuild | Replay a closed period; drop and rebuild projections | Replay `MATCH`; rebuilt projections equal stored ones |
| T13 | Over-redemption | Two pending requests together exceed the holding | Second rejected `INSUFFICIENT_UNITS` |
| T14 | Late request | Request received one second after cutoff | Assigned to the next period, dealt at that period's NAV |
| T15 | Carry-forward priority | Carry-forward mode; period 1 leaves remainders; period 2 has new requests | Tier 1 (remainders) filled before tier 2 receives anything |
| T16 | Duplicate settlement callback | Rail confirms the same payment twice | Second ignored and logged; one `PaymentSettled` event |

**Golden scenario tests**

The three bundled simulator scenarios have committed golden JSON outputs and digests. CI fails if any digest changes; a deliberate change requires updating the golden file in the same commit, so every behavioural change is visible in review.

**Coverage gates (CI)**

- Domain module: ≥ 90% line coverage (JaCoCo) and ≥ 75% mutation score (PIT).
- Application module: ≥ 75% line coverage.
- ArchUnit rules pass (§10).

## 10. Architecture, stack, API and CI/CD

Sovereign is one Spring Boot service over one Postgres database, with all business logic in a framework-free domain module that Spring merely hosts.

```
                      ┌──────────────────────────────────────────┐
   HTTP ──────────────▶ sovereign-app  (Spring Boot 3, JdbcClient)│
   Idempotency-Key    │                                          │
                      │  api ──▶ command ──┐      query ──┐      │
                      │                    │              │      │
                      │            eventstore + projection │      │
                      │          recon · rail · ta · Flyway │      │
                      └───────┬────────────────────┬───────┴──────┘
                              │ depends on         │ depends on
                      ┌───────▼─────────┐  ┌───────▼──────────────┐
                      │ sovereign-sim   │──▶ sovereign-domain     │
                      │ scenarios, YAML │  │ money · policy       │
                      │ multi-period run│  │ allocation · funding │
                      └─────────────────┘  │ gate · state · digest│
                                           │      (JDK only)      │
                                           └──────────────────────┘
                              ▲                      ▲
                              └── both call the same engine ──┘

                      ┌──────────────────────────────────────────┐
                      │ PostgreSQL 16                            │
                      │  events (append-only: trigger + grants)  │
                      │  projections: holdings, period_results,  │
                      │               payments, reconciliations  │
                      └──────────────────────────────────────────┘
```

Command handlers append events and update projections in one transaction; query services only read. Both the live API and the simulator call the same domain code.

**Maven modules**

| Module | Contains | May depend on |
| --- | --- | --- |
| `sovereign-domain` | Value objects, policy, allocation, capacity, waterfall, gate assessment, state machines, invariants, digest computation | JDK only |
| `sovereign-sim` | Scenario loader and multi-period runner | `sovereign-domain`, Jackson YAML |
| `sovereign-app` | REST controllers, command handlers, event store, projections, reconciliation, simulators for rail and TA, Flyway migrations | `sovereign-domain`, `sovereign-sim`, Spring Boot |

**ArchUnit rules**

- No class in `sovereign-domain` imports `org.springframework..`, `java.sql..`, `jakarta..` or `com.fasterxml..`.
- Controllers call only command handlers and query services, never repositories.
- Only the event store package issues SQL against `events`.
- No `double` or `float` fields anywhere in the domain.

**Stack**

| Layer | Choice | Why |
| --- | --- | --- |
| Language | Java 21 | Records for value objects, sealed interfaces and exhaustive `switch` for state machines |
| Framework | Spring Boot 3.3+ (Web, Validation, Actuator) | Named in the JD; hosts the domain without leaking into it |
| Persistence | PostgreSQL 16 + Spring `JdbcClient` | Explicit SQL over an append-only table; avoids JPA lazy-loading and dirty-checking surprises |
| Migrations | Flyway | Schema, append-only trigger and grants are versioned code |
| Build | Maven, multi-module | Standard in enterprise finance; module boundaries enforced at compile time |
| Tests | JUnit 5, AssertJ, jqwik, Testcontainers, ArchUnit, JaCoCo, PIT | Example, property, integration, architecture, coverage and mutation testing |
| API docs | springdoc-openapi | Generated OpenAPI spec and Swagger UI |
| Packaging | Docker multi-stage build, docker-compose for local Postgres | Same image locally, in CI and in the cloud |
| CI/CD | GitHub Actions → GitHub Container Registry → Google Cloud Run (P1) | Every push tested; every main build deployable |
| Observability | Structured JSON logs with `periodId`, `requestId`, `causationId`; Actuator health | Each decision traceable from a log line to its event |

**REST API (all write calls take an `Idempotency-Key` header)**

| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/policies` | Publish a new immutable policy version |
| GET | `/policies/{version}` | Read a policy version |
| POST | `/funds/{fundId}/periods` | Open a dealing period with dates and policy version |
| POST | `/periods/{periodId}/requests` | Submit a subscription or redemption |
| POST | `/periods/{periodId}/cutoff` | Close the request window |
| POST | `/periods/{periodId}/nav` | Strike or correct NAV per unit |
| POST | `/periods/{periodId}/run` | Run or resume the period (idempotent) |
| POST | `/rail/callbacks` | Simulated payment rail settlement or failure |
| POST | `/ta/position-files` | Upload a simulated TA position file |
| GET | `/periods/{periodId}/result` | Capacity, gate, allocations, funding, digests |
| GET | `/periods/{periodId}/statements/{investorId}` | Per-investor allocation statement |
| GET | `/periods/{periodId}/dilution` | Dilution report |
| POST | `/periods/{periodId}/replay` | Replay; with `?policyVersion=` a counterfactual diff |
| GET | `/reconciliations/{periodId}` | Check results and breaks |
| POST | `/simulations` | Run a scenario, optionally under two policies |

Errors use RFC 9457 problem details with stable codes (`MIN_HOLDING`, `NAV_LOCKED`, `IDEMPOTENCY_CONFLICT`, `PERIOD_CLOSED_INPUTS_CHANGED`, …).

**CI/CD pipeline (GitHub Actions)**

1. On every push and pull request: compile, unit and property tests, ArchUnit, Testcontainers integration tests.
2. JaCoCo and PIT thresholds enforced (§9); reports uploaded as artefacts.
3. Golden scenario digests compared with committed files.
4. Docker image built and smoke-tested against a throwaway Postgres container (`/actuator/health` plus the T01 flow).
5. On `main` only: image pushed to GHCR tagged with the commit SHA.
6. P1: deploy that image to Cloud Run; Flyway migrates on startup; post-deploy smoke test; failure rolls back to the previous revision.

The README shows build, coverage and mutation badges, a one-command local start (`docker compose up`), and the T01 walkthrough as curl calls.

**Repository layout**

```
Sovereign--Redemption-Gating-Engine/
  sovereign-domain/   src/main/java/.../domain/{money,policy,allocation,funding,gate,state,digest}
  sovereign-sim/      src/main/java/.../sim   scenarios/{baseline,adverse,severe}.yaml
  sovereign-app/      src/main/java/.../app/{api,command,query,eventstore,projection,recon,rail,ta}
                   src/main/resources/db/migration/V1__events.sql ...
  sovereign-console/  src/{api.ts,format.ts,App.tsx,components/}   (P2, served at /console)
  golden/          {baseline,adverse,severe}.{json,csv,digest}
  docs/adr/        0001-event-sourced-core.md ...
  scripts/         smoke-test.sh  check_badges.py
  .github/workflows/ci.yml
  docker-compose.yml  Dockerfile  README.md
```

## 11. Decisions, exclusions and build order

Each decision below is written up as a short ADR in `docs/adr/`; together they are the answer to "why did you build it this way?".

**Design decisions**

| ADR | Decision | Rejected alternative and why |
| --- | --- | --- |
| 0001 | Event-sourced core: one append-only table and a fold | CQRS with a message bus: adds moving parts with no benefit at one service |
| 0002 | Integer minor units in typed value objects | `BigDecimal` everywhere: correct but lets scale drift silently between call sites |
| 0003 | `JdbcClient` with explicit SQL | JPA: lazy loading and dirty checking fight an append-only model |
| 0004 | Framework-free domain module | Spring beans in the domain: logic becomes untestable without a container |
| 0005 | Capacity computed before allocation | Allocate, then trim to funding: needs iteration and is harder to prove |
| 0006 | Pro-rata cancel as default, carry-forward as policy | One hard-coded mode: hides the real fairness trade-off |
| 0007 | Minimum holding: reject at intake, flag after pro-ration | Force full exit: breaks the cap; reject after pro-ration: punishes the investor for others' demand |
| 0008 | Digest for replay equality; tamper resistance via DB grants and trigger | Hash-chained log: unclear who it defends against inside one fund |
| 0009 | Simulator drives the real engine | Separate spreadsheet-style model: two sources of truth |
| 0010 | Simulated payment rail and TA behind interfaces | Real integrations: out of reach, and simulators allow fault injection |

**Deliberately excluded**

- Kafka and an outbox relay. Designable later: `PaymentInstructed` events are already the outbox. Building it now would cost days for no change in correctness.
- Microservices. One bounded context; splitting it would add network failure modes to a problem about consistency.
- Subscriptions netted against redemptions. Real funds differ on this; gross treatment is simpler to audit. A policy flag is a natural extension.
- Fees, tax, multiple currencies and share classes, authentication, KYC.
- Stochastic simulation. Deterministic scenarios are reviewable line by line; randomness would undermine the core claim.

**Build milestones for Claude Code (in order)**

1. **M0 — Skeleton and CI green.** Three modules, Docker compose, Flyway V1, GitHub Actions running an empty test suite, ArchUnit rules in place.
2. **M1 — Money and allocation.** Value objects, rounding, pro-rata with largest remainder. Tests T01 (allocation part), T02, T07, invariants I2–I4, I8, I9.
3. **M2 — Capacity, waterfall and gate.** Tests T01 (funding part), T04, invariants I1, I6, I7.
4. **M3 — State machines, event store, idempotency.** Append-only trigger, intake validation, payment and trade lifecycles. Tests T03, T05, T06, T08, T09, T13, T14, T16.
5. **M4 — Orchestration, recovery and reconciliation.** `run` with resume, digests, close-time checks, TA and rail reconciliation with breaks. Tests T10, T11, invariant I5, I10.
6. **M5 — Replay, counterfactual, statements, dilution.** Tests T12 plus counterfactual diff tests.
7. **M6 — Simulator.** Scenario loader, three scenarios, golden outputs, carry-forward mode end to end (T15).
8. **M7 — Delivery.** Coverage and mutation gates, image to GHCR, Cloud Run deploy, README with curl walkthrough, ADRs.

**Cut line.** If time runs short, stop after M5: the engine is complete, correct and replayable, and the simulator is the only loss. M7's README and CI badges are never cut; they are what an interviewer sees first.

**Before the interview, you should be able to do without notes**

- [ ] Recompute the T01 table by hand, including the two residual micro-units and the $0.02.
- [ ] Explain why redemptions are requested in units and dealt at a forward NAV.
- [ ] Walk the redemption state machine and say where units are cancelled and why the payout becomes a liability.
- [ ] Explain how a crash after `PaymentInstructed` cannot cause a double payment.
- [ ] Argue pro-rata cancel against carry-forward, and say which you would pick.
- [ ] Explain dependency injection and transaction boundaries in `sovereign-app`, and why the domain module has no Spring in it.
