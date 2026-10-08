package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.WebhookRedeliveryCommittedTest;

/** Redelivery with real commits (same event, header, delivery log, audit atomicity) on real PostgreSQL. */
@PostgresTest
class PgWebhookRedeliveryCommittedTest extends WebhookRedeliveryCommittedTest {
}
