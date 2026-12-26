package com.shopnest.web;

import com.shopnest.common.Hashes;
import com.shopnest.common.Json;
import com.shopnest.config.ShopnestProperties;
import com.shopnest.gateway.WebhookService;
import com.shopnest.order.CommerceEvents;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Signed events from other systems. Both endpoints verify the raw bytes before reading them. */
@RestController
@Profile("api")
class EventController {
    private final WebhookService webhooks;
    private final CommerceEvents commerce;
    private final String commerceSecret;

    EventController(WebhookService webhooks, CommerceEvents commerce, ShopnestProperties properties) {
        this.webhooks = webhooks;
        this.commerce = commerce;
        this.commerceSecret = ShopnestProperties.require(properties.keys().commerceFeed(), "COMMERCE_FEED_SECRET");
    }

    @PostMapping("/api/webhooks/gateway")
    Map<String, String> gateway(@RequestBody byte[] raw, @RequestHeader(name = "X-Gateway-Signature", required = false) String signature) {
        return Map.of("result", webhooks.receive(raw, signature));
    }

    @PostMapping("/api/commerce/events")
    Map<String, String> commerce(@RequestBody byte[] raw, @RequestHeader(name = "X-Commerce-Signature", required = false) String signature) {
        if (!Hashes.same(Hashes.hmac(commerceSecret, raw), signature)) {
            throw new WebhookService.BadSignature();
        }
        CommerceEvents.Event event = Json.read(new String(raw, StandardCharsets.UTF_8), CommerceEvents.Event.class);
        return Map.of("result", commerce.apply(event));
    }
}
