package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.roles.domain.SystemRoles;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * V26 (schema) and V27 (system role rows and backfill) applied to a database that already holds V23 data: a throwaway
 * database is migrated to V23, filled with platform users and tenant users, and only then migrated to V26 and V27. No
 * Spring context. V24 and V25 do not exist in this tree (reserved by another branch), hence 23 then 26 then 27.
 */
public abstract class RolesBackfillV27Test {

	/** URL of a brand new, empty database that only this scenario uses. */
	protected abstract String freshDatabaseUrl(String scenario) throws Exception;

	protected abstract String user();

	protected abstract String password();

	private Flyway flyway(DataSource ds, String target) {
		return Flyway.configure().dataSource(ds).target(target).load();
	}

	private long insertTenant(JdbcTemplate jdbc, String slug) {
		jdbc.update("insert into tenants (public_id, name, slug, email, created_at, updated_at) values (?, ?, ?, ?, now(), now())",
				UUID.randomUUID(), slug, slug, slug + "@t.com");
		return jdbc.queryForObject("select id from tenants where slug = ?", Long.class, slug);
	}

	private void insertPlatformUser(JdbcTemplate jdbc, String email, boolean active, boolean blocked) {
		jdbc.update("insert into platform_users (public_id, email, password_hash, first_name, last_name, is_active, "
				+ "is_blocked, created_at, updated_at) values (?, ?, 'x', 'A', 'B', ?, ?, now(), now())", UUID.randomUUID(),
				email, active, blocked);
	}

	private void insertUser(JdbcTemplate jdbc, long tenantId, String email, boolean active) {
		jdbc.update("insert into users (public_id, tenant_id, email, password_hash, first_name, last_name, is_active, "
				+ "created_at, updated_at) values (?, ?, ?, 'x', 'A', 'B', ?, now(), now())", UUID.randomUUID(), tenantId,
				email, active);
	}

	@Test
	void everyExistingPlatformUserBecomesSuperAdminAndEveryTenantUserBecomesViewer() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl("backfill"), user(), password(), true);
		try {
			flyway(ds, "23").migrate();
			JdbcTemplate jdbc = new JdbcTemplate(ds);
			insertPlatformUser(jdbc, "a@k.com", true, false);
			insertPlatformUser(jdbc, "b@k.com", false, false);
			insertPlatformUser(jdbc, "c@k.com", true, true);
			long t1 = insertTenant(jdbc, "one");
			long t2 = insertTenant(jdbc, "two");
			insertUser(jdbc, t1, "u1@one.com", true);
			insertUser(jdbc, t1, "u2@one.com", false);
			insertUser(jdbc, t2, "u3@two.com", true);

			flyway(ds, "26").migrate();
			assertThat(jdbc.queryForObject("select count(*) from roles", Integer.class)).as("V26 creates tables only").isZero();
			assertThat(jdbc.queryForObject("select count(*) from permissions", Integer.class)).isZero();

			flyway(ds, "27").migrate();

			// the eight system rows carry the fixed ids and names that the code declares
			PermissionCatalog catalog = PermissionCatalog.defaults();
			Map<String, UUID> expected = catalog.systemRoles().stream()
					.collect(Collectors.toMap(r -> r.scope() + "/" + r.name(), SystemRoleDef::publicId));
			Map<String, UUID> actual = jdbc.queryForList("select scope, name, public_id from roles where is_system = true "
					+ "and tenant_id is null").stream().collect(Collectors.toMap(
							row -> row.get("scope") + "/" + row.get("name"), row -> (UUID) row.get("public_id")));
			assertThat(actual).isEqualTo(expected);
			assertThat(jdbc.queryForObject("select count(*) from roles", Integer.class)).isEqualTo(8);
			assertThat(jdbc.queryForObject("select count(*) from roles where tenant_key <> 0", Integer.class)).isZero();
			assertThat(jdbc.queryForObject("select count(*) from roles where name_key <> lower(name)", Integer.class)).isZero();

			// every platform user (active or not, blocked or not) holds SUPER_ADMIN and nothing else
			List<Map<String, Object>> platform = jdbc.queryForList("select pur.platform_user_id, r.name, r.public_id, "
					+ "pur.scope from platform_user_roles pur join roles r on r.id = pur.role_id");
			assertThat(platform).hasSize(3).allSatisfy(row -> {
				assertThat(row.get("name")).isEqualTo("SUPER_ADMIN");
				assertThat(row.get("public_id")).isEqualTo(SystemRoles.PLATFORM_SUPER_ADMIN);
				assertThat(row.get("scope")).isEqualTo("PLATFORM");
			});
			assertThat(platform.stream().map(r -> r.get("platform_user_id")).collect(Collectors.toSet())).hasSize(3);

			// every tenant user holds the TENANT viewer role (least privilege) and nothing else
			List<Map<String, Object>> tenant = jdbc.queryForList("select ur.user_id, r.name, r.public_id, r.scope from "
					+ "user_roles ur join roles r on r.id = ur.role_id");
			assertThat(tenant).hasSize(3).allSatisfy(row -> {
				assertThat(row.get("name")).isEqualTo("VIEWER");
				assertThat(row.get("public_id")).isEqualTo(SystemRoles.TENANT_VIEWER);
				assertThat(row.get("scope")).isEqualTo("TENANT");
			});

			// the migration creates no permission rows: the startup sync fills the permissions of system roles
			assertThat(jdbc.queryForObject("select count(*) from permissions", Integer.class)).isZero();
			assertThat(jdbc.queryForObject("select count(*) from role_permissions", Integer.class)).isZero();

			// data of the older tables is untouched
			assertThat(jdbc.queryForObject("select count(*) from platform_users", Integer.class)).isEqualTo(3);
			assertThat(jdbc.queryForObject("select count(*) from users", Integer.class)).isEqualTo(3);
		}
		finally {
			ds.destroy();
		}
	}

	@Test
	void emptyUserTablesBackfillNothingAndStillCreateTheSystemRoles() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl("empty"), user(), password(), true);
		try {
			flyway(ds, "23").migrate();
			flyway(ds, "26").migrate();
			flyway(ds, "27").migrate();
			JdbcTemplate jdbc = new JdbcTemplate(ds);
			assertThat(jdbc.queryForObject("select count(*) from roles where is_system = true", Integer.class)).isEqualTo(8);
			assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Integer.class)).isZero();
			assertThat(jdbc.queryForObject("select count(*) from user_roles", Integer.class)).isZero();
			assertThat(jdbc.queryForList("select version from flyway_schema_history where version is not null "
					+ "order by installed_rank", String.class).stream().toList())
					.containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16",
							"17", "18", "19", "20", "21", "22", "23", "24", "25", "26", "27");
			// a user created after the migration gets no role from the migration (an open point of T40b/T40c)
			insertPlatformUser(jdbc, "late@k.com", true, false);
			assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Integer.class)).isZero();
		}
		finally {
			ds.destroy();
		}
	}

	@Test
	void v27DoesNotDuplicateASystemRoleThatAlreadyExistsAndStillBackfills() throws Exception {
		SingleConnectionDataSource ds = new SingleConnectionDataSource(freshDatabaseUrl("preexisting"), user(), password(),
				true);
		try {
			flyway(ds, "23").migrate();
			JdbcTemplate jdbc = new JdbcTemplate(ds);
			insertPlatformUser(jdbc, "a@k.com", true, false);
			flyway(ds, "26").migrate();
			// the same row the startup sync would have created from code if it ran between V26 and V27
			jdbc.update("insert into roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, "
					+ "created_at, updated_at) values (?, 'PLATFORM', null, 0, 'SUPER_ADMIN', 'super_admin', 'x', true, now(), now())",
					SystemRoles.PLATFORM_SUPER_ADMIN);

			flyway(ds, "27").migrate();

			assertThat(jdbc.queryForObject("select count(*) from roles", Integer.class)).isEqualTo(8);
			assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Integer.class)).isOne();
		}
		finally {
			ds.destroy();
		}
	}
}
