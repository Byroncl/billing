package com.kodicia.billing.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V23 (the key rotation run table) applied to a database that already holds V22 data: a throwaway database is migrated to
 * V22, filled, and only then migrated to V23. No Spring context. Subclasses choose the database (H2, PostgreSQL).
 */
public abstract class RotationRunsV23MigrationTest {

	/** URL of a brand new, empty database that only this test uses. */
	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	@Test
	void addsTheRunTableWithItsConstraintsAndLeavesTheEncryptedTablesAlone() throws Exception {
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
		assertThat(columns(jdbc, "crypto_rotation_runs")).isEmpty();
		List<String> gatewaysBefore = columns(jdbc, "tenant_gateways");
		List<String> settingsBefore = columns(jdbc, "tenant_settings");
		List<String> idemBefore = columns(jdbc, "idempotency_keys");

		flyway(ds, "23").migrate();

		assertThat(columns(jdbc, "crypto_rotation_runs")).containsExactlyInAnyOrder("id", "public_id", "status", "dry_run",
				"active_key_id", "batch_size", "cancel_requested", "active_marker", "progress", "started_at", "finished_at",
				"version");
		assertThat(columns(jdbc, "tenant_gateways")).as("tenant_gateways untouched").isEqualTo(gatewaysBefore);
		assertThat(columns(jdbc, "tenant_settings")).as("tenant_settings untouched").isEqualTo(settingsBefore);
		assertThat(columns(jdbc, "idempotency_keys")).as("idempotency_keys untouched").isEqualTo(idemBefore);

		String insert = "insert into crypto_rotation_runs (public_id, status, dry_run, active_key_id, batch_size, "
				+ "active_marker, started_at) values (?, ?, ?, ?, ?, ?, now())";
		jdbc.update(insert, UUID.randomUUID(), "RUNNING", false, "k1", 200, 1);
		// defaults: no cancel request, no finish time, version 0, no progress document yet
		assertThat(jdbc.queryForObject("select cancel_requested from crypto_rotation_runs", Boolean.class)).isFalse();
		assertThat(jdbc.queryForObject("select finished_at from crypto_rotation_runs", java.sql.Timestamp.class)).isNull();
		assertThat(jdbc.queryForObject("select version from crypto_rotation_runs", Long.class)).isZero();
		assertThat(jdbc.queryForObject("select progress from crypto_rotation_runs", String.class)).isNull();

		// AT MOST ONE active run: a second row holding the marker is refused, any number of finished rows (NULL) is fine
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), "RUNNING", false, "k1", 200, 1))
				.isInstanceOf(DataIntegrityViolationException.class);
		jdbc.update(insert, UUID.randomUUID(), "COMPLETED", false, "k1", 200, null);
		jdbc.update(insert, UUID.randomUUID(), "CANCELED", true, "k1", 50, null);
		assertThat(jdbc.queryForObject("select count(*) from crypto_rotation_runs", Integer.class)).isEqualTo(3);
		// releasing the marker lets the next run start
		jdbc.update("update crypto_rotation_runs set active_marker = null, status = 'COMPLETED'");
		jdbc.update(insert, UUID.randomUUID(), "RUNNING", false, "k1", 200, 1);

		// the public id is unique and generated identities differ
		UUID same = UUID.randomUUID();
		jdbc.update(insert, same, "FAILED", false, "k1", 200, null);
		assertThatThrownBy(() -> jdbc.update(insert, same, "FAILED", false, "k1", 200, null))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThat(jdbc.queryForList("select id from crypto_rotation_runs", Long.class)).doesNotHaveDuplicates();

		// the progress document is a JSON column
		jdbc.update("update crypto_rotation_runs set progress = '{\"columns\":{\"a.b\":{\"processed\":3}}}' where status = 'FAILED'");
		assertThat(jdbc.queryForObject("select progress from crypto_rotation_runs where status = 'FAILED'", String.class))
				.contains("processed");

		// the mandatory columns
		assertThatThrownBy(() -> jdbc.update(insert, null, "RUNNING", false, "k1", 200, null))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), null, false, "k1", 200, null))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), "RUNNING", null, "k1", 200, null))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), "RUNNING", false, null, 200, null))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), "RUNNING", false, "k1", null, null))
				.isInstanceOf(DataIntegrityViolationException.class);
		// an 8 character key id fits, 9 do not
		jdbc.update(insert, UUID.randomUUID(), "FAILED", false, "abcdefgh", 200, null);
		assertThatThrownBy(() -> jdbc.update(insert, UUID.randomUUID(), "FAILED", false, "abcdefghi", 200, null))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	private List<String> columns(JdbcTemplate jdbc, String table) {
		return jdbc.queryForList("select column_name from information_schema.columns where table_name = ? "
				+ "and table_schema not in ('information_schema', 'pg_catalog') order by ordinal_position", String.class, table)
				.stream().map(String::toLowerCase).toList();
	}
}
