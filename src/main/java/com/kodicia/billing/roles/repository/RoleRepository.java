package com.kodicia.billing.roles.repository;

import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Roles and their permission links. JdbcTemplate rather than JPA on purpose: {@code role_permissions} has a composite
 * key that repeats both scopes (the database ties them with composite foreign keys), the sync and the permission
 * lookups are set-based, and inserting with {@code insert ... select ... where not exists} keeps every write idempotent
 * and race-safe; the same reasoning as the composite-key tables of the crypto package. Optimistic locking is kept: a
 * role update is conditional on its version.
 *
 * <p>The name key is always computed BY THE DATABASE ({@code lower(?)}) so it can never disagree with the CHECK that
 * holds it equal to {@code lower(name)}, whatever the locale rules of Java and of the database.
 */
@Repository
public class RoleRepository {

	private final JdbcTemplate jdbc;

	public RoleRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<Role> findByPublicId(UUID publicId) {
		return first(jdbc.query("select " + RoleRows.COLUMNS + " from roles r where r.public_id = ?", RoleRows.MAPPER,
				publicId));
	}

	/** By scope, tenant (null for a global role) and case-insensitive name: the exact uniqueness key of the table. */
	public Optional<Role> findByName(PermissionScope scope, Long tenantId, String name) {
		return first(jdbc.query("select " + RoleRows.COLUMNS + " from roles r where r.scope = ? and r.tenant_key = ? "
				+ "and r.name_key = lower(?)", RoleRows.MAPPER, scope.name(), tenantId == null ? 0L : tenantId, name));
	}

	/** Inserts a role; a duplicate name surfaces as a DuplicateKeyException (the caller turns it into a domain error). */
	public Role insert(UUID publicId, PermissionScope scope, Long tenantId, String name, String description,
			boolean system, Instant now) {
		jdbc.update("insert into roles (public_id, scope, tenant_id, tenant_key, name, name_key, description, is_system, "
				+ "created_at, updated_at, version) values (?, ?, ?, ?, ?, lower(?), ?, ?, ?, ?, 0)", publicId,
				scope.name(), tenantId, tenantId == null ? 0L : tenantId, name, name, description, system,
				RoleRows.param(now), RoleRows.param(now));
		return findByPublicId(publicId).orElseThrow();
	}

	/** Updates a CUSTOM role when {@code version} is still current; false means somebody else changed (or removed) it. */
	public boolean update(Long id, long version, String name, String description, Instant now) {
		return jdbc.update("update roles set name = ?, name_key = lower(?), description = ?, updated_at = ?, "
				+ "version = version + 1 where id = ? and version = ? and is_system = false", name, name, description,
				RoleRows.param(now), id, version) > 0;
	}

	/** Restores the description of a system role from code; true when it differed. */
	public boolean updateDescription(Long id, String description, Instant now) {
		return jdbc.update("update roles set description = ?, updated_at = ?, version = version + 1 where id = ? "
				+ "and (description is null or description <> ?)", description, RoleRows.param(now), id, description) > 0;
	}

	/** Deletes a CUSTOM role (its permission links cascade); an assigned role is refused by the foreign keys. */
	public void delete(Long id) {
		jdbc.update("delete from roles where id = ? and is_system = false", id);
	}

	/** Permission code to permission id, for every permission the role holds (active or not). */
	public Map<String, Long> grants(Long roleId) {
		Map<String, Long> result = new LinkedHashMap<>();
		jdbc.query("select p.code, p.id from role_permissions rp join permissions p on p.id = rp.permission_id "
				+ "where rp.role_id = ? order by p.code", rs -> {
					result.put(rs.getString("code"), rs.getLong("id"));
				}, roleId);
		return result;
	}

	/**
	 * Adds the link when absent; false when it already existed. A scope mismatch is refused by the database. A concurrent
	 * identical grant that wins the race for the primary key is skipped by {@code on conflict do nothing}, so no unique
	 * violation is raised (it would abort a PostgreSQL transaction) and the caller just sees "already there".
	 */
	public boolean grant(long roleId, long permissionId) {
		return jdbc.update("insert into role_permissions (role_id, role_scope, permission_id, permission_scope) "
				+ "select r.id, r.scope, p.id, p.scope from roles r cross join permissions p "
				+ "where r.id = ? and p.id = ? and not exists (select 1 from role_permissions x "
				+ "where x.role_id = r.id and x.permission_id = p.id) on conflict do nothing", roleId, permissionId) > 0;
	}

	/**
	 * Roles for the list API, system roles first: filtered by scope and, with a tenant, the roles a user of that tenant may hold
	 * (global TENANT roles plus the tenant's own custom roles).
	 */
	public List<Role> list(PermissionScope scope, Long tenantId) {
		StringBuilder sql = new StringBuilder("select " + RoleRows.COLUMNS + " from roles r where 1 = 1");
		List<Object> args = new ArrayList<>();
		if (scope != null) {
			sql.append(" and r.scope = ?");
			args.add(scope.name());
		}
		if (tenantId != null) {
			sql.append(" and r.scope = 'TENANT' and (r.tenant_key = 0 or r.tenant_key = ?)");
			args.add(tenantId);
		}
		sql.append(" order by r.scope, r.is_system desc, r.name_key, r.id");
		return jdbc.query(sql.toString(), RoleRows.MAPPER, args.toArray());
	}

	/** Permission codes (sorted) of each role in {@code roleIds}, in ONE statement; a role with none is absent. */
	public Map<Long, List<String>> codesOf(Collection<Long> roleIds) {
		Map<Long, List<String>> result = new LinkedHashMap<>();
		if (roleIds.isEmpty()) {
			return result;
		}
		String placeholders = String.join(", ", Collections.nCopies(roleIds.size(), "?"));
		jdbc.query("select rp.role_id as rid, p.code as code from role_permissions rp join permissions p on p.id = rp.permission_id "
				+ "where rp.role_id in (" + placeholders + ") order by p.code", rs -> {
					result.computeIfAbsent(rs.getLong("rid"), k -> new ArrayList<>()).add(rs.getString("code"));
				}, roleIds.toArray());
		return result;
	}

	/** Public id of each tenant in {@code tenantIds}, in ONE statement. */
	public Map<Long, UUID> tenantPublicIds(Collection<Long> tenantIds) {
		Map<Long, UUID> result = new LinkedHashMap<>();
		if (tenantIds.isEmpty()) {
			return result;
		}
		String placeholders = String.join(", ", Collections.nCopies(tenantIds.size(), "?"));
		jdbc.query("select id, public_id from tenants where id in (" + placeholders + ")",
				rs -> {
					result.put(rs.getLong("id"), rs.getObject("public_id", UUID.class));
				}, tenantIds.toArray());
		return result;
	}

	public int revoke(long roleId, long permissionId) {
		return jdbc.update("delete from role_permissions where role_id = ? and permission_id = ?", roleId, permissionId);
	}

	public boolean tenantExists(Long tenantId) {
		return jdbc.queryForObject("select count(*) from tenants where id = ?", Long.class, tenantId) > 0;
	}

	private static Optional<Role> first(List<Role> rows) {
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
	}
}
