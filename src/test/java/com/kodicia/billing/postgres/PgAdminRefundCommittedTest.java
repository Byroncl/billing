package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.AdminRefundCommittedTest;

/** The staff refund and its audit row with real commits and rollbacks on real PostgreSQL. */
@PostgresTest
class PgAdminRefundCommittedTest extends AdminRefundCommittedTest {
}
