package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.TransactionHistoryTest;

/** Status history written by every path (type, reason, source), unchanged, on real PostgreSQL. */
@PostgresTest
class PgTransactionHistoryTest extends TransactionHistoryTest {
}
