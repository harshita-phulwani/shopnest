package com.shopnest.refund;

import static com.shopnest.common.Times.db;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import com.shopnest.gateway.GatewayClient.Evidence;
import com.shopnest.gateway.GatewayClient.Status;
import com.shopnest.refund.Ledger.Refund;
import com.shopnest.support.CaseService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Applies provider evidence to a refund, once, whether it came from the reply, a webhook or an inquiry.
 * Money is released or marked refunded only on a matching final result. Silence never releases a hold.
 */
public class Settlement {
    private static final List<Duration> BACKOFF = List.of(Duration.ofSeconds(30), Duration.ofMinutes(2),
            Duration.ofMinutes(10), Duration.ofHours(1));
    private static final Duration ESCALATE_AFTER = Duration.ofMinutes(15);

    private final JdbcTemplate db;
    private final Tx tx;
    private final Ledger ledger;
    private final CaseService cases;
    private final AuditService audit;

    public Settlement(JdbcTemplate db, Tx tx, Ledger ledger, CaseService cases, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.ledger = ledger;
        this.cases = cases;
        this.audit = audit;
    }

    /** Returns APPLIED, DUPLICATE, STALE, MISMATCH, CONFLICT or NOT_SENT. */
    public String apply(String rid, Evidence evidence, String source) {
        return tx.call(() -> {
            Refund r = ledger.lockRefund(rid);
            String result = decide(r, evidence);
            audit.event(Actor.PROVIDER, "refund.evidence", r.orderId(), rid, result, evidence.status().name(),
                    Map.of("source", source, "stateBefore", r.state()));
            return result;
        });
    }

    private String decide(Refund r, Evidence e) {
        if (r.unsent() || r.state().equals("CANCELLED")) {
            // The provider knows a refund we never sent. Keep the books still and ask a person.
            if (e.status() != Status.UNKNOWN) {
                conflict(r, "UNEXPECTED_PROVIDER_REFUND");
            }
            return "NOT_SENT";
        }
        if (e.status() == Status.UNKNOWN) {
            if (r.state().equals("SENDING")) {
                ledger.state(r, "UNKNOWN", null);
            }
            if (!r.terminal()) {
                scheduleCheck(r);
            }
            return "APPLIED";
        }
        boolean matches = r.rid().equals(e.merchantRef()) && r.paymentId().equals(e.paymentId())
                && r.amountPaise() == e.amountPaise() && "INR".equals(e.currency())
                && (r.providerRef() == null || r.providerRef().equals(e.providerRef()));
        if (!matches) {
            conflict(r, "PROVIDER_MISMATCH");
            return "MISMATCH";
        }
        String next = switch (e.status()) {
            case SUCCESS -> "SUCCESS";
            case FAILED_FINAL -> "FAILED_FINAL";
            default -> "PENDING_PROVIDER";
        };
        if (r.state().equals(next)) {
            if (next.equals("PENDING_PROVIDER")) {
                scheduleCheck(r);
            }
            return "DUPLICATE";
        }
        if (r.terminal()) {
            if (next.equals("PENDING_PROVIDER")) {
                return "STALE";     // an old event that arrived late
            }
            conflict(r, "CONTRADICTORY_FINAL_RESULT");
            return "CONFLICT";
        }
        db.update("UPDATE refund SET provider_ref = COALESCE(provider_ref, ?) WHERE rid = ?", e.providerRef(), r.rid());
        ledger.state(r, next, null);
        if (next.equals("SUCCESS")) {
            ledger.settleSuccess(r);
        } else if (next.equals("FAILED_FINAL")) {
            ledger.settleFailed(r);
        } else {
            scheduleCheck(r);
        }
        return "APPLIED";
    }

    private void conflict(Refund r, String reason) {
        ledger.freeze(r.orderId());
        cases.open("FINANCE", r.customerId(), r.orderId(), reason, "en");
    }

    private void scheduleCheck(Refund r) {
        Instant now = Times.now(db);
        Duration wait = BACKOFF.get(Math.min(r.checks(), BACKOFF.size() - 1));
        db.update("UPDATE refund SET next_check_at = ?, checks = checks + 1 WHERE rid = ?", db(now.plus(wait)), r.rid());
        if (r.sentAt() != null && r.sentAt().plus(ESCALATE_AFTER).isBefore(now)) {
            cases.open("FINANCE", r.customerId(), r.orderId(), "OUTCOME_UNKNOWN", "en");
        }
    }
}
