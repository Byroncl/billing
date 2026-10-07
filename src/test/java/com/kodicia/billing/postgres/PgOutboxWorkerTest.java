package com.kodicia.billing.postgres;

import com.kodicia.billing.outbox.OutboxWorkerTest;

/** Outbox worker tests (including the SKIP LOCKED ones), unchanged, on real PostgreSQL. */
@PostgresTest
class PgOutboxWorkerTest extends OutboxWorkerTest {
}
