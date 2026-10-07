-- Indexes for the tenant reports (GET /api/v1/merchant/reports/*) and the monthly-limit usage queries.
-- The existing (tenant_id, created_at) index already serves the range scan; these two let the per-status and
-- per-gateway GROUP BY queries be answered from the index for one tenant and range.

-- summary, limits-usage (status IN (PENDING, APPROVED)) and the per-day timeseries filter by tenant, range and status.
CREATE INDEX idx_transactions_tenant_status_created_at ON transactions (tenant_id, status, created_at);

-- by-gateway groups by the tenant's gateway within a range.
CREATE INDEX idx_transactions_tenant_gateway_created_at ON transactions (tenant_id, tenant_gateway_id, created_at);
