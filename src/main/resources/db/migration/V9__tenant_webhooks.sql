-- Per-tenant webhook signing secret, AES-GCM encrypted with the same cipher as gateway credentials
-- (base64(IV || ciphertext || tag)). NULL means "no secret configured": webhooks are then never sent.
-- The plaintext secret is shown exactly once, when it is generated or rotated, and is never stored.
ALTER TABLE tenant_settings ADD COLUMN webhook_secret_encrypted VARCHAR(500);
