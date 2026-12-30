CREATE TABLE reservex.venues (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id uuid NOT NULL REFERENCES reservex.users (id) ON DELETE RESTRICT,
    name text NOT NULL CHECK (name ~ '[^[:space:]]'),
    address text NOT NULL CHECK (address ~ '[^[:space:]]'),
    city text NOT NULL CHECK (city ~ '[^[:space:]]'),
    timezone text NOT NULL CHECK (timezone ~ '[^[:space:]]'),
    archived_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX ix_venue_owner ON reservex.venues (owner_id, id);

CREATE TABLE reservex.sections (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    venue_id uuid NOT NULL REFERENCES reservex.venues (id) ON DELETE RESTRICT,
    name text NOT NULL CHECK (name ~ '[^[:space:]]'),
    display_order integer NOT NULL CHECK (display_order >= 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (venue_id, name),
    UNIQUE (id, venue_id)
);

CREATE TABLE reservex.seats (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    section_id uuid NOT NULL,
    venue_id uuid NOT NULL,
    row_label text NOT NULL CHECK (row_label ~ '^[A-Z]+$'),
    seat_no integer NOT NULL CHECK (seat_no > 0),
    label text NOT NULL CHECK (label = row_label || seat_no::text),
    x integer NOT NULL CHECK (x >= 0),
    y integer NOT NULL CHECK (y >= 0),
    segment integer NOT NULL CHECK (segment >= 0),
    accessible boolean NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (section_id, venue_id) REFERENCES reservex.sections (id, venue_id) ON DELETE RESTRICT,
    UNIQUE (venue_id, label),
    UNIQUE (section_id, x, y),
    UNIQUE (id, venue_id)
);

CREATE TABLE reservex.events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organizer_id uuid NOT NULL REFERENCES reservex.users (id) ON DELETE RESTRICT,
    title text NOT NULL CHECK (title ~ '[^[:space:]]'),
    slug text NOT NULL UNIQUE CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    category text NOT NULL CHECK (category IN ('CONCERT', 'COMEDY', 'SPORTS', 'COLLEGE_FEST', 'WORKSHOP', 'THEATRE')),
    description text NOT NULL CHECK (description ~ '[^[:space:]]'),
    image_path text,
    status text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'REVIEW', 'APPROVED', 'REJECTED', 'ARCHIVED')),
    review_note text,
    reviewed_by uuid REFERENCES reservex.users (id) ON DELETE RESTRICT,
    reviewed_at timestamptz,
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT rejection_needs_reason CHECK (status <> 'REJECTED' OR
            (review_note IS NOT NULL AND review_note ~ '[^[:space:]]')),
    CONSTRAINT no_self_review CHECK (reviewed_by IS NULL OR reviewed_by <> organizer_id)
);
CREATE INDEX ix_event_owner ON reservex.events (organizer_id, id);
CREATE INDEX ix_owned_event_status ON reservex.events (organizer_id, status);

-- Layout replacement is limited to unused venues in the organizer service.
GRANT SELECT, INSERT, UPDATE ON reservex.venues, reservex.events TO reservex_app;
GRANT SELECT, INSERT, DELETE ON reservex.sections, reservex.seats TO reservex_app;
