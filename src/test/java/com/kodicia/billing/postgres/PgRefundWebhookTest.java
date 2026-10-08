package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.RefundWebhookTest;

/** The refund webhook job (aggregate = refund, enqueued by the settlement) on real PostgreSQL. */
@PostgresTest
class PgRefundWebhookTest extends RefundWebhookTest {
}
