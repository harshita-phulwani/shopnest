package com.shopnest.chat;

import com.shopnest.common.Hashes;
import com.shopnest.common.Json;
import com.shopnest.refund.QuoteService.Customer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.Optional;

/**
 * A short-lived pass for one chat turn. The chatbot carries it back on every tool call but cannot make or
 * change one, so it can only read as the customer whose turn is running.
 */
public class PrincipalTokens {
    private static final String AUDIENCE = "chat-tools";
    private static final long LIFETIME_SECONDS = 60;
    private final String key;
    private final Clock clock;

    public PrincipalTokens(String key, Clock clock) {
        this.key = key;
        this.clock = clock;
    }

    record Claims(String aud, String customer, String session, long exp) {}

    public String mint(Customer customer) {
        Claims claims = new Claims(AUDIENCE, customer.id(), customer.sessionId(), clock.instant().getEpochSecond() + LIFETIME_SECONDS);
        String body = Base64.getUrlEncoder().withoutPadding().encodeToString(Json.write(claims).getBytes(StandardCharsets.UTF_8));
        return body + "." + Hashes.hmac(key, body);
    }

    public Optional<Customer> verify(String token) {
        if (token == null || token.length() > 1024) {
            return Optional.empty();
        }
        int dot = token.indexOf('.');
        if (dot < 1 || !Hashes.same(Hashes.hmac(key, token.substring(0, dot)), token.substring(dot + 1))) {
            return Optional.empty();
        }
        String json = new String(Base64.getUrlDecoder().decode(token.substring(0, dot)), StandardCharsets.UTF_8);
        Claims claims = Json.read(json, Claims.class);
        boolean live = AUDIENCE.equals(claims.aud()) && claims.exp() > clock.instant().getEpochSecond();
        return live ? Optional.of(new Customer(claims.customer(), claims.session())) : Optional.empty();
    }
}
