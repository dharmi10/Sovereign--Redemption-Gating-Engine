package io.sovereign.app.api;

import io.sovereign.app.command.FundCommands;
import io.sovereign.app.command.PeriodCommands;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.fund.Investor;
import io.sovereign.domain.fund.Sleeve;
import io.sovereign.domain.fund.SleevePosition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.policy.AssetClass;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Registering a fund, reading it, and opening dealing periods against it.
 */
@RestController
@RequestMapping("/funds")
public class FundController {

    private final FundCommands funds;
    private final PeriodCommands periods;
    private final Idempotent idempotent;

    public FundController(FundCommands funds, PeriodCommands periods, Idempotent idempotent) {
        this.funds = funds;
        this.periods = periods;
        this.idempotent = idempotent;
    }

    @PostMapping
    public FundView register(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ApiDtos.RegisterFundRequest request) {

        return idempotent.execute(idempotencyKey, "POST /funds", request, FundView.class,
                () -> FundView.of(funds.register(toFund(request), request.policyVersion()))).body();
    }

    @GetMapping("/{fundId}")
    public FundView read(@PathVariable String fundId) {
        return FundView.of(funds.read(fundId));
    }

    @PostMapping("/{fundId}/periods")
    public PeriodView openPeriod(
            @PathVariable String fundId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ApiDtos.OpenPeriodRequest request) {

        return idempotent.execute(idempotencyKey, "POST /funds/" + fundId + "/periods", request,
                PeriodView.class,
                () -> PeriodView.of(periods.open(request.periodId(), fundId, request.dealingDate(),
                        request.cutoffAt(), request.paymentDate(), request.policyVersion()))).body();
    }

    @GetMapping("/{fundId}/periods")
    public List<PeriodView> periodsOf(@PathVariable String fundId) {
        return periods.forFund(fundId).stream().map(PeriodView::of).toList();
    }

    private static Fund toFund(ApiDtos.RegisterFundRequest request) {
        Map<AssetClass, SleevePosition> positions = new EnumMap<>(AssetClass.class);
        for (AssetClass assetClass : AssetClass.values()) {
            ApiDtos.SleevePositionRequest position =
                    request.sleeve() == null ? null : request.sleeve().get(assetClass.name());
            positions.put(assetClass, SleevePosition.of(assetClass,
                    Money.ofCents(position == null ? 0L : position.marketValueCents()),
                    Rate.ofRaw(position == null ? 0L : position.haircutRaw())));
        }

        List<Investor> investors = new ArrayList<>();
        if (request.holdings() != null) {
            request.holdings().forEach(holding ->
                    investors.add(Investor.of(holding.investorId(), Units.ofMicro(holding.unitsMicro()))));
        }

        return Fund.of(request.fundId(), Money.ofCents(request.illiquidBookCents()),
                new Sleeve(positions), investors);
    }

    public record FundView(
            String fundId,
            String currency,
            ApiDtos.UnitsView unitsOutstanding,
            ApiDtos.MoneyView illiquidBookValue,
            Map<String, SleeveView> sleeve,
            ApiDtos.MoneyView nav,
            String navPerUnit,
            List<HoldingView> holdings) {

        public static FundView of(Fund fund) {
            Map<String, SleeveView> sleeve = new java.util.LinkedHashMap<>();
            for (AssetClass assetClass : AssetClass.values()) {
                SleevePosition position = fund.sleeve().positions().get(assetClass);
                sleeve.put(assetClass.name(), new SleeveView(
                        ApiDtos.MoneyView.of(position == null ? Money.ZERO : position.marketValue()),
                        ApiDtos.RateView.of(position == null ? Rate.ZERO : position.haircut()),
                        ApiDtos.MoneyView.of(position == null ? Money.ZERO : position.fundableValue())));
            }
            return new FundView(
                    fund.id(), "USD",
                    ApiDtos.UnitsView.of(fund.unitsOutstanding()),
                    ApiDtos.MoneyView.of(fund.illiquidBookValue()),
                    sleeve,
                    ApiDtos.MoneyView.of(fund.nav()),
                    fund.unitsOutstanding().isPositive() ? fund.navPerUnit().toPlainString() : "0.000000",
                    fund.investorsInIdOrder().stream()
                            .map(investor -> new HoldingView(investor.id(),
                                    ApiDtos.UnitsView.of(investor.holding())))
                            .toList());
        }
    }

    public record SleeveView(
            ApiDtos.MoneyView marketValue, ApiDtos.RateView haircut, ApiDtos.MoneyView fundableValue) {
    }

    public record HoldingView(String investorId, ApiDtos.UnitsView units) {
    }

    public record PeriodView(
            String periodId,
            String fundId,
            String dealingDate,
            String cutoffAt,
            String paymentDate,
            String state,
            int policyVersion,
            ApiDtos.MoneyView strikeNav,
            String navPerUnit,
            boolean navLocked) {

        public static PeriodView of(io.sovereign.app.projection.DealingPeriodRow row) {
            return new PeriodView(
                    row.periodId(), row.fundId(), row.dealingDate().toString(),
                    row.cutoffAt().toString(), row.paymentDate().toString(),
                    row.state().name(), row.policyVersion(),
                    row.strikeNav().map(ApiDtos.MoneyView::of).orElse(null),
                    row.navPerUnit().map(nav -> nav.toPlainString()).orElse(null),
                    row.navLocked());
        }
    }
}
