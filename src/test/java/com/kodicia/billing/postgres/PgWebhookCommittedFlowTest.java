package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.WebhookCommittedFlowTest;

/** Webhook job flow over committed transactions, unchanged, on real PostgreSQL. */
@PostgresTest
class PgWebhookCommittedFlowTest extends WebhookCommittedFlowTest {
}
