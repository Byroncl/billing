package com.kodicia.billing.ops;

/** V33 on an in-memory H2 database (PostgreSQL mode, as in the application tests) that only each run uses. */
class AdminAuditResultV33H2Test extends AdminAuditResultV33MigrationTest {

	private static int counter;

	@Override
	protected synchronized String freshDatabaseUrl() {
		return "jdbc:h2:mem:v33audit" + (counter++) + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;"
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
