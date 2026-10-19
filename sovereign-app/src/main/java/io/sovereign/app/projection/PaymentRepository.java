package io.sovereign.app.projection;

import io.sovereign.domain.money.Money;
import io.sovereign.domain.request.RequestStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * Payment instructions and their lifecycle.
 *
 * <p>{@code (period_id, request_id)} is unique and the instruction id is a deterministic hash of
 * exactly those two values plus a tag. Together they are the reason a crash between instructing
 * and recording cannot cause a second payment: the retry computes the same id, and the insert
 * collides instead of creating a new instruction.
 */
@Repository
public class PaymentRepository {

    private final JdbcClient jdbc;

    public PaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts the instruction if it does not exist, and returns whether this call created it. */
    public boolean instruct(String instructionId, String periodId, String requestId,
                            String investorId, Money amount) {
        int inserted = jdbc.sql("""
                        insert into payments (
                            instruction_id, period_id, request_id, investor_id, amount_cents,
                            status, instructed_at)
                        values (?, ?, ?, ?, ?, ?, now())
                        on conflict (instruction_id) do nothing
                        """)
                .params(instructionId, periodId, requestId, investorId, amount.cents(),
                        RequestStatus.PAYMENT_INSTRUCTED.name())
                .update();
        return inserted == 1;
    }

    /** A retry of a failed payment: the same instruction id, one more attempt. */
    public void retry(String instructionId) {
        jdbc.sql("""
                        update payments set status = ?, retry_count = retry_count + 1,
                                            instructed_at = now(), failure_reason = null
                        where instruction_id = ?
                        """)
                .params(RequestStatus.PAYMENT_INSTRUCTED.name(), instructionId)
                .update();
    }

    /**
     * Settles a payment, but only from {@code PAYMENT_INSTRUCTED}. A duplicate callback finds the
     * row already {@code SETTLED}, updates nothing and returns false, which is how T16 holds
     * without the caller having to remember to check first.
     */
    public boolean settle(String instructionId) {
        int updated = jdbc.sql("""
                        update payments set status = ?, settled_at = now()
                        where instruction_id = ? and status = ?
                        """)
                .params(RequestStatus.SETTLED.name(), instructionId,
                        RequestStatus.PAYMENT_INSTRUCTED.name())
                .update();
        return updated == 1;
    }

    public boolean fail(String instructionId, String reason) {
        int updated = jdbc.sql("""
                        update payments set status = ?, failure_reason = ?
                        where instruction_id = ? and status = ?
                        """)
                .params(RequestStatus.FAILED.name(), reason, instructionId,
                        RequestStatus.PAYMENT_INSTRUCTED.name())
                .update();
        return updated == 1;
    }

    public void hold(String instructionId) {
        jdbc.sql("update payments set status = ? where instruction_id = ?")
                .params(RequestStatus.HELD.name(), instructionId)
                .update();
    }

    public Optional<PaymentRow> find(String instructionId) {
        return jdbc.sql("select * from payments where instruction_id = ?")
                .param(instructionId)
                .query(PaymentRepository::mapRow)
                .optional();
    }

    public List<PaymentRow> findByPeriod(String periodId) {
        return jdbc.sql("select * from payments where period_id = ? order by instruction_id")
                .param(periodId)
                .query(PaymentRepository::mapRow)
                .list();
    }

    public List<PaymentRow> findByStatus(String periodId, RequestStatus status) {
        return jdbc.sql("""
                        select * from payments where period_id = ? and status = ?
                        order by instruction_id
                        """)
                .params(periodId, status.name())
                .query(PaymentRepository::mapRow)
                .list();
    }

    /**
     * The redemption payable balance: everything instructed, failed or held but not yet settled.
     * The §7 liability check compares this with the sum of unsettled payouts.
     */
    public Money unsettledLiability(String periodId) {
        Long cents = jdbc.sql("""
                        select coalesce(sum(amount_cents), 0) from payments
                        where period_id = ? and status <> ?
                        """)
                .params(periodId, RequestStatus.SETTLED.name())
                .query(Long.class)
                .single();
        return Money.ofCents(cents == null ? 0L : cents);
    }

    public Money settledTotal(String periodId) {
        Long cents = jdbc.sql("""
                        select coalesce(sum(amount_cents), 0) from payments
                        where period_id = ? and status = ?
                        """)
                .params(periodId, RequestStatus.SETTLED.name())
                .query(Long.class)
                .single();
        return Money.ofCents(cents == null ? 0L : cents);
    }

    public boolean allSettled(String periodId) {
        return jdbc.sql("""
                        select count(*) from payments where period_id = ? and status <> ?
                        """)
                .params(periodId, RequestStatus.SETTLED.name())
                .query(Integer.class)
                .single() == 0;
    }

    public record PaymentRow(
            String instructionId,
            String periodId,
            String requestId,
            String investorId,
            Money amount,
            RequestStatus status,
            int retryCount,
            Optional<String> failureReason) {
    }

    private static PaymentRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new PaymentRow(
                rs.getString("instruction_id"),
                rs.getString("period_id"),
                rs.getString("request_id"),
                rs.getString("investor_id"),
                Money.ofCents(rs.getLong("amount_cents")),
                RequestStatus.valueOf(rs.getString("status")),
                rs.getInt("retry_count"),
                Optional.ofNullable(rs.getString("failure_reason")));
    }
}
