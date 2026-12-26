package com.shopnest.web;

import com.shopnest.approval.ApprovalService;
import com.shopnest.audit.AuditService;
import com.shopnest.audit.AuditService.Actor;
import com.shopnest.auth.SessionService;
import com.shopnest.auth.SessionService.Kind;
import com.shopnest.auth.SessionService.Session;
import com.shopnest.common.Times;
import com.shopnest.config.ShopnestProperties;
import com.shopnest.ops.ControlService;
import com.shopnest.policy.Policy;
import com.shopnest.policy.PolicyService;
import com.shopnest.support.CaseService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The staff console API. Each action checks a role, and anything that changes state needs a fresh step-up. */
@RestController
@Profile("api")
@RequestMapping("/api/staff")
class StaffController {
    private final SessionService sessions;
    private final Cookies cookies;
    private final ApprovalService approvals;
    private final CaseService cases;
    private final ControlService control;
    private final PolicyService policies;
    private final AuditService audit;
    private final RateLimiter limiter;
    private final ShopnestProperties properties;
    private final JdbcTemplate db;

    StaffController(SessionService sessions, Cookies cookies, ApprovalService approvals, CaseService cases, ControlService control,
                    PolicyService policies, AuditService audit, RateLimiter limiter, ShopnestProperties properties, JdbcTemplate db) {
        this.sessions = sessions;
        this.cookies = cookies;
        this.approvals = approvals;
        this.cases = cases;
        this.control = control;
        this.policies = policies;
        this.audit = audit;
        this.limiter = limiter;
        this.properties = properties;
        this.db = db;
    }

    static void role(Session session, String role) {
        if (!session.roles().contains(role)) {
            throw new ApiException(403, "ROLE_REQUIRED");
        }
    }

    static void steppedUp(Session session, String role) {
        role(session, role);
        if (!session.steppedUp()) {
            throw new ApiException(403, "STEP_UP_REQUIRED");
        }
    }

    // ------------------------------------------------------------------ sign-in

    record Me(String id, String name, Set<String> roles, boolean steppedUp, String csrfToken) {
        static Me of(Session s) {
            return new Me(s.subjectId(), s.name(), s.roles(), s.steppedUp(), s.csrf());
        }
    }

    @PostMapping("/auth/login")
    ResponseEntity<Me> login(@Valid @RequestBody CustomerController.Login body, HttpServletRequest request) {
        limiter.check("login:" + request.getRemoteAddr(), properties.limits().loginsPerMinute());
        limiter.check("login:s:" + body.username().toLowerCase(), properties.limits().loginsPerMinute());
        SessionService.NewSession created = sessions.login(Kind.STAFF, body.username(), body.password())
                .orElseThrow(() -> new ApiException(401, "WRONG_CREDENTIALS"));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookies.set(AuthFilter.STAFF_COOKIE, created.token()))
                .body(Me.of(created.session()));
    }

    @GetMapping("/auth/me")
    Me me(@RequestAttribute(AuthFilter.SESSION) Session session) {
        return Me.of(session);
    }

    @PostMapping("/auth/logout")
    ResponseEntity<Void> logout(@RequestAttribute(AuthFilter.SESSION) Session session) {
        sessions.logout(session);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookies.clear(AuthFilter.STAFF_COOKIE)).build();
    }

    record Code(@NotBlank @Pattern(regexp = "[0-9]{6}") String code) {}

    @PostMapping("/auth/step-up")
    Map<String, Boolean> stepUp(@RequestAttribute(AuthFilter.SESSION) Session session, @Valid @RequestBody Code body) {
        limiter.check("stepup:" + session.subjectId(), 5);
        if (!sessions.stepUp(session, body.code())) {
            throw new ApiException(403, "CODE_NOT_ACCEPTED");
        }
        return Map.of("steppedUp", true);
    }

    // ------------------------------------------------------------------ approvals

    @GetMapping("/tickets")
    List<ApprovalService.TicketView> tickets(@RequestAttribute(AuthFilter.SESSION) Session session) {
        role(session, "APPROVER");
        return approvals.queue(session.subjectId());
    }

    record ChallengeRequest(long version) {}

    @PostMapping("/tickets/{id}/challenge")
    Map<String, String> challenge(@RequestAttribute(AuthFilter.SESSION) Session session, @PathVariable String id,
                                  @RequestBody ChallengeRequest body) {
        steppedUp(session, "APPROVER");
        return Map.of("challenge", approvals.challenge(session.subjectId(), id, body.version()));
    }

    record Vote(@NotBlank @Size(max = 80) String challenge, boolean approve, @NotBlank @Size(max = 40) String reasonCode) {}

    @PostMapping("/tickets/{id}/votes")
    ApprovalService.Receipt vote(@RequestAttribute(AuthFilter.SESSION) Session session, @PathVariable String id,
                                 @Valid @RequestBody Vote body) {
        steppedUp(session, "APPROVER");
        return audit.tool(Actor.staff(session.subjectId()), "decide_ticket", Map.of("ticketId", id, "approve", body.approve()),
                () -> approvals.vote(session.subjectId(), id, body.challenge(), body.approve(), body.reasonCode()),
                ApprovalService.Receipt::state);
    }

    // ------------------------------------------------------------------ cases

    @GetMapping("/cases")
    List<CaseService.Case> cases(@RequestAttribute(AuthFilter.SESSION) Session session) {
        role(session, "SUPPORT");
        return cases.list();
    }

    @PostMapping("/cases/{id}/close")
    Map<String, Boolean> close(@RequestAttribute(AuthFilter.SESSION) Session session, @PathVariable String id) {
        role(session, "SUPPORT");
        return Map.of("closed", cases.close(session.subjectId(), id));
    }

    // ------------------------------------------------------------------ operations

    @GetMapping("/control")
    ControlService.Status status(@RequestAttribute(AuthFilter.SESSION) Session session) {
        role(session, "OPS");
        return control.status();
    }

    /** Stopping is a safety action, so it needs the role but not a code. */
    @PostMapping("/control/stop")
    ControlService.Status stop(@RequestAttribute(AuthFilter.SESSION) Session session) {
        role(session, "OPS");
        return control.stop(session.subjectId());
    }

    @PostMapping("/control/resume")
    ControlService.Status resume(@RequestAttribute(AuthFilter.SESSION) Session session) {
        steppedUp(session, "OPS");
        return control.resume(session.subjectId());
    }

    // ------------------------------------------------------------------ policy

    record ReleaseRow(String version, String state, String digest, Policy.Release release, List<String> approvedBy) {}

    @GetMapping("/policy/releases")
    List<ReleaseRow> releases(@RequestAttribute(AuthFilter.SESSION) Session session) {
        role(session, "POLICY");
        return db.query("SELECT version, state, digest, body FROM policy_release ORDER BY created_at DESC LIMIT 20",
                (rs, i) -> new ReleaseRow(rs.getString("version"), rs.getString("state"), rs.getString("digest"),
                        com.shopnest.common.Json.read(rs.getString("body"), Policy.Release.class),
                        db.query("SELECT staff_id FROM policy_approval WHERE version = ? ORDER BY at",
                                (r, j) -> r.getString(1), rs.getString("version"))));
    }

    @PostMapping("/policy/releases")
    Map<String, String> stage(@RequestAttribute(AuthFilter.SESSION) Session session, @RequestBody Policy.Release release) {
        steppedUp(session, "POLICY");
        return Map.of("digest", policies.stage(session.subjectId(), release));
    }

    record Approval(@NotBlank String digest) {}

    @PostMapping("/policy/releases/{version}/approve")
    Map<String, Boolean> approve(@RequestAttribute(AuthFilter.SESSION) Session session, @PathVariable String version,
                                 @Valid @RequestBody Approval body) {
        steppedUp(session, "POLICY");
        return Map.of("activated", policies.approve(session.subjectId(), version, body.digest()));
    }

    record Dirty(boolean dirty) {}

    @PostMapping("/policy/dirty")
    Map<String, Boolean> dirty(@RequestAttribute(AuthFilter.SESSION) Session session, @RequestBody Dirty body) {
        steppedUp(session, "POLICY");
        policies.setDirty(session.subjectId(), body.dirty());
        return Map.of("dirty", body.dirty());
    }

    // ------------------------------------------------------------------ audit

    record AuditRow(long seq, Instant at, String phase, String actor, String action, String orderId, String rid, String decision,
                    String reason, String detail) {}

    @GetMapping("/audit")
    List<AuditRow> audit(@RequestAttribute(AuthFilter.SESSION) Session session,
                         @RequestParam(defaultValue = "") @Size(max = 40) String ref) {
        role(session, "AUDIT");
        audit.event(Actor.staff(session.subjectId()), "audit.view", null, null, "VIEWED", null, Map.of("ref", ref));
        return db.query("""
                SELECT * FROM audit_event WHERE ? = '' OR rid = ? OR order_id = ? ORDER BY seq DESC LIMIT 200""",
                (rs, i) -> new AuditRow(rs.getLong("seq"), Times.get(rs, "at"), rs.getString("phase"), rs.getString("actor"),
                        rs.getString("action"), rs.getString("order_id"), rs.getString("rid"), rs.getString("decision"),
                        rs.getString("reason"), rs.getString("detail")), ref, ref, ref);
    }
}
