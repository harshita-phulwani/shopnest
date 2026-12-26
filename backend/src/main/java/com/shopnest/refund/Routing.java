package com.shopnest.refund;

import static com.shopnest.common.Times.db;

import com.shopnest.policy.Policy.Rules;
import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Decides who has to agree to an eligible refund. The caller holds the customer guard, so the exposure read
 * here cannot change before the new debit is committed.
 */
public class Routing {
    /** Above this amount two different people must approve, whatever the reason for review. */
    static final long TWO_VOTES_ABOVE_PAISE = 1_000_000;

    private final JdbcTemplate db;
    private final Ledger ledger;

    public Routing(JdbcTemplate db, Ledger ledger) {
        this.db = db;
        this.ledger = ledger;
    }

    public record Route(boolean review, String reason, int votes) {}

    /** @param lastDecisionAt this customer's previous decision, or null to skip the clock check */
    public Route decide(String customerId, long amount, Instant t, Rules rules, Instant lastDecisionAt) {
        String reason = "WITHIN_LIMITS";
        boolean risk = false;
        if (lastDecisionAt != null && t.isBefore(lastDecisionAt)) {
            reason = "CLOCK_REGRESSION";
        } else if (riskFlag(customerId) || nearLimitBurst(customerId, amount, t, rules)) {
            reason = "RISK";
            risk = true;
        } else if (amount > rules.directPaise()) {
            reason = "ABOVE_DIRECT_LIMIT";
        } else if (ledger.exposure(customerId, t, rules.windowSeconds()) + amount > rules.capPaise()) {
            reason = "ABOVE_ROLLING_CAP";
        }
        int votes = risk || amount > TWO_VOTES_ABOVE_PAISE ? 2 : 1;
        return new Route(!reason.equals("WITHIN_LIMITS"), reason, votes);
    }

    boolean riskFlag(String customerId) {
        return db.queryForObject("SELECT risk_flag FROM customer WHERE id = ?", Boolean.class, customerId);
    }

    /** The third request in seven days for 90 to 100 percent of the direct limit goes to a person. */
    private boolean nearLimitBurst(String customerId, long amount, Instant t, Rules rules) {
        long floor = rules.directPaise() * 9 / 10;
        if (amount < floor || amount > rules.directPaise()) {
            return false;
        }
        int earlier = db.queryForObject("""
                SELECT COUNT(*) FROM refund
                 WHERE customer_id = ? AND created_at > ? AND amount_paise BETWEEN ? AND ?""",
                Integer.class, customerId, db(t.minus(Duration.ofDays(7))), floor, rules.directPaise());
        return earlier >= 2;
    }
}
