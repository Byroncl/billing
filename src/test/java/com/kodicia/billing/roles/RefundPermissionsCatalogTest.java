package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * T35b: the PLATFORM permissions {@code refunds:read} and {@code refunds:write} are in the code catalog and the system roles
 * hold exactly the decided grants (the startup sync mirrors this into the database; the HTTP tests prove the database side).
 * Plain unit test: no Spring context.
 */
class RefundPermissionsCatalogTest {

	private final PermissionCatalog catalog = PermissionCatalog.defaults();

	private Set<String> grantsOf(PermissionScope scope, String role) {
		SystemRoleDef def = catalog.systemRoles().stream().filter(r -> r.scope() == scope && r.name().equals(role)).findFirst()
				.orElseThrow();
		return catalog.codesGrantedTo(def);
	}

	@Test
	void bothPlatformPermissionsAreInTheCatalog() {
		assertThat(catalog.find(PermissionScope.PLATFORM, "refunds:read")).isPresent();
		assertThat(catalog.find(PermissionScope.PLATFORM, "refunds:write")).isPresent();
		// the tenant ones were there since T40
		assertThat(catalog.find(PermissionScope.TENANT, "refunds:read")).isPresent();
		assertThat(catalog.find(PermissionScope.TENANT, "refunds:write")).isPresent();
	}

	@Test
	void platformSystemRolesHoldTheDecidedGrants() {
		assertThat(grantsOf(PermissionScope.PLATFORM, "SUPER_ADMIN")).contains("refunds:read", "refunds:write");
		assertThat(grantsOf(PermissionScope.PLATFORM, "FINANCE")).contains("refunds:read", "refunds:write")
				.contains("transactions:read", "reports:read");
		assertThat(grantsOf(PermissionScope.PLATFORM, "SUPPORT")).contains("refunds:read").doesNotContain("refunds:write");
		assertThat(grantsOf(PermissionScope.PLATFORM, "READ_ONLY")).contains("refunds:read").doesNotContain("refunds:write");
	}

	@Test
	void tenantSystemRolesAreUnchanged() {
		assertThat(grantsOf(PermissionScope.TENANT, "OWNER")).contains("refunds:read", "refunds:write");
		assertThat(grantsOf(PermissionScope.TENANT, "ADMIN")).contains("refunds:read", "refunds:write");
		assertThat(grantsOf(PermissionScope.TENANT, "FINANCE")).contains("refunds:read", "refunds:write");
		assertThat(grantsOf(PermissionScope.TENANT, "VIEWER")).contains("refunds:read").doesNotContain("refunds:write");
	}
}
