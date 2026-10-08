package com.kodicia.billing.roles.repository;

import com.kodicia.billing.roles.domain.Permission;
import com.kodicia.billing.roles.domain.PermissionScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * The permission catalog table. JdbcTemplate on purpose (see {@link RoleRepository}): set-based statements, no entity
 * graph, portable SQL, and the statement count is visible.
 */
@Repository
public class PermissionRepository {

	private static final String COLUMNS = "id, code, scope, description, active, created_at, updated_at";
	private static final RowMapper<Permission> MAPPER = (rs, rowNum) -> new Permission(rs.getLong("id"),
			rs.getString("code"), PermissionScope.valueOf(rs.getString("scope")), rs.getString("description"),
			rs.getBoolean("active"), RoleRows.instant(rs, "created_at"), RoleRows.instant(rs, "updated_at"));

	private final JdbcTemplate jdbc;

	public PermissionRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public List<Permission> findAll() {
		return jdbc.query("select " + COLUMNS + " from permissions order by id", MAPPER);
	}

	/** The rows (active or not) of the given scope whose code is in {@code codes}. */
	public List<Permission> findByScopeAndCodes(PermissionScope scope, Collection<String> codes) {
		if (codes.isEmpty()) {
			return List.of();
		}
		String placeholders = String.join(", ", java.util.Collections.nCopies(codes.size(), "?"));
		List<Object> args = new ArrayList<>();
		args.add(scope.name());
		args.addAll(codes);
		return jdbc.query("select " + COLUMNS + " from permissions where scope = ? and code in (" + placeholders + ")",
				MAPPER, args.toArray());
	}

	/** Inserts an active row; a lost race with another instance surfaces as a DuplicateKeyException. */
	public Permission insert(PermissionScope scope, String code, String description, Instant now) {
		jdbc.update("insert into permissions (code, scope, description, active, created_at, updated_at) "
				+ "values (?, ?, ?, true, ?, ?)", code, scope.name(), description, RoleRows.param(now), RoleRows.param(now));
		return jdbc.queryForObject("select " + COLUMNS + " from permissions where code = ? and scope = ?", MAPPER, code,
				scope.name());
	}

	/** Writes description and active flag only when one of them differs; true when a row changed. */
	public boolean update(Long id, String description, boolean active, Instant now) {
		return jdbc.update("update permissions set description = ?, active = ?, updated_at = ? where id = ? "
				+ "and (description <> ? or active <> ?)", description, active, RoleRows.param(now), id, description,
				active) > 0;
	}
}
