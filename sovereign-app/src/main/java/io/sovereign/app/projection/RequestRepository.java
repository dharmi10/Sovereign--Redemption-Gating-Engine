package io.sovereign.app.projection;

import io.sovereign.domain.allocation.Allocation;
import io.sovereign.domain.allocation.RemainderDisposition;
import io.sovereign.domain.money.Money;
import io.sovereign.domain.money.Units;
import io.sovereign.domain.request.RedemptionRequest;
import io.sovereign.domain.request.RejectReason;
import io.sovereign.domain.request.RequestStatus;
import io.sovereign.domain.request.RequestTier;
import io.sovereign.domain.request.SubscriptionRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Redemption and subscription requests.
 *
 * <p>The {@code (period_id, client_request_id)} unique constraint is the database's half of the
 * idempotency contract: even if two concurrent calls both pass the application-level check, only
 * one row survives.
 */
@Repository
public class RequestRepository {

    private final JdbcClient jdbc;

    public RequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // --- redemptions ----------------------------------------------------------------------

    public void insertRedemption(String periodId, RedemptionRequest request, Instant receivedAt,
                                 RequestStatus status, RejectReason rejectReason) {
        jdbc.sql("""
                        insert into redemption_requests (
                            request_id, client_request_id, period_id, investor_id, requested_units,
                            received_sequence, received_at, tier, full_exit, status, reject_reason)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict (request_id) do nothing
                        """)
                .params(request.requestId(), request.clientRequestId(), periodId, request.investorId(),
                        request.requestedUnits().microUnits(), request.receivedSequence(),
                        java.sql.Timestamp.from(receivedAt), request.tier().name(), request.fullExit(),
                        status.name(), rejectReason == null ? null : rejectReason.name())
                .update();
    }

    public void updateStatus(String requestId, RequestStatus status) {
        jdbc.sql("update redemption_requests set status = ? where request_id = ?")
                .params(status.name(), requestId)
                .update();
    }

    public void saveAllocation(Allocation allocation, RequestStatus status) {
        jdbc.sql("""
                        update redemption_requests set
                            allocated_units = ?, payout_cents = ?, levy_cents = ?,
                            remainder_units = ?, disposition = ?, status = ?
                        where request_id = ?
                        """)
                .params(allocation.allocatedUnits().microUnits(), allocation.payout().cents(),
                        allocation.levy().cents(),
                        allocation.remainderUnits().microUnits(), allocation.disposition().name(),
                        status.name(), allocation.requestId())
                .update();
    }

    public Optional<RedemptionRow> findRedemption(String requestId) {
        return jdbc.sql("select * from redemption_requests where request_id = ?")
                .param(requestId)
                .query(RequestRepository::mapRedemption)
                .optional();
    }

    public Optional<RedemptionRow> findByClientRequestId(String periodId, String clientRequestId) {
        return jdbc.sql("""
                        select * from redemption_requests
                        where period_id = ? and client_request_id = ?
                        """)
                .params(periodId, clientRequestId)
                .query(RequestRepository::mapRedemption)
                .optional();
    }

    /** Accepted requests of a period, in request-id order: the engine's input book. */
    public List<RedemptionRow> findAccepted(String periodId) {
        return jdbc.sql("""
                        select * from redemption_requests
                        where period_id = ? and status not in (?, ?)
                        order by request_id
                        """)
                .params(periodId, RequestStatus.REQUESTED.name(), RequestStatus.REJECTED.name())
                .query(RequestRepository::mapRedemption)
                .list();
    }

    public List<RedemptionRow> findByPeriod(String periodId) {
        return jdbc.sql("select * from redemption_requests where period_id = ? order by request_id")
                .param(periodId)
                .query(RequestRepository::mapRedemption)
                .list();
    }

    public List<RedemptionRow> findByStatus(String periodId, RequestStatus status) {
        return jdbc.sql("""
                        select * from redemption_requests
                        where period_id = ? and status = ? order by request_id
                        """)
                .params(periodId, status.name())
                .query(RequestRepository::mapRedemption)
                .list();
    }

    /** Units already reserved against a holding by other pending requests in this period (T13). */
    public Units reservedUnits(String periodId, String investorId) {
        Long micro = jdbc.sql("""
                        select coalesce(sum(requested_units), 0) from redemption_requests
                        where period_id = ? and investor_id = ? and status in (?, ?, ?)
                        """)
                .params(periodId, investorId, RequestStatus.ACCEPTED.name(),
                        RequestStatus.ALLOCATED.name(), RequestStatus.FUNDED.name())
                .query(Long.class)
                .single();
        return Units.ofMicro(micro == null ? 0L : micro);
    }

    // --- subscriptions --------------------------------------------------------------------

    public void insertSubscription(String periodId, SubscriptionRequest request, String status) {
        jdbc.sql("""
                        insert into subscription_requests (
                            request_id, client_request_id, period_id, investor_id,
                            cash_cents, received_sequence, status)
                        values (?, ?, ?, ?, ?, ?, ?)
                        on conflict (request_id) do nothing
                        """)
                .params(request.requestId(), request.clientRequestId(), periodId, request.investorId(),
                        request.cash().cents(), request.receivedSequence(), status)
                .update();
    }

    public void recordIssuance(String requestId, Units unitsIssued, String status) {
        jdbc.sql("update subscription_requests set units_issued = ?, status = ? where request_id = ?")
                .params(unitsIssued.microUnits(), status, requestId)
                .update();
    }

    public List<SubscriptionRow> findSubscriptions(String periodId) {
        return jdbc.sql("select * from subscription_requests where period_id = ? order by request_id")
                .param(periodId)
                .query((rs, rowNum) -> new SubscriptionRow(
                        rs.getString("request_id"),
                        rs.getString("client_request_id"),
                        rs.getString("investor_id"),
                        Money.ofCents(rs.getLong("cash_cents")),
                        rs.getLong("received_sequence"),
                        rs.getString("status")))
                .list();
    }

    public Optional<SubscriptionRow> findSubscriptionByClientRequestId(String periodId, String clientRequestId) {
        return jdbc.sql("""
                        select * from subscription_requests
                        where period_id = ? and client_request_id = ?
                        """)
                .params(periodId, clientRequestId)
                .query((rs, rowNum) -> new SubscriptionRow(
                        rs.getString("request_id"),
                        rs.getString("client_request_id"),
                        rs.getString("investor_id"),
                        Money.ofCents(rs.getLong("cash_cents")),
                        rs.getLong("received_sequence"),
                        rs.getString("status")))
                .optional();
    }

    public long nextSequence(String periodId) {
        Long highest = jdbc.sql("""
                        select coalesce(max(received_sequence), 0) from (
                            select received_sequence from redemption_requests where period_id = ?
                            union all
                            select received_sequence from subscription_requests where period_id = ?
                        ) all_requests
                        """)
                .params(periodId, periodId)
                .query(Long.class)
                .single();
        return (highest == null ? 0L : highest) + 1L;
    }

    public record RedemptionRow(
            String requestId,
            String clientRequestId,
            String periodId,
            String investorId,
            Units requestedUnits,
            long receivedSequence,
            RequestTier tier,
            boolean fullExit,
            RequestStatus status,
            Optional<RejectReason> rejectReason,
            Optional<Units> allocatedUnits,
            Optional<Money> payout,
            Money levy,
            Optional<Units> remainderUnits,
            Optional<RemainderDisposition> disposition) {

        /**
         * What the rail is instructed for: the payout less the anti-dilution levy withheld from
         * it. The gross payout stays on the row, because that is the value of the units cancelled.
         */
        public Money netPayout() {
            return payout.orElse(Money.ZERO).minus(levy);
        }

        public RedemptionRequest toRequest() {
            return new RedemptionRequest(requestId, clientRequestId, investorId, requestedUnits,
                    receivedSequence, tier, fullExit);
        }
    }

    public record SubscriptionRow(
            String requestId,
            String clientRequestId,
            String investorId,
            Money cash,
            long receivedSequence,
            String status) {

        public SubscriptionRequest toRequest() {
            return new SubscriptionRequest(requestId, clientRequestId, investorId, cash, receivedSequence);
        }
    }

    private static RedemptionRow mapRedemption(ResultSet rs, int rowNum) throws SQLException {
        return new RedemptionRow(
                rs.getString("request_id"),
                rs.getString("client_request_id"),
                rs.getString("period_id"),
                rs.getString("investor_id"),
                Units.ofMicro(rs.getLong("requested_units")),
                rs.getLong("received_sequence"),
                RequestTier.valueOf(rs.getString("tier")),
                rs.getBoolean("full_exit"),
                RequestStatus.valueOf(rs.getString("status")),
                Optional.ofNullable(rs.getString("reject_reason")).map(RejectReason::valueOf),
                optionalUnits(rs, "allocated_units"),
                optionalMoney(rs, "payout_cents"),
                Money.ofCents(rs.getLong("levy_cents")),
                optionalUnits(rs, "remainder_units"),
                Optional.ofNullable(rs.getString("disposition")).map(RemainderDisposition::valueOf));
    }

    private static Optional<Units> optionalUnits(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? Optional.empty() : Optional.of(Units.ofMicro(value));
    }

    private static Optional<Money> optionalMoney(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? Optional.empty() : Optional.of(Money.ofCents(value));
    }
}
