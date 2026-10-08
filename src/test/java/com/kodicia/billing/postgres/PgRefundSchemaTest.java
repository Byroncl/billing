package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundSchemaTest;

/** V28 and V29 constraints (refunds table, refunded_amount CHECK) on real PostgreSQL. */
@PostgresTest
class PgRefundSchemaTest extends RefundSchemaTest {
}
