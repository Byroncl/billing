package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.roles.domain.SystemRoles;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The code-defined catalog: the single place that lists permissions and the sets of the eight system roles. */
class PermissionCatalogTest {

	private final PermissionCatalog catalog = PermissionCatalog.defaults();

	private Set<String> codes(PermissionScope scope) {
		return catalog.permissions().stream().filter(p -> p.scope() == scope).map(PermissionDef::code)
				.collect(Collectors.toSet());
	}

	private Set<String> granted(PermissionScope scope, String name) {
		SystemRoleDef role = catalog.systemRoles().stream().filter(r -> r.scope() == scope && r.name().equals(name))
				.findFirst().orElseThrow();
		return catalog.codesGrantedTo(role);
	}

	@Test
	void platformCatalogIsTheInitialSet() {
		assertThat(codes(PermissionScope.PLATFORM)).containsExactlyInAnyOrder("tenants:read", "tenants:write",
				"users:read", "users:write", "apikeys:read", "apikeys:write", "gateways:read", "gateways:write",
				"settings:read", "settings:write", "limits:read", "limits:write", "transactions:read", "reports:read",
				"platform-users:read", "platform-users:write", "roles:read", "roles:write", "crypto:read", "crypto:rotate",
				"ops:read", "ops:write", "audit:read", "refunds:read", "refunds:write");
	}

	@Test
	void tenantCatalogIsTheInitialSet() {
		assertThat(codes(PermissionScope.TENANT)).containsExactlyInAnyOrder("transactions:read", "reports:read",
				"apikeys:read", "apikeys:write", "webhooks:read", "webhooks:write", "settings:read", "settings:write",
				"users:read", "users:write", "roles:read", "roles:write", "refunds:read", "refunds:write");
	}

	@Test
	void theSameCodeMayExistInBothScopesButNeverTwiceInOne() {
		assertThat(codes(PermissionScope.PLATFORM)).contains("transactions:read");
		assertThat(codes(PermissionScope.TENANT)).contains("transactions:read");
		List<String> keys = catalog.permissions().stream().map(p -> p.scope() + "/" + p.code()).toList();
		assertThat(keys).doesNotHaveDuplicates();
	}

	@Test
	void everyCodeMatchesThePatternAndEveryDescriptionIsFixedEnglishText() {
		assertThat(catalog.permissions()).allSatisfy(p -> {
			assertThat(p.code()).matches("[a-z-]+:[a-z-]+");
			assertThat(p.description()).isNotBlank().hasSizeLessThanOrEqualTo(255).matches("[\\x20-\\x7E]+");
		});
		assertThat(catalog.permissions().stream().map(PermissionDef::description).collect(Collectors.toSet()))
				.as("descriptions are distinct per permission scope").hasSizeGreaterThan(20);
	}

	@Test
	void permissionDefinitionsRejectABadCodeOrDescription() {
		for (String bad : new String[] { "Tenants:read", "tenants", "tenants:", ":read", "tenants:read:x", "tenants read",
				"tenants:Read", "tenants:read2", "", "a:b ", "ñ:read" }) {
			assertThatThrownBy(() -> new PermissionDef(PermissionScope.PLATFORM, bad, "text"))
					.as(bad).isInstanceOf(IllegalArgumentException.class);
		}
		assertThatThrownBy(() -> new PermissionDef(PermissionScope.PLATFORM, "a:b", " "))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PermissionDef(PermissionScope.PLATFORM, "a:b", "x".repeat(256)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PermissionDef(null, "a:b", "text")).isInstanceOf(RuntimeException.class);
		assertThat(new PermissionDef(PermissionScope.TENANT, "a-b:c-d", "text").code()).isEqualTo("a-b:c-d");
	}

	@Test
	void thereAreEightSystemRolesWithFixedDistinctIds() {
		assertThat(catalog.systemRoles()).extracting(r -> r.scope() + "/" + r.name()).containsExactlyInAnyOrder(
				"PLATFORM/SUPER_ADMIN", "PLATFORM/SUPPORT", "PLATFORM/FINANCE", "PLATFORM/READ_ONLY", "TENANT/OWNER",
				"TENANT/ADMIN", "TENANT/FINANCE", "TENANT/VIEWER");
		assertThat(catalog.systemRoles().stream().map(SystemRoleDef::publicId).collect(Collectors.toSet())).hasSize(8);
		assertThat(catalog.systemRoles()).allSatisfy(r -> assertThat(r.description()).isNotBlank());
		assertThat(SystemRoles.PLATFORM_SUPER_ADMIN.toString()).isEqualTo("00000000-0000-4000-8000-00000000a001");
		assertThat(SystemRoles.TENANT_VIEWER.toString()).isEqualTo("00000000-0000-4000-8000-00000000b004");
	}

	@Test
	void platformSystemRolesGrantExactlyTheirSets() {
		Set<String> platform = codes(PermissionScope.PLATFORM);
		assertThat(granted(PermissionScope.PLATFORM, "SUPER_ADMIN")).isEqualTo(platform);
		Set<String> reads = platform.stream().filter(c -> c.endsWith(":read")).collect(Collectors.toSet());
		assertThat(granted(PermissionScope.PLATFORM, "READ_ONLY")).isEqualTo(reads);
		Set<String> support = new HashSet<>(reads);
		support.add("ops:write");
		assertThat(granted(PermissionScope.PLATFORM, "SUPPORT")).isEqualTo(support);
		assertThat(granted(PermissionScope.PLATFORM, "FINANCE")).containsExactlyInAnyOrder("transactions:read", "refunds:read", "refunds:write",
				"reports:read");
	}

	@Test
	void tenantSystemRolesGrantExactlyTheirSets() {
		Set<String> tenant = codes(PermissionScope.TENANT);
		assertThat(granted(PermissionScope.TENANT, "OWNER")).isEqualTo(tenant);
		Set<String> admin = new HashSet<>(tenant);
		admin.remove("roles:write");
		assertThat(granted(PermissionScope.TENANT, "ADMIN")).isEqualTo(admin);
		assertThat(granted(PermissionScope.TENANT, "FINANCE")).containsExactlyInAnyOrder("transactions:read",
				"reports:read", "refunds:read", "refunds:write");
		assertThat(granted(PermissionScope.TENANT, "VIEWER"))
				.isEqualTo(tenant.stream().filter(c -> c.endsWith(":read")).collect(Collectors.toSet()));
	}

	@Test
	void aRoleOnlyEverGrantsPermissionsOfItsOwnScope() {
		// "tenants:write" exists only in the platform catalog: no tenant role may receive it
		for (SystemRoleDef role : catalog.systemRoles()) {
			Set<String> own = codes(role.scope());
			assertThat(catalog.codesGrantedTo(role)).isSubsetOf(own);
		}
		assertThat(granted(PermissionScope.TENANT, "OWNER")).doesNotContain("tenants:write", "ops:write");
	}

	@Test
	void superAdminAndOwnerPickUpNewPermissionsAutomatically() {
		PermissionCatalog extended = catalog.with(new PermissionDef(PermissionScope.PLATFORM, "zz-new:run", "New."))
				.with(new PermissionDef(PermissionScope.PLATFORM, "zz-new:read", "New read."))
				.with(new PermissionDef(PermissionScope.TENANT, "zz-new:run", "New tenant."));
		SystemRoleDef superAdmin = extended.systemRoles().stream().filter(r -> r.name().equals("SUPER_ADMIN")).findFirst()
				.orElseThrow();
		assertThat(extended.codesGrantedTo(superAdmin)).contains("zz-new:run", "zz-new:read");
		SystemRoleDef readOnly = extended.systemRoles().stream()
				.filter(r -> r.scope() == PermissionScope.PLATFORM && r.name().equals("READ_ONLY")).findFirst().orElseThrow();
		assertThat(extended.codesGrantedTo(readOnly)).contains("zz-new:read").doesNotContain("zz-new:run");
		SystemRoleDef owner = extended.systemRoles().stream().filter(r -> r.name().equals("OWNER")).findFirst().orElseThrow();
		assertThat(extended.codesGrantedTo(owner)).contains("zz-new:run");
		assertThat(extended.codesGrantedTo(superAdmin)).as("the tenant code is not a platform grant").hasSize(
				codes(PermissionScope.PLATFORM).size() + 2);
	}

	@Test
	void withAndWithoutProduceNewCatalogsAndDoNotChangeTheOriginal() {
		int before = catalog.permissions().size();
		PermissionCatalog smaller = catalog.without(PermissionScope.PLATFORM, "tenants:read");
		assertThat(smaller.permissions()).hasSize(before - 1);
		assertThat(smaller.find(PermissionScope.PLATFORM, "tenants:read")).isEmpty();
		assertThat(smaller.find(PermissionScope.TENANT, "transactions:read")).isPresent();
		assertThat(catalog.permissions()).hasSize(before);
		assertThat(catalog.find(PermissionScope.PLATFORM, "tenants:read")).isPresent();
	}
}
