package com.kodicia.billing.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V33 (finer audit refusal codes) applied to a database that already holds V30 audit rows (V31 and V32 may or may not exist
 * in the line of work under test: the test only migrates to 30 and then to 33). Proves: every row written before survives
 * untouched, the old codes still insert, a new code that V25 refused now inserts, and the result code column keeps its
 * NOT NULL and its length while the list CHECK is gone and NOT replaced by another list (the Java enum {@link AuditResult} is
 * the single list). A throwaway database per run, no Spring context. Subclasses choose the database.
 */
public abstract class AdminAuditResultV33MigrationTest {

	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	@Test
	void dropsTheResultListCheckAndKeepsEveryExistingRow() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) {
		flyway(ds, "30").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		jdbc.update("insert into platform_users (public_id, email, password_hash, first_name, last_name, created_at, updated_at) "
				+ "values (?, 'a@b.c', 'x', 'A', 'B', now(), now())", UUID.randomUUID());
		long staff = jdbc.queryForObject("select id from platform_users where email = 'a@b.c'", Long.class);
		String audit = "insert into admin_audit_log (platform_user_id, action, target_type, target_public_id, result_code, "
				+ "occurred_at) values (?, ?, ?, ?, ?, now())";
		for (String old : new String[] { "OK", "STATE_NOT_ALLOWED", "TRANSACTION_FINAL", "TRANSACTION_NOT_FINAL",
				"JOB_IN_FLIGHT", "RATE_LIMITED" }) {
			jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), old);
		}
		// before V33 a finer code is refused by the list
		assertThatThrownBy(() -> jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), "JOB_SKIPPED"))
				.isInstanceOf(DataIntegrityViolationException.class);

		flyway(ds, "33").migrate();

		assertThat(jdbc.queryForObject("select count(*) from admin_audit_log", Integer.class)).isEqualTo(6);
		assertThat(jdbc.queryForList("select result_code from admin_audit_log order by id", String.class)).containsExactly("OK",
				"STATE_NOT_ALLOWED", "TRANSACTION_FINAL", "TRANSACTION_NOT_FINAL", "JOB_IN_FLIGHT", "RATE_LIMITED");
		// every code of the enum inserts now, the old and the new ones
		for (AuditResult result : AuditResult.values()) {
			jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), result.name());
		}
		assertThat(jdbc.queryForObject("select count(*) from admin_audit_log", Integer.class))
				.isEqualTo(6 + AuditResult.values().length);
		// the column is still mandatory and still bounded
		assertThatThrownBy(() -> jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), null))
				.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), "X".repeat(31)))
				.isInstanceOf(DataIntegrityViolationException.class);
		// and no list CHECK of any kind is left on the result column
		assertThat(jdbc.queryForObject("select count(*) from information_schema.check_constraints where lower(constraint_name) "
				+ "like '%admin_audit_log%'", Integer.class)).isZero();
	}
}
