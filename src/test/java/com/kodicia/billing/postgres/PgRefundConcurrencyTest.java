package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundConcurrencyTest;

/** Concurrent refunds with real commits (row lock, reservation, lock timeout, idempotency races) on real PostgreSQL. */
@PostgresTest
class PgRefundConcurrencyTest extends RefundConcurrencyTest {
}
