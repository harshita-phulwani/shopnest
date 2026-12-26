package com.shopnest.support;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Ids;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** Facts-only cases for people. A case holds codes and references, never what the customer typed. */
public class CaseService {
    private final JdbcTemplate db;
    private final Tx tx;
    private final AuditService audit;

    public CaseService(JdbcTemplate db, Tx tx, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.audit = audit;
    }

    public record Case(String id, String kind, String customer, String orderId, String reasonCode, String locale,
                       String state, Instant createdAt) {}

    /** One open case per customer, order and kind. Asking again returns the same reference. */
    public String open(String kind, String customerId, String orderId, String reasonCode, String locale) {
        String order = orderId == null ? "" : orderId;
        return tx.call(() -> {
            String id = Ids.next("C");
            int added = db.update("""
                    INSERT INTO support_case (id, kind, customer_id, order_id, reason_code, locale, state)
                    VALUES (?, ?, ?, ?, ?, ?, 'OPEN')
                    ON CONFLICT (customer_id, order_id, kind) WHERE state = 'OPEN' DO NOTHING""",
                    id, kind, customerId, order, reasonCode, locale);
            if (added == 0) {
                List<String> existing = db.query("""
                        SELECT id FROM support_case
                         WHERE customer_id = ? AND order_id = ? AND kind = ? AND state = 'OPEN'""",
                        (rs, i) -> rs.getString(1), customerId, order, kind);
                if (!existing.isEmpty()) {
                    return existing.get(0);
                }
                throw new org.springframework.dao.ConcurrencyFailureException("Case closed while reopening");
            }
            audit.event(Actor.customer(customerId), "case.open", orderId, null, "OPEN", reasonCode,
                    Map.of("caseId", id, "kind", kind));
            return id;
        });
    }

    public List<Case> list() {
        return db.query("SELECT * FROM support_case ORDER BY state DESC, created_at DESC LIMIT 100",
                (rs, i) -> new Case(rs.getString("id"), rs.getString("kind"), audit.alias(rs.getString("customer_id")),
                        rs.getString("order_id"), rs.getString("reason_code"), rs.getString("locale"),
                        rs.getString("state"), Times.get(rs, "created_at")));
    }

    public boolean close(String staffId, String caseId) {
        return tx.call(() -> {
            int closed = db.update("UPDATE support_case SET state = 'CLOSED', closed_by = ? WHERE id = ? AND state = 'OPEN'",
                    staffId, caseId);
            if (closed == 1) {
                audit.event(Actor.staff(staffId), "case.close", null, null, "CLOSED", null, Map.of("caseId", caseId));
            }
            return closed == 1;
        });
    }
}
