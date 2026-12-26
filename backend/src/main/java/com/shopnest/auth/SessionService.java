package com.shopnest.auth;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Hashes;
import com.shopnest.common.Ids;
import com.shopnest.common.Times;
import com.shopnest.common.Tx;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** Server-side sessions. Customers and staff use separate cookies, and one kind never works as the other. */
public class SessionService {
    public enum Kind { CUSTOMER, STAFF }

    private static final String LIVE = """
            s.revoked_at IS NULL AND s.last_seen > now() - interval '30 minutes' AND s.created_at > now() - interval '12 hours'""";

    private final JdbcTemplate db;
    private final Tx tx;
    private final AuditService audit;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String unknownUserHash = passwords.encode(Ids.secret());

    public SessionService(JdbcTemplate db, Tx tx, AuditService audit) {
        this.db = db;
        this.tx = tx;
        this.audit = audit;
    }

    public record Session(String id, Kind kind, String subjectId, String csrf, String name, Set<String> roles, boolean steppedUp) {}

    public record NewSession(String token, Session session) {}

    private record Account(String id, String hash) {}

    public Optional<NewSession> login(Kind kind, String username, String password) {
        String sql = kind == Kind.CUSTOMER ? "SELECT id, password_hash FROM customer WHERE email = lower(?)"
                : "SELECT id, password_hash FROM staff WHERE id = lower(?) AND active";
        List<Account> found = db.query(sql, (rs, i) -> new Account(rs.getString(1), rs.getString(2)), username);
        // An unknown user costs the same time as a wrong password.
        boolean ok = passwords.matches(password, found.isEmpty() ? unknownUserHash : found.get(0).hash());
        if (found.isEmpty() || !ok) {
            return Optional.empty();
        }
        String token = Ids.secret() + Ids.secret();
        db.update("INSERT INTO session (id, kind, subject_id, csrf) VALUES (?, ?, ?, ?)",
                Hashes.sha256(token), kind.name(), found.get(0).id(), Ids.secret());
        Actor actor = kind == Kind.CUSTOMER ? Actor.customer(found.get(0).id()) : Actor.staff(found.get(0).id());
        audit.event(actor, "session.login", null, null, "OK", null, Map.of());
        return find(kind, token).map(s -> new NewSession(token, s));
    }

    /** Checked on every request, so logout and deactivation take effect at once. */
    public Optional<Session> find(Kind kind, String token) {
        if (token == null) {
            return Optional.empty();
        }
        String id = Hashes.sha256(token);
        List<Session> found = kind == Kind.CUSTOMER
                ? db.query("SELECT s.*, c.name FROM session s JOIN customer c ON c.id = s.subject_id WHERE s.id = ? AND s.kind = 'CUSTOMER' AND " + LIVE,
                        (rs, i) -> new Session(id, kind, rs.getString("subject_id"), rs.getString("csrf"), rs.getString("name"), Set.of(), false), id)
                : db.query("""
                        SELECT s.*, p.name, p.roles, COALESCE(s.step_up_at > now() - interval '5 minutes', FALSE) AS fresh
                          FROM session s JOIN staff p ON p.id = s.subject_id AND p.active WHERE s.id = ? AND s.kind = 'STAFF' AND
                        """ + LIVE,
                        (rs, i) -> new Session(id, kind, rs.getString("subject_id"), rs.getString("csrf"), rs.getString("name"),
                                Set.of((String[]) rs.getArray("roles").getArray()), rs.getBoolean("fresh")), id);
        if (!found.isEmpty()) {
            db.update("UPDATE session SET last_seen = now() WHERE id = ? AND last_seen < now() - interval '1 minute'", id);
        }
        return found.stream().findFirst();
    }

    public void logout(Session session) {
        db.update("UPDATE session SET revoked_at = now() WHERE id = ?", session.id());
    }

    /** Verifies a one-time code. The same code can never be accepted twice. */
    public boolean stepUp(Session session, String code) {
        return tx.call(() -> {
            String[] row = db.queryForObject("SELECT totp_secret, last_totp_step FROM staff WHERE id = ? FOR UPDATE",
                    (rs, i) -> new String[] {rs.getString(1), rs.getString(2)}, session.subjectId());
            Instant now = Times.now(db);
            long step = Totp.match(row[0], code, now);
            boolean ok = step > Long.parseLong(row[1]);
            if (ok) {
                db.update("UPDATE staff SET last_totp_step = ? WHERE id = ?", step, session.subjectId());
                db.update("UPDATE session SET step_up_at = now() WHERE id = ?", session.id());
            }
            audit.event(Actor.staff(session.subjectId()), "session.step_up", null, null, ok ? "OK" : "REFUSED", null, Map.of());
            return ok;
        });
    }
}
