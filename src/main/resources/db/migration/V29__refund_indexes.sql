-- Indexes of the refunds (T35a). Valid on H2 and PostgreSQL.

-- The refunds of one transaction by status: the in-flight sum that keeps concurrent requests from oversubscribing a
-- transaction (read under the transaction's row lock) and the per-transaction history.
CREATE INDEX idx_refunds_transaction_status ON refunds (transaction_id, status);

-- The refunds of one tenant, newest first (tenant-scoped listings and reports).
CREATE INDEX idx_refunds_tenant_created ON refunds (tenant_id, created_at);

-- The platform-wide listing filtered by status (staff).
CREATE INDEX idx_refunds_status_created ON refunds (status, created_at);
