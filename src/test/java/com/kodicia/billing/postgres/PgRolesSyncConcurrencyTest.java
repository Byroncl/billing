package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.RolesSyncConcurrencyTest;

/** Concurrent catalog syncs from real threads on real PostgreSQL (unique constraints decide the races). */
@PostgresTest
class PgRolesSyncConcurrencyTest extends RolesSyncConcurrencyTest {
}
