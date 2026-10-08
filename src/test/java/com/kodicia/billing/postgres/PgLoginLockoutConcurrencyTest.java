package com.kodicia.billing.postgres;

import com.kodicia.billing.ratelimit.LoginLockoutConcurrencyTest;

/** Race-safe lazy creation, one lock under 16 racing threads and the bounded row wait, with real threads on PostgreSQL. */
@PostgresTest
class PgLoginLockoutConcurrencyTest extends LoginLockoutConcurrencyTest {
}
