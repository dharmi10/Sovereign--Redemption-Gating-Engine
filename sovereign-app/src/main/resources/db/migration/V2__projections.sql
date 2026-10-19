-- Sovereign V2: projections and reference data.
--
-- Everything below is disposable. The `rebuild` command drops and recomputes these tables from
-- the events, and the result must match byte for byte; a projection that cannot be rebuilt is a
-- bug, not a second source of truth.

-- Reference data: funds, investors and immutable policy versions. These are written by commands
-- as well as derived, so they are not strictly projections, but they share the same lifecycle.
create table funds (
    fund_id             text primary key,
    currency            text   not null default 'USD',
    units_outstanding   bigint not null,
    illiquid_book_cents bigint not null,
    constraint funds_units_non_negative check (units_outstanding >= 0),
    constraint funds_book_non_negative check (illiquid_book_cents >= 0)
);

create table sleeve_positions (
    fund_id            text   not null references funds (fund_id),
    asset_class        text   not null,
    market_value_cents bigint not null,
    haircut_raw        bigint not null,
    primary key (fund_id, asset_class),
    constraint sleeve_value_non_negative check (market_value_cents >= 0),
    constraint sleeve_haircut_in_range check (haircut_raw between 0 and 1000000)
);

create table policies (
    version                       int primary key,
    redemption_cap_raw            bigint not null,
    cash_buffer_raw               bigint not null,
    waterfall                     text   not null,
    haircut_cash_raw              bigint not null,
    haircut_tbill_raw             bigint not null,
    haircut_liquid_loan_raw       bigint not null,
    fairness_mode                 text   not null,
    minimum_holding_cents         bigint not null,
    below_minimum_after_proration text   not null,
    coverage_warn_raw             bigint not null,
    coverage_gate_raw             bigint not null,
    max_payment_retries           int    not null,
    published_at                  timestamptz not null default now()
);

-- A published policy version is never edited; publishing a change creates a new row.
create or replace function policies_are_immutable() returns trigger as $$
begin
    raise exception 'policy version % is immutable; publish a new version instead', old.version
        using errcode = 'restrict_violation';
end;
$$ language plpgsql;

create trigger policies_no_update
    before update on policies
    for each row execute function policies_are_immutable();

create table dealing_periods (
    period_id      text primary key,
    fund_id        text not null references funds (fund_id),
    dealing_date   date not null,
    cutoff_at      timestamptz not null,
    payment_date   date not null,
    state          text not null,
    policy_version int  not null references policies (version),
    strike_nav_cents  bigint,
    nav_per_unit_raw  bigint,
    nav_locked        boolean not null default false
);

create table redemption_requests (
    request_id        text primary key,
    client_request_id text not null,
    period_id         text not null references dealing_periods (period_id),
    investor_id       text not null,
    requested_units   bigint not null,
    received_sequence bigint not null,
    received_at       timestamptz not null,
    tier              text not null,
    full_exit         boolean not null default false,
    status            text not null,
    reject_reason     text,
    allocated_units   bigint,
    payout_cents      bigint,
    remainder_units   bigint,
    disposition       text,
    constraint redemption_client_key_unique unique (period_id, client_request_id),
    constraint redemption_units_positive check (requested_units > 0)
);

create index redemption_requests_period_idx on redemption_requests (period_id, status);
create index redemption_requests_investor_idx on redemption_requests (investor_id);

create table subscription_requests (
    request_id        text primary key,
    client_request_id text not null,
    period_id         text not null references dealing_periods (period_id),
    investor_id       text not null,
    cash_cents        bigint not null,
    received_sequence bigint not null,
    status            text not null,
    units_issued      bigint,
    constraint subscription_client_key_unique unique (period_id, client_request_id),
    constraint subscription_cash_positive check (cash_cents > 0)
);

-- Projection: units per investor, folded from allocations and issuances.
create table holdings (
    fund_id     text   not null references funds (fund_id),
    investor_id text   not null,
    units       bigint not null,
    primary key (fund_id, investor_id),
    constraint holdings_non_negative check (units >= 0)
);

-- Projection: one row per closed or in-flight period, carrying the run record of §7.
create table period_results (
    period_id                text primary key references dealing_periods (period_id),
    policy_version           int    not null,
    strike_nav_cents         bigint not null,
    nav_per_unit_raw         bigint not null,
    cap_amount_cents         bigint not null,
    buffer_amount_cents      bigint not null,
    fundable_cents           bigint not null,
    capacity_cents           bigint not null,
    capacity_units           bigint not null,
    capacity_limited_by      text   not null,
    gate_state               text   not null,
    gate_signal              text   not null,
    coverage_ratio_raw       bigint not null,
    demand_units             bigint not null,
    allocated_units          bigint not null,
    fill_fraction_raw        bigint not null,
    total_payout_cents       bigint not null,
    rounding_residual_cents  bigint not null,
    sub_cent_dust            numeric(40) not null,
    cash_drawn_cents         bigint not null,
    sale_proceeds_cents      bigint not null,
    haircut_cost_cents       bigint not null,
    input_digest             text   not null,
    result_digest            text   not null,
    engine_version           text   not null,
    first_event_seq          bigint,
    last_event_seq           bigint,
    closed_at                timestamptz
);

create table funding_trades (
    trade_id                text primary key,
    period_id               text   not null references dealing_periods (period_id),
    asset_class             text   not null,
    market_value_sold_cents bigint not null,
    haircut_raw             bigint not null,
    proceeds_cents          bigint not null,
    state                   text   not null,
    settlement_date         date   not null,
    constraint funding_trade_per_class unique (period_id, asset_class)
);

-- Projection: payment instructions and their lifecycle. The instruction id is deterministic, so a
-- retry after a crash collides here rather than paying twice.
create table payments (
    instruction_id  text primary key,
    period_id       text not null references dealing_periods (period_id),
    request_id      text not null references redemption_requests (request_id),
    investor_id     text not null,
    amount_cents    bigint not null,
    status          text not null,
    retry_count     int  not null default 0,
    failure_reason  text,
    instructed_at   timestamptz,
    settled_at      timestamptz,
    constraint payments_one_per_request unique (period_id, request_id),
    constraint payments_amount_non_negative check (amount_cents >= 0)
);

create index payments_period_status_idx on payments (period_id, status);

-- Reconciliation output: the §7 checks and any breaks they raised.
create table reconciliation_checks (
    period_id  text not null references dealing_periods (period_id),
    check_name text not null,
    passed     boolean not null,
    expected   text not null default '',
    actual     text not null default '',
    detail     text not null default '',
    run_at     timestamptz not null default now(),
    primary key (period_id, check_name)
);

create table reconciliation_breaks (
    break_id        text primary key,
    period_id       text not null references dealing_periods (period_id),
    break_type      text not null,
    source          text not null,
    investor_id     text,
    reference       text,
    internal_value  bigint,
    external_value  bigint,
    difference      bigint,
    status          text not null,
    first_seen_date date not null,
    age_days        int  not null default 0,
    cleared_date    date
);

create index reconciliation_breaks_period_idx on reconciliation_breaks (period_id, status);

-- The investor-level compulsory redemption flag of §5 step 6, carried into the next period.
create table compulsory_candidates (
    fund_id      text not null references funds (fund_id),
    investor_id  text not null,
    flagged_in   text not null references dealing_periods (period_id),
    resolved_in  text references dealing_periods (period_id),
    primary key (fund_id, investor_id, flagged_in)
);

-- The carry-forward queue of §5. A remainder sits here until a later period fills it.
create table carried_forward_remainders (
    remainder_id   text primary key,
    fund_id        text not null references funds (fund_id),
    investor_id    text not null,
    units          bigint not null,
    origin_period  text not null references dealing_periods (period_id),
    consumed_in    text references dealing_periods (period_id),
    constraint carried_units_positive check (units > 0)
);

create index carried_forward_open_idx on carried_forward_remainders (fund_id, consumed_in);
