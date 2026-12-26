package com.shopnest.audit;

import com.shopnest.common.Hashes;
import com.shopnest.common.Ids;
import com.shopnest.common.Json;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Append-only evidence. Financial events are written with {@link #event} inside the transaction that
 * moves the money, so neither exists without the other. Tool calls are wrapped by {@link #tool}, which
 * records a START before any work: if that insert fails the tool does not run.
 *
 * <p>Details are allow-listed typed values. Chat text, contact details, notes, secrets and raw provider
 * bodies are never passed in.
 */
public class AuditService {
    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final JdbcTemplate db;
    private final String aliasKey;

    public AuditService(JdbcTemplate db, String aliasKey) {
        this.db = db;
        this.aliasKey = aliasKey;
    }

    public record Actor(String type, String id) {
        public static final Actor SYSTEM = new Actor("SYSTEM", "system");
        public static final Actor WORKER = new Actor("SYSTEM", "worker");
        public static final Actor PROVIDER = new Actor("PROVIDER", "gateway");
        public static final Actor COMMERCE = new Actor("FEED", "commerce");

        public static Actor customer(String id) {
            return new Actor("CUSTOMER", id);
        }

        public static Actor staff(String id) {
            return new Actor("STAFF", id);
        }
    }

    /** Customers appear under a keyed alias, so the log alone does not identify anyone. */
    public String alias(String customerId) {
        return "c_" + Hashes.hmac(aliasKey, customerId).substring(0, 16);
    }

    public void event(Actor actor, String action, String orderId, String rid, String decision, String reason,
                      Map<String, ?> detail) {
        insert(Ids.next("E"), "EVENT", actor, action, orderId, rid, decision, reason, detail);
    }

    /** Runs a tool call between a START and a RESULT record that share one call id. */
    public <T> T tool(Actor actor, String action, Map<String, ?> arguments, Supplier<T> work,
                      Function<T, String> decision) {
        String callId = Ids.next("T");
        insert(callId, "START", actor, action, null, null, null, null, arguments);
        T result;
        try {
            result = work.get();
        } catch (RuntimeException e) {
            insert(callId, "RESULT", actor, action, null, null, "ERROR", e.getClass().getSimpleName(), Map.of());
            throw e;
        }
        insert(callId, "RESULT", actor, action, null, null, decision.apply(result), null, Map.of());
        return result;
    }

    private void insert(String callId, String phase, Actor actor, String action, String orderId, String rid,
                        String decision, String reason, Map<String, ?> detail) {
        String id = actor.type().equals("CUSTOMER") ? alias(actor.id()) : actor.id();
        db.update("""
                INSERT INTO audit_event (call_id, phase, actor_type, actor, action, order_id, rid, decision, reason, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""",
                callId, phase, actor.type(), id, action, orderId, rid, decision, reason, Json.write(detail));
        log.info("audit action={} phase={} rid={} decision={} reason={}", action, phase, rid, decision, reason);
    }
}
