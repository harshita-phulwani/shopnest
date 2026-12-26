package com.shopnest.approval;

import static com.shopnest.common.Times.db;

import com.shopnest.common.Hashes;
import com.shopnest.common.Ids;
import com.shopnest.common.Json;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.Refund;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/** Creates approval tickets and assigns reviewers. It has no way to approve one. */
public class TicketDesk {
    static final Duration LIFETIME = Duration.ofHours(72);
    private final JdbcTemplate db;
    private final Ledger ledger;

    public TicketDesk(JdbcTemplate db, Ledger ledger) {
        this.db = db;
        this.ledger = ledger;
    }

    /** request_approval. Runs inside the admission transaction, so a ticket never exists without its hold. */
    public String open(Refund refund, OrderFacts order, String reason, int votes, Instant t) {
        String id = Ids.next("T");
        db.update("""
                INSERT INTO ticket (id, rid, customer_id, digest, required_votes, state, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?)""",
                id, refund.rid(), refund.customerId(), digest(refund, order, reason), votes, db(t), db(t.plus(LIFETIME)));
        assign(id);
        return id;
    }

    /**
     * Fills empty seats with random active approvers who have no recorded conflict with the customer.
     * Reviewers cannot pick their own work. Seats held by someone who has since left are not counted.
     */
    public void assign(String ticketId) {
        db.update("""
                INSERT INTO ticket_assignment (ticket_id, staff_id)
                SELECT t.id, s.id FROM ticket t JOIN staff s ON s.active AND 'APPROVER' = ANY (s.roles)
                 WHERE t.id = ?
                   AND NOT EXISTS (SELECT 1 FROM staff_conflict x WHERE x.staff_id = s.id AND x.customer_id = t.customer_id)
                   AND NOT EXISTS (SELECT 1 FROM ticket_assignment a WHERE a.ticket_id = t.id AND a.staff_id = s.id)
                 ORDER BY random()
                 LIMIT (SELECT GREATEST(0, k.required_votes - (SELECT COUNT(*) FROM ticket_assignment a
                                                                JOIN staff p ON p.id = a.staff_id AND p.active
                                                               WHERE a.ticket_id = k.id))
                          FROM ticket k WHERE k.id = ?)""", ticketId, ticketId);
    }

    /** Binds a vote to every fact the reviewer saw. Any change produces a different digest. */
    public String digest(Refund refund, OrderFacts order, String reason) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("rid", refund.rid());
        facts.put("customer", refund.customerId());
        facts.put("payment", refund.paymentId());
        facts.put("order", refund.orderId());
        facts.put("orderVersion", order.version());
        facts.put("lines", ledger.lines(refund.rid()));
        facts.put("reason", reason);
        facts.put("amountPaise", refund.amountPaise());
        facts.put("destination", "ORIGINAL_PAYMENT");
        facts.put("rules", refund.rulesDigest());
        return Hashes.sha256(Json.write(facts));
    }

    public Optional<String> refFor(String rid) {
        List<String> ids = db.query("SELECT id FROM ticket WHERE rid = ?", (rs, i) -> rs.getString(1), rid);
        return ids.stream().findFirst();
    }
}
