package com.shopnest.gateway;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.shopnest.common.Json;
import com.shopnest.config.ShopnestProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Talks to the gateway over HTTP with separate send and read keys. */
public class HttpGatewayClient implements GatewayClient {
    private static final Logger log = LoggerFactory.getLogger(HttpGatewayClient.class);
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final ShopnestProperties.Gateway config;

    public HttpGatewayClient(ShopnestProperties.Gateway config) {
        ShopnestProperties.require(config.sendKey(), "GATEWAY_SEND_KEY");
        ShopnestProperties.require(config.readKey(), "GATEWAY_READ_KEY");
        this.config = config;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Body(String status, @JsonProperty("merchant_ref") String merchantRef, @JsonProperty("payment_id") String paymentId,
                @JsonProperty("refund_id") String refundId, @JsonProperty("amount_paise") long amountPaise, String currency) {}

    @Override
    public Evidence refund(Request r) {
        String body = Json.write(Map.of("merchant_ref", r.merchantRef(), "payment_id", r.paymentId(),
                "amount_paise", r.amountPaise(), "currency", "INR"));
        return call(HttpRequest.newBuilder(URI.create(config.url() + "/v1/refunds"))
                .header("Authorization", "Bearer " + config.sendKey())
                .header("Idempotency-Key", r.providerKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    @Override
    public Evidence inquire(String merchantRef) {
        return call(HttpRequest.newBuilder(URI.create(config.url() + "/v1/refunds/" + merchantRef))
                .header("Authorization", "Bearer " + config.readKey()).GET());
    }

    private Evidence call(HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = http.send(request.timeout(config.timeout()).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                // Even a 4xx is not proof: an earlier attempt with this key may already have succeeded.
                log.warn("gateway answered status={}", response.statusCode());
                return Evidence.unknown();
            }
            Body body = Json.read(response.body(), Body.class);
            Status status = switch (String.valueOf(body.status())) {
                case "processed" -> Status.SUCCESS;
                case "pending" -> Status.PENDING;
                case "failed" -> Status.FAILED_FINAL;
                default -> Status.UNKNOWN;
            };
            return new Evidence(status, body.merchantRef(), body.paymentId(), body.refundId(), body.amountPaise(), body.currency());
        } catch (IOException | IllegalArgumentException e) {
            log.warn("gateway gave no usable answer: {}", e.getClass().getSimpleName());
            return Evidence.unknown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Evidence.unknown();
        }
    }
}
