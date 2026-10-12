package com.kodicia.billing.roles.repository;

import com.kodicia.billing.roles.domain.Role;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Assignments of roles to platform users and tenant users, and the effective-permission lookups. Every write is
 * {@code insert ... select ... where not exists ... on conflict do nothing}: assigning twice is a no-op, and a concurrent
 * identical assignment that wins the race for the primary key is skipped by the database ITSELF, so no unique violation is
 * ever raised (on PostgreSQL a failed insert would abort the surrounding transaction, which the transactional API use cases
 * must never suffer). The composite foreign keys and CHECKs of the join tables refuse a role of the wrong scope even if a
 * caller skipped the service checks.
 */
@Repository
public class RoleAssignmentRepository {

	/** A tenant user located through its public ids: the internal ids stay inside the service layer. */
	public record TenantUserRef(Long userId, Long tenantId) {
	}

	private final JdbcTemplate jdbc;

	public RoleAssignmentRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** True when a row was added; false when the user already held the role (or the user or role does not exist). */
	public boolean assignPlatform(Long platformUserId, Long roleId) {
		return jdbc.update("insert into platform_user_roles (platform_user_id, role_id, scope) "
				+ "select pu.id, r.id, r.scope from platform_users pu cross join roles r where pu.id = ? and r.id = ? "
				+ "and not exists (select 1 from platform_user_roles x where x.platform_user_id = pu.id "
				+ "and x.role_id = r.id) on conflict do nothing", platformUserId, roleId) > 0;
	}

	public boolean unassignPlatform(Long platformUserId, Long roleId) {
		return jdbc.update("delete from platform_user_roles where platform_user_id = ? and role_id = ?", platformUserId,
				roleId) > 0;
	}

	public boolean assignTenantUser(Long userId, Long roleId) {
		return jdbc.update("insert into user_roles (user_id, role_id, scope) "
				+ "select u.id, r.id, r.scope from users u cross join roles r where u.id = ? and r.id = ? "
				+ "and not exists (select 1 from user_roles x where x.user_id = u.id and x.role_id = r.id) "
				+ "on conflict do nothing", userId, roleId) > 0;
	}

	public boolean unassignTenantUser(Long userId, Long roleId) {
		return jdbc.update("delete from user_roles where user_id = ? and role_id = ?", userId, roleId) > 0;
	}

	public boolean platformUserExists(Long platformUserId) {
		return jdbc.queryForObject("select count(*) from platform_users where id = ?", Long.class, platformUserId) > 0;
	}

	/** The internal id of the platform user with this public id, or empty. */
	public Optional<Long> platformUserIdByPublicId(UUID publicId) {
		List<Long> rows = jdbc.queryForList("select id from platform_users where public_id = ?", Long.class, publicId);
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
	}

	/** The tenant user with this public id that belongs to the tenant with that public id (any other pairing is empty). */
	public Optional<TenantUserRef> tenantUserRef(UUID tenantPublicId, UUID userPublicId) {
		List<TenantUserRef> rows = jdbc.query("select u.id, u.tenant_id from users u join tenants t on t.id = u.tenant_id "
				+ "where u.public_id = ? and t.public_id = ?", (rs, i) -> new TenantUserRef(rs.getLong(1), rs.getLong(2)),
				userPublicId, tenantPublicId);
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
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

	/** Role names (sorted) of each platform user in {@code userIds}, in ONE statement; users without roles are absent. */
	public Map<Long, List<String>> platformRoleNames(Collection<Long> userIds) {
		return names("platform_user_roles", "platform_user_id", userIds);
	}

	/** Role names (sorted) of each tenant user in {@code userIds}, in ONE statement; users without roles are absent. */
	public Map<Long, List<String>> tenantRoleNames(Collection<Long> userIds) {
		return names("user_roles", "user_id", userIds);
	}

	private Map<Long, List<String>> names(String table, String userColumn, Collection<Long> userIds) {
		Map<Long, List<String>> result = new LinkedHashMap<>();
		if (userIds.isEmpty()) {
			return result;
		}
		String placeholders = String.join(", ", Collections.nCopies(userIds.size(), "?"));
		jdbc.query("select ur." + userColumn + " as uid, r.name as role_name from " + table + " ur join roles r on r.id = ur.role_id "
				+ "where ur." + userColumn + " in (" + placeholders + ") order by r.name_key, r.id", rs -> {
					result.computeIfAbsent(rs.getLong("uid"), k -> new java.util.ArrayList<>()).add(rs.getString("role_name"));
				}, userIds.toArray());
		return result;
	}

	/** Does the platform user hold the role (any state of the user)? Read fresh, never cached. */
	public boolean holdsPlatformRole(Long platformUserId, UUID rolePublicId) {
		return jdbc.queryForObject("select count(*) from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "where ur.platform_user_id = ? and r.public_id = ?", Long.class, platformUserId, rolePublicId) > 0;
	}

	/** Is the platform user active AND not blocked right now (the only state in which it counts as a holder)? */
	public boolean isPlatformUserActive(Long platformUserId) {
		return jdbc.queryForObject("select count(*) from platform_users where id = ? and is_active = true and is_blocked = false",
				Long.class, platformUserId) > 0;
	}

	/** Active, not blocked holders of the role other than {@code excludedUserId}. */
	public long activePlatformHoldersExcluding(UUID rolePublicId, Long excludedUserId) {
		return jdbc.queryForObject("select count(*) from platform_user_roles ur join roles r on r.id = ur.role_id "
				+ "join platform_users pu on pu.id = ur.platform_user_id where r.public_id = ? and pu.is_active = true "
				+ "and pu.is_blocked = false and pu.id <> ?", Long.class, rolePublicId, excludedUserId);
	}

	/** Does the tenant user hold the role right now? */
	public boolean holdsTenantRole(Long userId, UUID rolePublicId) {
		return jdbc.queryForObject("select count(*) from user_roles ur join roles r on r.id = ur.role_id "
				+ "where ur.user_id = ? and r.public_id = ?", Long.class, userId, rolePublicId) > 0;
	}

	/** Is the tenant user active AND not blocked right now (the only state in which it counts as a holder)? */
	public boolean isTenantUserActive(Long userId) {
		return jdbc.queryForObject("select count(*) from users where id = ? and is_active = true and is_blocked = false",
				Long.class, userId) > 0;
	}

	/** Active, not blocked holders of the role in the tenant other than {@code excludedUserId}. */
	public long activeTenantHoldersExcluding(UUID rolePublicId, Long tenantId, Long excludedUserId) {
		return jdbc.queryForObject("select count(*) from user_roles ur join roles r on r.id = ur.role_id "
				+ "join users u on u.id = ur.user_id where r.public_id = ? and u.tenant_id = ? and u.is_active = true "
				+ "and u.is_blocked = false and u.id <> ?", Long.class, rolePublicId, tenantId, excludedUserId);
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

	/** The same set for the platform user with this public id (the request principal): one statement, user joined in. */
	public Set<String> effectivePlatformPermissionsByPublicId(UUID publicId) {
		return new HashSet<>(jdbc.queryForList("select distinct p.code from platform_users pu "
				+ "join platform_user_roles ur on ur.platform_user_id = pu.id "
				+ "join role_permissions rp on rp.role_id = ur.role_id join permissions p on p.id = rp.permission_id "
				+ "where pu.public_id = ? and p.active = true", String.class, publicId));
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
