package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneCommittedFlowTest;

/** Payphone link flow over committed transactions (after-commit initiation, throttle), on real PostgreSQL. */
@PostgresTest
class PgPayphoneCommittedFlowTest extends PayphoneCommittedFlowTest {
}
