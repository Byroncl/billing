package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneRateLimitTest;

/** The handling of Payphone's HTTP 429 (creation backoff, synchronous queueing, status deferral), unchanged, on real PostgreSQL. */
@PostgresTest
class PgPayphoneRateLimitTest extends PayphoneRateLimitTest {
}
