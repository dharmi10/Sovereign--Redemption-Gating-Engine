package io.sovereign.app.api;

import io.sovereign.app.command.PolicyCommands;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Rate;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.BelowMinimumAction;
import io.sovereign.domain.policy.FairnessMode;
import io.sovereign.domain.policy.Policy;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Publishing and reading policy versions.
 */
@RestController
@RequestMapping("/policies")
public class PolicyController {

    private final PolicyCommands commands;
    private final Idempotent idempotent;

    public PolicyController(PolicyCommands commands, Idempotent idempotent) {
        this.commands = commands;
        this.idempotent = idempotent;
    }

    @PostMapping
    public PolicyView publish(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ApiDtos.PublishPolicyRequest request) {

        return idempotent.execute(idempotencyKey, "POST /policies", request, PolicyView.class,
                () -> PolicyView.of(commands.publish(toPolicy(request)))).body();
    }

    @GetMapping("/{version}")
    public PolicyView read(@PathVariable int version) {
        return PolicyView.of(commands.read(version));
    }

    @GetMapping
    public List<PolicyView> readAll() {
        return commands.readAll().stream().map(PolicyView::of).toList();
    }

    private static Policy toPolicy(ApiDtos.PublishPolicyRequest request) {
        Policy.Builder builder = Policy.builder(request.version())
                .redemptionCap(Rate.ofRaw(request.redemptionCapRaw()))
                .cashBuffer(Rate.ofRaw(request.cashBufferRaw()))
                .minimumHolding(Money.ofCents(request.minimumHoldingCents()))
                .coverageWarn(Rate.ofRaw(request.coverageWarnRaw()))
                .coverageGate(Rate.ofRaw(request.coverageGateRaw()))
                .maxPaymentRetries(request.maxPaymentRetries())
                .antiDilutionLevy(Rate.ofRaw(request.antiDilutionLevyRaw()));

        if (request.fairnessMode() != null) {
            builder.fairnessMode(FairnessMode.valueOf(request.fairnessMode()));
        }
        if (request.belowMinimumAfterProration() != null) {
            builder.belowMinimumAfterProration(
                    BelowMinimumAction.valueOf(request.belowMinimumAfterProration()));
        }
        if (request.waterfall() != null && !request.waterfall().isEmpty()) {
            builder.waterfall(request.waterfall().stream().map(AssetClass::valueOf).toList());
        }
        if (request.haircutsRaw() != null && !request.haircutsRaw().isEmpty()) {
            Map<AssetClass, Rate> haircuts = new EnumMap<>(AssetClass.class);
            for (AssetClass assetClass : AssetClass.values()) {
                Long raw = request.haircutsRaw().get(assetClass.name());
                haircuts.put(assetClass, Rate.ofRaw(raw == null ? 0L : raw));
            }
            builder.haircuts(haircuts);
        }
        return builder.build();
    }

    /** A policy as it crosses the wire: raw integers, plus a readable rendering of each rate. */
    public record PolicyView(
            int version,
            ApiDtos.RateView redemptionCap,
            ApiDtos.RateView cashBuffer,
            List<String> waterfall,
            Map<String, ApiDtos.RateView> haircuts,
            String fairnessMode,
            ApiDtos.MoneyView minimumHolding,
            String belowMinimumAfterProration,
            ApiDtos.RateView coverageWarn,
            ApiDtos.RateView coverageGate,
            int maxPaymentRetries,
            ApiDtos.RateView antiDilutionLevy) {

        public static PolicyView of(Policy policy) {
            Map<String, ApiDtos.RateView> haircuts = new java.util.LinkedHashMap<>();
            for (AssetClass assetClass : AssetClass.values()) {
                haircuts.put(assetClass.name(), ApiDtos.RateView.of(policy.haircutFor(assetClass)));
            }
            return new PolicyView(
                    policy.version(),
                    ApiDtos.RateView.of(policy.redemptionCap()),
                    ApiDtos.RateView.of(policy.cashBuffer()),
                    policy.waterfall().stream().map(AssetClass::name).toList(),
                    haircuts,
                    policy.fairnessMode().name(),
                    ApiDtos.MoneyView.of(policy.minimumHolding()),
                    policy.belowMinimumAfterProration().name(),
                    ApiDtos.RateView.of(policy.coverageWarn()),
                    ApiDtos.RateView.of(policy.coverageGate()),
                    policy.maxPaymentRetries(),
                    ApiDtos.RateView.of(policy.antiDilutionLevy()));
        }
    }
}
