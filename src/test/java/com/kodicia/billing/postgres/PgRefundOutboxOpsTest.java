package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundOutboxOpsTest;

/** The outbox ops views for refund jobs (the join through the refund, other aggregates without an owner) on real PostgreSQL. */
@PostgresTest
class PgRefundOutboxOpsTest extends RefundOutboxOpsTest {
}
