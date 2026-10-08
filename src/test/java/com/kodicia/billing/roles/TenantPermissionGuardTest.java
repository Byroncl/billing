package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import com.kodicia.billing.auth.RequestPaths;
import com.kodicia.billing.auth.TenantAuthenticationFilter;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.transactions.TransactionsTestSupport;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The architecture guard of the tenant portal (plain JUnit, no new Spring context: it reuses the
 * {@link TransactionsTestSupport} context only to read the application's real handler mappings). It FAILS THE BUILD when a
 * handler under {@code /api/v1/tenant} has neither {@link RequiresPermission} nor {@link AuthenticatedOnly}, has both, or
 * uses a code that is not in the TENANT catalog. The rule is {@link TenantPermissionGuard}; here it runs over the REAL
 * application (must report nothing) and over deliberately wrong fixtures (must report them), so a guard that silently
 * stopped looking would fail too. Anyone adding a tenant endpoint (for example the refund ones) is held to it.
 */
public class TenantPermissionGuardTest extends TransactionsTestSupport {

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mapping;
	@Autowired
	PermissionCatalog catalog;

	private Set<String> tenantCodes() {
		return catalog.permissions().stream().filter(p -> p.scope() == PermissionScope.TENANT).map(PermissionDef::code)
				.collect(Collectors.toSet());
	}

	// ---------------------------------------------------------------------------------------------- fixtures

	/** Deliberately WRONG: a tenant handler with no annotation at all. */
	static class UnannotatedFixture {
		@GetMapping("/api/v1/tenant/fixture")
		public void forgotten() {
		}
	}

	/** Deliberately WRONG: codes that are not TENANT catalog codes (a PLATFORM-only code and an unknown one). */
	static class WrongCodeFixture {
		@RequiresPermission("tenants:read")
		@GetMapping("/api/v1/tenant/platform-code")
		public void platformOnlyCode() {
		}

		@RequiresPermission("nonsense:read")
		@GetMapping("/api/v1/tenant/unknown-code")
		public void unknownCode() {
		}
	}

	/** Deliberately WRONG: both markers. */
	static class BothFixture {
		@RequiresPermission("reports:read")
		@AuthenticatedOnly
		@GetMapping("/api/v1/tenant/both")
		public void both() {
		}
	}

	/** Compliant, and handlers that are not tenant handlers at all. */
	static class CompliantFixture {
		@RequiresPermission("transactions:read")
		@GetMapping("/api/v1/tenant/fixture-ok")
		public void annotated() {
		}

		@AuthenticatedOnly
		@GetMapping("/api/v1/tenant/fixture-me")
		public void authenticatedOnly() {
		}

		@GetMapping("/api/v1/merchant/fixture")
		public void notTenant() {
		}

		@RequiresPermission("tenants:read")
		@GetMapping("/api/v1/tenants/fixture")
		public void adminHandlerWithAPlatformCode() {
		}
	}

	static class WildcardAndLookAlikeFixture {
		@GetMapping("/api/v1/{area}/anything")
		public void wildcardSegment() {
		}

		@GetMapping("/api/**")
		public void doubleStar() {
		}

		@GetMapping("/**")
		public void catchAll() {
		}

		@GetMapping("/API/V1/Tenant/Upper")
		public void upperCase() {
		}

		@GetMapping("/api/v1/tenant*/x")
		public void partialWildcard() {
		}
	}

	static class LookAlikeFixture {
		@GetMapping("/api/v1/tenantX/deep")
		public void tenantLookAlike() {
		}

		@GetMapping("/api/v1/tenant-portal")
		public void dashed() {
		}
	}

	private static Map<RequestMappingInfo, HandlerMethod> mappingsOf(Object bean) {
		Map<RequestMappingInfo, HandlerMethod> map = new LinkedHashMap<>();
		for (java.lang.reflect.Method m : bean.getClass().getDeclaredMethods()) {
			if (!m.isAnnotationPresent(GetMapping.class)) {
				continue; // synthetic members (coverage agents)
			}
			map.put(RequestMappingInfo.paths(m.getAnnotation(GetMapping.class).value()[0])
					.methods(org.springframework.web.bind.annotation.RequestMethod.GET).build(), new HandlerMethod(bean, m));
		}
		return map;
	}

	// ---------------------------------------------------------------------------------------------- the real application

	@Test
	void everyTenantHandlerOfTheRealApplicationIsAnnotatedWithATenantCodeOrTheAuthenticatedOnlyMarker() {
		Map<RequestMappingInfo, HandlerMethod> real = mapping.getHandlerMethods();
		assertThat(real).as("the real mappings are visible to the guard").isNotEmpty();
		assertThat(TenantPermissionGuard.violations(real, tenantCodes())).isEmpty();
	}

	@Test
	void theGuardReallySeesTheTenantControllers() {
		long tenant = mapping.getHandlerMethods().keySet().stream().map(AdminPermissionGuard::patternsOf)
				.filter(p -> p.stream().anyMatch(TenantPermissionGuard::mayFallUnderTheTenantPrefix)).count();
		assertThat(tenant).as("handlers under /api/v1/tenant that the guard checks").isGreaterThanOrEqualTo(5);
		// it does not claim the admin, merchant, checkout, login or webhook handlers
		long other = mapping.getHandlerMethods().keySet().stream().map(AdminPermissionGuard::patternsOf)
				.filter(p -> p.stream().anyMatch(s -> s.startsWith("/api/v1/merchant") || s.startsWith("/api/v1/checkout")
						|| s.startsWith("/api/v1/auth") || s.startsWith("/api/v1/webhooks") || s.startsWith("/api/v1/tenants")
						|| s.startsWith("/api/v1/admin") || s.startsWith("/api/v1/gateways") || s.startsWith("/api/v1/platform-users")))
				.filter(p -> p.stream().anyMatch(TenantPermissionGuard::mayFallUnderTheTenantPrefix)).count();
		assertThat(other).isZero();
	}

	@Test
	void everyCodeInUseIsATenantCatalogCodeAndTheAdminGuardStillSeesNoTenantHandler() {
		Set<String> used = TenantPermissionGuard.codesUsed(mapping.getHandlerMethods());
		assertThat(used).contains("transactions:read", "reports:read");
		assertThat(tenantCodes()).containsAll(used);
		used.forEach(code -> assertThat(PermissionDef.CODE_PATTERN.matcher(code).matches()).as(code).isTrue());
		assertThat(mapping.getHandlerMethods().keySet().stream().map(AdminPermissionGuard::patternsOf)
				.filter(p -> p.stream().anyMatch(s -> s.startsWith("/api/v1/tenant/") || s.equals("/api/v1/tenant")))
				.filter(p -> p.stream().anyMatch(AdminPermissionGuard::mayFallUnderAnAdminPrefix)).count()).isZero();
	}

	@Test
	void theMeEndpointIsExplicitlyDeclaredAuthenticatedOnly() {
		long marked = mapping.getHandlerMethods().entrySet().stream()
				.filter(e -> e.getValue().hasMethodAnnotation(AuthenticatedOnly.class)).count();
		assertThat(marked).as("only the authenticated-only handlers of the tenant prefix carry the marker").isEqualTo(
				mapping.getHandlerMethods().entrySet().stream()
						.filter(e -> e.getValue().hasMethodAnnotation(AuthenticatedOnly.class))
						.filter(e -> AdminPermissionGuard.patternsOf(e.getKey()).stream().allMatch(s -> s.startsWith("/api/v1/tenant/")))
						.count());
		assertThat(marked).isGreaterThanOrEqualTo(1);
	}

	// ---------------------------------------------------------------------------------------------- the fixtures prove the guard

	@Test
	void anUnannotatedFixtureUnderTheTenantPrefixIsReported() {
		List<String> violations = TenantPermissionGuard.violations(mappingsOf(new UnannotatedFixture()), tenantCodes());
		assertThat(violations).hasSize(1);
		assertThat(violations.get(0)).contains("missing @RequiresPermission or @AuthenticatedOnly")
				.contains("UnannotatedFixture#forgotten").contains("/api/v1/tenant/fixture");
	}

	@Test
	void aCodeThatIsNotInTheTenantCatalogIsReported() {
		List<String> violations = TenantPermissionGuard.violations(mappingsOf(new WrongCodeFixture()), tenantCodes());
		assertThat(violations).hasSize(2);
		assertThat(violations).anyMatch(v -> v.contains("'tenants:read'")).anyMatch(v -> v.contains("'nonsense:read'"));
	}

	@Test
	void bothMarkersOnOneHandlerAreReported() {
		assertThat(TenantPermissionGuard.violations(mappingsOf(new BothFixture()), tenantCodes())).hasSize(1)
				.allMatch(v -> v.startsWith("both @RequiresPermission and @AuthenticatedOnly"));
	}

	@Test
	void aCompliantFixtureAndNonTenantHandlersAreNotReported() {
		assertThat(TenantPermissionGuard.violations(mappingsOf(new CompliantFixture()), tenantCodes())).isEmpty();
	}

	@Test
	void wildcardAndCaseVariantsAreTreatedAsTenantHandlers() {
		List<String> violations = TenantPermissionGuard.violations(mappingsOf(new WildcardAndLookAlikeFixture()), tenantCodes());
		assertThat(violations).hasSize(5);
		assertThat(violations).allMatch(v -> v.startsWith("missing @RequiresPermission or @AuthenticatedOnly"));
	}

	@Test
	void aLookAlikeThatNoAuthenticationFilterProtectsIsReported() {
		List<String> violations = TenantPermissionGuard.violations(mappingsOf(new LookAlikeFixture()), tenantCodes());
		assertThat(violations).hasSize(2).allMatch(v -> v.startsWith("look-alike of the tenant prefix"));
	}

	@Test
	void theGuardAgreesWithTheAuthenticationFilterOnLiteralSpellings() {
		List<String> literals = List.of("/api/v1/tenant", "/api/v1/tenant/", "/api/v1/tenant/me", "/api/v1/tenant/a/b",
				"/api/v1/Tenant/Me", "/api/v1/tenants", "/api/v1/tenants/x", "/api/v1/tenantsx", "/api/v1/gateways",
				"/api/v1/admin/x", "/api/v1/merchant/transactions", "/api/v1/auth/tenant/login", "/api/v1", "/");
		for (String path : literals) {
			boolean authFilter = TenantAuthenticationFilter.appliesTo(new MockHttpServletRequest("GET", path));
			assertThat(TenantPermissionGuard.mayFallUnderTheTenantPrefix(path)).as(path).isEqualTo(authFilter);
			boolean admin = PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream()
					.anyMatch(prefix -> RequestPaths.isUnderOrPrefixedBy(new MockHttpServletRequest("GET", path), prefix));
			assertThat(authFilter && admin).as("no path is claimed by both authentication filters: " + path).isFalse();
		}
	}

	@Test
	void theCatalogOfThisApplicationHasTenantCodesSoTheGuardIsMeaningful() {
		assertThat(PermissionCatalog.defaults().permissions().stream().filter(p -> p.scope() == PermissionScope.TENANT))
				.isNotEmpty();
	}
}
