-- Idempotency keys are scoped per API key (T26): the unique scope moves from (tenant_id, idem_key) to
-- (api_key_id, idem_key). tenant_id stays (tenant lock, cleanup, FK) but no longer takes part in uniqueness.
-- Valid on H2 and PostgreSQL.
ALTER TABLE idempotency_keys ADD COLUMN api_key_id BIGINT;

-- Existing rows belong to the API key that created the stored session.
UPDATE idempotency_keys SET api_key_id = (SELECT cs.api_key_id FROM checkout_sessions cs WHERE cs.id = idempotency_keys.checkout_session_id);

-- Rows whose session has no creating key (created before V15) cannot be attributed to a key. They live at most 24 h
-- (kodicia.idempotency.ttl), so they are deleted: at worst one retry inside that window creates a fresh session.
DELETE FROM idempotency_keys WHERE api_key_id IS NULL;

ALTER TABLE idempotency_keys ALTER COLUMN api_key_id SET NOT NULL;
ALTER TABLE idempotency_keys ADD CONSTRAINT fk_idempotency_keys_api_key FOREIGN KEY (api_key_id) REFERENCES api_keys (id);

ALTER TABLE idempotency_keys DROP CONSTRAINT uq_idempotency_keys_tenant_key;
-- Its unique index also serves lookups by api_key_id (leading column): no extra index.
ALTER TABLE idempotency_keys ADD CONSTRAINT uq_idempotency_keys_api_key_key UNIQUE (api_key_id, idem_key);
