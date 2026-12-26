package com.shopnest.approval;

import static com.shopnest.common.Times.db;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Hashes;
import com.shopnest.common.Ids;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import com.shopnest.policy.Policy;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Eligibility;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.Refund;
import com.shopnest.refund.RefundService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The human decision path. Only a signed-in staff session reaches it, a vote needs a fresh step-up and a
 * one-use challenge, and approving can lift a routing limit but never an eligibility rule.
 */
public class ApprovalService {
    static final Duration CHALLENGE_LIFETIME = Duration.ofMinutes(5);
    private static final Set<String> APPROVE_REASONS = Set.of("EVIDENCE_VERIFIED", "WITHIN_POLICY");
    private static final Set<String> REJECT_REASONS = Set.of("EVIDENCE_INSUFFICIENT", "OUTSIDE_POLICY", "SUSPECTED_ABUSE");

    private final JdbcTemplate db;
    private final Tx tx;
    private final Ledger ledger;
    private final TicketDesk desk;
    private final RefundService refunds;
    private final PolicyService policies;
    private final AuditService audit;

    public ApprovalService(JdbcTemplate db, Tx tx, Ledger ledger, TicketDesk desk, RefundService refunds,
                           PolicyService policies, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.ledger = ledger;
        this.desk = desk;
        this.refunds = refunds;
        this.policies = policies;
        this.audit = audit;
    }

    public static final class Refused extends RuntimeException {
        public Refused(String code) {
            super(code);
        }
    }

    public record TicketLine(String title, String category, String evidence, Boolean activated, long amountPaise,
                             long unitPaidPaise, long unitRefundedPaise) {}

    /** What a reviewer sees. The customer is an alias, and there is no contact detail or free text. */
    public record TicketView(String id, String rid, String customer, String orderId, String reason, String routeReason,
                             long amountPaise, List<TicketLine> lines, Instant deliveredAt, Instant createdAt,
                             Instant expiresAt, String state, long version, int votes, int requiredVotes) {}

    public record Receipt(String ticketId, String state, boolean approve, String rid) {}

    public List<TicketView> queue(String staffId) {
        List<String> ids = db.query("""
                SELECT t.id FROM ticket t JOIN ticket_assignment a ON a.ticket_id = t.id AND a.staff_id = ?
                 WHERE t.state IN ('PENDING', 'PART_VOTED') AND t.expires_at > now()
                   AND NOT EXISTS (SELECT 1 FROM ticket_vote v WHERE v.ticket_id = t.id AND v.staff_id = ?)
                 ORDER BY t.expires_at""", (rs, i) -> rs.getString(1), staffId, staffId);
        List<TicketView> tickets = ids.stream().map(this::view).toList();
        audit.event(Actor.staff(staffId), "ticket.queue", null, null, "VIEWED", null, Map.of("tickets", ids));
        return tickets;
    }

    private TicketView view(String ticketId) {
        return db.queryForObject("SELECT * FROM ticket WHERE id = ?", (rs, i) -> {
            Refund refund = ledger.refund(rs.getString("rid")).orElseThrow();
            OrderFacts order = ledger.order(refund.customerId(), refund.orderId()).orElseThrow();
            Map<String, Ledger.UnitFacts> units = new java.util.HashMap<>();
            ledger.units(order.id()).forEach(u -> units.put(u.alias(), u));
            List<TicketLine> lines = ledger.lines(refund.rid()).stream().map(l -> {
                Ledger.UnitFacts u = units.get(l.alias());
                return new TicketLine(u.titleEn(), u.category(), u.evidence(), u.activated(), l.amountPaise(), u.netPaise(),
                        u.refundedPaise());
            }).toList();
            return new TicketView(ticketId, refund.rid(), audit.alias(refund.customerId()), order.id(),
                    ledger.reasonOf(refund.claimId()), refund.routeReason(), refund.amountPaise(), lines, order.deliveredAt(),
                    Times.get(rs, "created_at"), Times.get(rs, "expires_at"), rs.getString("state"), rs.getLong("version"),
                    votes(ticketId), rs.getInt("required_votes"));
        }, ticketId);
    }

    private int votes(String ticketId) {
        return db.queryForObject("SELECT COUNT(*) FROM ticket_vote WHERE ticket_id = ?", Integer.class, ticketId);
    }

    /** Issues a one-use challenge for one reviewer, one ticket and one version. */
    public String challenge(String staffId, String ticketId, long version) {
        requireAssigned(staffId, ticketId);
        String id = Ids.next("V") + Ids.secret();
        db.update("INSERT INTO vote_challenge (id, ticket_id, ticket_version, staff_id, expires_at) VALUES (?, ?, ?, ?, ?)",
                id, ticketId, version, staffId, db(Times.now(db).plus(CHALLENGE_LIFETIME)));
        return id;
    }

    private void requireAssigned(String staffId, String ticketId) {
        int ok = db.queryForObject("""
                SELECT COUNT(*) FROM ticket_assignment a JOIN staff s ON s.id = a.staff_id
                 WHERE a.ticket_id = ? AND a.staff_id = ? AND s.active AND 'APPROVER' = ANY (s.roles)""",
                Integer.class, ticketId, staffId);
        if (ok == 0) {
            throw new Refused("NOT_ASSIGNED");
        }
    }

    private record Ticket(String rid, String digest, int required, String state, long version, Instant expiresAt) {}

    public Receipt vote(String staffId, String ticketId, String challengeId, boolean approve, String reasonCode) {
        if (!(approve ? APPROVE_REASONS : REJECT_REASONS).contains(reasonCode)) {
            throw new Refused("REASON_REQUIRED");
        }
        return tx.call(() -> cast(staffId, ticketId, challengeId, approve, reasonCode));
    }

    private Receipt cast(String staffId, String ticketId, String challengeId, boolean approve, String reasonCode) {
        Ledger.Control control = ledger.lockControl();
        List<String> rids = db.query("SELECT rid FROM ticket WHERE id = ?", (rs, i) -> rs.getString(1), ticketId);
        if (rids.isEmpty()) {
            throw new Refused("NOT_ASSIGNED");
        }
        Refund refund = ledger.lockRefund(rids.get(0));
        requireAssigned(staffId, ticketId);

        // Repeating the exact vote returns its receipt instead of voting again.
        List<Boolean> earlier = db.query("SELECT approve FROM ticket_vote WHERE challenge_id = ? AND staff_id = ? AND ticket_id = ?",
                (rs, i) -> rs.getBoolean(1), challengeId, staffId, ticketId);
        if (!earlier.isEmpty()) {
            return new Receipt(ticketId, state(ticketId), earlier.get(0), refund.rid());
        }

        Ticket ticket = db.queryForObject("SELECT * FROM ticket WHERE id = ?", (rs, i) -> new Ticket(rs.getString("rid"),
                rs.getString("digest"), rs.getInt("required_votes"), rs.getString("state"), rs.getLong("version"),
                Times.get(rs, "expires_at")), ticketId);
        Instant t = Times.now(db);
        if (!Set.of("PENDING", "PART_VOTED").contains(ticket.state()) || !ticket.expiresAt().isAfter(t)) {
            throw new Refused("TICKET_CLOSED");
        }
        int claimed = db.update("""
                UPDATE vote_challenge SET used_at = ? WHERE id = ? AND ticket_id = ? AND staff_id = ?
                   AND ticket_version = ? AND used_at IS NULL AND expires_at > ?""",
                db(t), challengeId, ticketId, staffId, ticket.version(), db(t));
        if (claimed == 0) {
            throw new Refused("CHALLENGE_NOT_USABLE");
        }
        int voted = db.queryForObject("SELECT COUNT(*) FROM ticket_vote WHERE ticket_id = ? AND staff_id = ?",
                Integer.class, ticketId, staffId);
        if (voted > 0) {
            throw new Refused("ALREADY_VOTED");
        }
        if (approve) {
            if (!control.paymentsEnabled()) {
                throw new Refused("PAYMENTS_OFF");
            }
            Optional<String> stale = staleReason(refund, ticket.digest());
            if (stale.isPresent()) {
                ledger.cancelUnsent(refund, stale.get(), "INVALIDATED", Actor.staff(staffId));
                return new Receipt(ticketId, "INVALIDATED", true, refund.rid());
            }
        }
        db.update("INSERT INTO ticket_vote (ticket_id, staff_id, challenge_id, approve, reason_code, at) VALUES (?, ?, ?, ?, ?, ?)",
                ticketId, staffId, challengeId, approve, reasonCode, db(t));
        audit.event(Actor.staff(staffId), "ticket.vote", refund.orderId(), refund.rid(), approve ? "APPROVE" : "REJECT",
                reasonCode, Map.of("ticketId", ticketId, "version", ticket.version(), "digest", ticket.digest()));
        if (!approve) {
            ledger.cancelUnsent(refund, "REVIEW_REJECTED", "REJECTED", Actor.staff(staffId));
            return new Receipt(ticketId, "REJECTED", false, refund.rid());
        }
        boolean complete = votes(ticketId) >= ticket.required();
        db.update("UPDATE ticket SET state = ?, version = version + 1 WHERE id = ?", complete ? "APPROVED" : "PART_VOTED", ticketId);
        if (complete) {
            db.update("INSERT INTO approval_grant (id, ticket_id, rid, digest, expires_at) VALUES (?, ?, ?, ?, ?)",
                    Ids.next("G"), ticketId, refund.rid(), ticket.digest(), db(ticket.expiresAt()));
            db.update("UPDATE refund SET state = 'READY', updated_at = ? WHERE rid = ?", db(t), refund.rid());
            db.update("INSERT INTO outbox (rid, action, state) VALUES (?, 'DISPATCH', 'READY')", refund.rid());
            audit.event(Actor.staff(staffId), "ticket.grant", refund.orderId(), refund.rid(), "APPROVED", null,
                    Map.of("ticketId", ticketId));
        }
        return new Receipt(ticketId, complete ? "APPROVED" : "PART_VOTED", true, refund.rid());
    }

    private String state(String ticketId) {
        return db.queryForObject("SELECT state FROM ticket WHERE id = ?", String.class, ticketId);
    }

    /**
     * Compares the ticket with the world as it is now. A dispute, a changed order, new rules or lost
     * eligibility all make an earlier decision unusable. The caller holds the refund's locks.
     */
    public Optional<String> staleReason(Refund refund, String digest) {
        OrderFacts order = ledger.order(refund.customerId(), refund.orderId()).orElseThrow();
        if (order.disputeOpen()) {
            return Optional.of("DISPUTE_OPEN");
        }
        String reason = ledger.reasonOf(refund.claimId());
        if (!Hashes.same(desk.digest(refund, order, reason), digest)) {
            return Optional.of("ORDER_CHANGED");
        }
        try {
            if (!Hashes.same(policies.active().rulesDigest(), refund.rulesDigest())) {
                return Optional.of("POLICY_CHANGED");
            }
        } catch (Policy.Unavailable e) {
            throw new Refused("POLICY_UNAVAILABLE");
        }
        Eligibility.Verdict verdict = refunds.recheck(order, reason, ledger.lines(refund.rid()));
        return verdict.kind() == Eligibility.Kind.ELIGIBLE ? Optional.empty() : Optional.of(verdict.code());
    }

    /** At dispatch: a live grant for this exact refund whose voters are all still active. */
    public boolean grantUsable(Refund refund, Instant t) {
        return db.queryForObject("""
                SELECT COUNT(*) FROM approval_grant g JOIN ticket k ON k.id = g.ticket_id
                 WHERE g.rid = ? AND g.digest = k.digest AND k.state = 'APPROVED' AND g.consumed_at IS NULL
                   AND g.revoked_at IS NULL AND g.expires_at > ?
                   AND k.required_votes = (SELECT COUNT(*) FROM ticket_vote v JOIN staff s ON s.id = v.staff_id AND s.active
                                            WHERE v.ticket_id = k.id AND v.approve)""",
                Integer.class, refund.rid(), db(t)) == 1;
    }

    public String ticketDigest(String rid) {
        return db.queryForObject("SELECT digest FROM ticket WHERE rid = ?", String.class, rid);
    }

    public void consumeGrant(String rid, Instant t) {
        db.update("UPDATE approval_grant SET consumed_at = ? WHERE rid = ?", db(t), rid);
        db.update("UPDATE ticket SET state = 'CONSUMED', version = version + 1 WHERE rid = ?", rid);
    }

    /** Expires overdue tickets and refills seats. A refund that may have been sent is never touched. */
    public int expireAndReassign() {
        int expired = 0;
        for (String rid : db.query("""
                SELECT rid FROM ticket WHERE state IN ('PENDING', 'PART_VOTED', 'APPROVED') AND expires_at <= now()""",
                (rs, i) -> rs.getString(1))) {
            expired += tx.call(() -> {
                Refund refund = ledger.lockRefund(rid);
                if (!refund.unsent()) {
                    return 0;
                }
                ledger.cancelUnsent(refund, "REVIEW_EXPIRED", "EXPIRED", Actor.SYSTEM);
                return 1;
            });
        }
        db.query("SELECT id FROM ticket WHERE state IN ('PENDING', 'PART_VOTED')", (rs, i) -> rs.getString(1)).forEach(desk::assign);
        return expired;
    }
}
