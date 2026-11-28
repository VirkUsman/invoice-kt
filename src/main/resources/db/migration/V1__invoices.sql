CREATE TABLE invoices (
    id             uuid PRIMARY KEY,
    number         text UNIQUE,
    customer_name  text        NOT NULL,
    customer_email text        NOT NULL,
    currency       char(3)     NOT NULL,
    status         text        NOT NULL
        CHECK (status IN ('DRAFT', 'ISSUED', 'PARTIALLY_PAID', 'PAID', 'OVERDUE', 'VOID')),
    due_date       date        NOT NULL,
    subtotal_minor bigint      NOT NULL CHECK (subtotal_minor >= 0),
    tax_minor      bigint      NOT NULL CHECK (tax_minor >= 0),
    total_minor    bigint      NOT NULL CHECK (total_minor >= 0),
    paid_minor     bigint      NOT NULL DEFAULT 0,
    created_at     timestamptz NOT NULL,
    issued_at      timestamptz,
    CONSTRAINT paid_within_total CHECK (paid_minor >= 0 AND paid_minor <= total_minor),
    CONSTRAINT total_is_sum CHECK (total_minor = subtotal_minor + tax_minor)
);

CREATE INDEX invoices_status_due_idx ON invoices (status, due_date);

CREATE TABLE invoice_lines (
    invoice_id       uuid   NOT NULL REFERENCES invoices (id) ON DELETE CASCADE,
    position         int    NOT NULL,
    description      text   NOT NULL,
    quantity         int    NOT NULL CHECK (quantity > 0),
    unit_price_minor bigint NOT NULL CHECK (unit_price_minor >= 0),
    tax_bps          int    NOT NULL CHECK (tax_bps BETWEEN 0 AND 10000),
    net_minor        bigint NOT NULL,
    tax_minor        bigint NOT NULL,
    PRIMARY KEY (invoice_id, position)
);

CREATE SEQUENCE invoice_number_seq START 1;
