package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundJobTest;

/** The REFUND job (exact Payphone request, retries, cutoff, settlement) against the fake providers, on real PostgreSQL. */
@PostgresTest
class PgRefundJobTest extends RefundJobTest {
}
