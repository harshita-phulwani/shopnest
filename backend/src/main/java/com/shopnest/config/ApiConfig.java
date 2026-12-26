package com.shopnest.config;

import static com.shopnest.config.ShopnestProperties.require;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.shopnest.audit.AuditService;
import com.shopnest.auth.SessionService;
import com.shopnest.chat.ChatService;
import com.shopnest.chat.ChatbotClient;
import com.shopnest.chat.PrincipalTokens;
import com.shopnest.common.Tx;
import com.shopnest.gateway.WebhookService;
import com.shopnest.ops.ControlService;
import com.shopnest.order.CommerceEvents;
import com.shopnest.order.OrderViews;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.Settlement;
import com.shopnest.web.AuthFilter;
import com.shopnest.web.Cookies;
import com.shopnest.web.RateLimiter;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/** The web-facing process. It can authorise a refund but has no key to send one. */
@Configuration
@Profile("api")
class ApiConfig {
    /** Request bodies follow the same strict rules as internal JSON. */
    @Bean
    Jackson2ObjectMapperBuilderCustomizer strictJson() {
        return builder -> builder
                .featuresToEnable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                .featuresToDisable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                .postConfigurer(mapper -> mapper.getFactory()
                        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION.mappedFeature()));
    }

    @Bean
    SessionService sessionService(JdbcTemplate db, Tx tx, AuditService audit) {
        return new SessionService(db, tx, audit);
    }

    @Bean
    PrincipalTokens principalTokens(ShopnestProperties p) {
        return new PrincipalTokens(require(p.keys().principal(), "PRINCIPAL_KEY"), Clock.systemUTC());
    }

    @Bean
    AuthFilter authFilter(SessionService sessions, PrincipalTokens principals, ShopnestProperties p) {
        return new AuthFilter(sessions, principals, require(p.chatbot().serviceToken(), "CHATBOT_SERVICE_TOKEN"));
    }

    @Bean
    Cookies cookies(@Value("${shopnest.secure-cookies}") boolean secure) {
        return new Cookies(secure);
    }

    @Bean
    RateLimiter rateLimiter() {
        return new RateLimiter(Clock.systemUTC());
    }

    @Bean
    OrderViews orderViews(Ledger ledger, RefundService refunds) {
        return new OrderViews(ledger, refunds);
    }

    @Bean
    ChatService chatService(JdbcTemplate db, PrincipalTokens tokens, ShopnestProperties p) {
        return new ChatService(db, tokens, new ChatbotClient(p.chatbot()));
    }

    @Bean
    ControlService controlService(JdbcTemplate db, Tx tx, AuditService audit) {
        return new ControlService(db, tx, audit);
    }

    @Bean
    CommerceEvents commerceEvents(JdbcTemplate db, Tx tx, Ledger ledger, AuditService audit) {
        return new CommerceEvents(db, tx, ledger, audit);
    }

    @Bean
    WebhookService webhookService(JdbcTemplate db, Tx tx, Settlement settlement, ShopnestProperties p) {
        return new WebhookService(db, tx, settlement, require(p.keys().gatewayWebhook(), "GATEWAY_WEBHOOK_SECRET"));
    }
}
