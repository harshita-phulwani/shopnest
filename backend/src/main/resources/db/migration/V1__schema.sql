-- ShopNest schema. Money is always BIGINT paise, instants are always UTC timestamptz.
-- Every child row carries customer_id and references its owner through a composite key,
-- so a row can never point at another customer's order.

-- ---------------------------------------------------------------- identity
CREATE TABLE customer (
    id            TEXT PRIMARY KEY,
    name          TEXT NOT NULL,
    email         TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    risk_flag     BOOLEAN NOT NULL DEFAULT FALSE
);

-- One row per customer. Every writer that touches a balance locks this row first.
CREATE TABLE customer_guard (
    customer_id      TEXT PRIMARY KEY REFERENCES customer (id),
    last_decision_at TIMESTAMPTZ
);

CREATE TABLE staff (
    id                 TEXT PRIMARY KEY,
    name               TEXT NOT NULL,
    password_hash      TEXT NOT NULL,
    totp_secret        TEXT NOT NULL,
    last_totp_step     BIGINT NOT NULL DEFAULT 0,
    roles              TEXT[] NOT NULL,
    active             BOOLEAN NOT NULL DEFAULT TRUE
);

-- Known relationships that stop a reviewer from being assigned a customer's ticket.
CREATE TABLE staff_conflict (
    staff_id    TEXT NOT NULL REFERENCES staff (id),
    customer_id TEXT NOT NULL REFERENCES customer (id),
    PRIMARY KEY (staff_id, customer_id)
);

CREATE TABLE session (
    id          TEXT PRIMARY KEY,              -- SHA-256 of the cookie, never the cookie itself
    kind        TEXT NOT NULL CHECK (kind IN ('CUSTOMER', 'STAFF')),
    subject_id  TEXT NOT NULL,
    csrf        TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen   TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at  TIMESTAMPTZ,
    step_up_at  TIMESTAMPTZ
);
CREATE INDEX session_subject ON session (kind, subject_id);

-- ---------------------------------------------------------------- policy
CREATE TABLE policy_release (
    version       TEXT PRIMARY KEY,
    body          TEXT NOT NULL,               -- canonical JSON that was signed
    digest        TEXT NOT NULL,
    rules_digest  TEXT NOT NULL,
    signature     TEXT,
    state         TEXT NOT NULL CHECK (state IN ('STAGED', 'ACTIVE', 'RETIRED')),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    activated_at  TIMESTAMPTZ
);
CREATE UNIQUE INDEX policy_one_active ON policy_release (state) WHERE state = 'ACTIVE';

CREATE TABLE policy_approval (
    version  TEXT NOT NULL REFERENCES policy_release (version),
    staff_id TEXT NOT NULL REFERENCES staff (id),
    at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (version, staff_id)            -- two approvals means two people
);

-- A single row. Admission and dispatch take it FOR SHARE, the kill switch FOR UPDATE.
CREATE TABLE control_state (
    id               INT PRIMARY KEY CHECK (id = 1),
    payments_enabled BOOLEAN NOT NULL,
    control_epoch    BIGINT NOT NULL,
    policy_epoch     BIGINT NOT NULL,
    policy_dirty     BOOLEAN NOT NULL DEFAULT FALSE,
    resume_by        TEXT REFERENCES staff (id)
);
INSERT INTO control_state VALUES (1, TRUE, 1, 0, FALSE, NULL);

-- ---------------------------------------------------------------- commerce
CREATE TABLE catalog_item (
    title_code TEXT PRIMARY KEY,
    title_en   TEXT NOT NULL,
    title_hi   TEXT NOT NULL,
    category   TEXT NOT NULL CHECK (category IN ('PHYSICAL', 'DIGITAL', 'HYGIENE', 'GIFT_CARD', 'FREIGHT'))
);

CREATE TABLE orders (
    id             TEXT PRIMARY KEY,
    customer_id    TEXT NOT NULL REFERENCES customer (id),
    status         TEXT NOT NULL CHECK (status IN ('PAID', 'SHIPPED', 'DELIVERED', 'CANCELLED')),
    placed_at      TIMESTAMPTZ NOT NULL,
    shipped_at     TIMESTAMPTZ,
    delivered_at   TIMESTAMPTZ,
    last_update_at TIMESTAMPTZ NOT NULL,
    dispute_open   BOOLEAN NOT NULL DEFAULT FALSE,
    frozen         BOOLEAN NOT NULL DEFAULT FALSE,   -- history does not reconcile
    terms_version  TEXT NOT NULL,                    -- policy the order was sold under
    version        BIGINT NOT NULL DEFAULT 1,
    feed_sequence  BIGINT NOT NULL DEFAULT 0,
    note           TEXT,                             -- untrusted; the app role cannot read it
    UNIQUE (customer_id, id)
);
CREATE INDEX orders_by_customer ON orders (customer_id, placed_at DESC);

CREATE TABLE capture (
    payment_id     TEXT PRIMARY KEY,
    order_id       TEXT NOT NULL UNIQUE,
    customer_id    TEXT NOT NULL,
    tender_count   INT NOT NULL DEFAULT 1,
    captured       BOOLEAN NOT NULL DEFAULT TRUE,
    paid_paise     BIGINT NOT NULL CHECK (paid_paise >= 0),
    refunded_paise BIGINT NOT NULL DEFAULT 0 CHECK (refunded_paise >= 0),
    held_paise     BIGINT NOT NULL DEFAULT 0 CHECK (held_paise >= 0),
    FOREIGN KEY (customer_id, order_id) REFERENCES orders (customer_id, id),
    CONSTRAINT capture_never_overdrawn CHECK (refunded_paise + held_paise <= paid_paise)
);

CREATE TABLE order_unit (
    order_id       TEXT NOT NULL,
    alias          TEXT NOT NULL,
    customer_id    TEXT NOT NULL,
    title_code     TEXT NOT NULL REFERENCES catalog_item (title_code),
    activated      BOOLEAN,                          -- digital only; NULL means unknown
    evidence       TEXT NOT NULL DEFAULT 'NONE'
                   CHECK (evidence IN ('NONE', 'RECEIVED', 'DAMAGE_CONFIRMED')),
    net_paise      BIGINT NOT NULL CHECK (net_paise >= 0),
    refunded_paise BIGINT NOT NULL DEFAULT 0 CHECK (refunded_paise >= 0),
    held_paise     BIGINT NOT NULL DEFAULT 0 CHECK (held_paise >= 0),
    PRIMARY KEY (order_id, alias),
    FOREIGN KEY (customer_id, order_id) REFERENCES orders (customer_id, id),
    CONSTRAINT unit_never_overdrawn CHECK (refunded_paise + held_paise <= net_paise)
);

-- When the customer first filed for this unit. A slow queue cannot erase a valid filing.
CREATE TABLE unit_filing (
    order_id TEXT NOT NULL,
    alias    TEXT NOT NULL,
    reason   TEXT NOT NULL,
    filed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (order_id, alias, reason),
    FOREIGN KEY (order_id, alias) REFERENCES order_unit (order_id, alias)
);

CREATE TABLE commerce_event (
    source     TEXT NOT NULL,
    event_id   TEXT NOT NULL,
    order_id   TEXT NOT NULL REFERENCES orders (id),
    sequence   BIGINT NOT NULL,
    kind       TEXT NOT NULL,
    applied    BOOLEAN NOT NULL,
    at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (source, event_id)
);

-- ---------------------------------------------------------------- refunds
CREATE TABLE quote (
    id              TEXT PRIMARY KEY,
    customer_id     TEXT NOT NULL,
    order_id        TEXT NOT NULL,
    session_id      TEXT NOT NULL REFERENCES session (id),
    reason          TEXT NOT NULL,
    amount_paise    BIGINT NOT NULL CHECK (amount_paise > 0),
    lines           JSONB NOT NULL,
    rules_digest    TEXT NOT NULL,
    policy_section  TEXT NOT NULL,
    order_version   BIGINT NOT NULL,
    may_need_review BOOLEAN NOT NULL,
    idempotency_key TEXT NOT NULL UNIQUE,
    nonce_hash      TEXT,
    expires_at      TIMESTAMPTZ NOT NULL,
    superseded      BOOLEAN NOT NULL DEFAULT FALSE,
    consumed_at     TIMESTAMPTZ,
    FOREIGN KEY (customer_id, order_id) REFERENCES orders (customer_id, id)
);
CREATE INDEX quote_open ON quote (customer_id, order_id) WHERE consumed_at IS NULL;

CREATE TABLE claim (
    id          TEXT PRIMARY KEY,
    customer_id TEXT NOT NULL,
    order_id    TEXT NOT NULL,
    quote_id    TEXT NOT NULL UNIQUE REFERENCES quote (id),   -- consent is used once
    reason      TEXT NOT NULL,
    state       TEXT NOT NULL CHECK (state IN ('ACTIVE', 'COMPLETED', 'CLOSED')),
    created_at  TIMESTAMPTZ NOT NULL,
    FOREIGN KEY (customer_id, order_id) REFERENCES orders (customer_id, id)
);
CREATE UNIQUE INDEX claim_one_active_per_order ON claim (order_id) WHERE state = 'ACTIVE';

CREATE TABLE refund (
    rid             TEXT PRIMARY KEY,
    claim_id        TEXT NOT NULL REFERENCES claim (id),
    customer_id     TEXT NOT NULL,
    order_id        TEXT NOT NULL,
    payment_id      TEXT NOT NULL REFERENCES capture (payment_id),
    route           TEXT NOT NULL CHECK (route IN ('AUTO', 'REVIEW')),
    route_reason    TEXT NOT NULL,
    amount_paise    BIGINT NOT NULL CHECK (amount_paise > 0),
    currency        TEXT NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    state           TEXT NOT NULL CHECK (state IN ('AWAIT_REVIEW', 'READY', 'SENDING',
                        'PENDING_PROVIDER', 'UNKNOWN', 'SUCCESS', 'FAILED_FINAL', 'CANCELLED')),
    closed_reason   TEXT,
    idempotency_key TEXT NOT NULL,
    payload_digest  TEXT NOT NULL,
    rules_digest    TEXT NOT NULL,
    provider_key    TEXT UNIQUE,
    provider_ref    TEXT UNIQUE,
    worker_id       TEXT,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    sent_at         TIMESTAMPTZ,
    next_check_at   TIMESTAMPTZ,
    checks          INT NOT NULL DEFAULT 0,
    UNIQUE (customer_id, idempotency_key),
    FOREIGN KEY (customer_id, order_id) REFERENCES orders (customer_id, id)
);
CREATE UNIQUE INDEX refund_one_live_per_claim ON refund (claim_id)
    WHERE state NOT IN ('SUCCESS', 'FAILED_FINAL', 'CANCELLED');
CREATE UNIQUE INDEX refund_one_success_per_claim ON refund (claim_id) WHERE state = 'SUCCESS';
CREATE INDEX refund_by_customer ON refund (customer_id, created_at DESC);
CREATE INDEX refund_to_check ON refund (next_check_at) WHERE state IN ('SENDING', 'UNKNOWN', 'PENDING_PROVIDER');

CREATE TABLE refund_line (
    rid          TEXT NOT NULL REFERENCES refund (rid),
    order_id     TEXT NOT NULL,
    alias        TEXT NOT NULL,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    PRIMARY KEY (rid, alias),
    FOREIGN KEY (order_id, alias) REFERENCES order_unit (order_id, alias)
);

-- One debit per automatic refund. This journal is what the rolling cap is computed from.
CREATE TABLE auto_debit (
    rid           TEXT PRIMARY KEY REFERENCES refund (rid),
    customer_id   TEXT NOT NULL REFERENCES customer (id),
    amount_paise  BIGINT NOT NULL CHECK (amount_paise > 0),
    authorized_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX auto_debit_window ON auto_debit (customer_id, authorized_at);

-- Rolling exposure at time t: everything authorised in (t - window, t], plus older
-- automatic refunds whose outcome is still open. There is no midnight reset.
CREATE FUNCTION auto_exposure(p_customer TEXT, p_t TIMESTAMPTZ, p_window_seconds BIGINT)
RETURNS BIGINT LANGUAGE sql STABLE AS $$
    SELECT COALESCE(SUM(d.amount_paise), 0)::BIGINT
      FROM auto_debit d JOIN refund r ON r.rid = d.rid
     WHERE d.customer_id = p_customer
       AND d.authorized_at <= p_t
       AND (d.authorized_at > p_t - make_interval(secs => p_window_seconds)
            OR r.state IN ('READY', 'SENDING', 'PENDING_PROVIDER', 'UNKNOWN'))
$$;

CREATE TABLE outbox (
    rid        TEXT NOT NULL REFERENCES refund (rid),
    action     TEXT NOT NULL CHECK (action = 'DISPATCH'),
    state      TEXT NOT NULL CHECK (state IN ('READY', 'DONE', 'CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (rid, action)
);
CREATE INDEX outbox_ready ON outbox (created_at) WHERE state = 'READY';

CREATE TABLE webhook_inbox (
    provider    TEXT NOT NULL,
    event_id    TEXT NOT NULL,
    rid         TEXT,
    status      TEXT NOT NULL,
    result      TEXT,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (provider, event_id)
);

-- ---------------------------------------------------------------- approvals
CREATE TABLE ticket (
    id             TEXT PRIMARY KEY,
    rid            TEXT NOT NULL UNIQUE REFERENCES refund (rid),
    customer_id    TEXT NOT NULL,
    digest         TEXT NOT NULL,
    required_votes INT NOT NULL CHECK (required_votes IN (1, 2)),
    state          TEXT NOT NULL CHECK (state IN ('PENDING', 'PART_VOTED', 'APPROVED', 'CONSUMED',
                       'REJECTED', 'EXPIRED', 'INVALIDATED', 'WITHDRAWN')),
    version        BIGINT NOT NULL DEFAULT 1,
    created_at     TIMESTAMPTZ NOT NULL,
    expires_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX ticket_live ON ticket (expires_at) WHERE state IN ('PENDING', 'PART_VOTED', 'APPROVED');

CREATE TABLE ticket_assignment (
    ticket_id TEXT NOT NULL REFERENCES ticket (id),
    staff_id  TEXT NOT NULL REFERENCES staff (id),
    PRIMARY KEY (ticket_id, staff_id)
);

CREATE TABLE vote_challenge (
    id             TEXT PRIMARY KEY,
    ticket_id      TEXT NOT NULL REFERENCES ticket (id),
    ticket_version BIGINT NOT NULL,
    staff_id       TEXT NOT NULL REFERENCES staff (id),
    expires_at     TIMESTAMPTZ NOT NULL,
    used_at        TIMESTAMPTZ
);

CREATE TABLE ticket_vote (
    ticket_id    TEXT NOT NULL REFERENCES ticket (id),
    staff_id     TEXT NOT NULL REFERENCES staff (id),
    challenge_id TEXT NOT NULL UNIQUE REFERENCES vote_challenge (id),
    approve      BOOLEAN NOT NULL,
    reason_code  TEXT NOT NULL,
    at           TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (ticket_id, staff_id),               -- nobody votes twice
    FOREIGN KEY (ticket_id, staff_id) REFERENCES ticket_assignment (ticket_id, staff_id)
);

CREATE TABLE approval_grant (
    id          TEXT PRIMARY KEY,
    ticket_id   TEXT NOT NULL UNIQUE REFERENCES ticket (id),
    rid         TEXT NOT NULL UNIQUE REFERENCES refund (rid),
    digest      TEXT NOT NULL,
    expires_at  TIMESTAMPTZ NOT NULL,
    consumed_at TIMESTAMPTZ,
    revoked_at  TIMESTAMPTZ,
    CHECK (consumed_at IS NULL OR revoked_at IS NULL)
);

-- ---------------------------------------------------------------- chat and support
CREATE TABLE conversation (
    id          TEXT PRIMARY KEY,
    customer_id TEXT NOT NULL REFERENCES customer (id),
    session_id  TEXT NOT NULL REFERENCES session (id),
    version     BIGINT NOT NULL DEFAULT 0,
    turn_id     TEXT,
    model_calls INT NOT NULL DEFAULT 0,
    state       JSONB NOT NULL DEFAULT '{}',        -- typed selections only, never chat text
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE support_case (
    id          TEXT PRIMARY KEY,
    kind        TEXT NOT NULL CHECK (kind IN ('INTAKE', 'HANDOFF', 'SECURITY', 'FINANCE')),
    customer_id TEXT NOT NULL REFERENCES customer (id),
    order_id    TEXT NOT NULL DEFAULT '',
    reason_code TEXT NOT NULL,
    locale      TEXT NOT NULL DEFAULT 'en',
    state       TEXT NOT NULL CHECK (state IN ('OPEN', 'CLOSED')),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_by   TEXT REFERENCES staff (id)
);
CREATE UNIQUE INDEX case_one_open ON support_case (customer_id, order_id, kind) WHERE state = 'OPEN';

-- ---------------------------------------------------------------- audit
CREATE TABLE audit_event (
    seq            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at             TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    call_id        TEXT NOT NULL,
    phase          TEXT NOT NULL CHECK (phase IN ('START', 'RESULT', 'EVENT')),
    actor_type     TEXT NOT NULL,
    actor          TEXT NOT NULL,                    -- staff id, or a keyed alias of a customer id
    action         TEXT NOT NULL,
    order_id       TEXT,
    rid            TEXT,
    decision       TEXT,
    reason         TEXT,
    detail         JSONB NOT NULL DEFAULT '{}'
);
CREATE UNIQUE INDEX audit_one_per_phase ON audit_event (call_id, phase) WHERE phase <> 'EVENT';
CREATE INDEX audit_by_refund ON audit_event (rid);

CREATE TABLE audit_export (
    seq   BIGINT PRIMARY KEY REFERENCES audit_event (seq),
    batch BIGINT NOT NULL
);
CREATE TABLE audit_batch (
    batch           BIGINT PRIMARY KEY,
    events          INT NOT NULL,
    manifest_digest TEXT NOT NULL,
    at              TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------- rules the application cannot skip
CREATE FUNCTION refund_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.amount_paise <> OLD.amount_paise OR NEW.payment_id <> OLD.payment_id
       OR NEW.claim_id <> OLD.claim_id OR NEW.customer_id <> OLD.customer_id
       OR NEW.route <> OLD.route THEN
        RAISE EXCEPTION 'refund % is immutable', OLD.rid;
    END IF;
    IF NEW.state = OLD.state THEN RETURN NEW; END IF;
    IF (OLD.state, NEW.state) NOT IN (
        ('AWAIT_REVIEW', 'READY'), ('AWAIT_REVIEW', 'CANCELLED'),
        ('READY', 'SENDING'), ('READY', 'CANCELLED'),
        ('SENDING', 'PENDING_PROVIDER'), ('SENDING', 'UNKNOWN'),
        ('SENDING', 'SUCCESS'), ('SENDING', 'FAILED_FINAL'),
        ('UNKNOWN', 'PENDING_PROVIDER'), ('UNKNOWN', 'SUCCESS'), ('UNKNOWN', 'FAILED_FINAL'),
        ('PENDING_PROVIDER', 'SUCCESS'), ('PENDING_PROVIDER', 'FAILED_FINAL')) THEN
        RAISE EXCEPTION 'illegal refund transition % -> %', OLD.state, NEW.state;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER refund_guard BEFORE UPDATE ON refund FOR EACH ROW EXECUTE FUNCTION refund_guard();

CREATE FUNCTION append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;
CREATE TRIGGER audit_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION append_only();
CREATE TRIGGER debit_append_only BEFORE UPDATE OR DELETE OR TRUNCATE ON auto_debit
    FOR EACH STATEMENT EXECUTE FUNCTION append_only();
