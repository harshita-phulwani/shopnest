package com.shopnest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Starts the real application with migrations and demo data, and checks who may call what. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"api", "demo"})
class ApplicationTest {
    private static final String DATABASE = "shopnest_app_test";

    @Autowired
    private TestRestTemplate http;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry r) throws Exception {
        try (Connection c = DriverManager.getConnection(TestWorld.URL, TestWorld.USER, TestWorld.PASSWORD); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
            s.execute("CREATE DATABASE " + DATABASE);
        }
        r.add("DB_URL", () -> TestWorld.URL.replaceAll("/[^/]+$", "/" + DATABASE));
        r.add("DB_OWNER", () -> TestWorld.USER);
        r.add("DB_OWNER_PASSWORD", () -> TestWorld.PASSWORD);
        r.add("DB_APP_PASSWORD", () -> TestWorld.APP_PASSWORD);
        r.add("SECURE_COOKIES", () -> "false");
        for (String key : new String[] {"POLICY_SIGNING_KEY", "AUDIT_ALIAS_KEY", "PRINCIPAL_KEY", "GATEWAY_WEBHOOK_SECRET",
                "COMMERCE_FEED_SECRET", "CHATBOT_SERVICE_TOKEN"}) {
            r.add(key, () -> "only-for-tests-" + key);
        }
        r.add("CHATBOT_URL", () -> "http://127.0.0.1:1");
    }

    private ResponseEntity<Map> call(HttpMethod method, String path, Object body, String cookie, String csrf) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (cookie != null) {
            headers.add(HttpHeaders.COOKIE, cookie);
        }
        if (csrf != null) {
            headers.add("X-CSRF-Token", csrf);
        }
        return http.exchange(path, method, new HttpEntity<>(body, headers), Map.class);
    }

    @Test
    void identityComesOnlyFromTheRightSession() {
        assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.GET, "/api/refunds", null, null, null).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.POST, "/internal/tools/lookup_order", Map.of(), null, null).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, call(HttpMethod.GET, "/anything", null, null, null).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.POST, "/api/webhooks/gateway", Map.of("a", "b"), null, null).getStatusCode());

        ResponseEntity<Map> login = call(HttpMethod.POST, "/api/auth/login",
                Map.of("username", "asha@example.com", "password", "shopnest-demo"), null, null);
        assertEquals(HttpStatus.OK, login.getStatusCode());
        String cookie = login.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";")[0];
        String csrf = (String) login.getBody().get("csrfToken");
        assertTrue(login.getHeaders().getFirst(HttpHeaders.SET_COOKIE).contains("HttpOnly"));

        assertEquals(HttpStatus.UNAUTHORIZED, call(HttpMethod.GET, "/api/staff/control", null, cookie, csrf).getStatusCode());
        assertEquals(HttpStatus.UNAUTHORIZED,
                call(HttpMethod.GET, "/api/staff/control", null, cookie.replace("SN_CUSTOMER", "SN_STAFF"), csrf).getStatusCode());
        Map<String, Object> turn = Map.of("version", 0, "turnId", "t1", "locale", "en", "text", "hello");
        assertEquals(HttpStatus.FORBIDDEN, call(HttpMethod.POST, "/api/chat/turn", turn, cookie, null).getStatusCode());
        ResponseEntity<Map> reply = call(HttpMethod.POST, "/api/chat/turn", turn, cookie, csrf);
        assertEquals(HttpStatus.OK, reply.getStatusCode());
        assertEquals(true, reply.getBody().get("fallback"), "with the chatbot down the customer still gets menus");
        assertNotNull(reply.getBody().get("conversationId"));
        Map<String, Object> smuggled = Map.of("version", 0, "turnId", "t2", "locale", "en", "text", "hi", "customerId", "cus_2");
        assertEquals(HttpStatus.BAD_REQUEST, call(HttpMethod.POST, "/api/chat/turn", smuggled, cookie, csrf).getStatusCode());
    }
}
