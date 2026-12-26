CREATE TABLE app_account (
    id UUID PRIMARY KEY,
    username VARCHAR(32) NOT NULL,
    keycloak_subject VARCHAR(128) UNIQUE,
    last_login_date DATE,
    guest_last_active TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT app_account_identity_check CHECK (
        (keycloak_subject IS NULL AND guest_last_active IS NOT NULL AND last_login_date IS NULL)
        OR (keycloak_subject IS NOT NULL AND guest_last_active IS NULL AND last_login_date IS NOT NULL)
    )
);

CREATE TABLE shared_snippet (
    id UUID PRIMARY KEY,
    owner_id UUID REFERENCES app_account(id) ON DELETE SET NULL,
    cid VARCHAR(128) NOT NULL,
    saved_at TIMESTAMP WITH TIME ZONE,
    imported BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE UNIQUE INDEX shared_snippet_imported_cid ON shared_snippet(cid) WHERE imported;
CREATE INDEX shared_snippet_owner ON shared_snippet(owner_id);
CREATE INDEX shared_snippet_saved_at ON shared_snippet(saved_at);
