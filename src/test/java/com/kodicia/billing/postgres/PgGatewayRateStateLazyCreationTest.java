package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.GatewayRateStateLazyCreationTest;

/** The race-safe lazy creation of the gateway rate state row with real threads on real PostgreSQL. */
@PostgresTest
class PgGatewayRateStateLazyCreationTest extends GatewayRateStateLazyCreationTest {
}
