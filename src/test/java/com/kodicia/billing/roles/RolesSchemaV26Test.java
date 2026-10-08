package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * The schema of V26 enforced by the DATABASE, proved with raw SQL (no application code in between): the scope of a role
 * and of its permissions can never differ, assignments can only point to roles of the right scope, uniqueness holds
 * for roles with a NULL tenant. A throwaway database per run, autocommit, no Spring context. Subclasses choose the
 * database (H2, PostgreSQL).
 */
public abstract class RolesSchemaV26Test {

	/** URL of a brand new, empty database that only this test uses. */
	protected abstract String freshDatabaseUrl() throws Exception;

	protected abstract String user();

	protected abstract String password();

	private JdbcTemplate jdbc;
	private SingleConnectionDataSource ds;

	private void open() throws Exception {
		ds = new SingleConnectionDataSource(freshDatabaseUrl(), user(), password(), true);
		Flyway.configure().dataSource((DataSource) ds).load().migrate();
		jdbc = new JdbcTemplate(ds);
	}

	private void close() {
		ds.destroy();
	}

	private long tenant(String slug) {
		jdbc.update("insert into tenants (public_id, name, slug, email, created_at, updated_at) "
				+ "values (?, ?, ?, ?, now(), now())", UUID.randomUUID(), slug, slug, slug + "@t.com");
		return jdbc.queryForObject("select id from tenants where slug = ?", Long.class, slug);
	}

	private long permission(String code, String scope) {
		jdbc.update("insert into permissions (code, scope, description, active, created_at, updated_at) "
				+ "values (?, ?, 'text', true, now(), now())", code, scope);
		return jdbc.queryForObject("select id from permissions where code = ? and scope = ?", Long.class, code, scope);
	}

	private int insertRole(String scope, Long tenantId, String name) {
		return jdbc.update("insert into roles (public_id, scope, tenant_id, tenant_key, name, name_key, is_system, "
				+ "created_at, updated_at) values (?, ?, ?, ?, ?, lower(?), false, now(), now())", UUID.randomUUID(), scope,
				tenantId, tenantId == null ? 0L : tenantId, name, name);
	}

	private long role(String scope, Long tenantId, String name) {
		insertRole(scope, tenantId, name);
		return jdbc.queryForObject("select id from roles where scope = ? and tenant_key = ? and name_key = lower(?)",
				Long.class, scope, tenantId == null ? 0L : tenantId, name);
	}

	private long platformUser(String email) {
		jdbc.update("insert into platform_users (public_id, email, password_hash, first_name, last_name, created_at, "
				+ "updated_at) values (?, ?, 'x', 'A', 'B', now(), now())", UUID.randomUUID(), email);
		return jdbc.queryForObject("select id from platform_users where email = ?", Long.class, email);
	}

	private long tenantUser(long tenantId, String email) {
		jdbc.update("insert into users (public_id, tenant_id, email, password_hash, first_name, last_name, created_at, "
				+ "updated_at) values (?, ?, ?, 'x', 'A', 'B', now(), now())", UUID.randomUUID(), tenantId, email);
		return jdbc.queryForObject("select id from users where email = ?", Long.class, email);
	}

	private int grant(long roleId, String roleScope, long permissionId, String permissionScope) {
		return jdbc.update("insert into role_permissions (role_id, role_scope, permission_id, permission_scope) "
				+ "values (?, ?, ?, ?)", roleId, roleScope, permissionId, permissionScope);
	}

	@Test
	void aRoleCanOnlyHoldPermissionsOfItsOwnScopeEvenWithRawSql() throws Exception {
		open();
		try {
			long platformRole = role("PLATFORM", null, "p-role");
			long tenantRole = role("TENANT", null, "t-role");
			long platformPerm = permission("tenants:read", "PLATFORM");
			long tenantPerm = permission("reports:read", "TENANT");

			// the valid combinations
			assertThat(grant(platformRole, "PLATFORM", platformPerm, "PLATFORM")).isOne();
			assertThat(grant(tenantRole, "TENANT", tenantPerm, "TENANT")).isOne();

			// roles scope PLATFORM, permission scope TENANT: the CHECK role_scope = permission_scope
			assertThatThrownBy(() -> grant(platformRole, "PLATFORM", tenantPerm, "TENANT"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> grant(tenantRole, "TENANT", platformPerm, "PLATFORM"))
					.isInstanceOf(DataIntegrityViolationException.class);
			// lying about the permission scope so the CHECK passes: the composite FK to permissions refuses it
			assertThatThrownBy(() -> grant(platformRole, "PLATFORM", tenantPerm, "PLATFORM"))
					.isInstanceOf(DataIntegrityViolationException.class);
			// lying about both scopes: the composite FK to roles refuses the role side
			assertThatThrownBy(() -> grant(platformRole, "TENANT", tenantPerm, "TENANT"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThat(jdbc.queryForObject("select count(*) from role_permissions", Integer.class)).isEqualTo(2);

			// the same row twice is the primary key
			assertThatThrownBy(() -> grant(platformRole, "PLATFORM", platformPerm, "PLATFORM"))
					.isInstanceOf(DuplicateKeyException.class);
		}
		finally {
			close();
		}
	}

	@Test
	void assignmentsCanOnlyPointToRolesOfTheRightScopeEvenWithRawSql() throws Exception {
		open();
		try {
			long tenantRole = role("TENANT", null, "t-role");
			long platformRole = role("PLATFORM", null, "p-role");
			long staff = platformUser("staff@k.com");
			long tenantId = tenant("acme");
			long member = tenantUser(tenantId, "member@acme.com");
			String insertPlatform = "insert into platform_user_roles (platform_user_id, role_id, scope, created_at) "
					+ "values (?, ?, ?, now())";
			String insertTenant = "insert into user_roles (user_id, role_id, scope, created_at) values (?, ?, ?, now())";

			// platform user -> TENANT role: scope 'PLATFORM' breaks the composite FK, scope 'TENANT' breaks the CHECK
			assertThatThrownBy(() -> jdbc.update(insertPlatform, staff, tenantRole, "PLATFORM"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(insertPlatform, staff, tenantRole, "TENANT"))
					.isInstanceOf(DataIntegrityViolationException.class);
			// tenant user -> PLATFORM role, both ways
			assertThatThrownBy(() -> jdbc.update(insertTenant, member, platformRole, "TENANT"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(insertTenant, member, platformRole, "PLATFORM"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Integer.class)).isZero();
			assertThat(jdbc.queryForObject("select count(*) from user_roles", Integer.class)).isZero();

			// the valid ones, and the primary key refuses a duplicate
			jdbc.update(insertPlatform, staff, platformRole, "PLATFORM");
			jdbc.update(insertTenant, member, tenantRole, "TENANT");
			assertThatThrownBy(() -> jdbc.update(insertPlatform, staff, platformRole, "PLATFORM"))
					.isInstanceOf(DuplicateKeyException.class);
			assertThatThrownBy(() -> jdbc.update(insertTenant, member, tenantRole, "TENANT"))
					.isInstanceOf(DuplicateKeyException.class);
			// unknown user or role
			assertThatThrownBy(() -> jdbc.update(insertPlatform, 987654L, platformRole, "PLATFORM"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(insertTenant, 987654L, tenantRole, "TENANT"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(insertPlatform, staff, 987654L, "PLATFORM"))
					.isInstanceOf(DataIntegrityViolationException.class);
		}
		finally {
			close();
		}
	}

	@Test
	void tenantAndScopeCombinationsOfARoleAreCheckedByTheDatabase() throws Exception {
		open();
		try {
			long tenantId = tenant("acme");
			// a PLATFORM role never has a tenant (also when tenant_key is kept consistent)
			assertThatThrownBy(() -> insertRole("PLATFORM", tenantId, "p")).isInstanceOf(DataIntegrityViolationException.class);
			// a TENANT role with a tenant that does not exist: foreign key
			assertThatThrownBy(() -> insertRole("TENANT", 424242L, "t")).isInstanceOf(DataIntegrityViolationException.class);
			// valid: global TENANT role, tenant-owned TENANT role, global PLATFORM role
			assertThat(insertRole("TENANT", null, "global-t")).isOne();
			assertThat(insertRole("TENANT", tenantId, "owned-t")).isOne();
			assertThat(insertRole("PLATFORM", null, "global-p")).isOne();

			String raw = "insert into roles (public_id, scope, tenant_id, tenant_key, name, name_key, is_system, created_at, "
					+ "updated_at) values (?, ?, ?, ?, ?, ?, false, now(), now())";
			// tenant_key must mirror tenant_id: 0 for no tenant, the tenant id otherwise
			assertThatThrownBy(() -> jdbc.update(raw, UUID.randomUUID(), "TENANT", null, 5L, "a", "a"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(raw, UUID.randomUUID(), "TENANT", tenantId, 0L, "b", "b"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(raw, UUID.randomUUID(), "TENANT", tenantId, tenantId + 1, "c", "c"))
					.isInstanceOf(DataIntegrityViolationException.class);
			// name_key must be lower(name)
			assertThatThrownBy(() -> jdbc.update(raw, UUID.randomUUID(), "TENANT", null, 0L, "Mixed", "Mixed"))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update(raw, UUID.randomUUID(), "TENANT", null, 0L, "Other", "different"))
					.isInstanceOf(DataIntegrityViolationException.class);
			jdbc.update(raw, UUID.randomUUID(), "TENANT", null, 0L, "Mixed", "mixed");
			// the tenant_key default is 0 for a global role when the column is omitted
			jdbc.update("insert into roles (public_id, scope, name, name_key, is_system, created_at, updated_at) "
					+ "values (?, 'TENANT', 'Omitted', 'omitted', false, now(), now())", UUID.randomUUID());
			assertThat(jdbc.queryForObject("select tenant_key from roles where name_key = 'omitted'", Long.class)).isZero();
		}
		finally {
			close();
		}
	}

	@Test
	void roleNamesAreUniquePerScopeTenantAndCaseEvenForGlobalRolesInsertedByRawSql() throws Exception {
		open();
		try {
			long a = tenant("tenant-a");
			long b = tenant("tenant-b");
			assertThat(insertRole("PLATFORM", null, "Auditor")).isOne();
			// two global roles with the same lower(name) in the same scope: rejected (NULL tenant does not escape it)
			assertThatThrownBy(() -> insertRole("PLATFORM", null, "Auditor")).isInstanceOf(DuplicateKeyException.class);
			assertThatThrownBy(() -> insertRole("PLATFORM", null, "AUDITOR")).isInstanceOf(DuplicateKeyException.class);
			assertThatThrownBy(() -> insertRole("PLATFORM", null, "auditor")).isInstanceOf(DuplicateKeyException.class);
			// the same name in a different scope is allowed
			assertThat(insertRole("TENANT", null, "Auditor")).isOne();
			// the same name for two different tenants is allowed, and next to the global role
			assertThat(insertRole("TENANT", a, "Auditor")).isOne();
			assertThat(insertRole("TENANT", b, "Auditor")).isOne();
			// the same name twice for the same tenant: rejected, also case-insensitively
			assertThatThrownBy(() -> insertRole("TENANT", a, "Auditor")).isInstanceOf(DuplicateKeyException.class);
			assertThatThrownBy(() -> insertRole("TENANT", a, "aUDITOR")).isInstanceOf(DuplicateKeyException.class);
			assertThat(jdbc.queryForObject("select count(*) from roles where name_key = 'auditor'", Integer.class))
					.isEqualTo(4);
			// the public id is unique
			UUID same = UUID.randomUUID();
			String insert = "insert into roles (public_id, scope, name, name_key, is_system, created_at, updated_at) "
					+ "values (?, 'TENANT', ?, ?, false, now(), now())";
			jdbc.update(insert, same, "x1", "x1");
			assertThatThrownBy(() -> jdbc.update(insert, same, "x2", "x2")).isInstanceOf(DuplicateKeyException.class);
		}
		finally {
			close();
		}
	}

	@Test
	void permissionsAreUniquePerCodeAndScopeAndCodesAreLowerCase() throws Exception {
		open();
		try {
			permission("transactions:read", "PLATFORM");
			permission("transactions:read", "TENANT");
			assertThat(jdbc.queryForObject("select count(*) from permissions where code = 'transactions:read'", Integer.class))
					.isEqualTo(2);
			assertThatThrownBy(() -> permission("transactions:read", "TENANT")).isInstanceOf(DuplicateKeyException.class);
			assertThatThrownBy(() -> permission("Reports:read", "TENANT")).isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> permission("", "TENANT")).isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> permission("a".repeat(65), "TENANT")).isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update("insert into permissions (code, scope, description, active, created_at, "
					+ "updated_at) values ('a:b', 'TENANT', ?, true, now(), now())", "x".repeat(256)))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update("insert into permissions (code, scope, description, created_at, "
					+ "updated_at) values ('c:d', 'TENANT', null, now(), now())"))
					.isInstanceOf(DataIntegrityViolationException.class);
			// active defaults to true
			jdbc.update("insert into permissions (code, scope, description, created_at, updated_at) "
					+ "values ('e:f', 'TENANT', 'text', now(), now())");
			assertThat(jdbc.queryForObject("select active from permissions where code = 'e:f'", Boolean.class)).isTrue();
		}
		finally {
			close();
		}
	}

	@Test
	void nameAndDescriptionLengthsAreBoundedByTheDatabase() throws Exception {
		open();
		try {
			assertThat(insertRole("TENANT", null, "n".repeat(64))).isOne();
			assertThatThrownBy(() -> insertRole("TENANT", null, "n".repeat(65)))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> insertRole("TENANT", null, "")).isInstanceOf(DataIntegrityViolationException.class);
			String withDescription = "insert into roles (public_id, scope, name, name_key, description, is_system, created_at, "
					+ "updated_at) values (?, 'TENANT', ?, ?, ?, false, now(), now())";
			jdbc.update(withDescription, UUID.randomUUID(), "d1", "d1", "x".repeat(255));
			assertThatThrownBy(() -> jdbc.update(withDescription, UUID.randomUUID(), "d2", "d2", "x".repeat(256)))
					.isInstanceOf(DataIntegrityViolationException.class);
			// version and system default
			assertThat(jdbc.queryForObject("select version from roles where name_key = 'd1'", Long.class)).isZero();
		}
		finally {
			close();
		}
	}

	@Test
	void cascadesAndRestrictionsMatchTheDesign() throws Exception {
		open();
		try {
			long tenantId = tenant("acme");
			long platformRole = role("PLATFORM", null, "p-role");
			long tenantRole = role("TENANT", tenantId, "t-role");
			long platformPerm = permission("tenants:read", "PLATFORM");
			long tenantPerm = permission("reports:read", "TENANT");
			grant(platformRole, "PLATFORM", platformPerm, "PLATFORM");
			grant(tenantRole, "TENANT", tenantPerm, "TENANT");
			long staff = platformUser("staff@k.com");
			long member = tenantUser(tenantId, "member@acme.com");
			jdbc.update("insert into platform_user_roles (platform_user_id, role_id, scope, created_at) values (?, ?, "
					+ "'PLATFORM', now())", staff, platformRole);
			jdbc.update("insert into user_roles (user_id, role_id, scope, created_at) values (?, ?, 'TENANT', now())",
					member, tenantRole);

			// a role with assignments, a permission in use and a tenant with roles cannot be deleted
			assertThatThrownBy(() -> jdbc.update("delete from roles where id = ?", platformRole))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update("delete from roles where id = ?", tenantRole))
					.isInstanceOf(DataIntegrityViolationException.class);
			assertThatThrownBy(() -> jdbc.update("delete from permissions where id = ?", platformPerm))
					.isInstanceOf(DataIntegrityViolationException.class);
			jdbc.update("delete from user_roles");
			assertThatThrownBy(() -> jdbc.update("delete from tenants where id = ?", tenantId))
					.isInstanceOf(DataIntegrityViolationException.class);

			// deleting the user removes its assignments; deleting an unassigned role removes its grants
			jdbc.update("delete from platform_users where id = ?", staff);
			assertThat(jdbc.queryForObject("select count(*) from platform_user_roles", Integer.class)).isZero();
			jdbc.update("insert into user_roles (user_id, role_id, scope, created_at) values (?, ?, 'TENANT', now())",
					member, tenantRole);
			jdbc.update("delete from users where id = ?", member);
			assertThat(jdbc.queryForObject("select count(*) from user_roles", Integer.class)).isZero();
			jdbc.update("delete from roles where id = ?", tenantRole);
			assertThat(jdbc.queryForObject("select count(*) from role_permissions where role_id = ?", Integer.class,
					tenantRole)).isZero();
			assertThat(jdbc.queryForObject("select count(*) from role_permissions where role_id = ?", Integer.class,
					platformRole)).isOne();
			jdbc.update("delete from tenants where id = ?", tenantId);
		}
		finally {
			close();
		}
	}

	@Test
	void theMigrationsAvoidInListChecksBecauseH2CachesTheirEvaluationWithTheFirstSession() throws Exception {
		Pattern inList = Pattern.compile("(?i)\\bin\\s*\\(");
		for (String file : List.of("V26__roles_and_permissions.sql", "V27__roles_system_roles_and_backfill.sql")) {
			String sql = Files.readAllLines(Path.of("src/main/resources/db/migration", file)).stream()
					.filter(line -> !line.trim().startsWith("--")).reduce("", (a, b) -> a + "\n" + b);
			assertThat(inList.matcher(sql).find()).as("%s must not use IN (...)", file).isFalse();
			assertThat(sql.toLowerCase()).as("%s has no trigger", file).doesNotContain("trigger");
		}
	}
}
