package io.sovereign.app.command;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.AssetClass;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Writes and reads the opening-fund snapshot carried on the {@code NavStruck} event.
 *
 * <p>Snapshotting the fund at the strike is what makes a period replayable from events alone. The
 * alternative — reading the live fund projection at replay time — would give the fund as it is
 * today, not as it was when the period ran, and every closed period would silently stop replaying
 * the moment the next one settled.
 *
 * <p>Writing uses the domain's own canonical writer, so the bytes that go into the digest are
 * produced by code the domain owns. Reading uses Jackson, which is allowed here because this class
 * lives in the application module.
 */
@Component
public class FundSnapshotCodec {

    private final ObjectMapper mapper;

    public FundSnapshotCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public CanonicalJson.Obj write(Fund fund) {
        CanonicalJson.Obj sleeve = CanonicalJson.object();
        for (AssetClass assetClass : AssetClass.values()) {
            SleevePosition position = fund.sleeve().positions().get(assetClass);
            sleeve.put(assetClass.name() + "Cents", position == null ? 0L : position.marketValue().cents());
            sleeve.put(assetClass.name() + "HaircutRaw", position == null ? 0L : position.haircut().raw());
        }

        List<CanonicalJson.Obj> holdings = new ArrayList<>();
        for (Investor investor : fund.investorsInIdOrder()) {
            holdings.add(CanonicalJson.object()
                    .put("investorId", investor.id())
                    .put("holdingMicro", investor.holding().microUnits()));
        }

        return CanonicalJson.object()
                .put("fundId", fund.id())
                .put("unitsOutstandingMicro", fund.unitsOutstanding().microUnits())
                .put("illiquidBookCents", fund.illiquidBookValue().cents())
                .put("sleeve", sleeve)
                .putArray("holdings", holdings);
    }

    public Fund read(String canonicalJson) {
        try {
            JsonNode root = mapper.readTree(canonicalJson);
            JsonNode snapshot = root.has("openingFund") ? root.get("openingFund") : root;

            Map<AssetClass, SleevePosition> positions = new EnumMap<>(AssetClass.class);
            JsonNode sleeve = snapshot.get("sleeve");
            for (AssetClass assetClass : AssetClass.values()) {
                long cents = sleeve.get(assetClass.name() + "Cents").asLong();
                long haircut = sleeve.get(assetClass.name() + "HaircutRaw").asLong();
                positions.put(assetClass, SleevePosition.of(
                        assetClass, Money.ofCents(cents), Rate.ofRaw(haircut)));
            }

            List<Investor> investors = new ArrayList<>();
            for (JsonNode holding : snapshot.get("holdings")) {
                investors.add(Investor.of(
                        holding.get("investorId").asText(),
                        Units.ofMicro(holding.get("holdingMicro").asLong())));
            }

            Fund fund = Fund.of(
                    snapshot.get("fundId").asText(),
                    Money.ofCents(snapshot.get("illiquidBookCents").asLong()),
                    new Sleeve(positions),
                    investors);

            long recordedUnits = snapshot.get("unitsOutstandingMicro").asLong();
            if (fund.unitsOutstanding().microUnits() != recordedUnits) {
                throw new IllegalStateException(
                        "snapshot for fund " + fund.id() + " records " + recordedUnits
                                + " micro-units outstanding but its holdings sum to "
                                + fund.unitsOutstanding().microUnits());
            }
            return fund;
        } catch (IOException e) {
            throw new IllegalStateException("could not read the opening fund snapshot", e);
        }
    }
}
