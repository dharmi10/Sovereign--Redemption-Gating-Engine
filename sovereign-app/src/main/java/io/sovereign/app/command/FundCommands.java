package io.sovereign.app.command;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.eventstore.EventStore;
import io.sovereign.app.eventstore.EventType;
import io.sovereign.app.eventstore.NewEvent;
import io.sovereign.app.projection.FundRepository;
import io.sovereign.domain.fund.Fund;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Registering a fund and reading it back. Northbank is the only fund Sovereign models, but it is
 * registered through the same path any other would be.
 */
@Service
public class FundCommands {

    private final EventStore events;
    private final FundRepository funds;
    private final FundSnapshotCodec snapshots;

    public FundCommands(EventStore events, FundRepository funds, FundSnapshotCodec snapshots) {
        this.events = events;
        this.funds = funds;
        this.snapshots = snapshots;
    }

    @Transactional
    public Fund register(Fund fund, int policyVersion) {
        funds.save(fund);

        String stream = NewEvent.fundStream(fund.id());
        events.append(stream, List.of(NewEvent.of(stream, EventType.FundRegistered,
                snapshots.write(fund), policyVersion, "registerFund:" + fund.id())));

        return fund;
    }

    public Fund read(String fundId) {
        return funds.find(fundId).orElseThrow(() ->
                new SovereignException(SovereignProblem.FUND_NOT_FOUND, "no fund " + fundId)
                        .with("fundId", fundId));
    }
}
