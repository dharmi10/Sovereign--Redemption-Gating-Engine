package io.sovereign.app.query;

import io.sovereign.app.api.SovereignException;
import io.sovereign.app.api.SovereignProblem;
import io.sovereign.app.command.PeriodInputsAssembler;
import io.sovereign.app.projection.DealingPeriodRow;
import io.sovereign.app.projection.PeriodRepository;
import io.sovereign.app.projection.PolicyRepository;
import io.sovereign.domain.dilution.DilutionReport;
import io.sovereign.domain.period.CounterfactualDiff;
import io.sovereign.domain.period.DealingPeriodEngine;
import io.sovereign.domain.period.PeriodInputs;
import io.sovereign.domain.period.PeriodReplay;
import io.sovereign.domain.period.PeriodResult;
import io.sovereign.domain.period.PeriodState;
import io.sovereign.domain.period.ReplayOutcome;
import io.sovereign.domain.policy.Policy;
import io.sovereign.domain.statement.AllocationStatement;
import io.sovereign.domain.statement.Statements;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only queries. Nothing here appends an event or writes a projection, which is what makes a
 * replay safe to run against a live system: it rebuilds the period in an isolated, in-memory
 * context from recorded inputs and compares digests.
 */
@Service
public class PeriodQueryService {

    private final PeriodRepository periods;
    private final PolicyRepository policies;
    private final PeriodInputsAssembler inputs;

    public PeriodQueryService(PeriodRepository periods, PolicyRepository policies,
                              PeriodInputsAssembler inputs) {
        this.periods = periods;
        this.policies = policies;
        this.inputs = inputs;
    }

    @Transactional(readOnly = true)
    public PeriodResult result(String periodId) {
        DealingPeriodRow period = require(periodId);
        if (!period.isPriced()) {
            throw new SovereignException(SovereignProblem.NAV_NOT_STRUCK, periodId)
                    .with("periodId", periodId);
        }
        return DealingPeriodEngine.run(inputs.assemble(period));
    }

    @Transactional(readOnly = true)
    public AllocationStatement statement(String periodId, String investorId) {
        DealingPeriodRow period = require(periodId);
        PeriodResult result = result(periodId);
        Policy policy = policies.require(period.policyVersion());

        if (result.allocationsFor(investorId).isEmpty()) {
            throw new SovereignException(SovereignProblem.REQUEST_NOT_FOUND,
                    "investor " + investorId + " has no request in period " + periodId)
                    .with("periodId", periodId)
                    .with("investorId", investorId);
        }
        return Statements.forInvestor(result, investorId, policy);
    }

    @Transactional(readOnly = true)
    public DilutionReport dilution(String periodId) {
        return result(periodId).dilution();
    }

    /**
     * Replays a closed period and compares both digests with the stored ones. Only a closed
     * period may be replayed: an open one has no final inputs to replay from.
     */
    @Transactional(readOnly = true)
    public ReplayOutcome replay(String periodId) {
        DealingPeriodRow period = requireClosed(periodId);
        PeriodRepository.StoredDigests stored = periods.findDigests(periodId)
                .orElseThrow(() -> new SovereignException(SovereignProblem.PERIOD_NOT_FOUND,
                        "period " + periodId + " has no stored result to replay against"));

        return PeriodReplay.replay(inputs.assemble(period), stored.inputDigest(), stored.resultDigest());
    }

    /**
     * The counterfactual of §7: the same recorded inputs under a different policy version, diffed
     * per investor and at period level. Writes nothing.
     */
    @Transactional(readOnly = true)
    public CounterfactualDiff counterfactual(String periodId, int otherPolicyVersion) {
        DealingPeriodRow period = requireClosed(periodId);
        Policy other = policies.find(otherPolicyVersion).orElseThrow(() ->
                new SovereignException(SovereignProblem.POLICY_NOT_FOUND,
                        "no policy version " + otherPolicyVersion)
                        .with("policyVersion", otherPolicyVersion));

        PeriodInputs recorded = inputs.assemble(period);
        return PeriodReplay.counterfactual(recorded, other);
    }

    public DealingPeriodRow require(String periodId) {
        return periods.find(periodId).orElseThrow(() ->
                new SovereignException(SovereignProblem.PERIOD_NOT_FOUND, periodId)
                        .with("periodId", periodId));
    }

    private DealingPeriodRow requireClosed(String periodId) {
        DealingPeriodRow period = require(periodId);
        if (period.state() != PeriodState.CLOSED) {
            throw new SovereignException(SovereignProblem.PERIOD_NOT_CLOSED,
                    "period " + periodId + " is " + period.state() + "; only a closed period can be replayed")
                    .with("periodId", periodId)
                    .with("state", period.state().name());
        }
        return period;
    }
}
