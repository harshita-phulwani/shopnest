package com.shopnest.gateway;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.shopnest.common.Hashes;
import com.shopnest.common.Json;
import com.shopnest.common.Tx;
import com.shopnest.gateway.GatewayClient.Evidence;
import com.shopnest.gateway.GatewayClient.Status;
import com.shopnest.refund.Settlement;
import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.JdbcTemplate;

/** Receives provider events. It holds a verification secret only, so it can record evidence but never send. */
public class WebhookService {
    private final JdbcTemplate db;
    private final Tx tx;
    private final Settlement settlement;
    private final String secret;

    public WebhookService(JdbcTemplate db, Tx tx, Settlement settlement, String secret) {
        this.db = db;
        this.tx = tx;
        this.settlement = settlement;
        this.secret = secret;
    }

    public static final class BadSignature extends RuntimeException {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Event(@JsonProperty("event_id") String eventId, String status, @JsonProperty("merchant_ref") String merchantRef,
                 @JsonProperty("payment_id") String paymentId, @JsonProperty("refund_id") String refundId,
                 @JsonProperty("amount_paise") long amountPaise, String currency) {}

    /** Verifies the original bytes before parsing them, then applies each event id once. */
    public String receive(byte[] raw, String signature) {
        if (!Hashes.same(Hashes.hmac(secret, raw), signature)) {
            throw new BadSignature();
        }
        Event event = Json.read(new String(raw, StandardCharsets.UTF_8), Event.class);
        return tx.call(() -> {
            int added = db.update("INSERT INTO webhook_inbox (provider, event_id, rid, status) VALUES ('gateway', ?, ?, ?) ON CONFLICT DO NOTHING",
                    event.eventId(), event.merchantRef(), event.status());
            if (added == 0) {
                return "DUPLICATE";
            }
            boolean known = db.queryForObject("SELECT COUNT(*) FROM refund WHERE rid = ?", Integer.class, event.merchantRef()) == 1;
            Status status = switch (String.valueOf(event.status())) {
                case "processed" -> Status.SUCCESS;
                case "pending" -> Status.PENDING;
                case "failed" -> Status.FAILED_FINAL;
                default -> null;
            };
            String result = !known ? "ORPHAN" : status == null ? "IGNORED" : settlement.apply(event.merchantRef(),
                    new Evidence(status, event.merchantRef(), event.paymentId(), event.refundId(), event.amountPaise(),
                            event.currency()), "WEBHOOK");
            db.update("UPDATE webhook_inbox SET result = ? WHERE provider = 'gateway' AND event_id = ?", result, event.eventId());
            return result;
        });
    }
}
