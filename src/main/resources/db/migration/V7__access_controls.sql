-- Per API key IP allowlist (normalized CIDR, bare IPs stored as /32 or /128).
-- No rows for a key means no IP restriction.
CREATE TABLE api_key_allowed_ips (
    api_key_id BIGINT NOT NULL,
    cidr VARCHAR(50) NOT NULL,
    PRIMARY KEY (api_key_id, cidr),
    CONSTRAINT fk_api_key_allowed_ips_key FOREIGN KEY (api_key_id) REFERENCES api_keys (id) ON DELETE CASCADE
);

-- Per tenant browser origin allowlist for the widget API (normalized scheme://host[:port]).
-- No rows for a tenant means no browser origin is accepted.
CREATE TABLE tenant_settings_allowed_origins (
    tenant_settings_id BIGINT NOT NULL,
    origin VARCHAR(255) NOT NULL,
    PRIMARY KEY (tenant_settings_id, origin),
    CONSTRAINT fk_tenant_settings_allowed_origins_settings FOREIGN KEY (tenant_settings_id) REFERENCES tenant_settings (id) ON DELETE CASCADE
);
