package com.kodicia.billing.roles;

/** V26 invariants on an in-memory H2 database (PostgreSQL mode, as in the application tests) that only each run uses. */
class RolesSchemaV26H2Test extends RolesSchemaV26Test {

	private static int counter;

	@Override
	protected synchronized String freshDatabaseUrl() {
		return "jdbc:h2:mem:v26schema" + (counter++) + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;"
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
