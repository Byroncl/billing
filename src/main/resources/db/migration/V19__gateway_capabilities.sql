-- Gateway capabilities (T32). The adapter in code is the source of truth for what a gateway can do; this column is a
-- MIRROR of its document, written at startup by the capability sync (never through the API) so the API and the dashboard
-- can read it without loading adapter code. NULL = no adapter for this gateway (capabilities unknown).
ALTER TABLE gateways ADD COLUMN capabilities JSON;
ALTER TABLE gateways ADD COLUMN capabilities_synced_at TIMESTAMP WITH TIME ZONE;

-- What a tenant switched OFF for a gateway: a JSON array of capability names (a tenant can only restrict, never add).
-- NULL = nothing disabled.
ALTER TABLE tenant_gateways ADD COLUMN disabled_capabilities JSON;
