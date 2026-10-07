package com.kodicia.billing.postgres;

import com.kodicia.billing.outbox.OutboxExplicitDelayTest;

/** Outbox explicit retry delay and deadline, unchanged, on real PostgreSQL. */
@PostgresTest
class PgOutboxExplicitDelayTest extends OutboxExplicitDelayTest {
}
