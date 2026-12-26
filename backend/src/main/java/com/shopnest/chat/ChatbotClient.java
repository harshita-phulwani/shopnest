package com.shopnest.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.shopnest.common.Json;
import com.shopnest.config.ShopnestProperties;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Calls the Python chatbot service. Empty means it is down or slow, and the caller shows menus instead. */
public class ChatbotClient {
    private static final Logger log = LoggerFactory.getLogger(ChatbotClient.class);
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final ShopnestProperties.Chatbot config;

    public ChatbotClient(ShopnestProperties.Chatbot config) {
        ShopnestProperties.require(config.serviceToken(), "CHATBOT_SERVICE_TOKEN");
        this.config = config;
    }

    public Optional<JsonNode> turn(String principal, Map<String, Object> payload) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(config.url() + "/v1/turn"))
                    .timeout(config.timeout())
                    .header("Authorization", "Bearer " + config.serviceToken())
                    .header("X-Principal", principal)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.write(payload))).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || response.body().length() > 65_536) {
                log.warn("chatbot answered status={}", response.statusCode());
                return Optional.empty();
            }
            return Optional.of(Json.MAPPER.readTree(response.body()));
        } catch (IOException e) {
            log.warn("chatbot unavailable: {}", e.getClass().getSimpleName());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
