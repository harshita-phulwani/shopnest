package com.shopnest.web;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.auth.SessionService;
import com.shopnest.auth.SessionService.Kind;
import com.shopnest.auth.SessionService.Session;
import com.shopnest.chat.ChatService;
import com.shopnest.config.ShopnestProperties;
import com.shopnest.order.OrderViews;
import com.shopnest.order.OrderViews.OrderView;
import com.shopnest.refund.QuoteService;
import com.shopnest.refund.QuoteService.Customer;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.RefundService.RefundView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Everything a signed-in customer's browser can do. Confirming a refund is possible here and only here. */
@RestController
@Profile("api")
@RequestMapping("/api")
class CustomerController {
    static final String LOCALE = "en|hi|hinglish";

    private final SessionService sessions;
    private final Cookies cookies;
    private final OrderViews orders;
    private final QuoteService quotes;
    private final RefundService refunds;
    private final ChatService chat;
    private final RateLimiter limiter;
    private final ShopnestProperties properties;
    private final AuditService audit;

    CustomerController(SessionService sessions, Cookies cookies, OrderViews orders, QuoteService quotes, RefundService refunds,
                       ChatService chat, RateLimiter limiter, ShopnestProperties properties, AuditService audit) {
        this.sessions = sessions;
        this.cookies = cookies;
        this.orders = orders;
        this.quotes = quotes;
        this.refunds = refunds;
        this.chat = chat;
        this.limiter = limiter;
        this.properties = properties;
        this.audit = audit;
    }

    record Login(@NotBlank @Size(max = 200) String username, @NotBlank @Size(max = 200) String password) {}

    record Me(String name, String csrfToken) {}

    @PostMapping("/auth/login")
    ResponseEntity<Me> login(@Valid @RequestBody Login body, HttpServletRequest request) {
        limiter.check("login:" + request.getRemoteAddr(), properties.limits().loginsPerMinute());
        limiter.check("login:c:" + body.username().toLowerCase(), properties.limits().loginsPerMinute());
        SessionService.NewSession created = sessions.login(Kind.CUSTOMER, body.username(), body.password())
                .orElseThrow(() -> new ApiException(401, "WRONG_CREDENTIALS"));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookies.set(AuthFilter.CUSTOMER_COOKIE, created.token()))
                .body(new Me(created.session().name(), created.session().csrf()));
    }

    @GetMapping("/auth/me")
    Me me(@RequestAttribute(AuthFilter.SESSION) Session session) {
        return new Me(session.name(), session.csrf());
    }

    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(@RequestAttribute(AuthFilter.SESSION) Session session) {
        sessions.logout(session);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookies.clear(AuthFilter.CUSTOMER_COOKIE)).build();
    }

    @GetMapping("/orders")
    List<OrderView> orders(@RequestAttribute(AuthFilter.SESSION) Session session) {
        return orders.list(session.subjectId());
    }

    @GetMapping("/refunds")
    List<RefundView> refunds(@RequestAttribute(AuthFilter.SESSION) Session session) {
        return refunds.list(session.subjectId());
    }

    /** The trusted card. Its nonce goes straight to the browser and never passes through the chatbot. */
    @PostMapping("/quotes/{id}/card")
    QuoteService.Card card(@RequestAttribute(AuthFilter.SESSION) Session session, @PathVariable String id,
                           @RequestParam(defaultValue = "en") @Pattern(regexp = LOCALE) String locale) {
        return quotes.card(customer(session), id, locale).orElseThrow(() -> new ApiException(410, "QUOTE_EXPIRED"));
    }

    record Confirm(@NotBlank @Size(max = 64) String quoteRef, @NotBlank @Size(max = 64) String confirmationRef,
                   @NotBlank @Size(max = 64) String idempotencyKey) {}

    /** The outcome without the reason. Saying which limit applied would teach people how to stay under it. */
    record PublicOutcome(String code, RefundView refund) {
        static PublicOutcome of(RefundService.Outcome o) {
            return new PublicOutcome(o.code(), o.refund());
        }
    }

    @PostMapping("/refunds")
    PublicOutcome confirm(@RequestAttribute(AuthFilter.SESSION) Session session, @Valid @RequestBody Confirm body) {
        limiter.check("confirm:" + session.subjectId(), 10);
        return PublicOutcome.of(audit.tool(Actor.customer(session.subjectId()), "issue_refund", Map.of("quoteRef", body.quoteRef()),
                () -> refunds.confirm(customer(session), body.quoteRef(), body.confirmationRef(), body.idempotencyKey()),
                RefundService.Outcome::code));
    }

    @PostMapping("/refunds/{rid}/withdraw")
    PublicOutcome withdraw(@RequestAttribute(AuthFilter.SESSION) Session session, @PathVariable String rid) {
        return PublicOutcome.of(refunds.withdraw(customer(session), rid));
    }

    record Turn(@Size(max = 64) String conversationId, long version, @NotBlank @Size(max = 64) String turnId,
                @NotNull @Pattern(regexp = LOCALE) String locale, @Size(max = 4000) String text, Map<String, Object> event) {}

    @PostMapping("/chat/turn")
    ChatService.Reply turn(@RequestAttribute(AuthFilter.SESSION) Session session, @Valid @RequestBody Turn body) {
        limiter.check("turn:" + session.subjectId(), properties.limits().turnsPerMinute());
        if ((body.text() == null) == (body.event() == null)) {
            throw new ApiException(400, "INVALID_REQUEST");
        }
        return chat.turn(customer(session), body.conversationId(), body.version(), body.turnId(), body.locale(), body.text(),
                body.event());
    }

    private static Customer customer(Session session) {
        return new Customer(session.subjectId(), session.id());
    }
}
