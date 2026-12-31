# Sovereign — Redemption Gating Engine

[![ci](https://github.com/dharmi10/Sovereign--Redemption-Gating-Engine/actions/workflows/ci.yml/badge.svg)](https://github.com/dharmi10/Sovereign--Redemption-Gating-Engine/actions/workflows/ci.yml)
![java](https://img.shields.io/badge/Java-21-007396)
![spring boot](https://img.shields.io/badge/Spring%20Boot-3.3-6DB33F)
![postgres](https://img.shields.io/badge/PostgreSQL-16-336791)
![domain line coverage](https://img.shields.io/badge/domain%20line%20coverage-95.0%25-brightgreen)
![mutation score](https://img.shields.io/badge/domain%20mutation%20score-87%25-brightgreen)
![app line coverage](https://img.shields.io/badge/app%20line%20coverage-91.5%25-brightgreen)
![tests](https://img.shields.io/badge/tests-251-brightgreen)

Sovereign decides, each dealing period, **how much of a semi-liquid private credit fund each
investor can redeem**, how the fund raises the cash, and whether it can survive the next period
without gating. The same inputs and policy version always produce the same result, down to the
last cent.

The problem it sits on is live. Large alternative managers are pushing private credit into the
private wealth channel through evergreen, semi-liquid vehicles: funds that hold mostly illiquid
loans but promise investors periodic liquidity, usually capped at a small percentage of NAV per
period. Whether that promise holds under stress is an open question across the industry. Sovereign
is the operations engine that has to answer it every quarter, with arithmetic rather than opinion.

The fund modelled is fictional — *Northbank Private Credit Fund I*, one currency, one share class,
roughly 85% of NAV in a loan book and 15% in a liquid sleeve, quarterly dealing, a 5% redemption
cap.

---

## The one number that matters

A period where investors ask for more than the cap allows:

| Investor | Requested | Exact pro-rata share | Allocated | Payout |
| --- | --- | --- | --- | --- |
| A | 40,000.000000 | 24,999.687503906… | 24,999.**687504** | $249,996.87 |
| B | 30,000.000000 | 18,749.765627929… | 18,749.**765628** | $187,497.65 |
| C | 10,001.000000 | 6,250.546868164… | 6,250.**546868** | $62,505.46 |
| **Total** | **80,001.000000** | **50,000.000000** | **50,000.000000** | **$499,999.98** |

Demand was 80,001 units against 50,000 units of capacity, so every request filled at **62.4992%**.

Three things in that table are the whole point of this codebase:

1. **A and B each gained one micro-unit.** Flooring every share leaves 49,999.999998 units
   allocated out of a capacity of 50,000. The two leftover micro-units go one each to the largest
   discarded fractions — A's `.906` and B's `.930` — with ties broken by investor id. Nothing is
   handed out arbitrarily and nothing is lost.
2. **The payouts total $499,999.98, not $500,000.00.** Flooring each payout to the cent discards
   sub-cent amounts. They sum to exactly **$0.02**, which is booked to the fund's rounding account.
   `499,999.98 + 0.02 = 500,000.00` holds exactly, and is checked as an invariant on every run.
3. **Funding that $499,999.98 cost $7,731.96 in haircuts** — and not one cent of it was paid by the
   investors who redeemed. They were paid at the NAV struck before the sale. It was paid by the
   investors who *stayed*, as a permanent $0.008138 reduction in NAV per unit. Sovereign reports
   this explicitly, because it is the fairness problem of semi-liquid funds and it is usually left
   unstated.

Every figure above is asserted in [`T01WorkedExampleTest`](sovereign-domain/src/test/java/io/sovereign/domain/T01WorkedExampleTest.java)
and re-asserted over HTTP by [`scripts/smoke-test.sh`](scripts/smoke-test.sh), which CI runs
against the built image.

### And the policy that fixes point 3

`antiDilutionLevy` recharges that cost to the investors who caused it. Set it to 100% and the same
period becomes:

| Investor | Payout | Levy | Paid |
| --- | --- | --- | --- |
| A | $249,996.87 | $3,865.93 | $246,130.94 |
| B | $187,497.65 | $2,899.45 | $184,598.20 |
| C | $62,505.46 | $966.58 | $61,538.88 |
| **Total** | **$499,999.98** | **$7,731.96** | **$492,268.02** |

The charges sum to exactly the $7,731.96 realised — pro rata to each payout, floored, leftover
cents by largest remainder with an investor-id tie-break, the same rule as the allocation itself.
The remaining investors now bear nothing, and NAV per unit is unaffected.

Two details are the interesting part:

- **The levy is charged after funding, never before.** Levying first would cut the cash the
  waterfall has to raise, which would cut the haircut, which would cut the levy — a fixed point.
  [ADR 0005](docs/adr/0005-capacity-before-allocation.md) commits this engine to a single pass, so
  the fund raises the gross payout and the levy is withheld from the payment, staying in the sleeve
  as cash. The gross payout remains the value of the units cancelled, which is why every
  conservation identity above is untouched.
- **It compounds.** Over the six quarters of `adverse`, the levied fund keeps that cash, enters
  each later period better funded, sells fewer loans, and so pays *less* haircut in total:
  **$350,810.17 against $366,015.18**. The simulator shows this because it drives the real engine
  period after period — it is not an effect you would get from reasoning about one quarter.

Off by default, because which way a real fund should go is a board decision and not the engine's.

---

## Run it

```bash
docker compose up --build        # Postgres + Flyway migrations + the service on :8080
./scripts/smoke-test.sh          # the walkthrough above, as curl calls, with every figure checked
```

Then:

- `http://localhost:8080/console` — the read-only console
- `http://localhost:8080/docs` — Swagger UI
- `http://localhost:8080/openapi` — the generated OpenAPI document
- `http://localhost:8080/actuator/health` — health and readiness probes

### Build and test from source

Needs JDK 21 and Maven.

```bash
mvn -pl sovereign-domain test     # 180 tests, no database, no Spring, ~6 seconds
mvn verify                        # everything, including coverage and architecture gates
```

The full suite needs a Postgres. Either let Testcontainers start one, or point the suite at the
compose database, which is faster and does not depend on your Docker Desktop build:

```bash
docker compose up -d db
SOVEREIGN_TEST_DB_URL=jdbc:postgresql://localhost:55432/sovereign_test mvn verify
```

**Note the `_test` suffix.** The suite truncates every table before each test — it has to — so it
gets its own database on that server, created by [`scripts/init-test-db.sql`](scripts/init-test-db.sql)
when the volume is first made. Point it at plain `/sovereign` instead and it will cheerfully wipe
whatever the running service has in it, and you will find out much later, as a 404 on a period
that definitely existed. If your volume predates this, `docker compose down -v` once to recreate it.

Mutation testing, and regenerating the simulator's golden files after reviewing a diff by hand:

```bash
mvn -pl sovereign-domain test-compile org.pitest:pitest-maven:mutationCoverage
mvn -pl sovereign-sim test -Dsovereign.golden.write=true
```

### The console

The image serves a read-only React console at `/console`. To work on it, run it against a local
service instead:

```bash
cd sovereign-console && npm install && npm run dev    # :5173, API proxied to :8080
```

It shows the period result, the per-investor statements, the reconciliation and the simulator's
trajectory — and nothing else, because there is no control in it that opens a period, strikes a
NAV or moves money. The one write it makes is running a simulation, which happens in memory and
never reaches the event store.

Two details carried over from the engine's own rules. The browser does **no money arithmetic**:
the API sends `{ "cents": 24999687, "formatted": "249996.87" }` and the console renders the string,
so no float ever touches a figure a client might read. And the coverage ratio gets its **own
chart** rather than a second y-axis beside demand and capacity — a dual axis would have invited a
reader to see a crossing that only the scales created. More in
[`sovereign-console/README.md`](sovereign-console/README.md).

---

## How a period works

Capacity is computed **before** allocation, so the engine runs in a single deterministic pass. It
never allocates and then discovers it cannot fund what it allocated.

Capacity is fixed at step 4, before a single unit is allocated. Everything after it is a
consequence of a number already decided, which is why there is no loop anywhere in the sequence
below.

1. **Intake.** Validation in order: investor exists; units ≤ holding minus units already reserved
   by other pending requests; a partial redemption leaving less than the $25,000 minimum is
   refused with `MIN_HOLDING`; a full exit is always allowed. Accepted units are reserved
   immediately.
2. **Cutoff.** Requests arriving after it roll to the next period and deal at *that* period's NAV.
   Forward pricing: nobody chooses which NAV they deal at.
3. **NAV strike.** A correction is accepted before allocation and refused `NAV_LOCKED` after.
4. **Capacity.** `capAmount = floor(5% × NAV)`. `fundable = (cash − ceil(2% × NAV)) + Σ floor(value × (1 − haircut))`.
   `capacity = min(capAmount, fundable)`.
5. **Allocation.** Pro-rata with largest remainder, tie-broken by investor id.
6. **Minimum holding after pro-ration.** A fill that leaves an investor below the minimum is
   flagged for priority compulsory redemption — or, under the alternative policy, carried forward
   whole so they exit in one piece later.
7. **Payouts.** `floor(units × navPerUnit)`, with the sub-cent residual booked to the fund.
8. **Funding.** The waterfall sells cash, then T-bills, then liquid loans. Sale sizing ceilings and
   proceeds floor, so a sale always covers the need and the fund never books a cent it could not
   realise.
9. **Gate assessment.** The coverage ratio for next period: `fundable ÷ cap` on the post-period
   fund. Below 1.00 warns; below 0.50 gates next period for board review.

### Gate states

| State | When | Effect |
| --- | --- | --- |
| `OPEN` | Demand ≤ capacity | Everything fills |
| `PRORATED_BY_CAP` | Capacity = the cap | The fund *chose* to limit redemptions |
| `LIMITED_BY_LIQUIDITY` | Capacity = fundable < cap | The fund *cannot reach* its own cap |

That distinction is the one a board cares about, and the engine reports which of the two bound it
rather than leaving it to be inferred.

---

## What makes the numbers trustworthy

**Integer money, everywhere.** No `double`, no `float`, no `BigDecimal` with drifting scale. Money
is `long` cents, units are `long` micro-units, NAV per unit is micro-dollars, rates are
fixed-point. Addition uses `Math.addExact`; products and quotients go through `BigInteger`
intermediates and return to `long` only after a *named, directional* rounding call. An ArchUnit
rule fails the build if a `double` field appears anywhere in the domain.

**Eleven invariants, as property tests.** jqwik generates 1,000 random request books per invariant
and shrinks any failure to the smallest book that still breaks it — conservation of units and
cash, capacity never exceeded, fairness within one micro-unit per request, the buffer never
drawn on, allocation invariant to request order, identical digests across runs, and the
anti-dilution levy never recovering more than the cost it exists to recover.

> On fairness: the PRD states the bound as one micro-unit over the *smaller* request. The provable
> bound is one micro-unit *per* request, so `|f_i − f_j| < 1/r_i + 1/r_j` — each request can lose
> one micro-unit to the floor or gain one from the largest-remainder pass, and the two errors can
> point opposite ways. The test asserts the provable bound and
> [says so](sovereign-domain/src/test/java/io/sovereign/domain/InvariantProperties.java).

**Determinism as a regression test, not a claim.** The engine reads no clock and no random source:
business dates are inputs. Collections in results are sorted by a stated key, never by hash order.
Every period's canonical JSON is hashed, every simulator scenario has a committed golden digest,
and CI fails if one changes — so a behavioural change has to be accepted deliberately, in the same
commit, where a reviewer sees it in numbers.

**87% mutation score on the domain.** Line coverage proves the tests ran the code. A mutation score
proves they would have noticed if the code were wrong.

**Replay, and counterfactual replay.** Any closed period can be re-run from its recorded inputs and
must produce both the same digests. Re-run it under a *different* policy version and you get a
per-investor diff — which answers the question a board actually asks:

> Had the cap been 7% instead of 5% in 2026Q4, every fill would have risen from 62.4992% to
> 87.4989%, the fund would have sold $200,000 more of loans, paid more in haircuts, and gone into
> the next quarter with less coverage.

Those numbers come from running the engine, never from an estimate. `POST /periods/2026Q4/replay?policyVersion=7`.

---

## Why a crash cannot pay twice

This is the claim the architecture exists to support, so it is worth stating precisely.

A redemption request moves through one state machine, and the money only leaves at the very end of
it. `SETTLED` is terminal: the transition table accepts nothing out of it.

```mermaid
stateDiagram-v2
    [*] --> REQUESTED
    REQUESTED --> ACCEPTED : units reserved
    REQUESTED --> REJECTED : INSUFFICIENT_UNITS, MIN_HOLDING, UNKNOWN_INVESTOR, AFTER_CUTOFF
    ACCEPTED --> ALLOCATED : AllocationComputed
    ACCEPTED --> UNFILLED : zero units, cancelled or carried forward
    ALLOCATED --> FUNDED : every funding trade settled
    FUNDED --> PAYMENT_INSTRUCTED : deterministic instruction id
    PAYMENT_INSTRUCTED --> SETTLED : rail confirms
    PAYMENT_INSTRUCTED --> FAILED : rail rejects
    FAILED --> PAYMENT_INSTRUCTED : retry, same id
    FAILED --> HELD : after maxPaymentRetries
    REJECTED --> [*]
    UNFILLED --> [*]
    SETTLED --> [*]
    HELD --> [*]
```

Units are cancelled from the register at `ALLOCATED` and the investor becomes a creditor from that
moment; a payment that later fails leaves the liability standing rather than flowing back into NAV.

`run` holds no progress in memory. On every invocation it reads the period's state from the
projection and executes the one step that state calls for. Each step commits atomically. Every id a
step generates is a deterministic hash — `paymentInstructionId = sha256(periodId | requestId | "PAY")` —
so a step re-executed after a crash produces **byte-identical events**, which the event store's
idempotency keys collapse onto the rows already there.

So:

- Crash between instructing a payment and recording it → the retry computes the same instruction id,
  the insert collides, and the payment rail (which deduplicates on that id, as a real rail does on
  an end-to-end reference) answers `DUPLICATE`.
- The rail confirms the same payment twice → the conditional update matches no row, the state
  machine reports the event as already applied, and no second `PaymentSettled` is appended.
- `SETTLED` is terminal. The transition table accepts nothing out of it, so a rail that contradicts
  itself produces a reconciliation break rather than a state change.
- Re-run a closed period with unchanged inputs → a no-op returning the stored result. With changed
  inputs → refused `PERIOD_CLOSED_INPUTS_CHANGED`, because silently re-deciding a closed period is
  how a fund pays an investor twice.

The first of those is the one worth drawing, because it is the case that actually pays an investor
twice in a system that gets it wrong:

```mermaid
sequenceDiagram
    participant R as run
    participant S as event store
    participant P as payment rail

    R->>S: append PaymentInstructed, id = sha256(periodId, requestId, "PAY")
    R->>P: submit(id, investor, amount)
    P-->>R: ACCEPTED
    Note over R: crash, before the ack is recorded

    Note over R: restarted, reads state from the projection
    R->>S: append PaymentInstructed, same id
    S-->>R: idempotency key collides, nothing appended
    R->>P: submit(id, investor, amount)
    P-->>R: DUPLICATE, already seen that id
    Note over R,P: one instruction, one payment
```

Nothing in that picture depends on the crash happening at a convenient moment. The id is a hash of
inputs that do not change across a restart, so the retry is not *similar* to the original — it is
byte-identical, and both the store and the rail recognise it as such.

A `FaultInjector`, active only in the test profile, throws after a named step so this is *proved*
rather than asserted — see
[`PaymentAndRecoveryTest`](sovereign-app/src/test/java/io/sovereign/app/PaymentAndRecoveryTest.java).

**Tamper resistance** is where it is in a real fund, and it is enforced in two layers that fail
differently on purpose. The application role holds no `UPDATE`/`DELETE` grant on `events` or
`policies` ([`V5`](sovereign-app/src/main/resources/db/migration/V5__append_only_grants.sql)), so
those statements are refused before any application or trigger code runs — the control an auditor
can read straight off `information_schema.role_table_grants`. Behind it, the append-only trigger on
`events` ([`V1`](sovereign-app/src/main/resources/db/migration/V1__events.sql)) and the immutability
trigger on `policies` ([`V2`](sovereign-app/src/main/resources/db/migration/V2__projections.sql))
refuse the write even from a role that does hold the grant; `eventsAreAppendOnly` grants each
privilege back specifically to prove that second layer, because a test that only asserts the trigger
passes just as happily with no grants configured at all. Beyond both, an external auditor holds a
copy. The digests prove *replay equality*; they are not a defence against a determined insider, and
a hash-chained log would look impressive while protecting against nobody in particular.

---

## Reconciliation

Run automatically at period close. A failure blocks `CLOSED` — a fund that cannot prove its units
and cash balance has no business declaring a period final. Tolerance is zero.

| Check | Rule |
| --- | --- |
| Unit conservation, fund and per investor | opening + issued − redeemed = closing |
| Cash conservation | opening cash + subscriptions + proceeds − payouts **net of levy** = closing cash |
| Payout conservation | Σ payouts + residual + dust = exact value of allocated units |
| Capacity | Σ allocated value ≤ capacity |
| Buffer | cash closes at or above the buffer |
| Liability | Σ unsettled payouts = redemption payable |
| Register vs transfer agent | internal register = the TA position file, per investor |
| Cash ledger vs payment rail | settled payments match rail confirmations by instruction id |
| Projection rebuild | rebuilt projections equal stored ones, exactly |

Differences are **classified**, not merely counted: `QUANTITY_BREAK`, `MISSING_AT_TA`,
`MISSING_INTERNAL`, or `TIMING` — the last being a difference fully explained by something
instructed but not yet settled, which ages by business day and clears itself. Break ids are
deterministic, so an unresolved break keeps its identity and its first-seen date across runs
instead of looking new every morning.

The checks and breaks are written in their **own transaction**, deliberately. A failing check makes
the caller abandon the close, rolling its transaction back — and evidence that rolled back with the
failure it explains would leave an operator with a refused close and no idea why.

---

## The liquidity simulator

Drives the **real engine** through six or more consecutive periods. There is no second model of the
fund, so what the simulator reports is exactly what the engine would do. Scenarios are YAML with
explicit per-period integers — no random numbers, no seeds, no Monte Carlo, because a scenario you
can read line by line is one you can defend.

What it adds is the bit *between* periods: coupons and principal repayments arriving in the sleeve,
marks moving, new money coming in, the carry-forward queue rolling over.

| Scenario | Demand vs 5% cap | Result |
| --- | --- | --- |
| `baseline` | 2.8–3.2% | `OPEN` every period; coverage **rises** 2.59 → 5.23 |
| `adverse` | 7–12%, inflows stop | `PRORATED_BY_CAP` throughout; coverage drifts 2.02 → **0.57**, `WARN` from period 4 |
| `severe` | 15–25%, haircuts double, 3-day settlement | `PRORATED_BY_CAP` → `WARN` → `GATED_NEXT` → `LIMITED_BY_LIQUIDITY`; coverage collapses to **0.013**; the queue builds to 1.78m units and never clears |

The baseline result is the interview point worth making: **private credit is cash-generative.**
Coupons and repayments refill the sleeve every period, and in the baseline they refill it *faster
than redemptions drain it* — coverage improves over six quarters of continuous 3% redemptions.
Whether a fund gates depends on demand outrunning that refill rate, not on one bad quarter.

The `severe` queue is the other half of the argument. Under `PRO_RATA_CARRY_FORWARD` the unfilled
remainders accumulate monotonically and never clear, which is the cost of rewarding patience. Under
`PRO_RATA_CANCEL` nothing queues, but investors learn to over-request to inflate their share of the
fraction — which `severe` models with `overRequestFactorPermille`. Run the same scenario under both
and compare:

```bash
curl -X POST 'localhost:8080/simulations/severe?policyVersion=1&comparePolicyVersion=2'
```

Worth having a view on. Mine: **carry-forward**, with a published maximum queue age that forces the
board to choose between suspending dealing and selling loans — because pro-rata cancel's incentive
to over-request corrupts the one signal the manager needs, which is honest demand.

---

## Architecture

```mermaid
flowchart TB
    CONSOLE["sovereign-console · read-only React, served at /console"]

    subgraph APP ["sovereign-app · Spring Boot 3.3"]
        API["api"]
        CMD["command"]
        QRY["query"]
        STORE["eventstore · projection"]
        EXT["recon · rail · ta"]
    end

    SIM["sovereign-sim · in memory, writes nothing"]
    DOMAIN["sovereign-domain · JDK only, all the arithmetic"]
    DB[("PostgreSQL 16 · append-only events, disposable projections")]

    CONSOLE -->|HTTP| API
    API --> CMD
    API --> QRY
    API --> SIM
    CMD --> STORE
    CMD --> EXT
    QRY --> STORE
    CMD --> DOMAIN
    QRY --> DOMAIN
    SIM --> DOMAIN
    STORE --> DB
    EXT --> DB
```

| Module | Contains | May depend on |
| --- | --- | --- |
| `sovereign-domain` | Value objects, policy, allocation, capacity, waterfall, gate, state machines, digests | **JDK only** |
| `sovereign-sim` | Scenario loader and multi-period runner | `sovereign-domain`, Jackson YAML |
| `sovereign-app` | REST, command handlers, event store, projections, reconciliation, simulators, Flyway | `sovereign-domain`, `sovereign-sim`, Spring Boot |

The dependency arrows point inward. Spring *hosts* the domain; it does not appear in it. That is
what lets the entire engine — 180 tests including 10,000 generated property cases — run in about
twenty seconds with no container anywhere.

**Eight ArchUnit rules** keep it true, because a comment saying so would rot within a sprint:

- the domain imports no `org.springframework`, `java.sql`, `jakarta`, `com.fasterxml`, `org.slf4j`
- no `double`, `float`, `Double` or `Float` field anywhere in the domain
- the domain reads no clock and no random source
- dependencies point inward: the domain names neither `app` nor `sim`
- no controller holds a repository or the event store
- SQL lives only in the repository packages
- the simulator never reaches the live event store

### Stack

| Layer | Choice | Why |
| --- | --- | --- |
| Language | Java 21 | Records for value objects; sealed interfaces and exhaustive `switch` for state machines |
| Framework | Spring Boot 3.3 | Hosts the domain without leaking into it |
| Persistence | PostgreSQL 16 + `JdbcClient` | Explicit SQL over an append-only table; no JPA lazy-loading or dirty-checking surprises |
| Migrations | Flyway | Schema, triggers and grants are versioned code |
| Tests | JUnit 5, AssertJ, jqwik, Testcontainers, ArchUnit, JaCoCo, PIT | Example, property, integration, architecture, coverage, mutation |
| Packaging | Multi-stage Docker, compose | Same image locally, in CI and in the cloud |
| CI/CD | GitHub Actions → GHCR | Every push tested; every `main` build deployable |

---

## API

All write calls take an `Idempotency-Key` header. Same key, same body → the original result. Same
key, **different** body → `409 IDEMPOTENCY_CONFLICT`, because silently returning someone else's
answer is a far worse failure than a 409.

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/policies` | Publish an immutable policy version |
| `GET` | `/policies/{version}` | Read one |
| `POST` | `/funds` | Register a fund |
| `POST` | `/funds/{fundId}/periods` | Open a dealing period |
| `POST` | `/periods/{id}/requests` | Submit a redemption or subscription |
| `POST` | `/periods/{id}/cutoff` | Close the request window |
| `POST` | `/periods/{id}/nav` | Strike or correct the NAV |
| `POST` | `/periods/{id}/run` | Run or resume the period (resumable, `?asOf=` for settlement) |
| `GET` | `/periods/{id}/result` | Capacity, gate, allocations, funding, digests |
| `GET` | `/periods/{id}/statements/{investorId}` | Per-investor allocation statement |
| `GET` | `/periods/{id}/dilution` | Dilution report |
| `POST` | `/periods/{id}/replay` | Replay; `?policyVersion=` for a counterfactual diff |
| `GET` | `/reconciliations/{id}` | Check results and breaks |
| `POST` | `/rail/callbacks` | Simulated payment rail settlement or failure |
| `POST` | `/ta/position-files` | Upload a simulated TA position file |
| `POST` | `/simulations/{scenario}` | Run a scenario, optionally under two policies |

Errors are RFC 9457 problem documents with a stable `code`. Clients branch on `code`, never on the
status or the prose, so the codes are an enum with exactly one definition.

**Every money and unit value crosses the wire as an integer in minor units**, with a formatted
string alongside for humans:

```json
{ "payout": { "cents": 24999687, "formatted": "249996.87" } }
```

`24999687` survives any JSON parser. `249996.87` is a trap, and one financial services falls into
regularly.

### The per-investor statement

The wealth-channel artefact. An advisor has to explain to a client why they got 62% of what they
asked for, and "the fund was oversubscribed" is not an answer a client accepts:

> You requested 10001.000000 units. Demand this period was 80001.000000 units against capacity of
> 50000.000000 units (5% cap), so every request was filled at 62.4992%. You received 6250.546868
> units at $10.000000, a payment of $62505.46. Your remaining 3750.453132 units were cancelled from
> the request; you may resubmit next period. Your holding after this period is 3750.453132 units,
> valued at $37504.53 at the same net asset value per unit.

Produced by a deterministic template from the period result. **Never by a language model** — so the
same period always yields the same words, and every number in the sentence traces to an integer an
auditor can check.

---

## Decisions

Written up in [`docs/adr/`](docs/adr/). The short version:

| ADR | Decision | Rejected, and why |
| --- | --- | --- |
| [0001](docs/adr/0001-event-sourced-core.md) | Event-sourced core: one append-only table and a fold | CQRS with a message bus — moving parts, no benefit at one service |
| [0002](docs/adr/0002-integer-money.md) | Integer minor units in typed value objects | `BigDecimal` everywhere — correct, but lets scale drift silently between call sites |
| [0003](docs/adr/0003-jdbcclient-over-jpa.md) | `JdbcClient` with explicit SQL | JPA — lazy loading and dirty checking fight an append-only model |
| [0004](docs/adr/0004-framework-free-domain.md) | Framework-free domain module | Spring beans in the domain — logic becomes untestable without a container |
| [0005](docs/adr/0005-capacity-before-allocation.md) | Capacity computed before allocation | Allocate then trim — needs iteration, harder to prove |
| [0006](docs/adr/0006-fairness-modes.md) | Pro-rata cancel as default, carry-forward as policy | One hard-coded mode — hides the real fairness trade-off |
| [0007](docs/adr/0007-minimum-holding.md) | Reject at intake, flag after pro-ration | Force full exit breaks the cap; reject after pro-ration punishes the investor for others' demand |
| [0008](docs/adr/0008-digests-not-hash-chains.md) | Digests for replay equality; tamper resistance via DB grants | Hash-chained log — unclear who it defends against inside one fund |
| [0009](docs/adr/0009-simulator-drives-the-engine.md) | The simulator drives the real engine | A spreadsheet-style model — two sources of truth |
| [0010](docs/adr/0010-simulated-rail-and-ta.md) | Simulated rail and TA behind interfaces | Real integrations — out of reach, and simulators allow fault injection |

### Deliberately excluded

Each with a reason, not an omission:

- **Kafka and an outbox relay.** `PaymentInstructed` events *are* already the outbox. Building the
  relay now costs days and changes nothing about correctness.
- **Microservices.** One bounded context. Splitting it would add network failure modes to a problem
  that is about consistency.
- **Netting subscriptions against redemptions.** Real funds differ; gross treatment is far simpler
  to audit. A policy flag is the natural extension.
- **A holiday calendar.** `BusinessDays` handles weekends only. A real one needs
  jurisdiction-specific data per settlement venue and would change nothing this engine is trying to
  prove. The simplification is [stated in the code](sovereign-domain/src/main/java/io/sovereign/domain/period/BusinessDays.java)
  rather than buried.
- **Stochastic simulation.** Deterministic scenarios are reviewable line by line. Randomness would
  undermine the core claim.
- Multi-currency, multiple share classes, fees, tax, authentication, KYC/AML.

### Known limitations

- **A deferred allocation leaves capacity unused.** Under `DEFER_TO_FULL_EXIT`, reversing an
  allocation that would push an investor below the minimum does not redistribute the freed
  capacity — that would need a second allocation pass, and the engine is single-pass by design
  (ADR 0005). An iterative fixed point is both harder to prove and harder to explain to a board.
- **Demand concentration can exhaust a roster.** Concentrating most of a scenario's demand on ten
  of two hundred investors drains their holdings within three periods, after which demand falls
  mechanically. `adverse` keeps concentration broad for this reason; `severe` concentrates
  deliberately, to show the effect.

---

## Repository layout

```
sovereign-domain/   money · policy · allocation · capacity · funding · gate · state · digest
                    recon · statement · dilution · period
sovereign-sim/      scenario loader + multi-period runner, scenarios/{baseline,adverse,severe}.yaml
sovereign-app/      api · command · query · eventstore · projection · recon · rail · ta
                    db/migration/V1__events.sql V2__projections.sql V3__idempotency.sql
                                 V4__anti_dilution_levy.sql V5__append_only_grants.sql
sovereign-console/  read-only React console (Vite + TypeScript), served at /console
golden/             committed scenario outputs, digests and CSV
docs/adr/           0001–0010
docs/PRD.md         the full product requirements document
scripts/            smoke-test.sh — the T01 walkthrough, run by CI against the built image
                    check_badges.py — fails the build if this README's numbers have drifted
.github/workflows/  ci.yml
```

## CI/CD

The cheapest and most informative checks fail first: nothing waits on a Postgres to find out the
arithmetic is wrong.

`domain` and `console` run in parallel with nothing to wait on; `integration` and `mutation` both
gate on `domain`; `image` gates on all three before it; and only `main` pushes and deploys.

1. **domain** — compile, 180 domain tests and property checks, golden scenario digests, ArchUnit
2. **console** — `tsc --noEmit` under `strict`, then the production bundle
3. **integration** — the full suite against a Postgres service container; JaCoCo gates at 90%
   (domain, actual 95.0%) and 75% (app, actual 91.5%)
4. **mutation** — PIT on the domain, threshold 75%
5. **image** — multi-stage build (console, then service), then the T01 smoke test against a
   throwaway Postgres
6. on `main` — pushed to GHCR tagged with the commit SHA
7. **deploy** — that image to Cloud Run; Flyway migrates on startup, the T01 smoke test runs
   against the deployed revision, and a failure returns all traffic to the revision that was
   serving before

The deploy job authenticates with Workload Identity Federation, so there is no long-lived
service-account key in this repository, and it is gated on the `CLOUD_RUN_SERVICE` repository
variable — a clone with no Google Cloud project behind it gets a fully green pipeline rather than
a permanently red job. It needs `CLOUD_RUN_SERVICE`, `CLOUD_RUN_REGION`, `GCP_PROJECT_ID`,
`GCP_WORKLOAD_IDENTITY_PROVIDER` and `GCP_SERVICE_ACCOUNT` as variables, and the three
`SOVEREIGN_DB_*` values as secrets.

The post-deploy check is the *same* `smoke-test.sh` — not a `/actuator/health` ping. An image that
starts is not the same as an image that works, and the script is re-runnable by construction:
every write carries a fixed `Idempotency-Key`, and `run` on a closed period with unchanged inputs
is a no-op (T11), so deploying twice neither corrupts the demo fund nor raises a false failure.

Every number in the badges above and in points 1 and 3 is recomputed from the JaCoCo CSV, the PIT
XML and the surefire XML on each run, and the build **fails if this README claims more than the
build delivered** — [`scripts/check_badges.py`](scripts/check_badges.py). Static badges rot; a
checked static badge does not.

The gate is one-directional on purpose. Overstating is a false claim and stops the build;
understating only means the build improved and nobody re-ran
`python3 scripts/check_badges.py --fix`, which is reported and allowed. PIT also gets a tolerance,
because a mutant that times out on a shared runner is scored differently from the same mutant on a
fast laptop, and failing CI over that teaches people to ignore the failure.

---

## License

Unlicensed coursework-style portfolio project. The fund, its investors and its loan book are
fictional.
