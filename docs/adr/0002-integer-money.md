# ADR 0002 — Integer minor units in typed value objects

Status: accepted · 2026-10-19

## Context

A dealing period multiplies units by a NAV, divides capacity by a NAV, applies percentage caps and
haircuts, and floors or ceilings at each step. Every one of those is a place a fraction of a cent
can go missing or be invented. The central claim of this engine is that its arithmetic is exact and
re-derivable by hand, so the money representation is not an implementation detail.

## Decision

Every quantity is a typed record backed by an integer:

| Type | Backing | Scale |
| --- | --- | --- |
| `Money` | `long` | cents |
| `Units` | `long` | micro-units (6 dp) |
| `NavPerUnit` | `long` | micro-dollars per unit (6 dp) |
| `Rate` | `long` | 6 dp of a fraction, so 5% is 50,000 |

No `double`, `float` or raw `long` appears in the domain API. Arithmetic goes through methods on the
types, never raw operators in business code. Additions use `Math.addExact`. Products and quotients
use `BigInteger` intermediates and return to `long` only after an explicitly named, directional
rounding call. Negative `Money` and `Units` are unrepresentable: the constructors reject them,
because a payout the fund owes is a liability, not a negative balance.

## Why this and not the alternatives

**`double`** is not arguable. It cannot represent $0.01.

**`BigDecimal` everywhere** was the real alternative, and it is *correct*. It was rejected because
it is correct only if every call site agrees on scale and rounding mode, and nothing in the type
system makes them. A `BigDecimal` with scale 2 and one with scale 6 are the same type, so a method
that quietly returns the wrong scale compiles, runs, and produces an answer that is wrong in the
fourth decimal place. `Money` and `Units` are different types that will not substitute for one
another, and there is exactly one scale per type.

**A raw `long` with a comment saying "cents"** was rejected for the same reason: `units * nav` type
checks and is meaningless.

## Consequences

**Good.** Scale cannot drift. Overflow throws rather than wrapping. Every rounding step has a name
and a direction, and the directions all favour the fund: the cap floors, the buffer ceilings,
proceeds floor, sale sizing ceilings. An ArchUnit rule fails the build on a `double` field anywhere
in the domain, and a second keeps the domain free of the dependencies that would introduce one.

**Costly.** More ceremony than `BigDecimal`. A new quantity means a new type rather than a new
field, and conversions between scales are explicit. That is the point, and it is also more code.

**A wrinkle worth knowing.** Payouts floor to the cent, so each one discards a sub-cent amount. The
sum of those discards is the rounding residual: its whole cents go to the fund rounding account and
what remains — strictly less than one cent for the whole period — stays in NAV as arithmetic dust.
Both are carried on the result, which is what makes the conservation identity exact rather than
approximate:

```
sum(payouts) x divisor + residual x divisor + dust = sum(allocatedUnits x navPerUnit)
```
