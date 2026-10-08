package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundServiceTest;

/** The refund creation rules (validation, capabilities, cutoff, in-flight reservation, idempotency) on real PostgreSQL. */
@PostgresTest
class PgRefundServiceTest extends RefundServiceTest {
}
