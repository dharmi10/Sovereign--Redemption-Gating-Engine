# ADR 0008 — Digests prove replay equality; tamper resistance comes from the database

Status: accepted · 2026-10-19

## Context

Every closed period stores two SHA-256 digests: one over the canonical JSON of its inputs, one over
its result. It is tempting to describe these as making the ledger tamper-proof. They do not, and
being precise about what they *are* for matters more than the marketing.

## Decision

The digests exist to prove **replay equality**: that re-running a period from its recorded inputs
produces the identical result, today and in three years, on a different machine and a different
build. They are a determinism regression test, and CI treats them as one.

Tamper resistance is handled where it is handled in a real fund:

- an application role with no `UPDATE` or `DELETE` grant on `events` or `policies` (`V5`)
- an append-only trigger on `events` that raises on `UPDATE` and `DELETE` (`V1`)
- an immutability trigger on `policies` (`V2`)
- an external auditor holding an independent copy

The grant and the triggers are both kept, in that order, because they fail differently. A missing
grant is a statement the role was never able to issue, which an auditor can verify from
`information_schema.role_table_grants` without trusting any application code. A trigger is a
statement that was issued and rejected, which is what still holds after someone grants the privilege
back. `eventsAreAppendOnly` asserts both, granting each privilege back to reach the trigger —
asserting only the trigger would pass equally well with no grants configured, which for a while was
exactly the state of this repository.

Ownership is untouched: the owner can re-grant whatever it revoked, which is why the external copy
rather than the grant is the control that does not reduce to "trust the database role". This layer
stops a stray `psql` session and a mistaken patch script, and claims nothing more.

The digests deliberately exclude `recorded_at` and the engine version, so the same period replayed
on a different day or a different build still matches. Two builds of the same engine *must* produce
the same result for the same inputs; baking the commit into the hash would hide it when they do not.

## Why not a hash-chained log

A hash chain — each event carrying the hash of its predecessor — looks impressive and is the first
thing people reach for. It was rejected because nobody could state the threat model it addresses.

Inside one fund, who is the attacker? An operator with database write access can rewrite the chain
as easily as the rows, because the chain lives in the same database. An attacker *without* write
access cannot alter the rows in the first place. A chain only becomes meaningful when its head is
published somewhere the attacker cannot reach — a notary, another organisation, a public ledger —
and at that point the chain is incidental and the *external publication* is the control.

So the chain would add ceremony, a migration concern and a per-append cost, while defending against
nobody in particular. Database grants and an external auditor are the honest version, and they are
what a fund actually relies on.

This is worth being able to say out loud, because "we hash-chain the audit log" invites exactly one
follow-up question and there is no good answer to it.

## Consequences

**Good.** The digests do a real job well. `POST /periods/{id}/replay` rebuilds a closed period in
an isolated in-memory context and compares both hashes, returning `MATCH` or the first differing
field. The same machinery gives counterfactual replay for free — re-run the same recorded inputs
under a different policy version and diff the outcomes per investor, which is how "what if the cap
had been 7%?" becomes a question with an exact answer rather than an estimate.

**Also good, and the reason this works at all.** Because the result digest is over canonical JSON —
sorted keys, integers only, no insignificant whitespace, written by the domain's own writer rather
than a library — the digest cannot shift under a Jackson upgrade.

**Costly.** A canonical JSON writer maintained by hand, and the discipline that every field entering
a digest must be an integer or a stable enum name. Nothing time-dependent, nothing hash-ordered,
nothing floating point. That constraint propagates back into the domain design, which is on balance
a benefit.

**The honest limit.** If someone with write access to the production database alters a stored input
*and* its stored digest, replay will agree with itself and nothing here will notice. That is what
the grants, the triggers and the external copy are for. It is also why `run` on a closed period
re-derives the input digest and refuses with `PERIOD_CLOSED_INPUTS_CHANGED` on a mismatch — the one
case the digest *can* catch is a change made without updating it.
