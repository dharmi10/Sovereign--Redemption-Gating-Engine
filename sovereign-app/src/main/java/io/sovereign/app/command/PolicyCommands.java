package io.sovereign.app.command;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.PolicyRepository;
import io.sovereign.domain.digest.CanonicalJson;
import io.sovereign.domain.policy.AssetClass;
import io.sovereign.domain.policy.Policy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Publishing policy versions. Publishing is append-only in the strongest sense: the table has an
 * immutability trigger and this class has no update path, so "what were the rules in 2026Q4?" is
 * always answerable.
 */
@Service
public class PolicyCommands {

    private final EventStore events;
    private final PolicyRepository policies;

    public PolicyCommands(EventStore events, PolicyRepository policies) {
        this.events = events;
        this.policies = policies;
    }

    @Transactional
    public Policy publish(Policy policy) {
        if (policies.exists(policy.version())) {
            throw new SovereignException(SovereignProblem.POLICY_VERSION_EXISTS,
                    "policy version " + policy.version() + " is already published")
                    .with("version", policy.version());
        }

        policies.insert(policy);

        String stream = NewEvent.policyStream(policy.version());
        events.append(stream, List.of(NewEvent.of(stream, EventType.PolicyPublished,
                CanonicalJson.object()
                        .put("version", policy.version())
                        .put("redemptionCapRaw", policy.redemptionCap().raw())
                        .put("cashBufferRaw", policy.cashBuffer().raw())
                        .put("fairnessMode", policy.fairnessMode())
                        .put("minimumHoldingCents", policy.minimumHolding().cents())
                        .put("belowMinimumAfterProration", policy.belowMinimumAfterProration())
                        .put("coverageWarnRaw", policy.coverageWarn().raw())
                        .put("coverageGateRaw", policy.coverageGate().raw())
                        .put("maxPaymentRetries", policy.maxPaymentRetries())
                        .put("antiDilutionLevyRaw", policy.antiDilutionLevy().raw())
                        .put("haircutCashRaw", policy.haircutFor(AssetClass.CASH).raw())
                        .put("haircutTbillRaw", policy.haircutFor(AssetClass.TBILL).raw())
                        .put("haircutLiquidLoanRaw", policy.haircutFor(AssetClass.LIQUID_LOAN).raw())
                        .putStringArray("waterfall",
                                policy.waterfall().stream().map(AssetClass::name).toList()),
                policy.version(), "publishPolicy:" + policy.version())));

        return policy;
    }

    public Policy read(int version) {
        return policies.find(version).orElseThrow(() ->
                new SovereignException(SovereignProblem.POLICY_NOT_FOUND, "no policy version " + version)
                        .with("version", version));
    }

    public List<Policy> readAll() {
        return policies.findAll();
    }
}
