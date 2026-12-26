package com.shopnest.gateway;

/** The payment provider. Only the worker process has an implementation with a send key. */
public interface GatewayClient {
    enum Status { SUCCESS, PENDING, FAILED_FINAL, UNKNOWN }

    /**
     * What the provider said about one refund. UNKNOWN covers a timeout, a dropped connection, an ambiguous
     * error and a lookup that found nothing. None of those prove that no money moved.
     */
    record Evidence(Status status, String merchantRef, String paymentId, String providerRef, long amountPaise,
                    String currency) {
        public static Evidence unknown() {
            return new Evidence(Status.UNKNOWN, null, null, null, 0, null);
        }
    }

    record Request(String merchantRef, String providerKey, String paymentId, long amountPaise) {}

    /** Sends once. Never retries, and never throws: anything unclear is UNKNOWN. */
    Evidence refund(Request request);

    /** Read-only lookup by our own reference. */
    Evidence inquire(String merchantRef);
}
