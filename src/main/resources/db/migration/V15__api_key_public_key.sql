-- Public key pair (T24). A public (publishable) key is NOT a secret: it is stored in clear and looked up by exact
-- match. It is nullable because keys created before this migration have none (they can be given one through the
-- rotation endpoint); UNIQUE allows any number of NULLs on both H2 and PostgreSQL.
ALTER TABLE api_keys ADD COLUMN public_key VARCHAR(64);
ALTER TABLE api_keys ADD CONSTRAINT uq_api_keys_public_key UNIQUE (public_key);

-- A checkout session remembers the API key that created it. NULL for sessions created before this migration; the
-- widget rejects those (a session without a creator cannot be tied to a public key).
ALTER TABLE checkout_sessions ADD COLUMN api_key_id BIGINT;
ALTER TABLE checkout_sessions ADD CONSTRAINT fk_checkout_sessions_api_key FOREIGN KEY (api_key_id) REFERENCES api_keys (id);
CREATE INDEX idx_checkout_sessions_api_key_id ON checkout_sessions (api_key_id);
