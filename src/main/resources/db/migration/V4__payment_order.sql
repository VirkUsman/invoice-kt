-- Two payments can carry the same received_at (same millisecond, or a fixed clock in tests),
-- and ordering by a random uuid then shuffled them. seq gives the history a stable order.
ALTER TABLE payments ADD COLUMN seq bigserial;
CREATE INDEX payments_invoice_seq_idx ON payments (invoice_id, seq);
