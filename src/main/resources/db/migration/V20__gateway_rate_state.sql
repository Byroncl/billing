-- Link creation queue (T28a): the per-gateway scheduling state and the slot of a queued transaction.
-- Valid on H2 and PostgreSQL.

-- One row per tenant gateway (one set of provider credentials = one provider budget), created lazily by the first payment
-- that needs a slot (INSERT ... ON CONFLICT DO NOTHING, so two first uses at once never abort a transaction).
--   next_link_slot     the next free instant a payment link may be created (NULL = nothing reserved yet)
--   status_tokens      token bucket of the status-query budget (fractional tokens; filled by the status-query budget task)
--   status_refilled_at when status_tokens was last refilled
--   version            optimistic version (the row is always updated under a short pessimistic row lock as well)
-- The row is derived scheduling data owned by its tenant gateway: it goes with it (ON DELETE CASCADE, like the status
-- history goes with its transaction); the API never deletes a tenant gateway, so the cascade only serves manual and test clean-up.
CREATE TABLE gateway_rate_state (
    tenant_gateway_id BIGINT NOT NULL PRIMARY KEY,
    next_link_slot TIMESTAMP WITH TIME ZONE,
    status_tokens NUMERIC(12, 4),
    status_refilled_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_gateway_rate_state_tenant_gateway FOREIGN KEY (tenant_gateway_id) REFERENCES tenant_gateways (id) ON DELETE CASCADE
);

-- The instant the link of a QUEUED transaction is due (its reserved slot). NULL for every transaction that was not queued
-- (immediate links, server-charged transactions, rows that existed before this migration).
ALTER TABLE transactions ADD COLUMN link_slot_at TIMESTAMP WITH TIME ZONE;

-- The queue position of a transaction counts the QUEUED transactions of the same gateway with an earlier slot: one index
-- range scan on (tenant_gateway_id, status, link_slot_at, id). Not a partial index (H2 has none); the QUEUED rows are the
-- only ones with a slot, so the extra entries are the few non-queued rows of a gateway.
CREATE INDEX idx_transactions_queue_position ON transactions (tenant_gateway_id, status, link_slot_at, id);
