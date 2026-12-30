CREATE TABLE reservex.orders (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    customer_id uuid NOT NULL REFERENCES reservex.users (id) ON DELETE RESTRICT,
    show_id uuid NOT NULL REFERENCES reservex.shows (id) ON DELETE RESTRICT,
    status text NOT NULL DEFAULT 'HELD'
        CHECK (status IN ('HELD', 'CONFIRMED', 'EXPIRED', 'RELEASED', 'CANCELLED')),
    expires_at timestamptz NOT NULL DEFAULT statement_timestamp() + interval '5 minutes',
    total_paise bigint NOT NULL CHECK (total_paise > 0),
    currency text NOT NULL DEFAULT 'INR' CHECK (currency = 'INR'),
    booking_ref text CHECK (btrim(booking_ref) <> ''),
    confirmed_at timestamptz,
    closed_at timestamptz,
    close_reason text CHECK (btrim(close_reason) <> ''),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (id, show_id),
    CONSTRAINT fixed_hold_deadline CHECK (
        isfinite(created_at) AND expires_at = created_at + interval '5 minutes'
    ),
    CONSTRAINT valid_confirmation CHECK (
        (status IN ('CONFIRMED', 'CANCELLED')) = (booking_ref IS NOT NULL)
        AND (booking_ref IS NOT NULL) = (confirmed_at IS NOT NULL)
        AND (confirmed_at IS NULL OR (created_at <= confirmed_at AND confirmed_at < expires_at))
    ),
    CONSTRAINT valid_closure CHECK (
        (status IN ('EXPIRED', 'RELEASED', 'CANCELLED')) = (closed_at IS NOT NULL)
        AND (closed_at IS NOT NULL) = (close_reason IS NOT NULL)
        AND (closed_at IS NULL OR (isfinite(closed_at) AND closed_at >= coalesce(confirmed_at, created_at)))
        AND (status <> 'EXPIRED' OR closed_at >= expires_at)
    )
);
CREATE UNIQUE INDEX uq_booking_ref ON reservex.orders (booking_ref) WHERE booking_ref IS NOT NULL;
CREATE UNIQUE INDEX uq_one_hold ON reservex.orders (customer_id, show_id) WHERE status = 'HELD';
CREATE INDEX ix_expiry ON reservex.orders (expires_at, id) WHERE status = 'HELD';
CREATE INDEX ix_customer_orders ON reservex.orders (customer_id, created_at DESC, id);
CREATE INDEX ix_show_orders ON reservex.orders (show_id);

-- CHECK validates one row. A trigger can also compare the old state with its replacement.
CREATE FUNCTION reservex.check_order_transition() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status = 'HELD' THEN RETURN NEW; END IF;
    ELSIF OLD.status = 'HELD' AND NEW.status IN ('CONFIRMED', 'EXPIRED', 'RELEASED') THEN
        RETURN NEW;
    ELSIF OLD.status = 'CONFIRMED' AND NEW.status = 'CANCELLED'
          AND NEW.booking_ref = OLD.booking_ref AND NEW.confirmed_at = OLD.confirmed_at THEN
        RETURN NEW;
    END IF;
    RAISE EXCEPTION 'Invalid order transition' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER order_transition BEFORE INSERT OR UPDATE ON reservex.orders
    FOR EACH ROW EXECUTE FUNCTION reservex.check_order_transition();

CREATE TABLE reservex.order_seats (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id uuid NOT NULL,
    show_id uuid NOT NULL,
    show_seat_id uuid NOT NULL,
    price_paise bigint NOT NULL CHECK (price_paise > 0),
    seat_label text NOT NULL CHECK (btrim(seat_label) <> ''),
    section_name text NOT NULL CHECK (btrim(section_name) <> ''),
    released_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    FOREIGN KEY (order_id, show_id) REFERENCES reservex.orders (id, show_id) ON DELETE RESTRICT,
    FOREIGN KEY (show_seat_id, show_id) REFERENCES reservex.show_seats (id, show_id) ON DELETE RESTRICT,
    UNIQUE (order_id, show_seat_id),
    CHECK (released_at IS NULL OR (isfinite(released_at) AND released_at >= created_at))
);

-- Both holds and confirmed bookings own seats. Only an explicit release frees the slot.
CREATE UNIQUE INDEX uq_live_allocation ON reservex.order_seats (show_seat_id) WHERE released_at IS NULL;
CREATE INDEX ix_allocation_history ON reservex.order_seats (show_seat_id, show_id);

CREATE FUNCTION reservex.check_allocation_release() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.released_at IS NOT NULL OR NEW.released_at IS NULL THEN
        RAISE EXCEPTION 'An allocation can only be released once' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER release_once BEFORE UPDATE ON reservex.order_seats
    FOR EACH ROW EXECUTE FUNCTION reservex.check_allocation_release();

-- The application can move the lifecycle forward, but cannot edit a deadline or a receipt.
GRANT SELECT, INSERT, UPDATE (status, booking_ref, confirmed_at, closed_at, close_reason, updated_at)
    ON reservex.orders TO reservex_app;
GRANT SELECT, INSERT (id, order_id, show_id, show_seat_id, price_paise, seat_label, section_name,
    created_at, updated_at), UPDATE (released_at, updated_at) ON reservex.order_seats TO reservex_app;
