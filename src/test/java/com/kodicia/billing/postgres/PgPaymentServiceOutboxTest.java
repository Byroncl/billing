package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.PaymentServiceOutboxTest;

/** Pay opens the outbox job in the same transaction, unchanged, on real PostgreSQL. */
@PostgresTest
class PgPaymentServiceOutboxTest extends PaymentServiceOutboxTest {
}
