-- Payment-link gateways (Payphone): the short client reference sent to the gateway (our 36-char public ids do not fit
-- its 15-char limit), the link the customer is sent to, when it expires and when the status was last checked on demand.
-- All nullable: only LINK transactions use them. UNIQUE allows many NULLs on H2 and PostgreSQL.
ALTER TABLE transactions ADD COLUMN gateway_client_ref VARCHAR(15);
ALTER TABLE transactions ADD COLUMN payment_url VARCHAR(500);
ALTER TABLE transactions ADD COLUMN payment_expires_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE transactions ADD COLUMN last_checked_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE transactions ADD CONSTRAINT uq_transactions_gateway_client_ref UNIQUE (gateway_client_ref);

-- Optional hard deadline of an outbox job (VERIFY): the job is not bounded by max_attempts, it ends at the deadline.
ALTER TABLE outbox_jobs ADD COLUMN deadline_at TIMESTAMP WITH TIME ZONE;
