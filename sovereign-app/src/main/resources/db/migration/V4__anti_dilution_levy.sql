-- The optional anti-dilution levy of §2: redeemers are charged their share of the cost of
-- raising the cash to pay them, instead of that cost falling on the investors who stayed.
--
-- Both columns default to zero, which is the existing behaviour, so every policy version and
-- allocation already recorded keeps meaning exactly what it meant before this migration ran.

alter table policies
    add column anti_dilution_levy_raw bigint not null default 0;

-- A rate is stored raw, at Rate.SCALE = 1,000,000. Zero is off; 1,000,000 recharges the whole
-- realised haircut cost.
alter table policies
    add constraint policies_levy_in_range
        check (anti_dilution_levy_raw >= 0 and anti_dilution_levy_raw <= 1000000);

-- Withheld from the payout, so the rail is instructed for payout_cents - levy_cents. The gross
-- payout stays on the row because it is the value of the units cancelled, which is what the
-- payout conservation check of §7 reconciles against.
alter table redemption_requests
    add column levy_cents bigint not null default 0;

alter table redemption_requests
    add constraint redemption_levy_not_negative check (levy_cents >= 0);

-- The policies table is immutable by trigger, and that trigger fires on update of any column.
-- This migration changes the table's shape rather than any row, so it is unaffected; no row is
-- rewritten, because both columns have a constant default.
comment on column policies.anti_dilution_levy_raw is
    'Share of the realised haircut cost recharged to redeeming investors; 0 = no levy';
comment on column redemption_requests.levy_cents is
    'Anti-dilution levy withheld from payout_cents; the investor is paid the difference';
