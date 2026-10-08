package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneNotificationTest;

/** The Payphone notification endpoint (answers, hint-only effect, spoof flood, personal data scan), unchanged, on real PostgreSQL. */
@PostgresTest
class PgPayphoneNotificationTest extends PayphoneNotificationTest {
}
