package com.shopnest.refund;

import static com.shopnest.common.Times.db;

import com.shopnest.approval.ApprovalService;
import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Hashes;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import com.shopnest.gateway.GatewayClient;
import com.shopnest.gateway.GatewayClient.Evidence;
import com.shopnest.gateway.GatewayClient.Request;
import com.shopnest.policy.Policy;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.Refund;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The only component that can reach the gateway's refund endpoint. It commits SENDING first and then calls
 * the provider once. If it dies on either side of that call the refund is treated as possibly sent, and is
 * settled by asking the provider, never by sending again.
 */
public class RefundWorker {
    private static final Logger log = LoggerFactory.getLogger(RefundWorker.class);
    private final JdbcTemplate db;
    private final Tx tx;
    private final Ledger ledger;
    private final PolicyService policies;
    private final Routing routing;
    private final RefundService refunds;
    private final ApprovalService approvals;
    private final Settlement settlement;
    private final GatewayClient gateway;
    private final AuditService audit;
    private final String workerId;
    private final long leaseSeconds;

    public RefundWorker(JdbcTemplate db, Tx tx, Ledger ledger, PolicyService policies, Routing routing,
                        RefundService refunds, ApprovalService approvals, Settlement settlement, GatewayClient gateway,
                        AuditService audit, String workerId, long leaseSeconds) {
        this.db = db;
        this.tx = tx;
        this.ledger = ledger;
        this.policies = policies;
        this.routing = routing;
        this.refunds = refunds;
        this.approvals = approvals;
        this.settlement = settlement;
        this.gateway = gateway;
        this.audit = audit;
        this.workerId = workerId;
        this.leaseSeconds = leaseSeconds;
    }

    /** Sends everything that is ready. Returns the number of provider calls made. */
    public int dispatchReady() {
        int sent = 0;
        for (String rid : db.query("SELECT rid FROM outbox WHERE state = 'READY' ORDER BY created_at LIMIT 20",
                (rs, i) -> rs.getString(1))) {
            sent += isolated(rid, () -> {
                Optional<Request> request = claim(rid);
                if (request.isPresent()) {
                    Evidence evidence = gateway.refund(request.get());     // outside every transaction and lock
                    settlement.apply(rid, evidence, "REPLY");
                }
                return request.isPresent();
            }) ? 1 : 0;
        }
        return sent;
    }

    /** READY to SENDING, after checking everything again. Only one worker can win this transition. */
    Optional<Request> claim(String rid) {
        return tx.call(() -> {
            if (!ledger.lockControl().paymentsEnabled()) {
                return Optional.empty();     // stays READY until payments resume
            }
            Refund r = ledger.lockRefund(rid);
            if (!r.state().equals("READY")) {
                return Optional.empty();
            }
            Policy.Active policy;
            try {
                policy = policies.active();
            } catch (Policy.Unavailable e) {
                return Optional.empty();
            }
            Instant t = Times.now(db);
            Optional<String> stale = staleReason(r, policy, t);
            if (stale.isPresent()) {
                ledger.cancelUnsent(r, stale.get(), "INVALIDATED", Actor.WORKER);
                return Optional.empty();
            }
            String providerKey = "sn-" + rid;
            ledger.state(r, "SENDING", null);
            db.update("UPDATE refund SET provider_key = ?, worker_id = ?, sent_at = ? WHERE rid = ?", providerKey, workerId, db(t), rid);
            db.update("UPDATE outbox SET state = 'DONE' WHERE rid = ?", rid);
            if (r.route().equals("REVIEW")) {
                approvals.consumeGrant(rid, t);
            }
            audit.event(Actor.WORKER, "refund.send", r.orderId(), rid, "SENDING", null,
                    Map.of("amountPaise", r.amountPaise(), "policyEpoch", policy.epoch(), "worker", workerId));
            return Optional.of(new Request(rid, providerKey, r.paymentId(), r.amountPaise()));
        });
    }

    private Optional<String> staleReason(Refund r, Policy.Active policy, Instant t) {
        if (!Hashes.same(policy.rulesDigest(), r.rulesDigest())) {
            return Optional.of("POLICY_CHANGED");
        }
        if (r.route().equals("REVIEW")) {
            Optional<String> stale = approvals.staleReason(r, approvals.ticketDigest(r.rid()));
            return stale.isPresent() || approvals.grantUsable(r, t) ? stale : Optional.of("GRANT_NOT_USABLE");
        }
        OrderFacts order = ledger.order(r.customerId(), r.orderId()).orElseThrow();
        Eligibility.Verdict verdict = refunds.recheck(order, ledger.reasonOf(r.claimId()), ledger.lines(r.rid()));
        if (verdict.kind() != Eligibility.Kind.ELIGIBLE) {
            return Optional.of(verdict.code());
        }
        // Exposure already contains this refund, so it is counted once.
        boolean overLimit = r.amountPaise() > policy.rules().directPaise()
                || ledger.exposure(r.customerId(), t, policy.rules().windowSeconds()) > policy.rules().capPaise();
        return overLimit || routing.riskFlag(r.customerId()) ? Optional.of("NEEDS_REVIEW") : Optional.empty();
    }

    /** Finds sends that went quiet and asks the provider about everything unresolved. */
    public void reconcile() {
        List<String> silent = db.query("SELECT rid FROM refund WHERE state = 'SENDING' AND sent_at < now() - make_interval(secs => ?)",
                (rs, i) -> rs.getString(1), leaseSeconds);
        silent.forEach(rid -> isolated(rid, () -> settlement.apply(rid, Evidence.unknown(), "LEASE_EXPIRED") != null));

        List<String> due = db.query("""
                SELECT rid FROM refund WHERE state IN ('UNKNOWN', 'PENDING_PROVIDER') AND next_check_at <= now()
                 ORDER BY next_check_at LIMIT 20""", (rs, i) -> rs.getString(1));
        due.forEach(rid -> isolated(rid, () -> settlement.apply(rid, gateway.inquire(rid), "INQUIRY") != null));
    }

    /** One bad record must not stop the others. Its state is already committed, so the next run continues it. */
    private static boolean isolated(String rid, BooleanSupplier work) {
        try {
            return work.getAsBoolean();
        } catch (RuntimeException e) {
            log.error("refund {} could not be processed: {}", rid, e.getClass().getSimpleName(), e);
            return false;
        }
    }
}
