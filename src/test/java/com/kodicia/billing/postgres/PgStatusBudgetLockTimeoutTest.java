package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.StatusBudgetLockTimeoutTest;

/** The bounded wait on the gateway rate state row for status queries (deferred VERIFY, skipped on-demand), on real PostgreSQL. */
@PostgresTest
class PgStatusBudgetLockTimeoutTest extends StatusBudgetLockTimeoutTest {
}
