package com.shopnest.refund;

import static com.shopnest.common.Times.db;

import com.shopnest.approval.BusinessHours;
import com.shopnest.approval.TicketDesk;
import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Hashes;
import com.shopnest.common.Ids;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import com.shopnest.policy.Policy;
import com.shopnest.policy.Policy.Release;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Eligibility.Kind;
import com.shopnest.refund.Eligibility.Reason;
import com.shopnest.refund.Eligibility.Verdict;
import com.shopnest.refund.Ledger.Line;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.Refund;
import com.shopnest.refund.Ledger.UnitFacts;
import com.shopnest.refund.QuoteService.Customer;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * issue_refund: the single place where a refund can be authorised. Consent, eligibility, balances, limits,
 * the hold, the ticket or dispatch intent, and the audit record are decided and committed together.
 */
public class RefundService {
    private final JdbcTemplate db;
    private final Tx tx;
    private final Ledger ledger;
    private final QuoteService quotes;
    private final PolicyService policies;
    private final Routing routing;
    private final TicketDesk tickets;
    private final BusinessHours hours;
    private final AuditService audit;

    public RefundService(JdbcTemplate db, Tx tx, Ledger ledger, QuoteService quotes, PolicyService policies,
                         Routing routing, TicketDesk tickets, BusinessHours hours, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.ledger = ledger;
        this.quotes = quotes;
        this.policies = policies;
        this.routing = routing;
        this.tickets = tickets;
        this.hours = hours;
        this.audit = audit;
    }

    /** What a customer may be told. status is ISSUED only when the provider's success is recorded. */
    public record RefundView(String rid, String orderId, long amountPaise, String status, String ticketRef,
                             Instant nextReviewAt, boolean canWithdraw, Instant createdAt, Instant updatedAt) {}

    /** code is ACCEPTED, EXISTING, REQUOTE, DENIED, PAUSED or KEY_CONFLICT. */
    public record Outcome(String code, String reasonCode, RefundView refund) {}

    /**
     * Confirms a quote. Sending the same request again returns the original refund. A second device that
     * confirms the same order also gets the original refund, because the order can carry one active claim.
     */
    public Outcome confirm(Customer customer, String quoteRef, String confirmationRef, String idempotencyKey) {
        String payload = Hashes.sha256(quoteRef + "|" + customer.id());
        return tx.call(() -> {
            Ledger.Control control = ledger.lockControl();
            Instant lastDecision = ledger.lockGuard(customer.id());

            Optional<Refund> replay = ledger.refundByKey(customer.id(), idempotencyKey);
            if (replay.isPresent()) {
                return Hashes.same(replay.get().payloadDigest(), payload)
                        ? new Outcome("EXISTING", null, view(replay.get()))
                        : reject(customer, null, "KEY_CONFLICT", "PAYLOAD_CHANGED");
            }
            Optional<QuoteService.Stored> loaded = quotes.load(customer, quoteRef, Times.now(db));
            if (loaded.isEmpty() || !Hashes.same(loaded.get().nonceHash(), Hashes.sha256(confirmationRef))
                    || !Hashes.same(loaded.get().idempotencyKey(), idempotencyKey)) {
                return afterStaleQuote(customer, quoteRef);
            }
            QuoteService.Stored quote = loaded.get();
            OrderFacts order = ledger.lockOrder(customer.id(), quote.orderId()).orElseThrow();
            Optional<Refund> active = ledger.activeRefund(order.id());
            if (active.isPresent()) {
                return new Outcome("EXISTING", null, view(active.get()));
            }
            if (!control.paymentsEnabled()) {
                return reject(customer, order.id(), "PAUSED", "PAYMENTS_OFF");
            }
            Policy.Active policy;
            try {
                policy = policies.active();
            } catch (Policy.Unavailable e) {
                return reject(customer, order.id(), "PAUSED", "POLICY_UNAVAILABLE");
            }
            if (!Hashes.same(policy.rulesDigest(), quote.rulesDigest())) {
                return reject(customer, order.id(), "REQUOTE", "POLICY_CHANGED");
            }
            if (order.version() != quote.orderVersion()) {
                return reject(customer, order.id(), "REQUOTE", "ORDER_CHANGED");
            }
            Verdict verdict = recheck(order, quote.reason(), quote.lines());
            if (verdict.kind() != Kind.ELIGIBLE) {
                return reject(customer, order.id(), "DENIED", verdict.code());
            }
            // Read after every lock is held, so this decision sees the previous one.
            Instant t = Times.now(db);
            Routing.Route route = routing.decide(customer.id(), quote.amountPaise(), t, policy.rules(), lastDecision);
            return new Outcome("ACCEPTED", route.reason(), view(admit(customer, order, quote, policy, route, payload, t)));
        });
    }

    private Refund admit(Customer customer, OrderFacts order, QuoteService.Stored quote, Policy.Active policy,
                         Routing.Route route, String payload, Instant t) {
        String claimId = Ids.next("K");
        String rid = Ids.next("R");
        db.update("UPDATE quote SET consumed_at = ? WHERE id = ?", db(t), quote.id());
        db.update("INSERT INTO claim (id, customer_id, order_id, quote_id, reason, state, created_at) VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?)",
                claimId, customer.id(), order.id(), quote.id(), quote.reason(), db(t));
        db.update("""
                INSERT INTO refund (rid, claim_id, customer_id, order_id, payment_id, route, route_reason, amount_paise, state,
                                    idempotency_key, payload_digest, rules_digest, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                rid, claimId, customer.id(), order.id(), order.paymentId(), route.review() ? "REVIEW" : "AUTO", route.reason(),
                quote.amountPaise(), route.review() ? "AWAIT_REVIEW" : "READY", quote.idempotencyKey(), payload,
                policy.rulesDigest(), db(t), db(t));
        for (Line line : quote.lines()) {
            db.update("INSERT INTO refund_line (rid, order_id, alias, amount_paise) VALUES (?, ?, ?, ?)",
                    rid, order.id(), line.alias(), line.amountPaise());
        }
        ledger.hold(order.id(), quote.lines());

        Map<String, Object> evidence = new HashMap<>();
        evidence.put("quoteId", quote.id());
        evidence.put("amountPaise", quote.amountPaise());
        evidence.put("lines", quote.lines());
        evidence.put("reason", quote.reason());
        evidence.put("orderVersion", order.version());
        evidence.put("rulesDigest", policy.rulesDigest());
        evidence.put("exposureBeforePaise", ledger.exposure(customer.id(), t, policy.rules().windowSeconds()));
        evidence.put("refundedBeforePaise", order.refundedPaise());
        Refund refund = ledger.refund(rid).orElseThrow();
        if (route.review()) {
            evidence.put("ticketId", tickets.open(refund, order, quote.reason(), route.votes(), t));
        } else {
            db.update("INSERT INTO auto_debit (rid, customer_id, amount_paise, authorized_at) VALUES (?, ?, ?, ?)",
                    rid, customer.id(), quote.amountPaise(), db(t));
            db.update("INSERT INTO outbox (rid, action, state) VALUES (?, 'DISPATCH', 'READY')", rid);
        }
        db.update("UPDATE customer_guard SET last_decision_at = GREATEST(last_decision_at, ?) WHERE customer_id = ?",
                db(t), customer.id());
        audit.event(Actor.customer(customer.id()), "refund.admit", order.id(), rid,
                route.review() ? "REVIEW_REQUIRED" : "QUEUED", route.reason(), evidence);
        return refund;
    }

    /** Re-evaluates stored lines against the order as it is now. Used at admission, at each vote and at dispatch. */
    public Verdict recheck(OrderFacts order, String reason, List<Line> lines) {
        Release terms = quotes.terms(order);
        Map<String, UnitFacts> units = new HashMap<>();
        ledger.units(order.id()).forEach(u -> units.put(u.alias(), u));
        Verdict last = null;
        for (Line line : lines) {
            Instant filed = ledger.filedAt(order.id(), line.alias(), reason, Times.now(db));
            last = Eligibility.check(order, units.get(line.alias()), Reason.valueOf(reason),
                    terms == null ? null : terms.rules(), filed);
            if (last.kind() != Kind.ELIGIBLE) {
                return last;
            }
        }
        return last;
    }

    /** The quote was replaced, used or expired. If its order already has a request, show that instead. */
    private Outcome afterStaleQuote(Customer customer, String quoteRef) {
        List<String> orders = db.query("SELECT order_id FROM quote WHERE id = ? AND customer_id = ?",
                (rs, i) -> rs.getString(1), quoteRef, customer.id());
        Optional<Refund> active = orders.stream().findFirst().flatMap(ledger::activeRefund);
        if (active.isPresent()) {
            return new Outcome("EXISTING", null, view(active.get()));
        }
        return reject(customer, orders.isEmpty() ? null : orders.get(0), "REQUOTE", "QUOTE_NOT_USABLE");
    }

    private Outcome reject(Customer customer, String orderId, String code, String reason) {
        audit.event(Actor.customer(customer.id()), "refund.reject", orderId, null, code, reason, Map.of());
        return new Outcome(code, reason, null);
    }

    // ------------------------------------------------------------------ tracking and withdrawal

    public List<RefundView> list(String customerId) {
        return ledger.refunds(customerId).stream().map(this::view).toList();
    }

    public Optional<RefundView> track(String customerId, String rid) {
        return ledger.refund(rid).filter(r -> r.customerId().equals(customerId)).map(this::view);
    }

    public List<RefundView> forOrder(String customerId, String orderId) {
        return ledger.refundsForOrder(orderId).stream().filter(r -> r.customerId().equals(customerId)).map(this::view).toList();
    }

    /** Withdraws a request that has not been sent. After that point the answer is TOO_LATE, never a promise. */
    public Outcome withdraw(Customer customer, String rid) {
        return tx.call(() -> {
            Optional<Refund> owned = ledger.refund(rid).filter(r -> r.customerId().equals(customer.id()));
            if (owned.isEmpty()) {
                return new Outcome("UNAVAILABLE", null, null);
            }
            Refund refund = ledger.lockRefund(rid);
            if (refund.unsent()) {
                ledger.cancelUnsent(refund, "CUSTOMER_WITHDREW", "WITHDRAWN", Actor.customer(customer.id()));
                return new Outcome("WITHDRAWN", null, view(ledger.refund(rid).orElseThrow()));
            }
            return new Outcome(refund.terminal() ? "ALREADY_FINAL" : "TOO_LATE", null, view(refund));
        });
    }

    private RefundView view(Refund r) {
        String status = switch (r.state()) {
            case "AWAIT_REVIEW" -> "IN_REVIEW";
            case "READY" -> r.route().equals("REVIEW") ? "APPROVED_PROCESSING" : "PROCESSING";
            case "SENDING", "PENDING_PROVIDER" -> "PROCESSING";
            case "UNKNOWN" -> "CHECKING";
            case "SUCCESS" -> "ISSUED";
            case "FAILED_FINAL" -> "FAILED";
            default -> "REVIEW_REJECTED".equals(r.closedReason()) ? "REJECTED" : "CANCELLED";
        };
        String ticket = tickets.refFor(r.rid()).orElse(null);
        Instant nextReview = status.equals("IN_REVIEW") ? hours.nextOpening(Times.now(db)) : null;
        return new RefundView(r.rid(), r.orderId(), r.amountPaise(), status, ticket, nextReview, r.unsent(),
                r.createdAt(), r.updatedAt());
    }
}
