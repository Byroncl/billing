package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.CryptoRotationJobTest;

/**
 * The re-encryption job with real commits and real threads (two instances, the single active run, row locks), unchanged,
 * on real PostgreSQL.
 */
@PostgresTest
class PgCryptoRotationJobTest extends CryptoRotationJobTest {
}
