package io.sovereign.app.projection;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.NavPerUnit;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.state.TradeState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Dealing periods, their stored results and their funding trades.
 */
@Repository
public class PeriodRepository {

    private final JdbcClient jdbc;

    public PeriodRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void open(String periodId, String fundId, LocalDate dealingDate, Instant cutoffAt,
                     LocalDate paymentDate, int policyVersion) {
        jdbc.sql("""
                        insert into dealing_periods (
                            period_id, fund_id, dealing_date, cutoff_at, payment_date, state, policy_version)
                        values (?, ?, ?, ?, ?, ?, ?)
                        on conflict (period_id) do nothing
                        """)
                .params(periodId, fundId, dealingDate, java.sql.Timestamp.from(cutoffAt),
                        paymentDate, PeriodState.OPEN.name(), policyVersion)
                .update();
    }

    public Optional<DealingPeriodRow> find(String periodId) {
        return jdbc.sql("select * from dealing_periods where period_id = ?")
                .param(periodId)
                .query(PeriodRepository::mapPeriod)
                .optional();
    }

    public DealingPeriodRow require(String periodId) {
        return find(periodId).orElseThrow(() ->
                new IllegalArgumentException("unknown dealing period " + periodId));
    }

    public List<DealingPeriodRow> findByFund(String fundId) {
        return jdbc.sql("select * from dealing_periods where fund_id = ? order by dealing_date")
                .param(fundId)
                .query(PeriodRepository::mapPeriod)
                .list();
    }

    public void updateState(String periodId, PeriodState state) {
        jdbc.sql("update dealing_periods set state = ? where period_id = ?")
                .params(state.name(), periodId)
                .update();
    }

    /** Records a struck or corrected NAV. Locking happens when allocation runs, not here. */
    public void strikeNav(String periodId, Money strikeNav, NavPerUnit navPerUnit) {
        jdbc.sql("""
                        update dealing_periods set strike_nav_cents = ?, nav_per_unit_raw = ?
                        where period_id = ?
                        """)
                .params(strikeNav.cents(), navPerUnit.raw(), periodId)
                .update();
    }

    public void lockNav(String periodId) {
        jdbc.sql("update dealing_periods set nav_locked = true where period_id = ?")
                .param(periodId)
                .update();
    }

    // --- period results -------------------------------------------------------------------

    public void saveResult(PeriodResult result, String engineVersion, long firstSeq, long lastSeq) {
        jdbc.sql("""
                        insert into period_results (
                            period_id, policy_version, strike_nav_cents, nav_per_unit_raw,
                            cap_amount_cents, buffer_amount_cents, fundable_cents, capacity_cents,
                            capacity_units, capacity_limited_by, gate_state, gate_signal,
                            coverage_ratio_raw, demand_units, allocated_units, fill_fraction_raw,
                            total_payout_cents, rounding_residual_cents, sub_cent_dust,
                            cash_drawn_cents, sale_proceeds_cents, haircut_cost_cents,
                            input_digest, result_digest, engine_version, first_event_seq, last_event_seq)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (period_id) do update set
                            gate_state = excluded.gate_state,
                            gate_signal = excluded.gate_signal,
                            coverage_ratio_raw = excluded.coverage_ratio_raw,
                            last_event_seq = excluded.last_event_seq
                        """)
                .params(result.periodId(), result.policyVersion(), result.strikeNav().cents(),
                        result.navPerUnit().raw(), result.capacity().capAmount().cents(),
                        result.capacity().bufferAmount().cents(), result.capacity().fundable().cents(),
                        result.capacity().amount().cents(), result.capacity().units().microUnits(),
                        result.capacity().limitedBy().name(), result.gate().state().name(),
                        result.gate().signal().name(), result.gate().coverageRatio().raw(),
                        result.allocation().demandUnits().microUnits(),
                        result.allocation().allocatedUnits().microUnits(),
                        result.allocation().fillFraction().raw(),
                        result.allocation().totalPayout().cents(),
                        result.allocation().roundingResidual().cents(),
                        result.allocation().subCentDust(),
                        result.funding().cashDrawn().cents(), result.funding().proceeds().cents(),
                        result.funding().haircutCost().cents(), result.inputDigest(),
                        result.resultDigest(), engineVersion, firstSeq, lastSeq)
                .update();
    }

    public Optional<StoredDigests> findDigests(String periodId) {
        return jdbc.sql("select input_digest, result_digest from period_results where period_id = ?")
                .param(periodId)
                .query((rs, rowNum) -> new StoredDigests(rs.getString(1), rs.getString(2)))
                .optional();
    }

    public void markClosed(String periodId) {
        jdbc.sql("update period_results set closed_at = now() where period_id = ?")
                .param(periodId)
                .update();
        updateState(periodId, PeriodState.CLOSED);
    }

    public record StoredDigests(String inputDigest, String resultDigest) {
    }

    // --- funding trades -------------------------------------------------------------------

    public void saveTrade(String periodId, io.sovereign.domain.funding.FundingTrade trade,
                          TradeState state, LocalDate settlementDate) {
        jdbc.sql("""
                        insert into funding_trades (
                            trade_id, period_id, asset_class, market_value_sold_cents,
                            haircut_raw, proceeds_cents, state, settlement_date)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (trade_id) do update set state = excluded.state
                        """)
                .params(trade.tradeId(), periodId, trade.assetClass().name(),
                        trade.marketValueSold().cents(), trade.haircut().raw(),
                        trade.proceeds().cents(), state.name(), settlementDate)
                .update();
    }

    public void updateTradeState(String tradeId, TradeState state) {
        jdbc.sql("update funding_trades set state = ? where trade_id = ?")
                .params(state.name(), tradeId)
                .update();
    }

    public List<TradeRow> findTrades(String periodId) {
        return jdbc.sql("""
                        select trade_id, asset_class, market_value_sold_cents, haircut_raw,
                               proceeds_cents, state, settlement_date
                        from funding_trades where period_id = ? order by asset_class
                        """)
                .param(periodId)
                .query((rs, rowNum) -> new TradeRow(
                        rs.getString(1), AssetClass.valueOf(rs.getString(2)),
                        Money.ofCents(rs.getLong(3)),
                        io.sovereign.domain.money.Rate.ofRaw(rs.getLong(4)),
                        Money.ofCents(rs.getLong(5)),
                        TradeState.valueOf(rs.getString(6)),
                        rs.getDate(7).toLocalDate()))
                .list();
    }

    /** True when every trade of the period has settled, which gates {@code SETTLING}. */
    public boolean allTradesSettled(String periodId) {
        return jdbc.sql("""
                        select count(*) from funding_trades
                        where period_id = ? and state <> ?
                        """)
                .params(periodId, TradeState.SETTLED.name())
                .query(Integer.class)
                .single() == 0;
    }

    public record TradeRow(
            String tradeId,
            AssetClass assetClass,
            Money marketValueSold,
            io.sovereign.domain.money.Rate haircut,
            Money proceeds,
            TradeState state,
            LocalDate settlementDate) {

        public io.sovereign.domain.funding.FundingTrade toTrade() {
            return new io.sovereign.domain.funding.FundingTrade(
                    tradeId, assetClass, marketValueSold, haircut, proceeds);
        }
    }

    private static DealingPeriodRow mapPeriod(ResultSet rs, int rowNum) throws SQLException {
        long strikeNav = rs.getLong("strike_nav_cents");
        boolean strikeNavNull = rs.wasNull();
        long navPerUnit = rs.getLong("nav_per_unit_raw");
        boolean navPerUnitNull = rs.wasNull();

        return new DealingPeriodRow(
                rs.getString("period_id"),
                rs.getString("fund_id"),
                rs.getDate("dealing_date").toLocalDate(),
                rs.getTimestamp("cutoff_at").toInstant(),
                rs.getDate("payment_date").toLocalDate(),
                PeriodState.valueOf(rs.getString("state")),
                rs.getInt("policy_version"),
                strikeNavNull ? Optional.empty() : Optional.of(Money.ofCents(strikeNav)),
                navPerUnitNull ? Optional.empty() : Optional.of(NavPerUnit.ofMicro(navPerUnit)),
                rs.getBoolean("nav_locked"));
    }
}
