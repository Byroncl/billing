package com.kodicia.billing.postgres;

import com.kodicia.billing.transactions.GatewayNotificationKeyV21MigrationTest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * V21 on real PostgreSQL, in a separate database of the shared container (dropped and recreated first), so no other
 * test sees it. A plain JUnit test: the {@code postgres} tag keeps it out of the default run; it needs no Spring context.
 */
@org.junit.jupiter.api.Tag("postgres")
class PgGatewayNotificationKeyV21MigrationTest extends GatewayNotificationKeyV21MigrationTest {

	@Override
	protected String freshDatabaseUrl() throws Exception {
		PostgreSQLContainer c = PostgresSupport.container();
		String adminUrl = c.getJdbcUrl();
		try (Connection admin = DriverManager.getConnection(adminUrl, c.getUsername(), c.getPassword());
				Statement st = admin.createStatement()) {
			st.execute("drop database if exists v21_migration with (force)");
			st.execute("create database v21_migration");
		}
		return adminUrl.replace("/" + c.getDatabaseName(), "/v21_migration");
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
