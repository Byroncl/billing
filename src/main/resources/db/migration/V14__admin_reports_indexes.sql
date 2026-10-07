-- Index for the cross-tenant admin reports (GET /api/v1/admin/reports/*).
-- Every existing transactions index starts with tenant_id, so a platform-wide scan of a created_at range
-- (summary, timeseries, by-gateway, by-tenant, overview, limits-alerts without a tenant filter) could not use any of
-- them. (created_at, status) serves the range scan and lets the per-status counts, the "PENDING older than N
-- minutes" count and the limits-alerts window be answered from the index. Plain column list: valid on H2 and PostgreSQL.
CREATE INDEX idx_transactions_created_at_status ON transactions (created_at, status);
