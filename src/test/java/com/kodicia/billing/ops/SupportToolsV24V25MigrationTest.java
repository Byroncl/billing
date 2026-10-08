package com.kodicia.billing.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V24 (the webhook delivery log) and V25 (the outbox public id and the staff audit trail) applied to a database that already
 * holds V22 data: a throwaway database is migrated to V22, filled, and only then migrated to V25 (V23 belongs to another
 * line of work and does not exist here). No Spring context. Subclasses choose the database (H2, PostgreSQL).
 */
public abstract class SupportToolsV24V25MigrationTest {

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
	void addsTheDeliveryLogThePublicIdWithBackfillAndTheAuditTrail() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) throws Exception {
		flyway(ds, "22").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(columns(jdbc, "webhook_deliveries")).isEmpty();
		assertThat(columns(jdbc, "admin_audit_log")).isEmpty();
		assertThat(columns(jdbc, "outbox_jobs")).doesNotContain("public_id");

		long tenant = insert(jdbc, "insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "values (?, 'T', ?, ?, now(), now())", UUID.randomUUID(), "t-" + UUID.randomUUID(),
				UUID.randomUUID() + "@t.com");
		long gateway = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		long tenantGateway = insert(jdbc, "insert into tenant_gateways (public_id, tenant_id, gateway_id, "
				+ "credentials_encrypted, created_at, updated_at) values (?, ?, ?, 'x', now(), now())",
				UUID.randomUUID(), tenant, gateway);
		long session = insert(jdbc, "insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, external_id, "
				+ "amount, token_hash, status, expires_at, created_at, updated_at) values (?, ?, ?, 'o', 5.00, ?, 'OPEN', "
				+ "now(), now(), now())", UUID.randomUUID(), tenant, tenantGateway, "h-" + UUID.randomUUID());
		long transaction = insert(jdbc, "insert into transactions (public_id, tenant_id, tenant_gateway_id, "
				+ "checkout_session_id, external_id, amount, status, created_at, updated_at) values (?, ?, ?, ?, 'o', 5.00, "
				+ "'APPROVED', now(), now())", UUID.randomUUID(), tenant, tenantGateway, session);
		String job = "insert into outbox_jobs (type, aggregate_id, status, attempts, max_attempts, next_attempt_at, "
				+ "created_at, updated_at) values (?, ?, 'PENDING', 0, 8, now(), now(), now())";
		jdbc.update(job, "WEBHOOK", transaction);
		jdbc.update(job, "CHARGE", transaction);
		jdbc.update(job, "VERIFY", transaction);
		long staff = insert(jdbc, "insert into platform_users (public_id, email, password_hash, first_name, last_name, "
				+ "created_at, updated_at) values (?, 'a@b.c', 'x', 'A', 'B', now(), now())", UUID.randomUUID());

		flyway(ds, "25").migrate();

		// V25: every existing job got its own public id; the column is mandatory and unique.
		assertThat(columns(jdbc, "outbox_jobs")).contains("public_id");
		List<UUID> publicIds = jdbc.queryForList("select public_id from outbox_jobs", UUID.class);
		assertThat(publicIds).hasSize(3).doesNotContainNull().doesNotHaveDuplicates();
		assertThat(jdbc.queryForObject("select count(*) from outbox_jobs", Integer.class)).isEqualTo(3);
		assertThat(jdbc.queryForObject("select is_nullable from information_schema.columns where table_name = 'outbox_jobs' "
				+ "and column_name = 'public_id'", String.class)).isEqualToIgnoringCase("NO");
		// A raw insert that does not know the column still gets a distinct id (safety net for any other insert path).
		jdbc.update(job, "WEBHOOK", 987L);
		jdbc.update(job, "CHARGE", 987L);
		assertThat(new HashSet<>(jdbc.queryForList("select public_id from outbox_jobs", UUID.class))).hasSize(5);
		UUID taken = publicIds.get(0);
		assertThatThrownBy(() -> jdbc.update("update outbox_jobs set public_id = ? where public_id <> ?", taken, taken))
				.isInstanceOf(DataIntegrityViolationException.class);

		// V24: the delivery log has exactly the allowed columns and nothing that could hold a URL, header, body or secret.
		assertThat(columns(jdbc, "webhook_deliveries")).containsExactlyInAnyOrder("id", "transaction_id", "event_id",
				"event_type", "attempt_no", "outcome", "http_status", "duration_ms", "occurred_at");
		String delivery = "insert into webhook_deliveries (transaction_id, event_id, event_type, attempt_no, outcome, "
				+ "http_status, duration_ms, occurred_at) values (?, ?, ?, ?, ?, ?, 12, now())";
		UUID event = UUID.randomUUID();
		jdbc.update(delivery, transaction, event, "transaction.approved", 1, "HTTP_ERROR", 503);
		jdbc.update(delivery, transaction, event, "transaction.approved", 2, "OK", 200);
		jdbc.update(delivery, transaction, UUID.randomUUID(), "transaction.failed", 1, "TIMEOUT", null);
		for (String outcome : List.of("OK", "HTTP_ERROR", "TIMEOUT", "CONNECTION_ERROR", "BLOCKED_ADDRESS",
				"SKIPPED_NO_URL", "SKIPPED_NO_SECRET", "SECRET_UNAVAILABLE")) {
			jdbc.update(delivery, transaction, UUID.randomUUID(), "transaction.declined", 1, outcome, null);
		}
		assertThatThrownBy(() -> jdbc.update(delivery, transaction, UUID.randomUUID(), "transaction.approved", 1, "BOGUS",
				null)).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(delivery, transaction, UUID.randomUUID(), "transaction.pending", 1, "OK", 200))
				.as("only final events").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(delivery, transaction, event, "transaction.approved", 2, "OK", 200))
				.as("one row per (event, attempt)").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(delivery, 424242L, UUID.randomUUID(), "transaction.approved", 1, "OK", 200))
				.as("a delivery belongs to a transaction").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(delivery, transaction, UUID.randomUUID(), "transaction.approved", 0, "OK", 200))
				.as("attempts start at 1").isInstanceOf(DataIntegrityViolationException.class);
		// The log goes with its transaction (a transaction is never deleted in production; the cascade keeps cleanups simple).
		jdbc.update("delete from webhook_deliveries");
		jdbc.update(delivery, transaction, UUID.randomUUID(), "transaction.approved", 1, "OK", 200);
		jdbc.update("delete from outbox_jobs");
		jdbc.update("delete from transactions where id = ?", transaction);
		assertThat(jdbc.queryForObject("select count(*) from webhook_deliveries", Integer.class)).isZero();

		// V25: the audit trail has exactly the allowed columns: no free text, no payload, no address.
		assertThat(columns(jdbc, "admin_audit_log")).containsExactlyInAnyOrder("id", "platform_user_id", "action",
				"target_type", "target_public_id", "result_code", "occurred_at");
		String audit = "insert into admin_audit_log (platform_user_id, action, target_type, target_public_id, result_code, "
				+ "occurred_at) values (?, ?, ?, ?, ?, now())";
		for (String action : List.of("OUTBOX_RETRY", "OUTBOX_CANCEL", "WEBHOOK_REDELIVER")) {
			jdbc.update(audit, staff, action, "OUTBOX_JOB", UUID.randomUUID(), "OK");
		}
		Set<String> results = Set.of("OK", "STATE_NOT_ALLOWED", "TRANSACTION_FINAL", "TRANSACTION_NOT_FINAL", "JOB_IN_FLIGHT",
				"RATE_LIMITED");
		for (String result : results) {
			jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), result);
		}
		assertThatThrownBy(() -> jdbc.update(audit, staff, "DROP_TABLE", "OUTBOX_JOB", UUID.randomUUID(), "OK"))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(audit, staff, "OUTBOX_RETRY", "OUTBOX_JOB", UUID.randomUUID(), "free text"))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(audit, 777777L, "OUTBOX_RETRY", "OUTBOX_JOB", UUID.randomUUID(), "OK"))
				.as("an action has an actor").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("delete from platform_users where id = ?", staff))
				.as("the actor of an audit row cannot be removed").isInstanceOf(DataIntegrityViolationException.class);
		assertThat(jdbc.queryForObject("select count(*) from admin_audit_log", Integer.class)).isEqualTo(3 + results.size());
		assertThat(jdbc.queryForObject("select max(occurred_at) from admin_audit_log", Timestamp.class).toInstant())
				.isBefore(Instant.now().plusSeconds(60));
	}

	private List<String> columns(JdbcTemplate jdbc, String table) {
		return jdbc.queryForList("select column_name from information_schema.columns where table_name = ?", String.class,
				table).stream().map(String::toLowerCase).toList();
	}
}
