-- Tenant portal refunds (tenant-portal-v1 T1). Valid on H2 and PostgreSQL.
-- A refund can now also be requested by a tenant portal user: requested_by_kind gains TENANT_USER (requested_by_id is then the
-- internal id of the tenant user; still no foreign key because it points to one of three tables). Nothing else changes: the
-- unique key (requested_by_kind, requested_by_id, idempotency_key) already keeps the keys of the three kinds apart.
ALTER TABLE refunds DROP CONSTRAINT ck_refunds_requested_by_kind;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_requested_by_kind CHECK (requested_by_kind IN ('API_KEY', 'PLATFORM_USER', 'TENANT_USER'));
