package com.shopnest.ops;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Tx;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** The payment stop. One person can stop, two different people are needed to resume. */
public class ControlService {
    private final JdbcTemplate db;
    private final Tx tx;
    private final AuditService audit;

    public ControlService(JdbcTemplate db, Tx tx, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.audit = audit;
    }

    public record Status(boolean paymentsEnabled, long controlEpoch, long policyEpoch, boolean policyDirty,
                         String resumeRequestedBy, long unresolved, long waitingToSend, long oldestUnresolvedSeconds,
                         long unassignedTickets) {}

    public Status status() {
        return db.queryForObject("""
                SELECT c.*,
                       (SELECT COUNT(*) FROM refund WHERE state IN ('SENDING', 'UNKNOWN', 'PENDING_PROVIDER')) AS unresolved,
                       (SELECT COUNT(*) FROM outbox WHERE state = 'READY') AS waiting,
                       (SELECT COALESCE(EXTRACT(EPOCH FROM now() - MIN(sent_at)), 0)::BIGINT FROM refund
                         WHERE state IN ('SENDING', 'UNKNOWN', 'PENDING_PROVIDER')) AS oldest,
                       (SELECT COUNT(*) FROM ticket t WHERE t.state IN ('PENDING', 'PART_VOTED') AND t.required_votes >
                           (SELECT COUNT(*) FROM ticket_assignment a WHERE a.ticket_id = t.id)) AS unassigned
                  FROM control_state c WHERE id = 1""",
                (rs, i) -> new Status(rs.getBoolean("payments_enabled"), rs.getLong("control_epoch"), rs.getLong("policy_epoch"),
                        rs.getBoolean("policy_dirty"), rs.getString("resume_by"), rs.getLong("unresolved"),
                        rs.getLong("waiting"), rs.getLong("oldest"), rs.getLong("unassigned")));
    }

    /** Takes effect once running admissions and send decisions commit. No new one can start after that. */
    public Status stop(String staffId) {
        tx.run(() -> {
            db.query("SELECT 1 FROM control_state WHERE id = 1 FOR UPDATE", rs -> {});
            db.update("UPDATE control_state SET payments_enabled = FALSE, resume_by = NULL, control_epoch = control_epoch + 1 WHERE id = 1");
            audit.event(Actor.staff(staffId), "control.stop", null, null, "PAYMENTS_OFF", null, Map.of());
        });
        return status();
    }

    /** First call records the request, a second person's call reopens payments. */
    public Status resume(String staffId) {
        tx.run(() -> {
            List<String> first = db.query("SELECT resume_by FROM control_state WHERE id = 1 AND NOT payments_enabled FOR UPDATE",
                    (rs, i) -> rs.getString(1));
            if (first.isEmpty()) {
                return;
            }
            boolean second = first.get(0) != null && !first.get(0).equals(staffId);
            if (second) {
                db.update("UPDATE control_state SET payments_enabled = TRUE, resume_by = NULL, control_epoch = control_epoch + 1 WHERE id = 1");
            } else {
                db.update("UPDATE control_state SET resume_by = ? WHERE id = 1", staffId);
            }
            audit.event(Actor.staff(staffId), "control.resume", null, null, second ? "PAYMENTS_ON" : "FIRST_APPROVAL", null, Map.of());
        });
        return status();
    }
}
