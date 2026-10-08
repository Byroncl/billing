package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.TenantPortalHttpTest;

/**
 * The tenant portal end to end, unchanged, on real PostgreSQL: the per-request liveness join of user and tenant, the tenant
 * isolation of the transaction views and reports, and the grouped permission statement over four tables. Same Spring context
 * as the other Pg subclasses of the shared support (no new context).
 */
@PostgresTest
class PgTenantPortalHttpTest extends TenantPortalHttpTest {
}
