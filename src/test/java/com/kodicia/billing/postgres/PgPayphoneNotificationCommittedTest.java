package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneNotificationCommittedTest;

/** Concurrent notifications over real commits and real threads, on real PostgreSQL. */
@PostgresTest
class PgPayphoneNotificationCommittedTest extends PayphoneNotificationCommittedTest {
}
