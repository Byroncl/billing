package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.TenantLockTimeoutTest;

/** Lock-timeout answer (503) of the tenant lock, unchanged, on real PostgreSQL. */
@PostgresTest
class PgTenantLockTimeoutTest extends TenantLockTimeoutTest {
}
