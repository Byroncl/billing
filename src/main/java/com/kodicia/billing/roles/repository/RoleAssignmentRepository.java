package com.kodicia.billing.roles.repository;

import com.kodicia.billing.roles.domain.Role;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Assignments of roles to platform users and tenant users, and the effective-permission lookups. Every write is
 * {@code insert ... select ... where not exists}: assigning twice is a no-op, and the composite foreign keys and CHECKs
 * of the join tables refuse a role of the wrong scope even if a caller skipped the service checks.
 */
@Repository
public class RoleAssignmentRepository {

	private final JdbcTemplate jdbc;

	public RoleAssignmentRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** True when a row was added; false when the user already held the role (or the user or role does not exist). */
	public boolean assignPlatform(Long platformUserId, Long roleId) {
		return jdbc.update("insert into platform_user_roles (platform_user_id, role_id, scope) "
				+ "select pu.id, r.id, r.scope from platform_users pu cross join roles r where pu.id = ? and r.id = ? "
				+ "and not exists (select 1 from platform_user_roles x where x.platform_user_id = pu.id "
				+ "and x.role_id = r.id)", platformUserId, roleId) > 0;
	}

	public boolean unassignPlatform(Long platformUserId, Long roleId) {
		return jdbc.update("delete from platform_user_roles where platform_user_id = ? and role_id = ?", platformUserId,
				roleId) > 0;
	}

	public boolean assignTenantUser(Long userId, Long roleId) {
		return jdbc.update("insert into user_roles (user_id, role_id, scope) "
				+ "select u.id, r.id, r.scope from users u cross join roles r where u.id = ? and r.id = ? "
				+ "and not exists (select 1 from user_roles x where x.user_id = u.id and x.role_id = r.id)", userId,
				roleId) > 0;
	}

	public boolean unassignTenantUser(Long userId, Long roleId) {
		return jdbc.update("delete from user_roles where user_id = ? and role_id = ?", userId, roleId) > 0;
	}

	public boolean platformUserExists(Long platformUserId) {
		return jdbc.queryForObject("select count(*) from platform_users where id = ?", Long.class, platformUserId) > 0;
	}

	/** The tenant of a tenant user, or empty when the user does not exist. */
	public Optional<Long> tenantIdOfUser(Long userId) {
		List<Long> rows = jdbc.queryForList("select tenant_id from users where id = ?", Long.class, userId);
		return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
	}

	public List<Role> rolesOfPlatformUser(Long platformUserId) {
		return jdbc.query("select " + RoleRows.COLUMNS + " from roles r join platform_user_roles ur on ur.role_id = r.id "
				+ "where ur.platform_user_id = ? order by r.name_key, r.id", RoleRows.MAPPER, platformUserId);
	}

	public List<Role> rolesOfTenantUser(Long userId) {
		return jdbc.query("select " + RoleRows.COLUMNS + " from roles r join user_roles ur on ur.role_id = r.id "
				+ "where ur.user_id = ? order by r.name_key, r.id", RoleRows.MAPPER, userId);
	}

	/**
	 * The codes of the ACTIVE permissions granted through the user's roles: ONE grouped statement however many roles or
	 * permissions there are (users to roles to permissions, filtered on {@code active}).
	 */
	public Set<String> effectivePlatformPermissions(Long platformUserId) {
		return new HashSet<>(jdbc.queryForList("select distinct p.code from platform_user_roles ur "
				+ "join role_permissions rp on rp.role_id = ur.role_id join permissions p on p.id = rp.permission_id "
				+ "where ur.platform_user_id = ? and p.active = true", String.class, platformUserId));
	}

	public Set<String> effectiveTenantPermissions(Long userId) {
		return new HashSet<>(jdbc.queryForList("select distinct p.code from user_roles ur "
				+ "join role_permissions rp on rp.role_id = ur.role_id join permissions p on p.id = rp.permission_id "
				+ "where ur.user_id = ? and p.active = true", String.class, userId));
	}

	/** Platform plus tenant assignments of a role, in one statement. */
	public long assignmentCount(Long roleId) {
		return jdbc.queryForObject("select (select count(*) from platform_user_roles where role_id = ?) "
				+ "+ (select count(*) from user_roles where role_id = ?)", Long.class, roleId, roleId);
	}
}
