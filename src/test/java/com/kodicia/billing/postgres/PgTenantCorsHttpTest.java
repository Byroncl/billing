package com.kodicia.billing.postgres;

import com.kodicia.billing.tenantportal.TenantCorsHttpTest;

/** Per-tenant CORS of the tenant portal (the allowed origins read from the settings table) on real PostgreSQL. */
@PostgresTest
class PgTenantCorsHttpTest extends TenantCorsHttpTest {
}
