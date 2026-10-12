package com.kodicia.billing.postgres;

import com.kodicia.billing.ops.RefundWebhookDeliveriesV32MigrationTest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** V32 on real PostgreSQL, in a separate database of the shared container (dropped and recreated first). */
@org.junit.jupiter.api.Tag("postgres")
class PgRefundWebhookDeliveriesV32MigrationTest extends RefundWebhookDeliveriesV32MigrationTest {

	@Override
	protected String freshDatabaseUrl() throws Exception {
		PostgreSQLContainer c = PostgresSupport.container();
		String adminUrl = c.getJdbcUrl();
		try (Connection admin = DriverManager.getConnection(adminUrl, c.getUsername(), c.getPassword());
				Statement st = admin.createStatement()) {
			st.execute("drop database if exists v32_refund_log_migration with (force)");
			st.execute("create database v32_refund_log_migration");
		}
		return adminUrl.replace("/" + c.getDatabaseName(), "/v32_refund_log_migration");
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
