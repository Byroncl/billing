package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.OutboxOpsApiTest;

/** Outbox operations and the audit trail (grouped counts, filters, retry, cancel, statement counts) on real PostgreSQL. */
@PostgresTest
class PgOutboxOpsApiTest extends OutboxOpsApiTest {
}
