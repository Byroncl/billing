package com.kodicia.billing.users.service;

import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.auth.TenantUserLookup;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Per-request liveness check of the tenant portal: ONE statement that joins the user to its tenant and demands that both are
 * active and not blocked and that the tenant is the one the token claims. Never cached, so deactivating or blocking a user or
 * its tenant (or deleting the user) takes effect on the very next request. Returns the internal ids as well, because the
 * portal handlers scope every query to {@code tenantId} and the permission lookup is by {@code userId}: both come from this
 * live row, never from the request.
 */
@Component
class TenantUserAccess implements TenantUserLookup {

	private static final String LIVE = "select u.id, u.tenant_id from users u join tenants t on t.id = u.tenant_id "
			+ "where u.public_id = ? and t.public_id = ? and u.is_active = true and u.is_blocked = false "
			+ "and t.is_active = true and t.is_blocked = false";

	private final JdbcTemplate jdbc;

	TenantUserAccess(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<TenantPrincipal> findLive(UUID userPublicId, UUID tenantPublicId) {
		if (userPublicId == null || tenantPublicId == null) {
			return Optional.empty();
		}
		List<TenantPrincipal> rows = jdbc.query(LIVE,
				(rs, i) -> new TenantPrincipal(userPublicId, tenantPublicId, rs.getLong(1), rs.getLong(2)), userPublicId,
				tenantPublicId);
		return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
	}
}
