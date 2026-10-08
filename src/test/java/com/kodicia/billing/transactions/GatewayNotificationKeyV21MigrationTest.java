package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V21 (the notification key of a tenant gateway) applied to a database that already holds V20 rows: a throwaway database is
 * migrated to V20, filled, and only then migrated to V21. No Spring context. Subclasses choose the database (H2, PostgreSQL).
 */
public abstract class GatewayNotificationKeyV21MigrationTest {

	/** URL of a brand new, empty database that only this test uses. */
	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	private long insert(JdbcTemplate jdbc, String sql, Object... args) {
		jdbc.update(sql, args);
		return jdbc.queryForObject("select max(id) from " + sql.split(" ")[2], Long.class);
	}

	@Test
	void addsTheNullableUniqueKeyWithoutTouchingExistingRows() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) throws Exception {
		flyway(ds, "20").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(columns(jdbc)).doesNotContain("notification_key");

		long tenant = insert(jdbc, "insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "values (?, 'T', ?, ?, now(), now())", UUID.randomUUID(), "t-" + UUID.randomUUID(),
				UUID.randomUUID() + "@t.com");
		long gateway1 = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		long gateway2 = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		long gateway3 = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		String insertTenantGateway = "insert into tenant_gateways (public_id, tenant_id, gateway_id, credentials_encrypted, "
				+ "created_at, updated_at) values (?, ?, ?, 'x', now(), now())";
		long first = insert(jdbc, insertTenantGateway, UUID.randomUUID(), tenant, gateway1);
		long second = insert(jdbc, insertTenantGateway, UUID.randomUUID(), tenant, gateway2);

		flyway(ds, "21").migrate();

		// The column: nullable, empty for every row that existed before, and wide enough for a 256-bit key (43 characters).
		assertThat(columns(jdbc)).contains("notification_key");
		assertThat(jdbc.queryForObject("select notification_key from tenant_gateways where id = ?", String.class, first)).isNull();
		assertThat(jdbc.queryForObject("select is_enabled from tenant_gateways where id = ?", Boolean.class, first)).isTrue();
		assertThat(jdbc.queryForObject("select count(*) from tenant_gateways", Integer.class)).isEqualTo(2);

		// Many rows may have no key (UNIQUE tolerates NULLs on both databases).
		long third = insert(jdbc, insertTenantGateway, UUID.randomUUID(), tenant, gateway3);
		assertThat(jdbc.queryForObject("select count(*) from tenant_gateways where notification_key is null", Integer.class))
				.isEqualTo(3);

		// A key identifies exactly one tenant gateway.
		String key = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ";
		jdbc.update("update tenant_gateways set notification_key = ? where id = ?", key, first);
		assertThatThrownBy(() -> jdbc.update("update tenant_gateways set notification_key = ? where id = ?", key, second))
				.isInstanceOf(DataIntegrityViolationException.class);
		jdbc.update("update tenant_gateways set notification_key = ? where id = ?", key + "x", second);
		assertThat(jdbc.queryForObject("select id from tenant_gateways where notification_key = ?", Long.class, key))
				.isEqualTo(first);

		// Rotating hands the old value to nobody else, and a rotated value can be reused only after it is gone.
		jdbc.update("update tenant_gateways set notification_key = ? where id = ?", "z".repeat(43), first);
		jdbc.update("update tenant_gateways set notification_key = ? where id = ?", key, third);
		assertThat(jdbc.queryForObject("select id from tenant_gateways where notification_key = ?", Long.class, key))
				.isEqualTo(third);

		// 64 characters fit, 65 do not.
		jdbc.update("update tenant_gateways set notification_key = ? where id = ?", "k".repeat(64), second);
		assertThatThrownBy(() -> jdbc.update("update tenant_gateways set notification_key = ? where id = ?", "k".repeat(65),
				second)).isInstanceOf(DataIntegrityViolationException.class);

		// The lookup by key is served by a unique index on exactly that column.
		List<String> uniqueIndexColumns = new ArrayList<>();
		try (Connection c = ds.getConnection();
				ResultSet rs = c.getMetaData().getIndexInfo(null, null, "tenant_gateways", true, false)) {
			while (rs.next()) {
				String column = rs.getString("COLUMN_NAME");
				if (column != null && column.equalsIgnoreCase("notification_key")) {
					uniqueIndexColumns.add(column.toLowerCase());
					assertThat(rs.getBoolean("NON_UNIQUE")).isFalse();
				}
			}
		}
		assertThat(uniqueIndexColumns).containsExactly("notification_key");
	}

	private List<String> columns(JdbcTemplate jdbc) {
		return jdbc.queryForList("select column_name from information_schema.columns where table_name = 'tenant_gateways'",
				String.class).stream().map(String::toLowerCase).toList();
	}
}
