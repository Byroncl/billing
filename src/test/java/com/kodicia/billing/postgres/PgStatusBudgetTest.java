package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.StatusBudgetTest;

/** The status-query budget (token bucket, deferral, on-demand skip, deadlines, 60 pending transactions), unchanged, on real PostgreSQL. */
@PostgresTest
class PgStatusBudgetTest extends StatusBudgetTest {
}
