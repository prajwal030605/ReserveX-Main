CREATE TABLE reservex.users (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    email text NOT NULL UNIQUE,
    display_name text NOT NULL,
    password_hash text NOT NULL,
    status text NOT NULL DEFAULT 'ACTIVE',
    last_login_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT users_email_normalized CHECK (
        email <> '' AND email = lower(email) AND email !~ '[[:space:]]'
    ),
    CONSTRAINT users_display_name_present CHECK (display_name ~ '[^[:space:]]'),
    CONSTRAINT users_password_hash_present CHECK (password_hash ~ '[^[:space:]]'),
    CONSTRAINT users_valid_status CHECK (status IN ('ACTIVE', 'SUSPENDED'))
);

CREATE TABLE reservex.user_roles (
    user_id uuid NOT NULL REFERENCES reservex.users (id) ON DELETE RESTRICT,
    role text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,

    PRIMARY KEY (user_id, role),
    CONSTRAINT user_roles_valid_role CHECK (role IN ('CUSTOMER', 'ORGANIZER', 'ADMIN'))
);

-- The runtime login can work with accounts. Flyway alone owns the tables.
GRANT USAGE ON SCHEMA reservex TO reservex_app;
GRANT SELECT, INSERT, UPDATE ON reservex.users TO reservex_app;
GRANT SELECT, INSERT ON reservex.user_roles TO reservex_app;
