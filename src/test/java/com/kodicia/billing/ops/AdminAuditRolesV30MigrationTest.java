package com.kodicia.billing.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V30 (the audit trail learns the role actions) applied to a database that already holds V27 data (V28 and V29 belong to
 * another line of work and may or may not exist: the test only migrates to 27 and then to 30). Proves: the rows written
 * before survive untouched, the old actions still insert, the new action and target values insert, the two dropped CHECKs
 * are gone and NOT replaced by a list, the result code CHECK still refuses garbage, and {@code related_public_id} is a
 * nullable column with no constraint. A throwaway database per run, no Spring context. Subclasses choose the database.
 */
public abstract class AdminAuditRolesV30MigrationTest {

	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	private List<String> columns(JdbcTemplate jdbc) {
		return jdbc.queryForList("select column_name from information_schema.columns where table_name = 'admin_audit_log'",
				String.class).stream().map(String::toLowerCase).toList();
	}

	@Test
	void dropsTheTwoListChecksAddsTheRelatedIdAndKeepsEveryExistingRow() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		try {
			verify(ds);
		}
		finally {
			ds.destroy();
		}
	}

	private void verify(SingleConnectionDataSource ds) {
		flyway(ds, "27").migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		assertThat(columns(jdbc)).doesNotContain("related_public_id");
		jdbc.update("insert into platform_users (public_id, email, password_hash, first_name, last_name, created_at, updated_at) "
				+ "values (?, 'a@b.c', 'x', 'A', 'B', now(), now())", UUID.randomUUID());
		long staff = jdbc.queryForObject("select id from platform_users where email = 'a@b.c'", Long.class);
		String audit = "insert into admin_audit_log (platform_user_id, action, target_type, target_public_id, result_code, "
				+ "occurred_at) values (?, ?, ?, ?, ?, now())";
		UUID oldTarget = UUID.randomUUID();
		jdbc.update(audit, staff, "OUTBOX_RETRY", "OUTBOX_JOB", oldTarget, "OK");
		jdbc.update(audit, staff, "WEBHOOK_REDELIVER", "TRANSACTION", UUID.randomUUID(), "RATE_LIMITED");
		// before V30 a role action is refused by the lists
		assertThatThrownBy(() -> jdbc.update(audit, staff, "ROLE_CREATE", "ROLE", UUID.randomUUID(), "OK"))
				.isInstanceOf(DataIntegrityViolationException.class);

		flyway(ds, "30").migrate();

		assertThat(columns(jdbc)).containsExactlyInAnyOrder("id", "platform_user_id", "action", "target_type",
				"target_public_id", "related_public_id", "result_code", "occurred_at");
		assertThat(jdbc.queryForObject("select is_nullable from information_schema.columns where table_name = 'admin_audit_log' "
				+ "and column_name = 'related_public_id'", String.class)).isEqualToIgnoringCase("YES");
		// existing rows survive, with no related id
		assertThat(jdbc.queryForObject("select count(*) from admin_audit_log", Integer.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from admin_audit_log where related_public_id is null", Integer.class))
				.isEqualTo(2);
		assertThat(jdbc.queryForObject("select target_public_id from admin_audit_log where action = 'OUTBOX_RETRY'", UUID.class))
				.isEqualTo(oldTarget);
		// the old actions still insert
		for (String action : List.of("OUTBOX_RETRY", "OUTBOX_CANCEL", "WEBHOOK_REDELIVER")) {
			jdbc.update(audit, staff, action, "OUTBOX_JOB", UUID.randomUUID(), "OK");
		}
		// the new actions and target kinds insert, with and without the related id
		String withRelated = "insert into admin_audit_log (platform_user_id, action, target_type, target_public_id, "
				+ "related_public_id, result_code, occurred_at) values (?, ?, ?, ?, ?, 'OK', now())";
		for (String action : List.of("ROLE_CREATE", "ROLE_UPDATE", "ROLE_DELETE")) {
			jdbc.update(audit, staff, action, "ROLE", UUID.randomUUID(), "OK");
		}
		for (String targetType : List.of("PLATFORM_USER", "TENANT_USER")) {
			for (String action : List.of("ROLE_ASSIGN", "ROLE_UNASSIGN")) {
				jdbc.update(withRelated, staff, action, targetType, UUID.randomUUID(), UUID.randomUUID());
			}
		}
		// a future value (the refunds actions of V28/V29) needs no migration: the Java enums are the single list
		jdbc.update(audit, staff, "SOMETHING_NEW", "SOMETHING_ELSE", UUID.randomUUID(), "OK");
		// the result code CHECK is untouched
		assertThatThrownBy(() -> jdbc.update(audit, staff, "ROLE_CREATE", "ROLE", UUID.randomUUID(), "free text"))
				.isInstanceOf(DataIntegrityViolationException.class);
		// the rest of the table keeps its guarantees
		assertThatThrownBy(() -> jdbc.update(audit, 777777L, "ROLE_CREATE", "ROLE", UUID.randomUUID(), "OK"))
				.as("an action has an actor").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("delete from platform_users where id = ?", staff))
				.as("the actor of an audit row cannot be removed").isInstanceOf(DataIntegrityViolationException.class);
		// the two list CHECKs are gone and no other CHECK constrains action or target_type
		assertThat(jdbc.queryForList("select constraint_name from information_schema.table_constraints where "
				+ "table_name = 'admin_audit_log' and constraint_type = 'CHECK'", String.class).stream().map(String::toLowerCase)
				.toList()).doesNotContain("ck_admin_audit_log_action", "ck_admin_audit_log_target_type")
				.contains("ck_admin_audit_log_result_code");
	}

	@Test
	void theMigrationFileHasNoListCheckAndNoEqualityChainAndTouchesNothingElse() throws Exception {
		String sql = Files.readString(Path.of("src/main/resources/db/migration/V30__admin_audit_roles.sql"));
		String code = sql.lines().filter(l -> !l.stripLeading().startsWith("--")).reduce("", (x, y) -> x + y + "\n");
		assertThat(code).doesNotContain(" IN (").doesNotContain(" in (").doesNotContain(" IN(");
		assertThat(code.toLowerCase()).contains("drop constraint ck_admin_audit_log_action")
				.contains("drop constraint ck_admin_audit_log_target_type").contains("add column related_public_id uuid")
				.doesNotContain("add constraint").doesNotContain("result_code");
		assertThat(code.toLowerCase()).doesNotContain("ck_admin_audit_log_result_code");
	}
}
