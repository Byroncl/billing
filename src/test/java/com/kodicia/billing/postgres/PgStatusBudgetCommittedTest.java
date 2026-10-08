package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.StatusBudgetCommittedTest;

/** Token taking with real commits and real parallelism (16 threads on one gateway) on PostgreSQL: the bucket is never exceeded. */
@PostgresTest
class PgStatusBudgetCommittedTest extends StatusBudgetCommittedTest {
}
