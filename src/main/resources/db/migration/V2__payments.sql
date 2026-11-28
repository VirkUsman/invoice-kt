CREATE TABLE payments (
    id           uuid PRIMARY KEY,
    invoice_id   uuid        NOT NULL REFERENCES invoices (id),
    amount_minor bigint      NOT NULL CHECK (amount_minor > 0),
    method       text        NOT NULL,
    reference    text,
    received_at  timestamptz NOT NULL
);

CREATE INDEX payments_invoice_idx ON payments (invoice_id, received_at);
