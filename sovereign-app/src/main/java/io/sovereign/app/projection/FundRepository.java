package io.sovereign.app.projection;

import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.AssetClass;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The fund, its sleeve and the holdings projection.
 *
 * <p>Holdings are a projection: {@link #rebuildHoldings} recomputes them from the register events
 * and the result must match what is stored. A projection that cannot be rebuilt is a bug, which is
 * why the rebuild is a reconciliation check rather than an operational convenience.
 */
@Repository
public class FundRepository {

    private final JdbcClient jdbc;

    public FundRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void save(Fund fund) {
        jdbc.sql("""
                        insert into funds (fund_id, units_outstanding, illiquid_book_cents)
                        values (?, ?, ?)
                        on conflict (fund_id) do update set
                            units_outstanding = excluded.units_outstanding,
                            illiquid_book_cents = excluded.illiquid_book_cents
                        """)
                .params(fund.id(), fund.unitsOutstanding().microUnits(), fund.illiquidBookValue().cents())
                .update();

        for (AssetClass assetClass : AssetClass.values()) {
            SleevePosition position = fund.sleeve().positions().get(assetClass);
            jdbc.sql("""
                            insert into sleeve_positions (fund_id, asset_class, market_value_cents, haircut_raw)
                            values (?, ?, ?, ?)
                            on conflict (fund_id, asset_class) do update set
                                market_value_cents = excluded.market_value_cents,
                                haircut_raw = excluded.haircut_raw
                            """)
                    .params(fund.id(), assetClass.name(),
                            position == null ? 0L : position.marketValue().cents(),
                            position == null ? 0L : position.haircut().raw())
                    .update();
        }

        for (Investor investor : fund.investorsInIdOrder()) {
            saveHolding(fund.id(), investor.id(), investor.holding());
        }
    }

    public void saveHolding(String fundId, String investorId, Units units) {
        jdbc.sql("""
                        insert into holdings (fund_id, investor_id, units) values (?, ?, ?)
                        on conflict (fund_id, investor_id) do update set units = excluded.units
                        """)
                .params(fundId, investorId, units.microUnits())
                .update();
    }

    public Optional<Fund> find(String fundId) {
        Optional<long[]> header = jdbc.sql("""
                        select units_outstanding, illiquid_book_cents from funds where fund_id = ?
                        """)
                .param(fundId)
                .query((rs, rowNum) -> new long[]{rs.getLong(1), rs.getLong(2)})
                .optional();

        if (header.isEmpty()) {
            return Optional.empty();
        }

        Map<AssetClass, SleevePosition> positions = new EnumMap<>(AssetClass.class);
        jdbc.sql("select asset_class, market_value_cents, haircut_raw from sleeve_positions where fund_id = ?")
                .param(fundId)
                .query((rs, rowNum) -> SleevePosition.of(
                        AssetClass.valueOf(rs.getString(1)),
                        Money.ofCents(rs.getLong(2)),
                        Rate.ofRaw(rs.getLong(3))))
                .list()
                .forEach(position -> positions.put(position.assetClass(), position));

        List<Investor> investors = loadHoldings(fundId);

        return Optional.of(new Fund(fundId,
                Units.ofMicro(header.get()[0]),
                Money.ofCents(header.get()[1]),
                new Sleeve(positions),
                investors.stream().collect(java.util.stream.Collectors.toMap(Investor::id, investor -> investor))));
    }

    public Fund require(String fundId) {
        return find(fundId).orElseThrow(() -> new IllegalArgumentException("unknown fund " + fundId));
    }

    /** Holdings in investor-id order, zero balances included: a departed investor is still on it. */
    public List<Investor> loadHoldings(String fundId) {
        return jdbc.sql("select investor_id, units from holdings where fund_id = ? order by investor_id")
                .param(fundId)
                .query((rs, rowNum) -> Investor.of(rs.getString(1), Units.ofMicro(rs.getLong(2))))
                .list();
    }

    /**
     * Recomputes holdings from the register events alone and returns them without writing. The
     * caller compares this against the stored projection; a difference is a break.
     */
    public List<Investor> rebuildHoldings(String fundId, List<RegisterMovement> movements) {
        Map<String, Long> units = new java.util.TreeMap<>();
        for (RegisterMovement movement : movements) {
            units.merge(movement.investorId(), movement.microUnits(), Long::sum);
        }
        List<Investor> rebuilt = new ArrayList<>(units.size());
        units.forEach((investorId, micro) -> rebuilt.add(Investor.of(investorId, Units.ofMicro(micro))));
        return List.copyOf(rebuilt);
    }

    /** One signed movement on the register; issuances are positive, cancellations negative. */
    public record RegisterMovement(String investorId, long microUnits) {
    }

    public void deleteHoldings(String fundId) {
        jdbc.sql("delete from holdings where fund_id = ?").param(fundId).update();
    }
}
