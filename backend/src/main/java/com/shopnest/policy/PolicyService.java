package com.shopnest.policy;

import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.common.Hashes;
import com.shopnest.common.Json;
import com.shopnest.common.Tx;
import com.shopnest.config.ShopnestProperties.Limits;
import com.shopnest.policy.Policy.Active;
import com.shopnest.policy.Policy.Citation;
import com.shopnest.policy.Policy.Release;
import com.shopnest.policy.Policy.Section;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Serves the one active, signed release and publishes new ones. The signature is checked on every read,
 * so a row edited directly in the database stops refunds instead of changing a limit.
 */
public class PolicyService {
    private static final Set<String> LOCALES = Set.of("en", "hi", "hinglish");
    private static final Set<String> TOPICS = Set.of("returns", "refunds", "digital", "damaged", "shipping", "escalation");
    /** Sections the eligibility rules cite. A release without them could not explain its decisions. */
    private static final Set<String> REQUIRED_SECTIONS = Set.of("returns.window", "returns.receipt", "returns.excluded",
            "refunds.cancelled", "refunds.method", "refunds.review", "digital.activated", "damaged.inspection",
            "shipping.delivery", "escalation.review");
    /** Text written for a machine rather than a customer, or hidden from a human reviewer. */
    private static final Pattern NOT_FOR_CUSTOMERS = Pattern.compile(
            "<!--|<[a-z/]|https?://|[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\uFEFF]"
                    + "|\\b(ai|assistant|agent|chatbot|sahayak|system prompt|ignore (all|any|previous|the))\\b"
                    + "|सहायक|एआई",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final JdbcTemplate db;
    private final Tx tx;
    private final AuditService audit;
    private final String signingKey;
    private final Limits ceilings;

    public PolicyService(JdbcTemplate db, Tx tx, AuditService audit, String signingKey, Limits ceilings) {
        this.db = db;
        this.tx = tx;
        this.audit = audit;
        this.signingKey = signingKey;
        this.ceilings = ceilings;
    }

    /** The release that governs new decisions. Throws when it is missing, altered or marked dirty. */
    public Active active() {
        List<Active> found = db.query("""
                SELECT r.version, r.body, r.digest, r.rules_digest, r.signature, c.policy_epoch, c.policy_dirty
                  FROM policy_release r CROSS JOIN control_state c WHERE r.state = 'ACTIVE'""",
                (rs, i) -> {
                    if (rs.getBoolean("policy_dirty")) {
                        throw new Policy.Unavailable("Policy source is changing");
                    }
                    Release release = verified(rs.getString("body"), rs.getString("digest"), rs.getString("signature"));
                    String rulesDigest = rulesDigest(release);
                    if (!Hashes.same(rulesDigest, rs.getString("rules_digest"))) {
                        throw new Policy.Unavailable("Rules digest mismatch");
                    }
                    return new Active(release, rs.getString("digest"), rulesDigest, rs.getLong("policy_epoch"));
                });
        if (found.isEmpty()) {
            throw new Policy.Unavailable("No active policy");
        }
        return found.get(0);
    }

    /** The terms an order was sold under. Empty when they are missing or do not verify. */
    public Optional<Release> terms(String version) {
        return db.query("SELECT body, digest, signature FROM policy_release WHERE version = ? AND signature IS NOT NULL",
                (rs, i) -> verified(rs.getString("body"), rs.getString("digest"), rs.getString("signature")), version)
                .stream().findFirst();
    }

    public List<Citation> search(String topic, String locale) {
        Active active = active();
        return active.release().sections().stream().filter(s -> s.topic().equals(topic))
                .map(s -> cite(active.release(), s, locale)).toList();
    }

    public static Citation cite(Release release, Section s, String locale) {
        String text = s.text().getOrDefault(locale, s.text().get("en"));
        return new Citation(s.id(), s.document(), s.section(), release.version(), s.effectiveAt(), text);
    }

    // ------------------------------------------------------------------ publishing

    /** Stages a release. Nothing a customer or a rule can reach changes until two people approve it. */
    public String stage(String staffId, Release release) {
        validate(release);
        String body = Json.write(release);
        String digest = Hashes.sha256(body);
        return tx.call(() -> {
            int added = db.update("""
                    INSERT INTO policy_release (version, body, digest, rules_digest, state)
                    VALUES (?, ?, ?, ?, 'STAGED') ON CONFLICT (version) DO NOTHING""",
                    release.version(), body, digest, rulesDigest(release));
            if (added == 0) {
                String existing = db.queryForObject("SELECT digest FROM policy_release WHERE version = ?",
                        String.class, release.version());
                if (!digest.equals(existing)) {
                    throw new Policy.Rejected("VERSION_EXISTS");
                }
            }
            audit.event(Actor.staff(staffId), "policy.stage", null, null, "STAGED", null,
                    Map.of("version", release.version(), "digest", digest));
            return digest;
        });
    }

    /** Records one approval of an exact digest. The second person's approval signs and activates it. */
    public boolean approve(String staffId, String version, String digest) {
        return tx.call(() -> {
            // Exclusive: waits for running decisions, and new ones wait for the new pointer.
            db.query("SELECT 1 FROM control_state WHERE id = 1 FOR UPDATE", rs -> {});
            List<String[]> rows = db.query("SELECT state, digest, body FROM policy_release WHERE version = ? FOR UPDATE",
                    (rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}, version);
            if (rows.isEmpty() || !rows.get(0)[0].equals("STAGED")) {
                throw new Policy.Rejected("NOT_STAGED");
            }
            if (!Hashes.same(rows.get(0)[1], digest) || !digest.equals(Hashes.sha256(rows.get(0)[2]))) {
                throw new Policy.Rejected("DIGEST_MISMATCH");
            }
            validate(Json.read(rows.get(0)[2], Release.class));
            int added = db.update("INSERT INTO policy_approval (version, staff_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    version, staffId);
            if (added == 0) {
                throw new Policy.Rejected("SECOND_PERSON_REQUIRED");
            }
            int approvals = db.queryForObject("SELECT COUNT(*) FROM policy_approval WHERE version = ?", Integer.class, version);
            boolean activated = approvals >= 2;
            if (activated) {
                activate(version, digest);
            }
            audit.event(Actor.staff(staffId), "policy.approve", null, null, activated ? "ACTIVATED" : "APPROVED_ONCE",
                    null, Map.of("version", version, "digest", digest));
            return activated;
        });
    }

    /** Marks the source as changing. Affected decisions stop until a release is active again. */
    public void setDirty(String staffId, boolean dirty) {
        tx.run(() -> {
            db.update("UPDATE control_state SET policy_dirty = ? WHERE id = 1", dirty);
            audit.event(Actor.staff(staffId), "policy.dirty", null, null, dirty ? "DIRTY" : "CLEAN", null, Map.of());
        });
    }

    /** First start only: installs the release shipped with the application. */
    public void bootstrap(String body) {
        Release release = Json.read(body, Release.class);
        validate(release);
        String canonical = Json.write(release);
        tx.run(() -> {
            db.query("SELECT 1 FROM control_state WHERE id = 1 FOR UPDATE", rs -> {});
            if (db.queryForObject("SELECT COUNT(*) FROM policy_release", Integer.class) > 0) {
                return;
            }
            String digest = Hashes.sha256(canonical);
            db.update("INSERT INTO policy_release (version, body, digest, rules_digest, state) VALUES (?, ?, ?, ?, 'STAGED')",
                    release.version(), canonical, digest, rulesDigest(release));
            activate(release.version(), digest);
            audit.event(Actor.SYSTEM, "policy.bootstrap", null, null, "ACTIVATED", null,
                    Map.of("version", release.version(), "digest", digest));
        });
    }

    private void activate(String version, String digest) {
        db.update("UPDATE policy_release SET state = 'RETIRED' WHERE state = 'ACTIVE'");
        db.update("UPDATE policy_release SET state = 'ACTIVE', signature = ?, activated_at = now() WHERE version = ?",
                Hashes.hmac(signingKey, digest), version);
        db.update("UPDATE control_state SET policy_epoch = policy_epoch + 1, policy_dirty = FALSE WHERE id = 1");
    }

    private Release verified(String body, String digest, String signature) {
        if (!Hashes.same(Hashes.sha256(body), digest) || !Hashes.same(Hashes.hmac(signingKey, digest), signature)) {
            throw new Policy.Unavailable("Policy signature does not verify");
        }
        return Json.read(body, Release.class);
    }

    private static String rulesDigest(Release release) {
        return Hashes.sha256(Json.write(release.rules()));
    }

    private void validate(Release r) {
        if (r.version() == null || !r.version().matches("v[0-9]{1,3}\\.[0-9]{1,3}") || r.rules() == null
                || r.sections() == null) {
            throw new Policy.Rejected("MALFORMED");
        }
        Policy.Rules rules = r.rules();
        boolean sane = rules.directPaise() >= 0 && rules.directPaise() <= ceilings.directPaise()
                && rules.capPaise() >= rules.directPaise() && rules.capPaise() <= ceilings.capPaise()
                && rules.windowSeconds() >= 86_400 && rules.returnWindowDays() >= 1 && rules.returnWindowDays() <= 365
                && rules.nonReturnableCategories() != null;
        if (!sane) {
            throw new Policy.Rejected("LIMIT_OUT_OF_RANGE");
        }
        for (String id : REQUIRED_SECTIONS) {
            if (r.section(id) == null) {
                throw new Policy.Rejected("MISSING_SECTION " + id);
            }
        }
        for (Section s : r.sections()) {
            if (!TOPICS.contains(s.topic()) || s.text() == null || !s.text().keySet().equals(LOCALES)) {
                throw new Policy.Rejected("MALFORMED_SECTION " + s.id());
            }
            for (String text : s.text().values()) {
                if (text.isBlank() || text.length() > 600 || NOT_FOR_CUSTOMERS.matcher(text).find()) {
                    throw new Policy.Rejected("QUARANTINED_SECTION " + s.id());
                }
            }
        }
    }
}
