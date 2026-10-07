package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.IdempotencyKeyConcurrencyTest;

/** T19 one-key-many-threads tests, unchanged, on real PostgreSQL. */
@PostgresTest
class PgIdempotencyKeyConcurrencyTest extends IdempotencyKeyConcurrencyTest {
}
