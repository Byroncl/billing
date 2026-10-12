package com.kodicia.billing.postgres;

import com.kodicia.billing.tenantportal.TenantRefreshHttpTest;

/** The tenant portal refresh token (user and tenant liveness join, password fingerprint) on real PostgreSQL. */
@PostgresTest
class PgTenantRefreshHttpTest extends TenantRefreshHttpTest {
}
