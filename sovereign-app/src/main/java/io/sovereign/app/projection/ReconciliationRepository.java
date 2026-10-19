package io.sovereign.app.projection;

import io.sovereign.app.recon.BreakType;
import io.sovereign.app.recon.ReconciliationBreak;
import io.sovereign.domain.recon.CheckResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Stores check outcomes and breaks so that {@code GET /reconciliations/{periodId}} answers from a
 * record rather than by re-deriving, and so a break's age survives a restart.
 */
@Repository
public class ReconciliationRepository {

    private final JdbcClient jdbc;

    public ReconciliationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void saveCheck(String periodId, CheckResult check) {
        jdbc.sql("""
                        insert into reconciliation_checks (
                            period_id, check_name, passed, expected, actual, detail, run_at)
                        values (?, ?, ?, ?, ?, ?, now())
                        on conflict (period_id, check_name) do update set
                            passed = excluded.passed,
                            expected = excluded.expected,
                            actual = excluded.actual,
                            detail = excluded.detail,
                            run_at = now()
                        """)
                .params(periodId, check.name(), check.passed(), check.expected(),
                        check.actual(), check.detail())
                .update();
    }

    public List<CheckResult> findChecks(String periodId) {
        return jdbc.sql("""
                        select check_name, passed, expected, actual, detail
                        from reconciliation_checks where period_id = ? order by check_name
                        """)
                .param(periodId)
                .query((rs, rowNum) -> new CheckResult(
                        rs.getString(1), rs.getBoolean(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)))
                .list();
    }

    /**
     * Raises a break, or ages an existing one. The break id is deterministic, so a difference that
     * is still there on the next run keeps its first-seen date and its age goes up.
     */
    public void raise(ReconciliationBreak raised, LocalDate asOf) {
        Optional<ReconciliationBreak> existing = find(raised.breakId());
        if (existing.isPresent()) {
            ReconciliationBreak current = existing.get();
            if (current.isOpen()) {
                int age = io.sovereign.domain.period.BusinessDays.between(current.firstSeenDate(), asOf);
                jdbc.sql("""
                                update reconciliation_breaks set
                                    internal_value = ?, external_value = ?, difference = ?,
                                    break_type = ?, age_days = ?
                                where break_id = ?
                                """)
                        .params(raised.internalValue(), raised.externalValue(), raised.difference(),
                                raised.type().name(), age, raised.breakId())
                        .update();
            }
            return;
        }

        jdbc.sql("""
                        insert into reconciliation_breaks (
                            break_id, period_id, break_type, source, investor_id, reference,
                            internal_value, external_value, difference, status, first_seen_date, age_days)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                        """)
                .params(raised.breakId(), raised.periodId(), raised.type().name(), raised.source(),
                        raised.investorId().orElse(null), raised.reference().orElse(null),
                        raised.internalValue(), raised.externalValue(), raised.difference(),
                        ReconciliationBreak.Status.OPEN.name(), asOf)
                .update();
    }

    /** Clears a break. A timing break clears itself here the moment what it was waiting on settles. */
    public void clear(String breakId, LocalDate asOf) {
        jdbc.sql("""
                        update reconciliation_breaks set status = ?, cleared_date = ?
                        where break_id = ? and status = ?
                        """)
                .params(ReconciliationBreak.Status.CLEARED.name(), asOf, breakId,
                        ReconciliationBreak.Status.OPEN.name())
                .update();
    }

    public Optional<ReconciliationBreak> find(String breakId) {
        return jdbc.sql("select * from reconciliation_breaks where break_id = ?")
                .param(breakId)
                .query(ReconciliationRepository::mapRow)
                .optional();
    }

    public List<ReconciliationBreak> findBreaks(String periodId) {
        return jdbc.sql("select * from reconciliation_breaks where period_id = ? order by break_id")
                .param(periodId)
                .query(ReconciliationRepository::mapRow)
                .list();
    }

    public List<ReconciliationBreak> findOpenBreaks(String periodId) {
        return jdbc.sql("""
                        select * from reconciliation_breaks
                        where period_id = ? and status = ? order by break_id
                        """)
                .params(periodId, ReconciliationBreak.Status.OPEN.name())
                .query(ReconciliationRepository::mapRow)
                .list();
    }

    private static ReconciliationBreak mapRow(ResultSet rs, int rowNum) throws SQLException {
        java.sql.Date cleared = rs.getDate("cleared_date");
        return new ReconciliationBreak(
                rs.getString("break_id"),
                rs.getString("period_id"),
                BreakType.valueOf(rs.getString("break_type")),
                rs.getString("source"),
                Optional.ofNullable(rs.getString("investor_id")),
                Optional.ofNullable(rs.getString("reference")),
                rs.getLong("internal_value"),
                rs.getLong("external_value"),
                rs.getLong("difference"),
                ReconciliationBreak.Status.valueOf(rs.getString("status")),
                rs.getDate("first_seen_date").toLocalDate(),
                rs.getInt("age_days"),
                cleared == null ? Optional.empty() : Optional.of(cleared.toLocalDate()));
    }
}
