package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.TransactionHistoryCommittedFlowTest;

/** Atomicity of status and event over real commits and rollbacks, unchanged, on real PostgreSQL. */
@PostgresTest
class PgTransactionHistoryCommittedFlowTest extends TransactionHistoryCommittedFlowTest {
}
