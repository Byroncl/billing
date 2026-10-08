package com.kodicia.billing.postgres;

import com.kodicia.billing.ratelimit.LoginLockoutHttpTest;

/** The lockout over the whole stack on real PostgreSQL: the same assertions as on H2. */
@PostgresTest
class PgLoginLockoutHttpTest extends LoginLockoutHttpTest {
}
