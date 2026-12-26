package com.shopnest.web;

import com.shopnest.auth.SessionService;
import com.shopnest.auth.SessionService.Kind;
import com.shopnest.auth.SessionService.Session;
import com.shopnest.chat.PrincipalTokens;
import com.shopnest.common.Hashes;
import com.shopnest.refund.QuoteService.Customer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Decides who is calling before any controller runs. Each path prefix accepts one kind of identity, and
 * a path that matches nothing is refused. Customer ids are taken from here and nowhere else.
 */
public class AuthFilter extends OncePerRequestFilter {
    public static final String CUSTOMER_COOKIE = "SN_CUSTOMER";
    public static final String STAFF_COOKIE = "SN_STAFF";
    static final String SESSION = "shopnest.session";
    static final String TOOL_CUSTOMER = "shopnest.toolCustomer";
    /** These endpoints verify their own credential: a password or a signature over the body. */
    private static final Set<String> OPEN = Set.of("/api/auth/login", "/api/staff/auth/login", "/api/webhooks/gateway",
            "/api/commerce/events", "/actuator/health");

    private final SessionService sessions;
    private final PrincipalTokens principals;
    private final String chatbotToken;

    public AuthFilter(SessionService sessions, PrincipalTokens principals, String chatbotToken) {
        this.sessions = sessions;
        this.principals = principals;
        this.chatbotToken = chatbotToken;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        String path = request.getServletPath();
        if (OPEN.contains(path)) {
            chain.doFilter(request, response);
        } else if (path.startsWith("/api/staff/")) {
            session(request, response, chain, Kind.STAFF, STAFF_COOKIE);
        } else if (path.startsWith("/api/")) {
            session(request, response, chain, Kind.CUSTOMER, CUSTOMER_COOKIE);
        } else if (path.startsWith("/internal/tools/")) {
            tool(request, response, chain);
        } else {
            refuse(response, 404, "NOT_FOUND");
        }
    }

    private void session(HttpServletRequest request, HttpServletResponse response, FilterChain chain, Kind kind, String cookie)
            throws ServletException, IOException {
        Optional<Session> session = sessions.find(kind, cookie(request, cookie));
        if (session.isEmpty()) {
            refuse(response, 401, "SIGN_IN_REQUIRED");
        } else if (!request.getMethod().equals("GET")
                && !Hashes.same(session.get().csrf(), request.getHeader("X-CSRF-Token"))) {
            refuse(response, 403, "CSRF");
        } else {
            request.setAttribute(SESSION, session.get());
            chain.doFilter(request, response);
        }
    }

    private void tool(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<Customer> customer = Hashes.same("Bearer " + chatbotToken, request.getHeader("Authorization"))
                ? principals.verify(request.getHeader("X-Principal")) : Optional.empty();
        if (customer.isEmpty()) {
            refuse(response, 401, "UNAUTHENTICATED");
            return;
        }
        request.setAttribute(TOOL_CUSTOMER, customer.get());
        chain.doFilter(request, response);
    }

    private static String cookie(HttpServletRequest request, String name) {
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if (c.getName().equals(name)) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    private static void refuse(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"" + code + "\"}");
    }
}
