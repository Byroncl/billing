-- The endpoint key of a tenant gateway for provider notifications (T29). Valid on H2 and PostgreSQL.
--
-- A provider that notifies us (Payphone's "notificacion externa") calls a public URL that carries a random key; the key
-- identifies WHICH tenant gateway the notification belongs to (so the confirming query uses the right credentials). It is an
-- identifier, never proof of authenticity: a notification is only a hint. The key is generated lazily by the admin API
-- (32 random bytes as base64url = 43 characters; the column leaves room up to 64) and can be rotated at any time.
-- NULL = no key yet. UNIQUE tolerates any number of NULLs on both databases and its index serves the lookup by key.
ALTER TABLE tenant_gateways ADD COLUMN notification_key VARCHAR(64);
ALTER TABLE tenant_gateways ADD CONSTRAINT uq_tenant_gateways_notification_key UNIQUE (notification_key);
