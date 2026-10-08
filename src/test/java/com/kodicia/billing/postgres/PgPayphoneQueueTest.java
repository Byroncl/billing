package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneQueueTest;

/** The link creation queue (slots, QUEUED, job, backpressure, result phase and queue), unchanged, on real PostgreSQL. */
@PostgresTest
class PgPayphoneQueueTest extends PayphoneQueueTest {
}
