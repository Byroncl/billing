package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.TenantRefundApiTest;

/** The tenant portal refund API (permissions, isolation, idempotency scoped per requester kind) on real PostgreSQL. */
@PostgresTest
class PgTenantRefundApiTest extends TenantRefundApiTest {
}
