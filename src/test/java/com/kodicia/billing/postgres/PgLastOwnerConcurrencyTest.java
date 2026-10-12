package com.kodicia.billing.postgres;

import com.kodicia.billing.tenantportal.LastOwnerConcurrencyTest;

/** The last-OWNER rule under real concurrent threads on real PostgreSQL. */
@PostgresTest
class PgLastOwnerConcurrencyTest extends LastOwnerConcurrencyTest {
}
