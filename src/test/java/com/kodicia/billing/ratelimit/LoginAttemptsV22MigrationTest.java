package com.kodicia.billing.ratelimit;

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
 * V22 (the durable login lockout table) applied to a database that already holds V21 data: a throwaway database is
 * migrated to V21, filled, and only then migrated to V22. No Spring context. Subclasses choose the database (H2,
 * PostgreSQL).
 */
public abstract class LoginAttemptsV22MigrationTest {

	/** URL of a brand new, empty database that only this test uses. */
	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	@Test
	void addsTheTableWithItsConstraintsAndLeavesTheAccountTablesAlone() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) throws Exception {
		flyway(ds, "21").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(columns(jdbc, "login_attempts")).isEmpty();
		jdbc.update("insert into platform_users (public_id, email, password_hash, first_name, last_name, created_at, "
				+ "updated_at) values (?, 'a@b.c', 'x', 'A', 'B', now(), now())", UUID.randomUUID());
		List<String> usersBefore = columns(jdbc, "users");
		List<String> platformBefore = columns(jdbc, "platform_users");

		flyway(ds, "22").migrate();

		assertThat(columns(jdbc, "login_attempts")).containsExactlyInAnyOrder("id", "kind", "subject_hash", "ip_hash",
				"failures", "first_failure_at", "last_failure_at", "locked_until", "lockouts", "last_lockout_at", "version");
		assertThat(columns(jdbc, "users")).as("users untouched").isEqualTo(usersBefore);
		assertThat(columns(jdbc, "platform_users")).as("platform_users untouched").isEqualTo(platformBefore);
		assertThat(jdbc.queryForObject("select count(*) from platform_users", Integer.class)).isEqualTo(1);

		String insert = "insert into login_attempts (kind, subject_hash, ip_hash, failures, last_failure_at, version) "
				+ "values (?, ?, ?, 1, now(), 0)";
		jdbc.update(insert, "PLATFORM", "s1", "i1");
		// defaults: no lockout memory yet, no lock
		assertThat(jdbc.queryForObject("select lockouts from login_attempts", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("select locked_until from login_attempts", java.sql.Timestamp.class)).isNull();
		jdbc.update("insert into login_attempts (kind, subject_hash, ip_hash, failures, last_failure_at) values "
				+ "('TENANT', 's1', 'i1', 0, now())");
		assertThat(jdbc.queryForObject("select version from login_attempts where kind = 'TENANT'", Long.class)).isZero();

		// the identity is generated, and a pair is unique (per kind): the same account from another address or kind is not
		assertThat(jdbc.queryForList("select id from login_attempts", Long.class)).doesNotHaveDuplicates().hasSize(2);
		jdbc.update(insert, "PLATFORM", "s1", "i2");
		jdbc.update(insert, "PLATFORM", "s2", "i1");
		assertThatThrownBy(() -> jdbc.update(insert, "PLATFORM", "s1", "i1")).isInstanceOf(DataIntegrityViolationException.class);
		assertThat(jdbc.queryForObject("select count(*) from login_attempts", Integer.class)).isEqualTo(4);

		// ON CONFLICT DO NOTHING (the lazy creation) is a no-op on the existing pair, on both databases
		assertThat(jdbc.update("insert into login_attempts (kind, subject_hash, ip_hash, failures, last_failure_at, "
				+ "version) values ('PLATFORM', 's1', 'i1', 0, now(), 0) on conflict do nothing")).isZero();

		// the mandatory columns
		assertThatThrownBy(() -> jdbc.update("insert into login_attempts (kind, subject_hash, ip_hash, last_failure_at) "
				+ "values ('PLATFORM', 'n1', 'n1', now())")).as("failures is NOT NULL").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, null, "n2", "n2")).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, "PLATFORM", null, "n3")).isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(insert, "PLATFORM", "n4", null)).isInstanceOf(DataIntegrityViolationException.class);

		// a 22 character hash fits, 65 characters do not
		jdbc.update(insert, "PLATFORM", "h".repeat(22), "k".repeat(22));
		assertThatThrownBy(() -> jdbc.update(insert, "PLATFORM", "h".repeat(65), "k")).isInstanceOf(DataIntegrityViolationException.class);

		// the cleanup scans by last_failure_at: an index starts with that column; the unique index serves the pair lookup
		List<String> indexed = new ArrayList<>();
		try (Connection c = ds.getConnection(); ResultSet rs = c.getMetaData().getIndexInfo(null, null, "login_attempts", false, false)) {
			while (rs.next()) {
				if (rs.getShort("ORDINAL_POSITION") == 1 && rs.getString("COLUMN_NAME") != null) {
					indexed.add(rs.getString("COLUMN_NAME").toLowerCase());
				}
			}
		}
		assertThat(indexed).contains("last_failure_at", "kind");
	}

	private List<String> columns(JdbcTemplate jdbc, String table) {
		return jdbc.queryForList("select column_name from information_schema.columns where table_name = ? "
				+ "and table_schema not in ('information_schema', 'pg_catalog') order by ordinal_position", String.class, table)
				.stream().map(String::toLowerCase).toList();
	}
}
