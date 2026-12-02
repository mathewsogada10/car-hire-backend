CREATE TABLE owner_credentials (
    id boolean PRIMARY KEY DEFAULT true CHECK (id),
    password_hash text NOT NULL,
    bootstrap_password_hash text NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    reset_requested_at timestamptz,
    recovery_email text,
    sender_email text,
    pending_email text,
    email_verification_hash varchar(64),
    email_verification_expires_at timestamptz,
    email_verification_version bigint
);

CREATE TABLE password_reset_tokens (
    token_hash varchar(64) PRIMARY KEY,
    credential_version bigint NOT NULL,
    expires_at timestamptz NOT NULL
);
