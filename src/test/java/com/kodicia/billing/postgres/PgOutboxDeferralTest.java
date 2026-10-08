package com.kodicia.billing.postgres;

import com.kodicia.billing.outbox.OutboxDeferralTest;

/** Outbox deferral (a retry that is not a failed attempt), unchanged, on real PostgreSQL. */
@PostgresTest
class PgOutboxDeferralTest extends OutboxDeferralTest {
}
