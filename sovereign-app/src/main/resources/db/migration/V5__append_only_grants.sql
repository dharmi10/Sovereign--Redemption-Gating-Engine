-- Sovereign V5: the grants half of append-only.
--
-- V1 gave `events` a trigger that raises on UPDATE and DELETE, and V2 gave `policies` the same.
-- ADR 0008 and §6 of the PRD both name a second control alongside those triggers — an application
-- role holding no UPDATE or DELETE grant on either table — and until this migration nothing
-- enforced it. Worse than nothing: the service connected as the database's bootstrap role, which
-- is a superuser, and a superuser bypasses privilege checks altogether. A `revoke` against it
-- would have reported success and changed precisely nothing, which is the most expensive kind of
-- control — one everybody believes is in place.
--
-- So the role is the fix, not the revoke. This migration creates a plain, non-superuser role that
-- owns nothing and is granted exactly the verbs the application actually issues, and the service's
-- datasource connects as that role. Flyway keeps the administrative credentials, because migrating
-- the schema is the one job that legitimately needs them.
--
-- Why keep the triggers as well, when the missing grant already refuses the write. They fail
-- differently, and the difference is the point. A missing grant is a statement the role was never
-- able to issue, which an auditor reads straight off `information_schema.role_table_grants` without
-- trusting a line of application code. A trigger is a statement that was issued and rejected, which
-- is what still holds for the administrative role, for a restored dump, and for anyone who grants
-- the privilege back. Neither subsumes the other.
--
-- What this deliberately does not do. The administrative role remains able to do anything, and an
-- owner can always re-grant what it revoked. That is why ADR 0008 names an external auditor holding
-- an independent copy as the control that does not reduce to "trust the database role". This layer
-- stops the stray `psql` session, the mistaken patch script and a compromised application process.
-- It does not stop a determined DBA, and has never claimed to.

-- The role name and password are Flyway placeholders so that a deployment can set them without
-- editing a tracked file; their defaults match the local-development credentials already in
-- docker-compose.yml. A real deployment overrides both, exactly as it overrides SOVEREIGN_DB_*.
do $$
begin
    if exists (select 1 from pg_roles where rolname = '${appRole}') then
        alter role ${appRole} with login password '${appRolePassword}';
    else
        create role ${appRole} with login password '${appRolePassword}';
    end if;
end
$$;

grant usage on schema public to ${appRole};

-- The append-only pair: read and append, nothing else. No UPDATE, no DELETE, and no TRUNCATE
-- either — truncation is how a table is emptied without tripping a row trigger, so withholding it
-- is part of the same control rather than an afterthought.
grant select, insert on events to ${appRole};
grant select, insert on policies to ${appRole};

-- The projections are disposable by design: `rebuild` recomputes them from the log and has to be
-- able to rewrite every row, so they carry full row-level DML. This is the honest boundary of the
-- claim — Sovereign's source of truth is append-only, and its caches are not pretending to be.
grant select, insert, update, delete on
    funds,
    sleeve_positions,
    dealing_periods,
    redemption_requests,
    subscription_requests,
    holdings,
    period_results,
    funding_trades,
    payments,
    reconciliation_checks,
    reconciliation_breaks,
    compulsory_candidates,
    carried_forward_remainders,
    idempotency_records
to ${appRole};

-- `events.seq` is a bigserial, so appending needs the sequence as well as the table.
grant usage, select on all sequences in schema public to ${appRole};

-- A table added by a later migration is not covered by the grants above, and the failure mode is a
-- permission error at runtime rather than at migration time. Default privileges close that gap for
-- anything the administrative role creates from here on; a future append-only table must revoke
-- its UPDATE and DELETE back, which is the right way round — a new table is a projection unless
-- someone says otherwise.
alter default privileges in schema public
    grant select, insert, update, delete on tables to ${appRole};
alter default privileges in schema public
    grant usage, select on sequences to ${appRole};

-- Belt and braces on the two tables that matter: should a later `alter default privileges` or a
-- restored dump hand these back, they are revoked here explicitly rather than implicitly absent.
revoke update, delete, truncate on events from ${appRole};
revoke update, delete, truncate on policies from ${appRole};
revoke update, delete on events from public;
revoke update, delete on policies from public;

-- The control is worth asserting rather than assuming: if the role can still update `events` —
-- because a deployment pointed `appRole` at a superuser, which is exactly the mistake this
-- migration exists to correct — the migration fails here rather than leaving a claim the README
-- makes and the database does not keep.
do $$
begin
    if has_table_privilege('${appRole}', 'events', 'update')
        or has_table_privilege('${appRole}', 'policies', 'update') then
        raise exception
            'append-only is not enforced: role % can still UPDATE events or policies. A superuser '
            'bypasses privilege checks, so the application role must not be one.', '${appRole}';
    end if;
end
$$;

comment on table events is
    'Append-only. Enforced twice: the application role holds no UPDATE, DELETE or TRUNCATE grant '
    '(V5), and the triggers in V1 raise if a role that does hold one attempts the write.';
