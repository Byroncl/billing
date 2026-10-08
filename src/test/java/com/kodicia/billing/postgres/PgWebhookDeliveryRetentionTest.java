package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.WebhookDeliveryRetentionTest;

/** The retention clean-up of the webhook delivery log on real PostgreSQL. */
@PostgresTest
class PgWebhookDeliveryRetentionTest extends WebhookDeliveryRetentionTest {
}
