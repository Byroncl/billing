package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.OutboxOpsCommittedTest;

/** The audit row and the effect of a staff action commit or roll back together, on real PostgreSQL. */
@PostgresTest
class PgOutboxOpsCommittedTest extends OutboxOpsCommittedTest {
}
