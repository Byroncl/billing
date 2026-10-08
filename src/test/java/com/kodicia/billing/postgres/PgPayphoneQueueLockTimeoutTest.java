package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneQueueLockTimeoutTest;

/** Lock order and the bounded wait (503) on the gateway rate state row, on real PostgreSQL. */
@PostgresTest
class PgPayphoneQueueLockTimeoutTest extends PayphoneQueueLockTimeoutTest {
}
