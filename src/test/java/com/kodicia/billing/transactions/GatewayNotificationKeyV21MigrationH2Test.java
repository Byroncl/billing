package com.kodicia.billing.transactions;

/** V21 on an in-memory H2 database (PostgreSQL mode, as in the application tests) that only this test uses. */
class GatewayNotificationKeyV21MigrationH2Test extends GatewayNotificationKeyV21MigrationTest {

	@Override
	protected String freshDatabaseUrl() {
		return "jdbc:h2:mem:v21migration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;"
				+ "DB_CLOSE_DELAY=-1";
	}

	@Override
	protected String user() {
		return "sa";
	}

	@Override
	protected String password() {
		return "";
	}
}
