package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundLimitsReportsTest;

/**
 * The refund-aware usage and report computation (net amount, refunded field, count not given back, month of the original
 * transaction, summaries, admin alerts and ranking) on real PostgreSQL.
 */
@PostgresTest
class PgRefundLimitsReportsTest extends RefundLimitsReportsTest {
}
