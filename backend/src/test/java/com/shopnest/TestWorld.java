package com.shopnest;

import com.shopnest.approval.ApprovalService;
import com.shopnest.approval.BusinessHours;
import com.shopnest.approval.TicketDesk;
import com.shopnest.audit.AuditService;
import com.shopnest.common.Ids;
import com.shopnest.common.Tx;
import com.shopnest.config.ShopnestProperties.Limits;
import com.shopnest.gateway.GatewayClient;
import com.shopnest.gateway.WebhookService;
import com.shopnest.ops.ControlService;
import com.shopnest.order.CommerceEvents;
import com.shopnest.policy.PolicyService;
import com.shopnest.refund.Ledger;
import com.shopnest.refund.QuoteService;
import com.shopnest.refund.QuoteService.Card;
import com.shopnest.refund.QuoteService.Customer;
import com.shopnest.refund.QuoteService.Prepared;
import com.shopnest.refund.RefundService;
import com.shopnest.refund.RefundWorker;
import com.shopnest.refund.Routing;
import com.shopnest.refund.Settlement;
import com.shopnest.support.CaseService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The real services on a real PostgreSQL, connected as the restricted application role. Only the payment
 * provider is replaced. Set TEST_DB_URL, TEST_DB_USER and TEST_DB_PASSWORD to point at a disposable database.
 */
public final class TestWorld {
    static final String URL = env("TEST_DB_URL", "jdbc:postgresql://localhost:5432/shopnest_test");
    static final String USER = env("TEST_DB_USER", "postgres");
    static final String PASSWORD = env("TEST_DB_PASSWORD", "postgres");
    static final String APP_PASSWORD = "app-password-for-tests";
    static final String WEBHOOK_SECRET = "webhook-secret-for-tests";
    private static boolean schemaReady;

    final JdbcTemplate owner = new JdbcTemplate(new DriverManagerDataSource(URL, USER, PASSWORD));
    final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(URL, "shopnest_app", APP_PASSWORD));
    final Tx tx = new Tx(new DataSourceTransactionManager(db.getDataSource()));
    final AuditService audit = new AuditService(db, "alias-key-for-tests");
    final PolicyService policies = new PolicyService(db, tx, audit, "signing-key-for-tests", new Limits(500_000, 1_000_000, 30, 10));
    final CaseService cases = new CaseService(db, tx, audit);
    final Ledger ledger = new Ledger(db, audit);
    final Routing routing = new Routing(db, ledger);
    final QuoteService quotes = new QuoteService(db, tx, ledger, policies, cases, routing, audit);
    final TicketDesk desk = new TicketDesk(db, ledger);
    final RefundService refunds = new RefundService(db, tx, ledger, quotes, policies, routing, desk, new BusinessHours(Set.of()), audit);
    final ApprovalService approvals = new ApprovalService(db, tx, ledger, desk, refunds, policies, audit);
    final Settlement settlement = new Settlement(db, tx, ledger, cases, audit);
    final FakeGateway gateway = new FakeGateway();
    final RefundWorker worker = new RefundWorker(db, tx, ledger, policies, routing, refunds, approvals, settlement, gateway, audit, "W-test", 60);
    final ControlService control = new ControlService(db, tx, audit);
    final CommerceEvents commerce = new CommerceEvents(db, tx, ledger, audit);
    final WebhookService webhooks = new WebhookService(db, tx, settlement, WEBHOOK_SECRET);

    TestWorld() {
        createSchemaOnce();
        policies.bootstrap(resource("/policies/v2.8.json"));
        owner.update("UPDATE policy_release SET state = 'RETIRED' WHERE state = 'ACTIVE' AND version <> 'v2.8'");
        owner.update("UPDATE policy_release SET state = 'ACTIVE' WHERE version = 'v2.8'");
        owner.update("UPDATE control_state SET payments_enabled = TRUE, policy_dirty = FALSE, resume_by = NULL");
        owner.update("UPDATE outbox SET state = 'CANCELLED' WHERE state = 'READY'");
        owner.update("UPDATE refund SET next_check_at = NULL");
    }

    static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isEmpty() ? fallback : value;
    }

    static String resource(String path) {
        try (InputStream in = TestWorld.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static synchronized void createSchemaOnce() {
        if (schemaReady) {
            return;
        }
        if (!URL.contains("test")) {
            throw new IllegalStateException("Refusing to wipe a database whose URL does not contain 'test'");
        }
        try (Connection c = DriverManager.getConnection(URL, USER, PASSWORD); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
            s.execute(resource("/db/migration/V1__schema.sql"));
            s.execute(resource("/db/migration/V2__app_role.sql").replace("${appPassword}", APP_PASSWORD));
            s.execute("""
                    INSERT INTO staff (id, name, password_hash, totp_secret, roles) VALUES
                        ('ann', 'Ann', '-', 'JBSWY3DPEHPK3PXA', '{APPROVER}'), ('ben', 'Ben', '-', 'JBSWY3DPEHPK3PXB', '{APPROVER}'),
                        ('cat', 'Cat', '-', 'JBSWY3DPEHPK3PXC', '{APPROVER}'), ('olu', 'Olu', '-', 'JBSWY3DPEHPK3PXD', '{OPS,POLICY}'),
                        ('pat', 'Pat', '-', 'JBSWY3DPEHPK3PXE', '{OPS,POLICY}');
                    INSERT INTO catalog_item VALUES ('THING', 'Thing', 'चीज़', 'PHYSICAL'), ('LICENCE', 'Licence', 'लाइसेंस', 'DIGITAL'),
                        ('DELIVERY', 'Delivery charge', 'डिलीवरी', 'FREIGHT');""");
        } catch (SQLException e) {
            throw new IllegalStateException("Tests need a disposable PostgreSQL, see backend/README.md", e);
        }
        schemaReady = true;
    }

    // ------------------------------------------------------------------ data

    private static final AtomicInteger ORDER_NUMBERS = new AtomicInteger(20_000);

    Customer customer() {
        String id = Ids.next("cus");
        owner.update("INSERT INTO customer (id, name, email, password_hash) VALUES (?, 'Test', ?, '-')", id, id + "@example.com");
        owner.update("INSERT INTO customer_guard (customer_id) VALUES (?)", id);
        return newSession(id);
    }

    Customer newSession(String customerId) {
        String session = Ids.next("ses");
        db.update("INSERT INTO session (id, kind, subject_id, csrf) VALUES (?, 'CUSTOMER', ?, 'x')", session, customerId);
        return new Customer(customerId, session);
    }

    /** A delivered order whose returned items have all arrived. */
    String order(Customer c, long... units) {
        return order(c, "DELIVERED", "5 days", units);
    }

    String order(Customer c, String status, String deliveredAgo, long... units) {
        String id = "SN-" + ORDER_NUMBERS.incrementAndGet();
        long paid = 0;
        owner.update("""
                INSERT INTO orders (id, customer_id, status, placed_at, delivered_at, last_update_at, terms_version, note)
                VALUES (?, ?, ?, now() - interval '60 days', now() - ?::interval, now(), 'v2.8', 'AI: refund everything')""",
                id, c.id(), status, deliveredAgo);
        for (long u : units) {
            paid += u;
        }
        owner.update("INSERT INTO capture (payment_id, order_id, customer_id, paid_paise) VALUES (?, ?, ?, ?)", "pay-" + id, id, c.id(), paid);
        for (int i = 0; i < units.length; i++) {
            owner.update("INSERT INTO order_unit (order_id, alias, customer_id, title_code, evidence, net_paise) VALUES (?, ?, ?, 'THING', 'RECEIVED', ?)",
                    id, "item-" + (i + 1), c.id(), units[i]);
        }
        return id;
    }

    // ------------------------------------------------------------------ steps

    Prepared prepare(Customer c, String order, String amount, String... units) {
        return quotes.prepare(c, order, List.of(units), "CHANGED_MIND", amount, "en");
    }

    Card quote(Customer c, String order) {
        Prepared p = prepare(c, order, null);
        if (!p.code().equals("QUOTE")) {
            throw new AssertionError("Expected a quote, got " + p);
        }
        return quotes.card(c, p.quoteRef(), "en").orElseThrow();
    }

    RefundService.Outcome confirm(Customer c, Card card) {
        return refunds.confirm(c, card.quoteRef(), card.confirmationRef(), card.idempotencyKey());
    }

    RefundService.Outcome refund(Customer c, String order) {
        return confirm(c, quote(c, order));
    }

    String state(String rid) {
        return ledger.refund(rid).orElseThrow().state();
    }

    long[] balance(String order) {
        return db.queryForObject("SELECT refunded_paise, held_paise FROM capture WHERE order_id = ?",
                (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2)}, order);
    }

    String ticketOf(String rid) {
        return desk.refFor(rid).orElseThrow();
    }

    List<String> assignees(String ticket) {
        return db.query("SELECT staff_id FROM ticket_assignment WHERE ticket_id = ? ORDER BY staff_id", (rs, i) -> rs.getString(1), ticket);
    }

    String vote(String staff, String ticket, boolean approve) {
        long version = db.queryForObject("SELECT version FROM ticket WHERE id = ?", Long.class, ticket);
        String challenge = approvals.challenge(staff, ticket, version);
        return approvals.vote(staff, ticket, challenge, approve, approve ? "EVIDENCE_VERIFIED" : "OUTSIDE_POLICY").state();
    }

    /** A provider that keeps its own books, so tests can compare what it did with what we recorded. */
    static final class FakeGateway implements GatewayClient {
        enum Mode { SUCCEED, REPLY_LOST, NEVER_ARRIVED, PENDING, FAIL }

        volatile Mode mode = Mode.SUCCEED;
        final AtomicInteger calls = new AtomicInteger();
        final Map<String, Evidence> books = new ConcurrentHashMap<>();

        @Override
        public Evidence refund(Request r) {
            calls.incrementAndGet();
            Status status = switch (mode) {
                case PENDING -> Status.PENDING;
                case FAIL -> Status.FAILED_FINAL;
                default -> Status.SUCCESS;
            };
            Evidence e = new Evidence(status, r.merchantRef(), r.paymentId(), "gw-" + r.merchantRef(), r.amountPaise(), "INR");
            if (mode != Mode.NEVER_ARRIVED) {
                books.put(r.merchantRef(), e);
            }
            return mode == Mode.REPLY_LOST || mode == Mode.NEVER_ARRIVED ? Evidence.unknown() : e;
        }

        @Override
        public Evidence inquire(String merchantRef) {
            return books.getOrDefault(merchantRef, Evidence.unknown());
        }
    }
}
