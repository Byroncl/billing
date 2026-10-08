package com.kodicia.billing.postgres;

import com.kodicia.billing.roles.RolesSchemaV26Test;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V26 invariants on real PostgreSQL, in a separate database of the shared container (dropped and recreated first per
 * test). A plain JUnit test: the {@code postgres} tag keeps it out of the default run; it needs no Spring context.
 */
@org.junit.jupiter.api.Tag("postgres")
class PgRolesSchemaV26Test extends RolesSchemaV26Test {

	private static int counter;

	@Override
	protected synchronized String freshDatabaseUrl() throws Exception {
		PostgreSQLContainer c = PostgresSupport.container();
		String adminUrl = c.getJdbcUrl();
		String name = "v26_schema_" + (counter++);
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
