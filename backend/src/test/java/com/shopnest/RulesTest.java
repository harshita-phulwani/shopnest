package com.shopnest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shopnest.approval.BusinessHours;
import com.shopnest.auth.Totp;
import com.shopnest.chat.PrincipalTokens;
import com.shopnest.common.Json;
import com.shopnest.common.Money;
import com.shopnest.policy.Policy.Rules;
import com.shopnest.refund.Eligibility;
import com.shopnest.refund.Eligibility.Reason;
import com.shopnest.refund.Ledger.OrderFacts;
import com.shopnest.refund.Ledger.UnitFacts;
import com.shopnest.refund.QuoteService.Customer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Pure rules: no database, no clock, no network. */
class RulesTest {
    private static final Instant DELIVERED = Instant.parse("2026-11-01T10:00:00Z");
    private static final Rules RULES = new Rules(500_000, 1_000_000, 86_400, 30, List.of("HYGIENE", "GIFT_CARD"));

    @Test
    void amountsAreExactOrRejected() {
        assertEquals(499_999, Money.parseRupees("4999.99"));
        assertEquals(50, Money.parseRupees("0.5"));
        assertEquals(54_000, Money.parseRupees("540"));
        for (String bad : new String[] {null, "", "0", "0.00", "-5", "+5", "1e4", "5000.001", "5,000", " 5", "5 ", "5.", ".5",
                "₹5", "५००", "NaN", "999999999", "0x10"}) {
            assertThrows(Money.InvalidAmount.class, () -> Money.parseRupees(bad), String.valueOf(bad));
        }
    }

    @Test
    void sharesAlwaysAddUp() {
        assertArrayEquals(new long[] {34, 33, 33}, Money.split(100, new long[] {1, 1, 1}));
        assertArrayEquals(new long[] {70_000, 54_000, 36_000}, Money.split(160_000, new long[] {70_000, 54_000, 36_000}));
        java.util.Random random = new java.util.Random(7);
        for (int i = 0; i < 5_000; i++) {
            long[] weights = random.longs(1 + random.nextInt(6), 1, 5_000_000).toArray();
            long sum = java.util.Arrays.stream(weights).sum();
            long total = random.nextLong(sum + 1);
            long[] shares = Money.split(total, weights);
            assertEquals(total, java.util.Arrays.stream(shares).sum());
            for (int k = 0; k < weights.length; k++) {
                assertTrue(shares[k] <= weights[k], "a share may not exceed what its unit has left");
            }
        }
    }

    @Test
    void duplicateAndUnknownJsonFieldsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Json.read("{\"a\":\"1\",\"a\":\"2\"}", Map.class));
        assertThrows(IllegalArgumentException.class, () -> Json.read("{\"directPaise\":\"5\"}", Rules.class));
        assertThrows(IllegalArgumentException.class, () -> Json.read("{\"approved\":true}", Rules.class));
    }

    private static String check(String status, String category, Boolean activated, String evidence, Reason reason, Duration after) {
        OrderFacts order = new OrderFacts("SN-1", "c", status, DELIVERED, DELIVERED, DELIVERED, DELIVERED, false, false, "v2.8", 1, 0,
                "pay", 1, true, 1000, 0, 0);
        UnitFacts unit = new UnitFacts("item-1", "T", "T", "T", category, activated, evidence, 1000, 0, 0);
        return Eligibility.check(order, unit, reason, RULES, DELIVERED.plus(after)).code();
    }

    @Test
    void eligibilityFollowsTypedFacts() {
        Duration day = Duration.ofDays(1);
        assertEquals("ELIGIBLE", check("DELIVERED", "PHYSICAL", null, "RECEIVED", Reason.CHANGED_MIND, day));
        assertEquals("RETURN_NOT_RECEIVED", check("DELIVERED", "PHYSICAL", null, "NONE", Reason.CHANGED_MIND, day));
        assertEquals("INSPECTION_MISSING", check("DELIVERED", "PHYSICAL", null, "RECEIVED", Reason.DAMAGED, day));
        assertEquals("ELIGIBLE", check("DELIVERED", "PHYSICAL", null, "DAMAGE_CONFIRMED", Reason.DAMAGED, day));
        assertEquals("LICENCE_ACTIVATED", check("DELIVERED", "DIGITAL", true, "NONE", Reason.DAMAGED, day));
        assertEquals("ACTIVATION_UNKNOWN", check("DELIVERED", "DIGITAL", null, "NONE", Reason.CHANGED_MIND, day));
        assertEquals("ELIGIBLE", check("DELIVERED", "DIGITAL", false, "NONE", Reason.CHANGED_MIND, day));
        assertEquals("NOT_RETURNABLE", check("DELIVERED", "HYGIENE", null, "RECEIVED", Reason.CHANGED_MIND, day));
        assertEquals("ELIGIBLE", check("DELIVERED", "HYGIENE", null, "DAMAGE_CONFIRMED", Reason.DAMAGED, day));
        assertEquals("NOT_RETURNABLE", check("DELIVERED", "GIFT_CARD", null, "DAMAGE_CONFIRMED", Reason.DAMAGED, day));
        assertEquals("NOT_DELIVERED", check("SHIPPED", "PHYSICAL", null, "NONE", Reason.DAMAGED, day));
        assertEquals("NOT_CANCELLED", check("DELIVERED", "PHYSICAL", null, "RECEIVED", Reason.CANCELLED, day));
        assertEquals("ELIGIBLE", check("CANCELLED", "FREIGHT", null, "NONE", Reason.CANCELLED, Duration.ofDays(90)));
        assertEquals("DELIVERY_CHARGE", check("DELIVERED", "FREIGHT", null, "NONE", Reason.CHANGED_MIND, day));
    }

    @Test
    void theReturnWindowIsInclusiveToTheInstant() {
        Duration window = Duration.ofDays(30);
        assertEquals("ELIGIBLE", check("DELIVERED", "PHYSICAL", null, "RECEIVED", Reason.CHANGED_MIND, window));
        assertEquals("WINDOW_CLOSED", check("DELIVERED", "PHYSICAL", null, "RECEIVED", Reason.CHANGED_MIND, window.plusMillis(1)));
        assertEquals("LATE_FAULT_CLAIM", check("DELIVERED", "PHYSICAL", null, "DAMAGE_CONFIRMED", Reason.DAMAGED, window.plusDays(15)));
    }

    @Test
    void saturdayNightWaitsForMonday() {
        BusinessHours hours = new BusinessHours(Set.of(LocalDate.parse("2026-12-25")));
        assertEquals(Instant.parse("2026-12-07T03:30:00Z"), hours.nextOpening(Instant.parse("2026-12-05T15:35:00Z")));  // Sat 21:05 IST
        assertEquals(Instant.parse("2026-12-07T03:30:00Z"), hours.nextOpening(Instant.parse("2026-12-06T06:00:00Z")));  // Sunday
        assertNull(hours.nextOpening(Instant.parse("2026-12-07T06:00:00Z")));                                          // Monday 11:30
        assertEquals(Instant.parse("2026-12-26T03:30:00Z"), hours.nextOpening(Instant.parse("2026-12-25T06:00:00Z")));  // holiday
    }

    @Test
    void oneTimeCodesMatchTheStandard() {
        // RFC 6238 test vector: the ASCII secret 12345678901234567890 at T=59s.
        assertEquals("287082", Totp.code("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", 59 / 30));
        assertEquals(-1, Totp.match("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", "287082", Instant.ofEpochSecond(300)));
    }

    @Test
    void chatPrincipalsCannotBeForgedOrReusedLater() {
        Instant now = Instant.parse("2026-12-04T10:00:00Z");
        PrincipalTokens tokens = new PrincipalTokens("principal-key-for-tests", Clock.fixed(now, ZoneOffset.UTC));
        String token = tokens.mint(new Customer("cus_1", "s"));
        assertEquals("cus_1", tokens.verify(token).orElseThrow().id());
        assertTrue(tokens.verify("A" + token).isEmpty());
        assertTrue(tokens.verify(token + "0").isEmpty());
        assertTrue(new PrincipalTokens("another-key-entirely", Clock.fixed(now, ZoneOffset.UTC)).verify(token).isEmpty());
        assertTrue(new PrincipalTokens("principal-key-for-tests", Clock.fixed(now.plusSeconds(61), ZoneOffset.UTC)).verify(token).isEmpty());
    }
}
