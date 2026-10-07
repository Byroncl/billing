package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V18 (finer transaction statuses and the append-only history) applied to a database that already holds V17 rows: a
 * throwaway database is migrated to V17, filled with transactions of every old status, and only then migrated to V18. No
 * Spring context: the schema is owned by Flyway here, in a database nothing else uses. Subclasses choose the database
 * (H2, PostgreSQL).
 */
public abstract class StatusesAndEventsV18MigrationTest {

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
	void movesPendingWithALinkToAwaitingPaymentKeepsTheOtherStatusesAndAllowsTheNewOnes() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) throws Exception {
		flyway(ds, "17").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(jdbc.queryForObject("select count(*) from information_schema.tables "
				+ "where table_name = 'transaction_events'", Integer.class)).isZero();

		long tenant = insert(jdbc, "insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "values (?, 'T', ?, ?, now(), now())", UUID.randomUUID(), "t-" + UUID.randomUUID(),
				UUID.randomUUID() + "@t.com");
		long gateway = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		long tenantGateway = insert(jdbc, "insert into tenant_gateways (public_id, tenant_id, gateway_id, "
				+ "credentials_encrypted, created_at, updated_at) values (?, ?, ?, 'x', now(), now())",
				UUID.randomUUID(), tenant, gateway);

		Map<String, Long> ids = new LinkedHashMap<>();
		ids.put("pendingWithUrl", transaction(jdbc, tenant, tenantGateway, "PENDING", "https://pay.example/link"));
		ids.put("pendingWithoutUrl", transaction(jdbc, tenant, tenantGateway, "PENDING", null));
		ids.put("approved", transaction(jdbc, tenant, tenantGateway, "APPROVED", "https://pay.example/old"));
		ids.put("declined", transaction(jdbc, tenant, tenantGateway, "DECLINED", null));
		ids.put("failed", transaction(jdbc, tenant, tenantGateway, "FAILED", null));
		// The old constraint is still in force before V18: the new names are not allowed yet.
		assertThatThrownBy(() -> transaction(jdbc, tenant, tenantGateway, "AWAITING_PAYMENT", null))
				.isInstanceOf(DataIntegrityViolationException.class);

		flyway(ds, "18").migrate();

		assertThat(statusOf(jdbc, ids.get("pendingWithUrl"))).isEqualTo("AWAITING_PAYMENT");
		assertThat(statusOf(jdbc, ids.get("pendingWithoutUrl"))).isEqualTo("PENDING");
		assertThat(statusOf(jdbc, ids.get("approved"))).as("a settled row with a URL keeps its name").isEqualTo("APPROVED");
		assertThat(statusOf(jdbc, ids.get("declined"))).isEqualTo("DECLINED");
		assertThat(statusOf(jdbc, ids.get("failed"))).isEqualTo("FAILED");
		assertThat(jdbc.queryForObject("select count(*) from transactions", Integer.class)).isEqualTo(5);
		assertThat(jdbc.queryForObject("select count(*) from transaction_events", Integer.class))
				.as("no backfill of events").isZero();

		// Every status of the new model is accepted; anything else is still refused.
		for (String status : List.of("PENDING", "QUEUED", "AWAITING_PAYMENT", "APPROVED", "DECLINED", "CANCELED",
				"EXPIRED", "FAILED")) {
			transaction(jdbc, tenant, tenantGateway, status, null);
		}
		assertThatThrownBy(() -> transaction(jdbc, tenant, tenantGateway, "BOGUS", null))
				.isInstanceOf(DataIntegrityViolationException.class);

		verifyEventsTable(ds, jdbc, ids.get("pendingWithUrl"));
	}

	private void verifyEventsTable(SingleConnectionDataSource ds, JdbcTemplate jdbc, long transactionId)
			throws Exception {
		assertThat(jdbc.queryForList("select column_name from information_schema.columns "
				+ "where table_name = 'transaction_events' order by ordinal_position", String.class))
				.containsExactly("id", "transaction_id", "from_status", "to_status", "event_type", "reason_code",
						"source", "provider_status", "occurred_at");

		long id = insert(jdbc, "insert into transaction_events (transaction_id, from_status, to_status, event_type, "
				+ "reason_code, source, provider_status, occurred_at) values (?, 'PENDING', 'AWAITING_PAYMENT', "
				+ "'LINK_CREATED', null, 'WIDGET', null, ?)", transactionId, Timestamp.from(Instant.now()));
		assertThat(id).isPositive();
		// A creation event has no previous status.
		jdbc.update("insert into transaction_events (transaction_id, from_status, to_status, event_type, source, "
				+ "occurred_at) values (?, null, 'PENDING', 'CREATED', 'WIDGET', ?)", transactionId,
				Timestamp.from(Instant.now()));
		// Mandatory columns and the foreign key.
		assertThatThrownBy(() -> jdbc.update("insert into transaction_events (transaction_id, to_status, event_type, "
				+ "source, occurred_at) values (?, null, 'CREATED', 'WIDGET', ?)", transactionId,
				Timestamp.from(Instant.now()))).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into transaction_events (transaction_id, to_status, event_type, "
				+ "source, occurred_at) values (987654321, 'PENDING', 'CREATED', 'WIDGET', ?)",
				Timestamp.from(Instant.now()))).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into transaction_events (transaction_id, to_status, event_type, "
				+ "source, occurred_at) values (?, 'PENDING', 'CREATED', 'WIDGET', null)", transactionId))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into transaction_events (transaction_id, to_status, event_type, "
				+ "source, occurred_at) values (?, 'PENDING', 'CREATED', null, ?)", transactionId,
				Timestamp.from(Instant.now()))).isInstanceOf(DataIntegrityViolationException.class);

		// The timeline index covers (transaction_id, occurred_at).
		List<String> indexColumns = new ArrayList<>();
		try (Connection c = ds.getConnection();
				ResultSet rs = c.getMetaData().getIndexInfo(null, null, "transaction_events", false, false)) {
			while (rs.next()) {
				if ("idx_transaction_events_tx_occurred".equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
					indexColumns.add(rs.getString("COLUMN_NAME").toLowerCase());
				}
			}
		}
		assertThat(indexColumns).containsExactly("transaction_id", "occurred_at");

		// Events are children of their transaction: deleting the transaction (never done by the API) removes them.
		jdbc.update("delete from transactions where id = ?", transactionId);
		assertThat(jdbc.queryForObject("select count(*) from transaction_events where transaction_id = ?",
				Integer.class, transactionId)).isZero();
	}

	private String statusOf(JdbcTemplate jdbc, long id) {
		return jdbc.queryForObject("select status from transactions where id = ?", String.class, id);
	}

	private long transaction(JdbcTemplate jdbc, long tenant, long tenantGateway, String status, String paymentUrl) {
		long session = insert(jdbc, "insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, "
				+ "external_id, amount, token_hash, status, expires_at, created_at, updated_at) "
				+ "values (?, ?, ?, 'o', 5.00, ?, 'COMPLETED', now(), now(), now())", UUID.randomUUID(), tenant,
				tenantGateway, UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
		return insert(jdbc, "insert into transactions (public_id, tenant_id, tenant_gateway_id, checkout_session_id, "
				+ "external_id, amount, status, payment_url, created_at, updated_at) "
				+ "values (?, ?, ?, ?, 'o', ?, ?, ?, now(), now())", UUID.randomUUID(), tenant, tenantGateway, session,
				new BigDecimal("5.00"), status, paymentUrl);
	}
}
