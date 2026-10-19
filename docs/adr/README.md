# Architecture decision records

Ten decisions, each with the alternative it rejected and why. Together they are the answer to "why
did you build it this way?".

| ADR | Decision |
| --- | --- |
| [0001](0001-event-sourced-core.md) | An event-sourced core: one append-only table and a fold |
| [0002](0002-integer-money.md) | Integer minor units in typed value objects |
| [0003](0003-jdbcclient-over-jpa.md) | `JdbcClient` with explicit SQL, not JPA |
| [0004](0004-framework-free-domain.md) | A framework-free domain module |
| [0005](0005-capacity-before-allocation.md) | Capacity is computed before allocation |
| [0006](0006-fairness-modes.md) | Pro-rata cancel as the default, carry-forward as a policy |
| [0007](0007-minimum-holding.md) | Minimum holding: reject at intake, flag after pro-ration |
| [0008](0008-digests-not-hash-chains.md) | Digests prove replay equality; tamper resistance comes from the database |
| [0009](0009-simulator-drives-the-engine.md) | The simulator drives the real engine |
| [0010](0010-simulated-rail-and-ta.md) | A simulated payment rail and transfer agent, behind interfaces |

The three worth reading first, because they are the ones an interviewer is most likely to push on:

- **[0008](0008-digests-not-hash-chains.md)** states plainly what the digests do *not* prove, and
  why a hash-chained log was rejected rather than adopted for appearances.
- **[0006](0006-fairness-modes.md)** takes a position on the fairness argument the industry has not
  settled, and says which mode to pick and why.
- **[0005](0005-capacity-before-allocation.md)** documents the one place this ordering costs
  something real: a deferred allocation leaves capacity unused rather than triggering a second pass.
