package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.TransactionRepositoryTest;

/** Transaction persistence (including the JSON metadata column), unchanged, on real PostgreSQL. */
@PostgresTest
class PgTransactionRepositoryTest extends TransactionRepositoryTest {
}
