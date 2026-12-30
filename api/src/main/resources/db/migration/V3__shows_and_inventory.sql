-- Equality on the venue UUID and overlap on a time range share one index.
CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA reservex;

CREATE TABLE reservex.shows (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id uuid NOT NULL REFERENCES reservex.events (id) ON DELETE RESTRICT,
    venue_id uuid NOT NULL REFERENCES reservex.venues (id) ON DELETE RESTRICT,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    sales_open_at timestamptz NOT NULL,
    sales_close_at timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED', 'CANCELLED', 'ENDED')),
    cancelled_at timestamptz,
    cancel_reason text,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (id, venue_id),
    CONSTRAINT valid_show_time CHECK (isfinite(starts_at) AND isfinite(ends_at) AND starts_at < ends_at),
    CONSTRAINT valid_sales_window CHECK (
        isfinite(sales_open_at) AND sales_open_at < sales_close_at
        AND sales_close_at <= starts_at - interval '5 minutes'
    ),
    -- Drafts do not reserve a venue. Adjacent published slots may share an endpoint.
    CONSTRAINT published_venue_schedule EXCLUDE USING gist (
        venue_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    ) WHERE (status = 'PUBLISHED')
);
CREATE INDEX ix_event_shows ON reservex.shows (event_id, starts_at, id);
CREATE INDEX ix_venue_schedule ON reservex.shows (venue_id, starts_at);
CREATE INDEX ix_public_shows ON reservex.shows (status, starts_at, id);

CREATE TABLE reservex.show_seats (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    show_id uuid NOT NULL,
    venue_id uuid NOT NULL,
    seat_id uuid NOT NULL,
    price_paise bigint NOT NULL CHECK (price_paise > 0),
    blocked boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (show_id, venue_id) REFERENCES reservex.shows (id, venue_id) ON DELETE RESTRICT,
    FOREIGN KEY (seat_id, venue_id) REFERENCES reservex.seats (id, venue_id) ON DELETE RESTRICT,
    UNIQUE (show_id, seat_id),
    UNIQUE (id, show_id)
);
CREATE INDEX ix_inventory_seat ON reservex.show_seats (seat_id, venue_id);

GRANT SELECT, INSERT, UPDATE ON reservex.shows TO reservex_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON reservex.show_seats TO reservex_app;
