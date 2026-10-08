package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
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
 * V20 (the gateway rate state and the queue slot of a transaction) applied to a database that already holds V19 rows: a
 * throwaway database is migrated to V19, filled, and only then migrated to V20. No Spring context. Subclasses choose the
 * database (H2, PostgreSQL).
 */
public abstract class GatewayRateStateV20MigrationTest {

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
	void addsTheRateStateTableAndTheQueueSlotWithoutTouchingExistingRows() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) throws Exception {
		flyway(ds, "19").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(jdbc.queryForObject("select count(*) from information_schema.tables "
				+ "where table_name = 'gateway_rate_state'", Integer.class)).isZero();

		long tenant = insert(jdbc, "insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "values (?, 'T', ?, ?, now(), now())", UUID.randomUUID(), "t-" + UUID.randomUUID(),
				UUID.randomUUID() + "@t.com");
		long gateway = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		long tenantGateway = insert(jdbc, "insert into tenant_gateways (public_id, tenant_id, gateway_id, "
				+ "credentials_encrypted, created_at, updated_at) values (?, ?, ?, 'x', now(), now())",
				UUID.randomUUID(), tenant, gateway);
		long oldTransaction = transaction(jdbc, tenant, tenantGateway, "AWAITING_PAYMENT");

		flyway(ds, "20").migrate();

		// The new column is nullable and empty for rows that existed before.
		assertThat(jdbc.queryForObject("select link_slot_at from transactions where id = ?", Timestamp.class,
				oldTransaction)).isNull();
		assertThat(jdbc.queryForObject("select status from transactions where id = ?", String.class, oldTransaction))
				.isEqualTo("AWAITING_PAYMENT");
		long queued = transaction(jdbc, tenant, tenantGateway, "QUEUED");
		jdbc.update("update transactions set link_slot_at = ? where id = ?", Timestamp.from(Instant.now()), queued);

		// The table: one row per tenant gateway, every column the budgets need.
		assertThat(jdbc.queryForList("select column_name from information_schema.columns "
				+ "where table_name = 'gateway_rate_state' order by ordinal_position", String.class))
				.containsExactly("tenant_gateway_id", "next_link_slot", "status_tokens", "status_refilled_at",
						"version");
		jdbc.update("insert into gateway_rate_state (tenant_gateway_id, version) values (?, 0)", tenantGateway);
		assertThat(jdbc.queryForObject("select next_link_slot from gateway_rate_state where tenant_gateway_id = ?",
				Timestamp.class, tenantGateway)).isNull();
		assertThat(jdbc.queryForObject("select status_tokens from gateway_rate_state where tenant_gateway_id = ?",
				BigDecimal.class, tenantGateway)).isNull();

		// One row per tenant gateway (primary key) and it must point at a real tenant gateway.
		assertThatThrownBy(() -> jdbc.update("insert into gateway_rate_state (tenant_gateway_id, version) values (?, 0)",
				tenantGateway)).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into gateway_rate_state (tenant_gateway_id, version) "
				+ "values (987654321, 0)")).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into gateway_rate_state (tenant_gateway_id) values (null)"))
				.isInstanceOf(DataIntegrityViolationException.class);

		// The lazy creation statement is idempotent on this database: a second one inserts nothing and does not fail.
		int created = jdbc.update("insert into gateway_rate_state (tenant_gateway_id, version) values (?, 0) "
				+ "on conflict do nothing", tenantGateway);
		assertThat(created).isZero();
		assertThat(jdbc.queryForObject("select count(*) from gateway_rate_state", Integer.class)).isEqualTo(1);

		// The columns hold what the queue stores: a slot, a fractional token count and the last refill instant.
		jdbc.update("update gateway_rate_state set next_link_slot = ?, status_tokens = ?, status_refilled_at = ?, "
				+ "version = version + 1 where tenant_gateway_id = ?", Timestamp.from(Instant.parse("2026-10-07T10:00:00Z")),
				new BigDecimal("2.5000"), Timestamp.from(Instant.parse("2026-10-07T10:00:01Z")), tenantGateway);
		assertThat(jdbc.queryForObject("select status_tokens from gateway_rate_state where tenant_gateway_id = ?",
				BigDecimal.class, tenantGateway)).isEqualByComparingTo("2.5");

		// The queue position index covers (tenant_gateway_id, status, link_slot_at, id).
		List<String> indexColumns = new ArrayList<>();
		try (Connection c = ds.getConnection();
				ResultSet rs = c.getMetaData().getIndexInfo(null, null, "transactions", false, false)) {
			while (rs.next()) {
				if ("idx_transactions_queue_position".equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
					indexColumns.add(rs.getString("COLUMN_NAME").toLowerCase());
				}
			}
		}
		assertThat(indexColumns).containsExactly("tenant_gateway_id", "status", "link_slot_at", "id");

		// The state belongs to its tenant gateway: deleting the gateway row (never done by the API) removes it.
		jdbc.update("delete from transactions where tenant_gateway_id = ?", tenantGateway);
		jdbc.update("delete from checkout_sessions where tenant_gateway_id = ?", tenantGateway);
		jdbc.update("delete from tenant_gateways where id = ?", tenantGateway);
		assertThat(jdbc.queryForObject("select count(*) from gateway_rate_state", Integer.class)).isZero();
	}

	private long transaction(JdbcTemplate jdbc, long tenant, long tenantGateway, String status) {
		long session = insert(jdbc, "insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, "
				+ "external_id, amount, token_hash, status, expires_at, created_at, updated_at) "
				+ "values (?, ?, ?, 'o', 5.00, ?, 'COMPLETED', now(), now(), now())", UUID.randomUUID(), tenant,
				tenantGateway, UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
		return insert(jdbc, "insert into transactions (public_id, tenant_id, tenant_gateway_id, checkout_session_id, "
				+ "external_id, amount, status, created_at, updated_at) "
				+ "values (?, ?, ?, ?, 'o', ?, ?, now(), now())", UUID.randomUUID(), tenant, tenantGateway, session,
				new BigDecimal("5.00"), status);
	}
}
