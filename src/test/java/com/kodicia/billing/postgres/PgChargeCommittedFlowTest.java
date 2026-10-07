package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.ChargeCommittedFlowTest;

/** Charge job flow over committed transactions, unchanged, on real PostgreSQL. */
@PostgresTest
class PgChargeCommittedFlowTest extends ChargeCommittedFlowTest {
}
