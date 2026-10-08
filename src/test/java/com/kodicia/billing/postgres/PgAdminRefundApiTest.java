package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.AdminRefundApiTest;

/** The staff refund API (the cross-tenant list SQL, filters, statement counts, audit rows) on real PostgreSQL. */
@PostgresTest
class PgAdminRefundApiTest extends AdminRefundApiTest {
}
