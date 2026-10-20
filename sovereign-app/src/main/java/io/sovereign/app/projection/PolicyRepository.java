package io.sovereign.app.projection;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.BelowMinimumAction;
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes policy versions. A published version is immutable — a database trigger enforces
 * it — so this repository has an insert and no update.
 */
@Repository
public class PolicyRepository {

    private final JdbcClient jdbc;

    public PolicyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Policy policy) {
        jdbc.sql("""
                        insert into policies (
                            version, redemption_cap_raw, cash_buffer_raw, waterfall,
                            haircut_cash_raw, haircut_tbill_raw, haircut_liquid_loan_raw,
                            fairness_mode, minimum_holding_cents, below_minimum_after_proration,
                            coverage_warn_raw, coverage_gate_raw, max_payment_retries,
                            anti_dilution_levy_raw)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(policy.version(),
                        policy.redemptionCap().raw(),
                        policy.cashBuffer().raw(),
                        String.join(",", policy.waterfall().stream().map(AssetClass::name).toList()),
                        policy.haircutFor(AssetClass.CASH).raw(),
                        policy.haircutFor(AssetClass.TBILL).raw(),
                        policy.haircutFor(AssetClass.LIQUID_LOAN).raw(),
                        policy.fairnessMode().name(),
                        policy.minimumHolding().cents(),
                        policy.belowMinimumAfterProration().name(),
                        policy.coverageWarn().raw(),
                        policy.coverageGate().raw(),
                        policy.maxPaymentRetries(),
                        policy.antiDilutionLevy().raw())
                .update();
    }

    public Optional<Policy> find(int version) {
        return jdbc.sql("select * from policies where version = ?")
                .param(version)
                .query(PolicyRepository::mapRow)
                .optional();
    }

    public Policy require(int version) {
        return find(version).orElseThrow(() ->
                new IllegalArgumentException("no policy version " + version + " has been published"));
    }

    public List<Policy> findAll() {
        return jdbc.sql("select * from policies order by version")
                .query(PolicyRepository::mapRow)
                .list();
    }

    public int latestVersion() {
        return jdbc.sql("select coalesce(max(version), 0) from policies").query(Integer.class).single();
    }

    public boolean exists(int version) {
        return find(version).isPresent();
    }

    private static Policy mapRow(ResultSet rs, int rowNum) throws SQLException {
        Map<AssetClass, Rate> haircuts = new EnumMap<>(AssetClass.class);
        haircuts.put(AssetClass.CASH, Rate.ofRaw(rs.getLong("haircut_cash_raw")));
        haircuts.put(AssetClass.TBILL, Rate.ofRaw(rs.getLong("haircut_tbill_raw")));
        haircuts.put(AssetClass.LIQUID_LOAN, Rate.ofRaw(rs.getLong("haircut_liquid_loan_raw")));

        List<AssetClass> waterfall = Arrays.stream(rs.getString("waterfall").split(","))
                .map(String::trim)
                .map(AssetClass::valueOf)
                .toList();

        return new Policy(
                rs.getInt("version"),
                Rate.ofRaw(rs.getLong("redemption_cap_raw")),
                Rate.ofRaw(rs.getLong("cash_buffer_raw")),
                waterfall,
                haircuts,
                FairnessMode.valueOf(rs.getString("fairness_mode")),
                Money.ofCents(rs.getLong("minimum_holding_cents")),
                BelowMinimumAction.valueOf(rs.getString("below_minimum_after_proration")),
                Rate.ofRaw(rs.getLong("coverage_warn_raw")),
                Rate.ofRaw(rs.getLong("coverage_gate_raw")),
                rs.getInt("max_payment_retries"),
                Rate.ofRaw(rs.getLong("anti_dilution_levy_raw")));
    }
}
