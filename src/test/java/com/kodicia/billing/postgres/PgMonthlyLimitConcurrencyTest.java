package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.MonthlyLimitConcurrencyTest;

/** T20 tenant-lock concurrency tests, unchanged, on real PostgreSQL (real row locks and real parallelism). */
@PostgresTest
class PgMonthlyLimitConcurrencyTest extends MonthlyLimitConcurrencyTest {
}
