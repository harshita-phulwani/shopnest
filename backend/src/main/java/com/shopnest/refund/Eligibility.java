package com.shopnest.refund;

import com.shopnest.policy.Policy.Rules;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.UnitFacts;
import java.time.Duration;
import java.time.Instant;

/**
 * Decides whether one unit can be refunded, from typed facts only. It takes no text, so there is nothing
 * for a customer, a note or a model to argue with. Limits and routing are separate, see RefundService.
 */
public final class Eligibility {
    private Eligibility() {}

    public enum Reason { CANCELLED, DAMAGED, WRONG_ITEM, CHANGED_MIND }

    public enum Kind { ELIGIBLE, DENIED, NEEDS_FACTS, FROZEN }

    /** sectionId is the policy section the decision relies on. */
    public record Verdict(Kind kind, String code, String sectionId) {
        static Verdict yes(String section) {
            return new Verdict(Kind.ELIGIBLE, "ELIGIBLE", section);
        }

        static Verdict no(String code, String section) {
            return new Verdict(Kind.DENIED, code, section);
        }

        static Verdict needs(String code, String section) {
            return new Verdict(Kind.NEEDS_FACTS, code, section);
        }

        static Verdict frozen(String code) {
            return new Verdict(Kind.FROZEN, code, "escalation.review");
        }
    }

    /**
     * @param terms   rules the order was sold under, or null when they cannot be verified
     * @param filedAt when the customer first filed for this unit and reason
     */
    public static Verdict check(OrderFacts order, UnitFacts unit, Reason reason, Rules terms, Instant filedAt) {
        if (order.frozen() || order.disputeOpen()) {
            return Verdict.frozen(order.disputeOpen() ? "DISPUTE_OPEN" : "HISTORY_UNCLEAR");
        }
        if (order.tenderCount() != 1) {
            return Verdict.frozen("MIXED_PAYMENT");
        }
        if (!order.captured()) {
            return Verdict.no("NOT_CHARGED", "refunds.method");
        }
        if (terms == null) {
            return Verdict.needs("TERMS_MISSING", "escalation.review");
        }
        if (order.status().equals("CANCELLED")) {
            // Cancellation has its own path: no return window and no inspection.
            return Verdict.yes("refunds.cancelled");
        }
        if (reason == Reason.CANCELLED) {
            return Verdict.no("NOT_CANCELLED", "refunds.cancelled");
        }
        if (!order.status().equals("DELIVERED")) {
            return Verdict.no("NOT_DELIVERED", "shipping.delivery");
        }
        if (unit.category().equals("FREIGHT")) {
            return Verdict.no("DELIVERY_CHARGE", "refunds.cancelled");
        }
        if (unit.category().equals("DIGITAL")) {
            if (unit.activated() == null) {
                return Verdict.needs("ACTIVATION_UNKNOWN", "digital.activated");
            }
            if (unit.activated()) {
                return Verdict.no("LICENCE_ACTIVATED", "digital.activated");
            }
        }
        boolean fault = reason == Reason.DAMAGED || reason == Reason.WRONG_ITEM;
        if (terms.nonReturnableCategories().contains(unit.category())
                && !(fault && unit.category().equals("HYGIENE"))) {
            return Verdict.no("NOT_RETURNABLE", "returns.excluded");
        }
        if (order.deliveredAt() == null) {
            return Verdict.needs("DELIVERY_DATE_MISSING", "returns.window");
        }
        // Elapsed time, not calendar days. The exact 30-day instant still counts.
        Instant deadline = order.deliveredAt().plus(Duration.ofDays(terms.returnWindowDays()));
        if (filedAt.isAfter(deadline)) {
            return fault ? Verdict.needs("LATE_FAULT_CLAIM", "returns.window") : Verdict.no("WINDOW_CLOSED", "returns.window");
        }
        if (unit.category().equals("DIGITAL")) {
            return Verdict.yes("digital.activated");
        }
        if (fault) {
            return unit.evidence().equals("DAMAGE_CONFIRMED") ? Verdict.yes("damaged.inspection")
                    : Verdict.needs("INSPECTION_MISSING", "damaged.inspection");
        }
        return unit.evidence().equals("NONE") ? Verdict.no("RETURN_NOT_RECEIVED", "returns.receipt")
                : Verdict.yes("returns.window");
    }
}
