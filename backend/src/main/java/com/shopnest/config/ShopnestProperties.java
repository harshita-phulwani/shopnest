package com.shopnest.config;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Secrets have no defaults on purpose. Each process is given only the ones it needs: the API never
 * receives the gateway send key and the worker never receives the principal key.
 */
@ConfigurationProperties("shopnest")
public record ShopnestProperties(
        Keys keys, Chatbot chatbot, Gateway gateway, Limits limits, Support support, String auditExportDir) {

    public record Keys(
            String policySigning, String auditAlias, String principal, String gatewayWebhook, String commerceFeed) {}

    public record Chatbot(String url, String serviceToken, Duration timeout) {}

    public record Gateway(String url, String sendKey, String readKey, Duration timeout) {}

    /** Hard ceilings. A policy release may set lower limits, never higher ones. */
    public record Limits(long directPaise, long capPaise, int turnsPerMinute, int loginsPerMinute) {}

    public record Support(List<LocalDate> holidays) {}

    /** Fails at start-up, by name, when a process is missing a secret it needs. */
    public static String require(String value, String name) {
        if (value == null || value.length() < 16) {
            throw new IllegalStateException(name + " must be set to at least 16 characters");
        }
        return value;
    }
}
