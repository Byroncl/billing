package com.kodicia.billing.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V17 (idempotency scoped per API key) applied to a database that already holds V13 rows: a throwaway database is
 * migrated to V16, filled with idempotency rows, and only then migrated to the latest version. No Spring context: the
 * schema is owned by Flyway here, in a database nothing else uses. Subclasses choose the database (H2, PostgreSQL).
 */
public abstract class IdempotencyV17MigrationTest {

	/** URL of a brand new, empty database that only this test uses. */
	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	/** One shared connection (close suppressed): H2 check constraints stay bound to the session that created them. */
	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	private long insert(JdbcTemplate jdbc, String sql, Object... args) {
		jdbc.update(sql, args);
		return jdbc.queryForObject("select max(id) from " + sql.split(" ")[2], Long.class);
	}

	@Test
	void backfillsTheCreatingKeyDeletesRowsWithoutOneAndSwitchesTheUniqueScope() throws Exception {
		String url = freshDatabaseUrl();
		SingleConnectionDataSource ds = new SingleConnectionDataSource(url, user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(DataSource ds) {
		flyway(ds, "16").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(jdbc.queryForObject("select count(*) from information_schema.columns "
				+ "where table_name = 'idempotency_keys' and column_name = 'api_key_id'", Integer.class)).isZero();

		long tenant = insert(jdbc, "insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "values (?, 'T', ?, ?, now(), now())", UUID.randomUUID(), "t-" + UUID.randomUUID(),
				UUID.randomUUID() + "@t.com");
		long gateway = insert(jdbc, "insert into gateways (public_id, code, name, created_at, updated_at) "
				+ "values (?, ?, 'G', now(), now())", UUID.randomUUID(), "G" + UUID.randomUUID().toString().substring(0, 8));
		long tenantGateway = insert(jdbc, "insert into tenant_gateways (public_id, tenant_id, gateway_id, "
				+ "credentials_encrypted, created_at, updated_at) values (?, ?, ?, 'x', now(), now())",
				UUID.randomUUID(), tenant, gateway);
		long keyA = apiKey(jdbc, tenant, "a");
		long keyB = apiKey(jdbc, tenant, "b");
		long sessionA = session(jdbc, tenant, tenantGateway, keyA);
		long sessionB = session(jdbc, tenant, tenantGateway, keyB);
		long sessionOld = session(jdbc, tenant, tenantGateway, null);
		long rowA = legacyRow(jdbc, tenant, "same-string", sessionA);
		long rowB = legacyRow(jdbc, tenant, "other-string", sessionB);
		long rowOld = legacyRow(jdbc, tenant, "pre-t24", sessionOld);

		flyway(ds, "17").migrate();

		// Backfill: each row now names the key that created its session.
		Map<Long, Long> byId = new java.util.HashMap<>();
		jdbc.queryForList("select id, api_key_id from idempotency_keys")
				.forEach(r -> byId.put(((Number) r.get("id")).longValue(), ((Number) r.get("api_key_id")).longValue()));
		assertThat(byId).containsEntry(rowA, keyA).containsEntry(rowB, keyB);
		// Deletion: the row whose session has no creating key is gone, and nothing else was lost.
		assertThat(byId).doesNotContainKey(rowOld).hasSize(2);
		assertThat(jdbc.queryForObject("select count(*) from checkout_sessions", Integer.class)).isEqualTo(3);
		assertThat(jdbc.queryForObject("select token_encrypted from idempotency_keys where id = ?", String.class, rowA))
				.isEqualTo("enc");

		// New uniqueness: (api_key_id, idem_key). The same string for ANOTHER key of the tenant is now allowed...
		jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, request_hash, checkout_session_id, "
				+ "token_encrypted, created_at, expires_at) values (?, ?, 'same-string', ?, ?, 'enc', now(), now())",
				tenant, keyB, "1".repeat(64), sessionB);
		// ... the same pair is not,
		assertThatThrownBy(() -> jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, "
				+ "request_hash, checkout_session_id, token_encrypted, created_at, expires_at) "
				+ "values (?, ?, 'same-string', ?, ?, 'enc', now(), now())", tenant, keyA, "2".repeat(64), sessionA))
				.isInstanceOf(DuplicateKeyException.class);
		// the column is mandatory and references a real key,
		assertThatThrownBy(() -> jdbc.update("insert into idempotency_keys (tenant_id, idem_key, request_hash, "
				+ "checkout_session_id, token_encrypted, created_at, expires_at) values (?, 'no-key', ?, ?, 'enc', now(), now())",
				tenant, "3".repeat(64), sessionA)).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("insert into idempotency_keys (tenant_id, api_key_id, idem_key, "
				+ "request_hash, checkout_session_id, token_encrypted, created_at, expires_at) "
				+ "values (?, 987654321, 'ghost', ?, ?, 'enc', now(), now())", tenant, "4".repeat(64), sessionA))
				.isInstanceOf(DataIntegrityViolationException.class);
		// and the old tenant-wide constraint is gone while the new one exists.
		List<String> constraints = jdbc.queryForList("select constraint_name from information_schema.table_constraints "
				+ "where table_name = 'idempotency_keys'", String.class);
		assertThat(constraints).contains("uq_idempotency_keys_api_key_key", "fk_idempotency_keys_api_key")
				.doesNotContain("uq_idempotency_keys_tenant_key");
	}

	private long apiKey(JdbcTemplate jdbc, long tenant, String label) {
		return insert(jdbc, "insert into api_keys (public_id, tenant_id, name, key_prefix, key_hash, created_at, "
				+ "updated_at) values (?, ?, ?, 'kod_', ?, now(), now())", UUID.randomUUID(), tenant, label,
				UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
	}

	private long session(JdbcTemplate jdbc, long tenant, long tenantGateway, Long apiKey) {
		return insert(jdbc, "insert into checkout_sessions (public_id, tenant_id, tenant_gateway_id, api_key_id, "
				+ "external_id, amount, token_hash, status, expires_at, created_at, updated_at) "
				+ "values (?, ?, ?, ?, 'o', 5.00, ?, 'OPEN', now(), now(), now())", UUID.randomUUID(), tenant,
				tenantGateway, apiKey, UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
	}

	private long legacyRow(JdbcTemplate jdbc, long tenant, String key, long session) {
		return insert(jdbc, "insert into idempotency_keys (tenant_id, idem_key, request_hash, checkout_session_id, "
				+ "token_encrypted, created_at, expires_at) values (?, ?, ?, ?, 'enc', now(), now())", tenant, key,
				"0".repeat(64), session);
	}
}
