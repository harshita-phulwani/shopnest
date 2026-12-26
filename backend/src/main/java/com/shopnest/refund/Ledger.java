package com.shopnest.refund;

import static com.shopnest.common.Times.db;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Times;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The only code that changes balances. Every method expects an open transaction, and every writer takes
 * locks in the same order: control, customer guard, order, capture, units (by alias), claim, refund, ticket.
 * Two refunds for one customer therefore always queue up behind the same guard row, even for different orders.
 */
public class Ledger {
    private final JdbcTemplate db;
    private final AuditService audit;

    public Ledger(JdbcTemplate db, AuditService audit) {
        this.db = db;
        this.audit = audit;
    }

    public record OrderFacts(String id, String customerId, String status, Instant placedAt, Instant shippedAt,
                             Instant deliveredAt, Instant lastUpdateAt, boolean disputeOpen, boolean frozen,
                             String termsVersion, long version, long feedSequence, String paymentId, int tenderCount,
                             boolean captured, long paidPaise, long refundedPaise, long heldPaise) {
        public long availablePaise() {
            return paidPaise - refundedPaise - heldPaise;
        }
    }

    public record UnitFacts(String alias, String titleCode, String titleEn, String titleHi, String category,
                            Boolean activated, String evidence, long netPaise, long refundedPaise, long heldPaise) {
        public long availablePaise() {
            return netPaise - refundedPaise - heldPaise;
        }
    }

    public record Line(String alias, long amountPaise) {}

    public record Refund(String rid, String claimId, String customerId, String orderId, String paymentId, String route,
                         String routeReason, long amountPaise, String state, String closedReason, String idempotencyKey,
                         String payloadDigest, String rulesDigest, String providerRef, Instant createdAt,
                         Instant updatedAt, Instant sentAt, int checks) {
        public boolean unsent() {
            return state.equals("AWAIT_REVIEW") || state.equals("READY");
        }

        public boolean terminal() {
            return state.equals("SUCCESS") || state.equals("FAILED_FINAL") || state.equals("CANCELLED");
        }
    }

    public record Control(boolean paymentsEnabled, long controlEpoch) {}

    private static final String ORDER_SQL = """
            SELECT o.id, o.customer_id, o.status, o.placed_at, o.shipped_at, o.delivered_at, o.last_update_at,
                   o.dispute_open, o.frozen, o.terms_version, o.version, o.feed_sequence,
                   c.payment_id, c.tender_count, c.captured, c.paid_paise, c.refunded_paise, c.held_paise
              FROM orders o JOIN capture c ON c.order_id = o.id
            """;
    private static final RowMapper<OrderFacts> ORDER = (rs, i) -> new OrderFacts(rs.getString("id"),
            rs.getString("customer_id"), rs.getString("status"), Times.get(rs, "placed_at"), Times.get(rs, "shipped_at"),
            Times.get(rs, "delivered_at"), Times.get(rs, "last_update_at"), rs.getBoolean("dispute_open"),
            rs.getBoolean("frozen"), rs.getString("terms_version"), rs.getLong("version"), rs.getLong("feed_sequence"),
            rs.getString("payment_id"), rs.getInt("tender_count"), rs.getBoolean("captured"), rs.getLong("paid_paise"),
            rs.getLong("refunded_paise"), rs.getLong("held_paise"));
    private static final RowMapper<Refund> REFUND = (rs, i) -> new Refund(rs.getString("rid"), rs.getString("claim_id"),
            rs.getString("customer_id"), rs.getString("order_id"), rs.getString("payment_id"), rs.getString("route"),
            rs.getString("route_reason"), rs.getLong("amount_paise"), rs.getString("state"), rs.getString("closed_reason"),
            rs.getString("idempotency_key"), rs.getString("payload_digest"), rs.getString("rules_digest"),
            rs.getString("provider_ref"), Times.get(rs, "created_at"), Times.get(rs, "updated_at"),
            Times.get(rs, "sent_at"), rs.getInt("checks"));

    // ------------------------------------------------------------------ reads

    /** Owner and id are matched together. Someone else's order and a missing order both come back empty. */
    public Optional<OrderFacts> order(String customerId, String orderId) {
        return db.query(ORDER_SQL + " WHERE o.customer_id = ? AND o.id = ?", ORDER, customerId, orderId).stream().findFirst();
    }

    public List<OrderFacts> orders(String customerId) {
        return db.query(ORDER_SQL + " WHERE o.customer_id = ? ORDER BY o.placed_at DESC, o.id DESC LIMIT 50", ORDER, customerId);
    }

    public List<UnitFacts> units(String orderId) {
        return db.query("""
                SELECT u.alias, u.title_code, t.title_en, t.title_hi, t.category, u.activated, u.evidence,
                       u.net_paise, u.refunded_paise, u.held_paise
                  FROM order_unit u JOIN catalog_item t USING (title_code)
                 WHERE u.order_id = ? ORDER BY u.alias""",
                (rs, i) -> new UnitFacts(rs.getString("alias"), rs.getString("title_code"), rs.getString("title_en"),
                        rs.getString("title_hi"), rs.getString("category"), (Boolean) rs.getObject("activated"),
                        rs.getString("evidence"), rs.getLong("net_paise"), rs.getLong("refunded_paise"),
                        rs.getLong("held_paise")), orderId);
    }

    public Optional<Refund> refund(String rid) {
        return db.query("SELECT * FROM refund WHERE rid = ?", REFUND, rid).stream().findFirst();
    }

    public Optional<Refund> refundByKey(String customerId, String key) {
        return db.query("SELECT * FROM refund WHERE customer_id = ? AND idempotency_key = ?", REFUND, customerId, key)
                .stream().findFirst();
    }

    public List<Refund> refunds(String customerId) {
        return db.query("SELECT * FROM refund WHERE customer_id = ? ORDER BY created_at DESC LIMIT 50", REFUND, customerId);
    }

    public List<Refund> refundsForOrder(String orderId) {
        return db.query("SELECT * FROM refund WHERE order_id = ? ORDER BY created_at DESC", REFUND, orderId);
    }

    /** The refund attached to this order's active claim, if there is one. */
    public Optional<Refund> activeRefund(String orderId) {
        return db.query("""
                SELECT r.* FROM refund r JOIN claim c ON c.id = r.claim_id
                 WHERE c.order_id = ? AND c.state = 'ACTIVE' ORDER BY r.created_at DESC LIMIT 1""", REFUND, orderId)
                .stream().findFirst();
    }

    public List<Line> lines(String rid) {
        return db.query("SELECT alias, amount_paise FROM refund_line WHERE rid = ? ORDER BY alias",
                (rs, i) -> new Line(rs.getString(1), rs.getLong(2)), rid);
    }

    public Instant filedAt(String orderId, String alias, String reason, Instant fallback) {
        return db.query("SELECT filed_at FROM unit_filing WHERE order_id = ? AND alias = ? AND reason = ?",
                (rs, i) -> rs.getTimestamp(1).toInstant(), orderId, alias, reason).stream().findFirst().orElse(fallback);
    }

    public String reasonOf(String claimId) {
        return db.queryForObject("SELECT reason FROM claim WHERE id = ?", String.class, claimId);
    }

    /** Automatic refunds that count against the rolling cap at time t. */
    public long exposure(String customerId, Instant t, long windowSeconds) {
        return db.queryForObject("SELECT auto_exposure(?, ?, ?)", Long.class, customerId, db(t), windowSeconds);
    }

    // ------------------------------------------------------------------ locks

    /** Shared, so refunds run in parallel but the kill switch and policy changes wait for them. */
    public Control lockControl() {
        return db.queryForObject("SELECT payments_enabled, control_epoch FROM control_state WHERE id = 1 FOR SHARE",
                (rs, i) -> new Control(rs.getBoolean(1), rs.getLong(2)));
    }

    /** Returns the time of this customer's last automatic decision. A missing guard row is an error. */
    public Instant lockGuard(String customerId) {
        return db.queryForObject("SELECT last_decision_at FROM customer_guard WHERE customer_id = ? FOR UPDATE",
                (rs, i) -> Times.get(rs, "last_decision_at"), customerId);
    }

    /** Locks order, capture and units, then reads them again with fresh statements. */
    public Optional<OrderFacts> lockOrder(String customerId, String orderId) {
        List<Integer> found = db.query("SELECT 1 FROM orders WHERE customer_id = ? AND id = ? FOR UPDATE",
                (rs, i) -> 1, customerId, orderId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        db.query("SELECT 1 FROM capture WHERE order_id = ? FOR UPDATE", rs -> {}, orderId);
        db.query("SELECT 1 FROM order_unit WHERE order_id = ? ORDER BY alias FOR UPDATE", rs -> {}, orderId);
        return order(customerId, orderId);
    }

    /** Locks everything a refund depends on, in the common order, and returns its current row. */
    public Refund lockRefund(String rid) {
        Refund seen = refund(rid).orElseThrow();
        lockGuard(seen.customerId());
        lockOrder(seen.customerId(), seen.orderId()).orElseThrow();
        db.query("SELECT 1 FROM claim WHERE id = ? FOR UPDATE", rs -> {}, seen.claimId());
        db.query("SELECT 1 FROM refund WHERE rid = ? FOR UPDATE", rs -> {}, rid);
        db.query("SELECT 1 FROM ticket WHERE rid = ? FOR UPDATE", rs -> {}, rid);
        return refund(rid).orElseThrow();
    }

    // ------------------------------------------------------------------ balance changes

    /** Reserves money at both levels. The CHECK constraints reject anything above what is left. */
    void hold(String orderId, List<Line> lines) {
        long total = 0;
        for (Line line : lines) {
            one(db.update("UPDATE order_unit SET held_paise = held_paise + ? WHERE order_id = ? AND alias = ?",
                    line.amountPaise(), orderId, line.alias()));
            total += line.amountPaise();
        }
        one(db.update("UPDATE capture SET held_paise = held_paise + ? WHERE order_id = ?", total, orderId));
    }

    private void release(Refund r) {
        for (Line line : lines(r.rid())) {
            one(db.update("UPDATE order_unit SET held_paise = held_paise - ? WHERE order_id = ? AND alias = ?",
                    line.amountPaise(), r.orderId(), line.alias()));
        }
        one(db.update("UPDATE capture SET held_paise = held_paise - ? WHERE order_id = ?", r.amountPaise(), r.orderId()));
    }

    void state(Refund r, String next, String closedReason) {
        one(db.update("""
                UPDATE refund SET state = ?, closed_reason = COALESCE(?, closed_reason), updated_at = clock_timestamp()
                 WHERE rid = ? AND state = ?""", next, closedReason, r.rid(), r.state()));
    }

    /**
     * Closes a refund that has certainly not been sent and frees its hold once. The caller holds the locks
     * from {@link #lockRefund}. A sent refund is refused: only provider evidence can settle that.
     */
    public void cancelUnsent(Refund r, String reason, String ticketState, Actor actor) {
        if (!r.unsent()) {
            throw new IllegalStateException("Refund may already have been sent");
        }
        state(r, "CANCELLED", reason);
        release(r);
        db.update("UPDATE claim SET state = 'CLOSED' WHERE id = ?", r.claimId());
        db.update("UPDATE outbox SET state = 'CANCELLED' WHERE rid = ? AND state = 'READY'", r.rid());
        db.update("""
                UPDATE ticket SET state = ?, version = version + 1
                 WHERE rid = ? AND state IN ('PENDING', 'PART_VOTED', 'APPROVED')""", ticketState, r.rid());
        db.update("UPDATE approval_grant SET revoked_at = clock_timestamp() WHERE rid = ? AND consumed_at IS NULL AND revoked_at IS NULL",
                r.rid());
        audit.event(actor, "refund.cancel", r.orderId(), r.rid(), "CANCELLED", reason,
                Map.of("amountPaise", r.amountPaise(), "ticketState", ticketState));
    }

    /** Provider proved the money moved: the hold becomes a refunded amount. */
    void settleSuccess(Refund r) {
        for (Line line : lines(r.rid())) {
            one(db.update("""
                    UPDATE order_unit SET held_paise = held_paise - ?, refunded_paise = refunded_paise + ?
                     WHERE order_id = ? AND alias = ?""",
                    line.amountPaise(), line.amountPaise(), r.orderId(), line.alias()));
        }
        one(db.update("UPDATE capture SET held_paise = held_paise - ?, refunded_paise = refunded_paise + ? WHERE order_id = ?",
                r.amountPaise(), r.amountPaise(), r.orderId()));
        db.update("UPDATE claim SET state = 'COMPLETED' WHERE id = ?", r.claimId());
    }

    /** Provider proved nothing moved and nothing will: the hold is freed. */
    void settleFailed(Refund r) {
        release(r);
        db.update("UPDATE claim SET state = 'CLOSED' WHERE id = ?", r.claimId());
    }

    /** Stops every new refund on an order whose records contradict each other. */
    public void freeze(String orderId) {
        db.update("UPDATE orders SET frozen = TRUE WHERE id = ?", orderId);
    }

    private static void one(int changed) {
        if (changed != 1) {
            throw new IllegalStateException("Expected exactly one row to change");
        }
    }
}
