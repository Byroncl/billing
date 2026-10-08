package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PayphoneQueueCommittedFlowTest;

/** Slot allocation with real commits and real parallelism (two and sixteen threads on two gateways) on PostgreSQL. */
@PostgresTest
class PgPayphoneQueueCommittedFlowTest extends PayphoneQueueCommittedFlowTest {
}
