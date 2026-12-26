package com.shopnest.refund;

import static com.shopnest.common.Times.db;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Hashes;
import com.shopnest.common.Ids;
import com.shopnest.common.Json;
import com.shopnest.common.Money;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import com.shopnest.policy.Policy;
import com.shopnest.policy.Policy.Citation;
import com.shopnest.policy.Policy.Release;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Eligibility.Kind;
import com.shopnest.refund.Eligibility.Reason;
import com.shopnest.refund.Eligibility.Verdict;
import com.shopnest.refund.Ledger.Line;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.Refund;
import com.shopnest.refund.Ledger.UnitFacts;
import com.shopnest.support.CaseService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Turns a selection into an exact, short-lived offer. Preparing a quote moves nothing. The nonce that can
 * confirm it is only ever given to the customer's own browser through {@link #card}, never to the chatbot.
 */
public class QuoteService {
    static final Duration TTL = Duration.ofMinutes(10);

    private final JdbcTemplate db;
    private final Tx tx;
    private final Ledger ledger;
    private final PolicyService policies;
    private final CaseService cases;
    private final Routing routing;
    private final AuditService audit;

    public QuoteService(JdbcTemplate db, Tx tx, Ledger ledger, PolicyService policies, CaseService cases,
                        Routing routing, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.ledger = ledger;
        this.policies = policies;
        this.cases = cases;
        this.routing = routing;
        this.audit = audit;
    }

    public record Customer(String id, String sessionId) {}

    /**
     * code is QUOTE, ACTIVE_REQUEST, PARTLY_ELIGIBLE, NEEDS_FACTS, DENIED, FROZEN, PAUSED, INVALID_AMOUNT,
     * AMOUNT_TOO_HIGH or UNAVAILABLE.
     */
    public record Prepared(String code, String reasonCode, Citation citation, String quoteRef, Long amountPaise,
                           Long maximumPaise, String rid, String caseRef, List<String> eligibleUnits) {
        static Prepared of(String code) {
            return new Prepared(code, null, null, null, null, null, null, null, List.of());
        }
    }

    public Prepared prepare(Customer customer, String orderId, List<String> units, String reasonText, String amountText,
                            String locale) {
        Reason reason;
        try {
            reason = Reason.valueOf(reasonText);
        } catch (IllegalArgumentException | NullPointerException e) {
            return Prepared.of("UNAVAILABLE");
        }
        Long requested;
        try {
            requested = amountText == null ? null : Money.parseRupees(amountText);
        } catch (Money.InvalidAmount e) {
            return Prepared.of("INVALID_AMOUNT");
        }
        return tx.call(() -> build(customer, orderId, units, reason, requested, locale));
    }

    private Prepared build(Customer customer, String orderId, List<String> wanted, Reason reason, Long requested,
                           String locale) {
        if (!ledger.lockControl().paymentsEnabled()) {
            return Prepared.of("PAUSED");
        }
        ledger.lockGuard(customer.id());
        Optional<OrderFacts> found = ledger.lockOrder(customer.id(), orderId);
        if (found.isEmpty()) {
            return Prepared.of("UNAVAILABLE");
        }
        OrderFacts order = found.get();
        Optional<Refund> active = ledger.activeRefund(orderId);
        if (active.isPresent()) {
            return new Prepared("ACTIVE_REQUEST", null, null, null, active.get().amountPaise(), null, active.get().rid(),
                    null, List.of());
        }
        Policy.Active policy;
        try {
            policy = policies.active();
        } catch (Policy.Unavailable e) {
            return Prepared.of("PAUSED");
        }

        List<UnitFacts> all = ledger.units(orderId);
        boolean cancelled = order.status().equals("CANCELLED");
        List<UnitFacts> chosen = all.stream()
                .filter(u -> wanted.isEmpty() ? cancelled || !u.category().equals("FREIGHT") : wanted.contains(u.alias())).toList();
        if (chosen.isEmpty() || (!wanted.isEmpty() && chosen.size() != new HashSet<>(wanted).size())) {
            return Prepared.of("UNAVAILABLE");
        }

        Instant now = Times.now(db);
        Release terms = terms(order);
        List<UnitFacts> eligible = new ArrayList<>();
        Verdict problem = null;
        Verdict basis = null;
        for (UnitFacts unit : chosen) {
            if (unit.availablePaise() <= 0) {
                problem = problem == null ? new Verdict(Kind.DENIED, "ALREADY_REFUNDED", "refunds.method") : problem;
                continue;
            }
            Instant filed = ledger.filedAt(orderId, unit.alias(), reason.name(), now);
            Verdict verdict = Eligibility.check(order, unit, reason, terms == null ? null : terms.rules(), filed);
            if (verdict.kind() == Kind.ELIGIBLE || verdict.kind() == Kind.NEEDS_FACTS) {
                db.update("INSERT INTO unit_filing (order_id, alias, reason, filed_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                        orderId, unit.alias(), reason.name(), db(now));
            }
            if (verdict.kind() == Kind.ELIGIBLE) {
                eligible.add(unit);
                basis = verdict;
            } else if (problem == null || problem.code().equals("ALREADY_REFUNDED")) {
                problem = verdict;
            }
        }
        Release citedFrom = terms == null ? policy.release() : terms;
        boolean onlyRefundedSkipped = wanted.isEmpty() && problem != null && problem.code().equals("ALREADY_REFUNDED");
        if (eligible.isEmpty()) {
            return refuse(customer, orderId, problem, citedFrom, locale);
        }
        if (problem != null && !onlyRefundedSkipped) {
            // Never shrink a request silently. Say which items qualify and let the customer choose again.
            return new Prepared("PARTLY_ELIGIBLE", problem.code(), cite(citedFrom, problem, locale), null, null, null, null,
                    null, eligible.stream().map(UnitFacts::alias).toList());
        }

        long[] available = eligible.stream().mapToLong(UnitFacts::availablePaise).toArray();
        long maximum = 0;
        for (long a : available) {
            maximum += a;
        }
        maximum = Math.min(maximum, order.availablePaise());
        long amount = requested == null ? maximum : requested;
        if (amount > maximum || amount <= 0) {
            return new Prepared("AMOUNT_TOO_HIGH", null, null, null, null, maximum, null, null, List.of());
        }
        long[] shares = Money.split(amount, available);
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < shares.length; i++) {
            if (shares[i] > 0) {
                lines.add(new Line(eligible.get(i).alias(), shares[i]));
            }
        }

        Routing.Route route = routing.decide(customer.id(), amount, now, policy.rules(), null);
        String id = Ids.next("Q");
        db.update("UPDATE quote SET superseded = TRUE WHERE customer_id = ? AND order_id = ? AND consumed_at IS NULL",
                customer.id(), orderId);
        db.update("""
                INSERT INTO quote (id, customer_id, order_id, session_id, reason, amount_paise, lines, rules_digest,
                                   policy_section, order_version, may_need_review, idempotency_key, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)""",
                id, customer.id(), orderId, customer.sessionId(), reason.name(), amount, Json.write(lines),
                policy.rulesDigest(), basis.sectionId(), order.version(), route.review(), Ids.secret(), db(now.plus(TTL)));
        audit.event(Actor.customer(customer.id()), "quote.create", orderId, null, "QUOTE", basis.code(),
                Map.of("quoteId", id, "amountPaise", amount, "lines", lines, "reason", reason.name(),
                        "rulesDigest", policy.rulesDigest(), "section", basis.sectionId()));
        return new Prepared("QUOTE", null, cite(citedFrom, basis, locale), id, amount, maximum, null, null, List.of());
    }

    private Prepared refuse(Customer customer, String orderId, Verdict problem, Release release, String locale) {
        String caseRef = null;
        if (problem.kind() == Kind.NEEDS_FACTS) {
            caseRef = cases.open("INTAKE", customer.id(), orderId, problem.code(), locale);
        } else if (problem.kind() == Kind.FROZEN) {
            caseRef = cases.open("FINANCE", customer.id(), orderId, problem.code(), locale);
        }
        audit.event(Actor.customer(customer.id()), "quote.refuse", orderId, null, problem.kind().name(), problem.code(),
                Map.of("section", problem.sectionId()));
        return new Prepared(problem.kind().name(), problem.code(), cite(release, problem, locale), null, null, null, null,
                caseRef, List.of());
    }

    Release terms(OrderFacts order) {
        try {
            return policies.terms(order.termsVersion()).orElse(null);
        } catch (Policy.Unavailable e) {
            return null;
        }
    }

    private static Citation cite(Release release, Verdict verdict, String locale) {
        return PolicyService.cite(release, release.section(verdict.sectionId()), locale);
    }

    // ------------------------------------------------------------------ the trusted card

    public record CardLine(String alias, String titleEn, String titleHi, long amountPaise) {}

    /** Everything the customer agrees to, plus the one-use proof that they were shown it. */
    public record Card(String quoteRef, String orderId, List<CardLine> lines, long amountPaise, String currency,
                       String reason, boolean mayNeedReview, Citation citation, Instant expiresAt,
                       String confirmationRef, String idempotencyKey) {}

    /** Shows a quote to the session it belongs to. Each view replaces the previous nonce. */
    public Optional<Card> card(Customer customer, String quoteId, String locale) {
        return tx.call(() -> {
            ledger.lockGuard(customer.id());
            Instant now = Times.now(db);
            Optional<Stored> found = load(customer, quoteId, now);
            if (found.isEmpty()) {
                return Optional.empty();
            }
            Stored q = found.get();
            String nonce = Ids.secret();
            db.update("UPDATE quote SET nonce_hash = ? WHERE id = ?", Hashes.sha256(nonce), quoteId);
            Map<String, UnitFacts> units = new java.util.HashMap<>();
            ledger.units(q.orderId()).forEach(u -> units.put(u.alias(), u));
            List<CardLine> lines = q.lines().stream().map(l -> new CardLine(l.alias(), units.get(l.alias()).titleEn(),
                    units.get(l.alias()).titleHi(), l.amountPaise())).toList();
            OrderFacts order = ledger.order(customer.id(), q.orderId()).orElseThrow();
            Release terms = terms(order);
            Citation citation = terms == null ? null : PolicyService.cite(terms, terms.section(q.section()), locale);
            return Optional.of(new Card(quoteId, q.orderId(), lines, q.amountPaise(), "INR", q.reason(), q.mayNeedReview(),
                    citation, q.expiresAt(), nonce, q.idempotencyKey()));
        });
    }

    record Stored(String id, String orderId, String reason, long amountPaise, List<Line> lines, String rulesDigest,
                  String section, long orderVersion, boolean mayNeedReview, String idempotencyKey, String nonceHash,
                  Instant expiresAt) {}

    /** A quote is usable only by its owner, in the session that asked, until it expires, is replaced or is used. */
    Optional<Stored> load(Customer customer, String quoteId, Instant now) {
        return db.query("""
                SELECT * FROM quote WHERE id = ? AND customer_id = ? AND session_id = ? AND consumed_at IS NULL
                   AND NOT superseded AND expires_at > ?""",
                (rs, i) -> new Stored(rs.getString("id"), rs.getString("order_id"), rs.getString("reason"),
                        rs.getLong("amount_paise"), List.of(Json.read(rs.getString("lines"), Line[].class)),
                        rs.getString("rules_digest"), rs.getString("policy_section"), rs.getLong("order_version"),
                        rs.getBoolean("may_need_review"), rs.getString("idempotency_key"), rs.getString("nonce_hash"),
                        Times.get(rs, "expires_at")),
                quoteId, customer.id(), customer.sessionId(), db(now)).stream().findFirst();
    }
}
