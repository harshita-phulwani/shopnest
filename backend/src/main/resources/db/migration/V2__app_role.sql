-- The running application does not own the schema. It gets only what it needs.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'shopnest_app') THEN
        CREATE ROLE shopnest_app LOGIN;
    END IF;
END $$;
ALTER ROLE shopnest_app PASSWORD '${appPassword}';

GRANT USAGE ON SCHEMA public TO shopnest_app;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA public TO shopnest_app;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO shopnest_app;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO shopnest_app;

-- The journals can be appended to and read, never changed.
REVOKE UPDATE ON audit_event, auto_debit, ticket_vote, policy_approval FROM shopnest_app;
-- Identity and catalogue data is read-only here, apart from the TOTP replay counter.
REVOKE INSERT, UPDATE ON customer, staff, staff_conflict, catalog_item FROM shopnest_app;
GRANT UPDATE (last_totp_step) ON staff TO shopnest_app;

-- orders.note is untrusted free text. No column privilege, so no query can leak it.
REVOKE SELECT, INSERT ON orders FROM shopnest_app;
GRANT SELECT (id, customer_id, status, placed_at, shipped_at, delivered_at, last_update_at,
              dispute_open, frozen, terms_version, version, feed_sequence) ON orders TO shopnest_app;
-- Flyway's own table is none of the application's business.
DO $$
BEGIN
    IF to_regclass('flyway_schema_history') IS NOT NULL THEN
        REVOKE ALL ON flyway_schema_history FROM shopnest_app;
    END IF;
END $$;
