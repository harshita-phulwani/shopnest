package com.shopnest.order;

import static com.shopnest.common.Times.db;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.Refund;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Applies facts from the commerce, warehouse and dispute systems. This feed is the only source of
 * evidence: neither a customer's message nor a reviewer can change what happened to an order.
 */
public class CommerceEvents {
    private static final Set<String> UNIT_EVENTS = Set.of("UNIT_RECEIVED", "UNIT_DAMAGE_CONFIRMED", "LICENCE_ACTIVATED");
    private final JdbcTemplate db;
    private final Tx tx;
    private final Ledger ledger;
    private final AuditService audit;

    public CommerceEvents(JdbcTemplate db, Tx tx, Ledger ledger, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.ledger = ledger;
        this.audit = audit;
    }

    public record Event(String source, String eventId, String orderId, long sequence, String kind, String unit) {}

    public Optional<Long> nextSequence(String orderId) {
        return db.query("SELECT feed_sequence + 1 FROM orders WHERE id = ?", (rs, i) -> rs.getLong(1), orderId).stream().findFirst();
    }

    /** Returns APPLIED, DUPLICATE, STALE, FROZEN, INVALID or UNKNOWN_ORDER. */
    public String apply(Event e) {
        return tx.call(() -> {
            List<String> owner = db.query("SELECT customer_id FROM orders WHERE id = ?", (rs, i) -> rs.getString(1), e.orderId());
            if (owner.isEmpty()) {
                return "UNKNOWN_ORDER";
            }
            ledger.lockGuard(owner.get(0));
            OrderFacts order = ledger.lockOrder(owner.get(0), e.orderId()).orElseThrow();
            int seen = db.queryForObject("SELECT COUNT(*) FROM commerce_event WHERE source = ? AND event_id = ?",
                    Integer.class, e.source(), e.eventId());
            if (seen > 0) {
                return "DUPLICATE";
            }
            String result = e.sequence() <= order.feedSequence() ? "STALE" : change(e, order);
            db.update("INSERT INTO commerce_event (source, event_id, order_id, sequence, kind, applied) VALUES (?, ?, ?, ?, ?, ?)",
                    e.source(), e.eventId(), e.orderId(), e.sequence(), e.kind(), result.equals("APPLIED"));
            audit.event(Actor.COMMERCE, "order.event", e.orderId(), null, result, e.kind(), Map.of("sequence", e.sequence()));
            return result;
        });
    }

    private String change(Event e, OrderFacts order) {
        if (e.sequence() > order.feedSequence() + 1) {
            // A missing event could be a dispute or a refund made elsewhere. Stop until someone reconciles.
            ledger.freeze(order.id());
            db.update("UPDATE orders SET feed_sequence = ?, version = version + 1 WHERE id = ?", e.sequence(), order.id());
            return "FROZEN";
        }
        Instant now = Times.now(db);
        int changed = switch (e.kind()) {
            case "SHIPPED" -> db.update("UPDATE orders SET status = 'SHIPPED', shipped_at = ? WHERE id = ? AND status = 'PAID'", db(now), order.id());
            case "DELIVERED" -> db.update("UPDATE orders SET status = 'DELIVERED', delivered_at = ? WHERE id = ? AND status = 'SHIPPED'", db(now), order.id());
            case "CANCELLED" -> db.update("UPDATE orders SET status = 'CANCELLED' WHERE id = ? AND status = 'PAID'", order.id());
            case "DISPUTE_OPENED" -> db.update("UPDATE orders SET dispute_open = TRUE WHERE id = ?", order.id());
            case "DISPUTE_CLOSED" -> db.update("UPDATE orders SET dispute_open = FALSE WHERE id = ?", order.id());
            case "UNIT_RECEIVED" -> db.update("UPDATE order_unit SET evidence = 'RECEIVED' WHERE order_id = ? AND alias = ? AND evidence = 'NONE'", order.id(), e.unit());
            case "UNIT_DAMAGE_CONFIRMED" -> db.update("UPDATE order_unit SET evidence = 'DAMAGE_CONFIRMED' WHERE order_id = ? AND alias = ?", order.id(), e.unit());
            case "LICENCE_ACTIVATED" -> db.update("""
                    UPDATE order_unit u SET activated = TRUE FROM catalog_item t
                     WHERE u.order_id = ? AND u.alias = ? AND t.title_code = u.title_code AND t.category = 'DIGITAL'""", order.id(), e.unit());
            default -> 0;
        };
        if (changed != 1 || (UNIT_EVENTS.contains(e.kind()) && e.unit() == null)) {
            return "INVALID";
        }
        db.update("UPDATE orders SET feed_sequence = ?, version = version + 1, last_update_at = ? WHERE id = ?",
                e.sequence(), db(now), order.id());
        if (e.kind().equals("DISPUTE_OPENED")) {
            Optional<Refund> active = ledger.activeRefund(order.id()).filter(Refund::unsent);
            active.ifPresent(r -> ledger.cancelUnsent(ledger.lockRefund(r.rid()), "DISPUTE_OPEN", "INVALIDATED", Actor.COMMERCE));
        }
        return "APPLIED";
    }
}
