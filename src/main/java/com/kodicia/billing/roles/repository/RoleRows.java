package com.kodicia.billing.roles.repository;

import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.RowMapper;

/** Shared column list and row mapping of the JDBC repositories of this package (every query aliases roles as {@code r}). */
final class RoleRows {

	static final String COLUMNS = "r.id, r.public_id, r.scope, r.tenant_id, r.name, r.description, r.is_system, "
			+ "r.created_at, r.updated_at, r.version";

	static final RowMapper<Role> MAPPER = (rs, rowNum) -> new Role(rs.getLong("id"), rs.getObject("public_id", UUID.class),
			PermissionScope.valueOf(rs.getString("scope")), rs.getObject("tenant_id", Long.class), rs.getString("name"),
			rs.getString("description"), rs.getBoolean("is_system"), instant(rs, "created_at"), instant(rs, "updated_at"),
			rs.getLong("version"));

	private RoleRows() {
	}

	static Instant instant(ResultSet rs, String column) throws SQLException {
		OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	/** Timestamps are bound as OffsetDateTime: both the PostgreSQL and the H2 driver accept it (an Instant is not portable). */
	static OffsetDateTime param(Instant instant) {
		return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
	}
}
