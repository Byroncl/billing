package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.RolesBackfillV27Test;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V26 and V27 on real PostgreSQL, one separate database per scenario in the shared container (dropped and recreated
 * first). A plain JUnit test: the {@code postgres} tag keeps it out of the default run; it needs no Spring context.
 */
@org.junit.jupiter.api.Tag("postgres")
class PgRolesBackfillV27Test extends RolesBackfillV27Test {

	@Override
	protected String freshDatabaseUrl(String scenario) throws Exception {
		PostgreSQLContainer c = PostgresSupport.container();
		String adminUrl = c.getJdbcUrl();
		String name = "v27_backfill_" + scenario;
		try (Connection admin = DriverManager.getConnection(adminUrl, c.getUsername(), c.getPassword());
				Statement st = admin.createStatement()) {
			st.execute("drop database if exists " + name + " with (force)");
			st.execute("create database " + name);
		}
		return adminUrl.replace("/" + c.getDatabaseName(), "/" + name);
	}

	@Override
	protected String user() {
		return PostgresSupport.container().getUsername();
	}

	@Override
	protected String password() {
		return PostgresSupport.container().getPassword();
	}
}
