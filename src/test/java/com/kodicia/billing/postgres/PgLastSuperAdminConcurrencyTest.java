package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.LastSuperAdminConcurrencyTest;

/** Simultaneous demotions, deactivations and blocks of the last two SUPER_ADMIN users from real threads on real PostgreSQL. */
@PostgresTest
class PgLastSuperAdminConcurrencyTest extends LastSuperAdminConcurrencyTest {
}
