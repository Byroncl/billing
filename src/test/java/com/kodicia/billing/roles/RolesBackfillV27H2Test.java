package com.kodicia.billing.roles;

/** V26 and V27 on in-memory H2 databases (PostgreSQL mode, as in the application tests) that only this test uses. */
class RolesBackfillV27H2Test extends RolesBackfillV27Test {

	@Override
	protected String freshDatabaseUrl(String scenario) {
		return "jdbc:h2:mem:v27backfill_" + scenario + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;"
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
