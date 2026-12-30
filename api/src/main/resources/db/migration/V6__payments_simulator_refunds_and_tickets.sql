-- An attempt belongs to one order. Recording a capture and applying it to a booking
-- are different decisions. Several captures may need recording, only one can apply.
CREATE TABLE reservex.payments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id uuid NOT NULL REFERENCES reservex.orders (id) ON DELETE RESTRICT,
    provider text NOT NULL DEFAULT 'SIMULATOR' CHECK (provider = 'SIMULATOR'),
    provider_ref text NOT NULL CHECK (btrim(provider_ref) <> ''),
    amount_paise bigint NOT NULL CHECK (amount_paise > 0),
    currency text NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    applied_at timestamptz CHECK (isfinite(applied_at)),
    settled_at timestamptz CHECK (isfinite(settled_at)),
    failure_code text CHECK (btrim(failure_code) <> ''),
    next_check_at timestamptz DEFAULT statement_timestamp() + interval '30 seconds' CHECK (isfinite(next_check_at)),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (provider, provider_ref),
    CHECK ((status = 'PENDING') = (settled_at IS NULL)),
    CHECK ((status = 'PENDING') = (next_check_at IS NOT NULL)),
    CHECK ((status = 'FAILED') = (failure_code IS NOT NULL)),
    CHECK (applied_at IS NULL OR status = 'SUCCEEDED')
);
CREATE UNIQUE INDEX uq_pending_payment ON reservex.payments (order_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX uq_applied_payment ON reservex.payments (order_id) WHERE applied_at IS NOT NULL;
CREATE INDEX ix_payment_order ON reservex.payments (order_id, created_at, id);
CREATE INDEX ix_pending_checks ON reservex.payments (next_check_at, id) WHERE status = 'PENDING';

CREATE FUNCTION reservex.check_payment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'PENDING' OR NOT EXISTS (
            SELECT 1 FROM reservex.orders o WHERE o.id = NEW.order_id
              AND o.total_paise = NEW.amount_paise AND o.currency = NEW.currency
        ) THEN
            RAISE EXCEPTION 'Payment must start pending at the order total' USING ERRCODE = '23514';
        END IF;
    ELSIF OLD.status <> 'PENDING' AND (
        OLD.status <> NEW.status OR OLD.settled_at IS DISTINCT FROM NEW.settled_at
        OR OLD.failure_code IS DISTINCT FROM NEW.failure_code
        OR (OLD.applied_at IS NOT NULL AND OLD.applied_at IS DISTINCT FROM NEW.applied_at)
    ) THEN
        RAISE EXCEPTION 'A settled payment cannot be reversed' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER payment_transition BEFORE INSERT OR UPDATE ON reservex.payments
    FOR EACH ROW EXECUTE FUNCTION reservex.check_payment();

-- The simulated provider has its own durable identity and clock. No order, payment
-- or outbox foreign key. A provider result can survive a failed callback transaction.
CREATE TABLE reservex.simulator_operations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    operation_key text NOT NULL UNIQUE CHECK (btrim(operation_key) <> ''),
    operation_type text NOT NULL CHECK (operation_type IN ('CHARGE', 'REFUND')),
    external_ref text NOT NULL UNIQUE CHECK (btrim(external_ref) <> ''),
    amount_paise bigint NOT NULL CHECK (amount_paise > 0),
    currency text NOT NULL CHECK (currency = 'INR'),
    scenario text NOT NULL CHECK (scenario IN (
        'SUCCESS', 'FAILURE', 'TIMEOUT', 'DELAYED_SUCCESS', 'LATE_SUCCESS', 'DUPLICATE_SUCCESS'
    )),
    outcome text NOT NULL CHECK (outcome IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    ready_at timestamptz NOT NULL CHECK (isfinite(ready_at)),
    final_at timestamptz CHECK (isfinite(final_at)),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    CHECK ((outcome = 'PENDING') = (final_at IS NULL)),
    CHECK (final_at IS NULL OR final_at >= ready_at),
    CHECK ((outcome = 'FAILED') = (scenario = 'FAILURE')),
    CHECK (outcome <> 'PENDING' OR scenario IN ('DELAYED_SUCCESS', 'LATE_SUCCESS'))
);
CREATE INDEX ix_simulator_due ON reservex.simulator_operations (ready_at, id) WHERE outcome = 'PENDING';

CREATE FUNCTION reservex.check_simulator_transition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.outcome <> 'PENDING' OR NEW.outcome = 'PENDING' OR NEW.ready_at > clock_timestamp() THEN
        RAISE EXCEPTION 'Only a due simulator result can settle once' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER simulator_transition BEFORE UPDATE ON reservex.simulator_operations
    FOR EACH ROW EXECUTE FUNCTION reservex.check_simulator_transition();

-- A payment can receive the same message twice or two different messages for the same capture.
CREATE TABLE reservex.payment_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id uuid NOT NULL REFERENCES reservex.payments (id) ON DELETE RESTRICT,
    provider text NOT NULL DEFAULT 'SIMULATOR' CHECK (provider = 'SIMULATOR'),
    external_event_id text NOT NULL CHECK (btrim(external_event_id) <> ''),
    event_type text NOT NULL CHECK (event_type IN ('CHARGE_SUCCEEDED', 'CHARGE_FAILED')),
    observed_amount_paise bigint NOT NULL CHECK (observed_amount_paise > 0),
    observed_currency text NOT NULL CHECK (observed_currency ~ '^[A-Z]{3}$'),
    disposition text NOT NULL CHECK (disposition IN ('RECEIVED', 'APPLIED', 'DUPLICATE_EFFECT', 'REFUND_DUE', 'REVIEW')),
    received_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    processed_at timestamptz CHECK (isfinite(processed_at)),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (provider, external_event_id)
);
CREATE INDEX ix_payment_events ON reservex.payment_events (payment_id, received_at, id);

CREATE TABLE reservex.refunds (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_id uuid NOT NULL UNIQUE REFERENCES reservex.payments (id) ON DELETE RESTRICT,
    reason text NOT NULL CHECK (reason IN ('CANCELLED', 'SHOW_CANCELLED', 'LATE_CAPTURE', 'EXTRA_CAPTURE')),
    amount_paise bigint NOT NULL CHECK (amount_paise > 0),
    currency text NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED', 'PROCESSING', 'SUCCEEDED', 'FAILED')),
    operation_key text NOT NULL UNIQUE CHECK (btrim(operation_key) <> ''),
    provider_ref text UNIQUE CHECK (btrim(provider_ref) <> ''),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    last_error text,
    completed_at timestamptz CHECK (isfinite(completed_at)),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    CHECK ((status = 'SUCCEEDED') = (completed_at IS NOT NULL))
);
CREATE FUNCTION reservex.check_refund() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status = 'QUEUED' AND EXISTS (
            SELECT 1 FROM reservex.payments p WHERE p.id = NEW.payment_id AND p.status = 'SUCCEEDED'
              AND p.amount_paise = NEW.amount_paise AND p.currency = NEW.currency
        ) THEN RETURN NEW; END IF;
    ELSIF (OLD.status = 'QUEUED' AND NEW.status = 'PROCESSING')
       OR (OLD.status = 'PROCESSING' AND NEW.status IN ('SUCCEEDED', 'FAILED'))
       OR (OLD.status = 'FAILED' AND NEW.status = 'QUEUED') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid refund amount or transition' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER refund_transition BEFORE INSERT OR UPDATE ON reservex.refunds
    FOR EACH ROW EXECUTE FUNCTION reservex.check_refund();

CREATE TABLE reservex.tickets (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_seat_id uuid NOT NULL UNIQUE REFERENCES reservex.order_seats (id) ON DELETE RESTRICT,
    ticket_ref text NOT NULL UNIQUE CHECK (btrim(ticket_ref) <> ''),
    token_digest text NOT NULL UNIQUE CHECK (btrim(token_digest) <> ''),
    token_version integer NOT NULL DEFAULT 1 CHECK (token_version > 0),
    status text NOT NULL DEFAULT 'VALID' CHECK (status IN ('VALID', 'USED', 'VOID')),
    used_at timestamptz CHECK (isfinite(used_at)),
    used_by uuid REFERENCES reservex.users (id) ON DELETE RESTRICT,
    voided_at timestamptz CHECK (isfinite(voided_at)),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    CHECK ((status = 'USED') = (used_at IS NOT NULL) AND (used_at IS NULL) = (used_by IS NULL)),
    CHECK ((status = 'VOID') = (voided_at IS NOT NULL))
);
CREATE INDEX ix_ticket_scanner ON reservex.tickets (used_by) WHERE used_by IS NOT NULL;

CREATE FUNCTION reservex.check_ticket() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status = 'VALID' AND EXISTS (
            SELECT 1 FROM reservex.order_seats a JOIN reservex.orders o ON o.id = a.order_id
            JOIN reservex.payments p ON p.order_id = o.id AND p.applied_at IS NOT NULL
            WHERE a.id = NEW.order_seat_id AND a.released_at IS NULL AND o.status = 'CONFIRMED'
        ) THEN RETURN NEW; END IF;
    ELSIF OLD.status = 'VALID' AND NEW.status IN ('USED', 'VOID') THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid ticket issue or transition' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER ticket_transition BEFORE INSERT OR UPDATE ON reservex.tickets
    FOR EACH ROW EXECUTE FUNCTION reservex.check_ticket();

GRANT SELECT, INSERT (id, order_id, provider_ref, amount_paise, currency),
    UPDATE (status, settled_at, failure_code, applied_at, next_check_at, updated_at)
    ON reservex.payments TO reservex_app;
GRANT SELECT, INSERT, UPDATE (outcome, final_at, updated_at)
    ON reservex.simulator_operations TO reservex_app;
GRANT SELECT, INSERT ON reservex.payment_events TO reservex_app;
GRANT SELECT, INSERT (id, payment_id, reason, amount_paise, currency, operation_key),
    UPDATE (status, operation_key, provider_ref, attempts, last_error, completed_at, updated_at)
    ON reservex.refunds TO reservex_app;
GRANT SELECT, INSERT (id, order_seat_id, ticket_ref, token_digest, token_version),
    UPDATE (status, used_at, used_by, voided_at, updated_at)
    ON reservex.tickets TO reservex_app;
