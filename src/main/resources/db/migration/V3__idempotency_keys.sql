CREATE TABLE idempotency_keys (
    key             text PRIMARY KEY,
    scope           text        NOT NULL,
    request_hash    text        NOT NULL,
    response_status int,
    response_body   text,
    created_at      timestamptz NOT NULL DEFAULT now()
);
