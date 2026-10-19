package io.sovereign.app.command;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.DealingPeriodRow;
import io.sovereign.app.projection.PolicyRepository;
import io.sovereign.app.projection.RequestRepository;
import io.sovereign.domain.fund.Fund;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.SubscriptionRequest;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Reassembles a period's engine inputs from the event store and the request projection.
 *
 * <p>The opening fund comes from the snapshot on the {@code NavStruck} event, never from the live
 * fund projection. That distinction is what makes a closed period still replay: the live
 * projection is the fund as it is now, and a period that ran three quarters ago needs the fund as
 * it was then.
 *
 * <p>Both the orchestrator and the reconciliation service need these inputs, and they must be
 * identical in both — otherwise a period could close against one set of numbers and reconcile
 * against another. Hence one assembler rather than two copies.
 */
@Component
public class PeriodInputsAssembler {

    private final EventStore events;
    private final RequestRepository requests;
    private final PolicyRepository policies;
    private final FundSnapshotCodec snapshots;

    public PeriodInputsAssembler(EventStore events, RequestRepository requests,
                                 PolicyRepository policies, FundSnapshotCodec snapshots) {
        this.events = events;
        this.requests = requests;
        this.policies = policies;
        this.snapshots = snapshots;
    }

    public PeriodInputs assemble(DealingPeriodRow period) {
        return assemble(period, policies.require(period.policyVersion()));
    }

    /** The same inputs under a nominated policy, which is how a counterfactual is set up. */
    public PeriodInputs assemble(DealingPeriodRow period, Policy policy) {
        List<RedemptionRequest> redemptions = requests.findAccepted(period.periodId()).stream()
                .map(RequestRepository.RedemptionRow::toRequest)
                .toList();

        List<SubscriptionRequest> subscriptions = requests.findSubscriptions(period.periodId()).stream()
                .filter(row -> !"CANCELLED".equals(row.status()))
                .map(RequestRepository.SubscriptionRow::toRequest)
                .toList();

        return new PeriodInputs(period.periodId(), period.dealingDate(), openingFund(period),
                period.requireStrikeNav(), period.requireNavPerUnit(),
                redemptions, subscriptions, policy);
    }

    /** The fund as it stood when the NAV was struck, read back from the event that recorded it. */
    public Fund openingFund(DealingPeriodRow period) {
        String stream = NewEvent.periodStream(period.periodId());
        return events.readStream(stream).stream()
                .filter(event -> event.type() == EventType.NavStruck)
                // A corrected NAV appends a second NavStruck; the last one is the one that counts.
                .reduce((first, second) -> second)
                .map(event -> snapshots.read(event.payload()))
                .orElseThrow(() -> new SovereignException(SovereignProblem.NAV_NOT_STRUCK,
                        "period " + period.periodId() + " has no NavStruck event to snapshot from"));
    }
}
