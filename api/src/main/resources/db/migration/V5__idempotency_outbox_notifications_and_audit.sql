CREATE TABLE reservex.idempotency_keys (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES reservex.users (id) ON DELETE RESTRICT,
    operation text NOT NULL CHECK (operation ~ '[^[:space:]]'),
    client_key text NOT NULL CHECK (client_key ~ '[^[:space:]]'),
    request_fingerprint text NOT NULL CHECK (request_fingerprint ~ '[^[:space:]]'),
    resource_id uuid,
    response_code integer CHECK (response_code BETWEEN 200 AND 599),
    safe_result jsonb CHECK (jsonb_typeof(safe_result) = 'object'),
    retain_until timestamptz NOT NULL DEFAULT statement_timestamp() + interval '24 hours',
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (user_id, operation, client_key),
    CHECK (isfinite(created_at) AND retain_until >= created_at + interval '24 hours'),
    CONSTRAINT complete_result CHECK (
        (response_code IS NULL AND safe_result IS NULL AND resource_id IS NULL)
        OR (response_code IS NOT NULL AND safe_result IS NOT NULL)
    )
);

-- A claim can be completed once. Discarding a key is a separate retention decision.
CREATE FUNCTION reservex.check_replay_result() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.response_code IS NOT NULL THEN
        RAISE EXCEPTION 'Cannot replace a recorded result' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER finish_once BEFORE UPDATE ON reservex.idempotency_keys
    FOR EACH ROW EXECUTE FUNCTION reservex.check_replay_result();

CREATE TABLE reservex.outbox_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    topic text NOT NULL CHECK (topic ~ '[^[:space:]]'),
    aggregate_id uuid NOT NULL,
    dedupe_key text NOT NULL UNIQUE CHECK (dedupe_key ~ '[^[:space:]]'),
    payload jsonb NOT NULL,
    status text NOT NULL DEFAULT 'READY' CHECK (status IN ('READY', 'RUNNING', 'DONE', 'DEAD')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at timestamptz NOT NULL DEFAULT statement_timestamp() CHECK (isfinite(available_at)),
    lease_until timestamptz CHECK (isfinite(lease_until)),
    lease_owner text CHECK (lease_owner ~ '[^[:space:]]'),
    processed_at timestamptz CHECK (isfinite(processed_at)),
    last_error text,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    -- Consumers fetch the referenced record. Never queue a copy of a request or response.
    CONSTRAINT reference_only_v1 CHECK (
        payload = jsonb_build_object('schemaVersion', 1, 'aggregateId', aggregate_id)
    ),
    CONSTRAINT active_lease CHECK (
        (status = 'RUNNING') = (lease_owner IS NOT NULL)
        AND (lease_owner IS NOT NULL) = (lease_until IS NOT NULL)
    ),
    CHECK ((status = 'DONE') = (processed_at IS NOT NULL))
);
CREATE INDEX ix_outbox_due ON reservex.outbox_events (available_at, id) WHERE status = 'READY';
CREATE INDEX ix_reclaim ON reservex.outbox_events (lease_until) WHERE status = 'RUNNING';

CREATE TABLE reservex.notifications (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    recipient_id uuid NOT NULL REFERENCES reservex.users (id) ON DELETE RESTRICT,
    source_event_id uuid NOT NULL REFERENCES reservex.outbox_events (id) ON DELETE RESTRICT,
    kind text NOT NULL CHECK (kind ~ '[^[:space:]]'),
    order_id uuid REFERENCES reservex.orders (id) ON DELETE RESTRICT,
    message text NOT NULL CHECK (message ~ '[^[:space:]]'),
    read_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (recipient_id, source_event_id, kind),
    CHECK (read_at IS NULL OR (isfinite(read_at) AND read_at >= created_at))
);
CREATE INDEX ix_recipient_notices ON reservex.notifications (recipient_id, created_at DESC, id);
CREATE INDEX ix_notice_source ON reservex.notifications (source_event_id);
CREATE INDEX ix_notice_order ON reservex.notifications (order_id) WHERE order_id IS NOT NULL;

CREATE TABLE reservex.audit_log (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_id uuid REFERENCES reservex.users (id) ON DELETE RESTRICT,
    action text NOT NULL CHECK (action ~ '[^[:space:]]'),
    entity_type text NOT NULL CHECK (entity_type ~ '[^[:space:]]'),
    entity_id uuid NOT NULL,
    request_id uuid NOT NULL,
    reason text,
    safe_details jsonb NOT NULL CHECK (jsonb_typeof(safe_details) = 'object'),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp()
);
CREATE INDEX ix_audit_entity ON reservex.audit_log (entity_type, entity_id, created_at);
CREATE INDEX ix_audit_actor ON reservex.audit_log (actor_id) WHERE actor_id IS NOT NULL;

GRANT SELECT, INSERT, UPDATE (resource_id, response_code, safe_result, updated_at)
    ON reservex.idempotency_keys TO reservex_app;
GRANT SELECT, INSERT, UPDATE (status, attempts, available_at, lease_until, lease_owner,
    processed_at, last_error, updated_at) ON reservex.outbox_events TO reservex_app;
GRANT SELECT, INSERT, UPDATE (read_at, updated_at) ON reservex.notifications TO reservex_app;
GRANT SELECT, INSERT ON reservex.audit_log TO reservex_app;
