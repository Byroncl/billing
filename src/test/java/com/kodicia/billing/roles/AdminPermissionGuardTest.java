package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import com.kodicia.billing.auth.RequestPaths;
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
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The architecture guard of the platform permissions (plain JUnit, no new dependency, no new Spring context: it reuses the
 * {@link TransactionsTestSupport} context only to read the application's real handler mappings). The rule itself lives in
 * {@link AdminPermissionGuard}; here it is applied to the REAL application (must report nothing) and to deliberately wrong
 * fixtures (must report them), so a guard that silently stopped looking would fail the build too.
 */
public class AdminPermissionGuardTest extends TransactionsTestSupport {

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mapping;
	@Autowired
	PermissionCatalog catalog;

	private Set<String> platformCodes() {
		return catalog.permissions().stream().filter(p -> p.scope() == PermissionScope.PLATFORM).map(PermissionDef::code)
				.collect(Collectors.toSet());
	}

	// ---------------------------------------------------------------------------------------------- fixtures

	/** Deliberately WRONG: an admin handler with no annotation. */
	static class UnannotatedFixture {
		@GetMapping("/api/v1/admin/fixture")
		public void forgotten() {
		}
	}

	/** Deliberately WRONG: an admin handler with a code that is not in the PLATFORM catalog (it exists for TENANT only). */
	static class WrongCodeFixture {
		@RequiresPermission("webhooks:read")
		@GetMapping("/api/v1/tenants/fixture")
		public void tenantOnlyCode() {
		}

		@RequiresPermission("nonsense:read")
		@GetMapping("/api/v1/platform-users/fixture")
		public void unknownCode() {
		}
	}

	/** Compliant, and handlers that are not admin handlers at all. */
	static class CompliantFixture {
		@RequiresPermission("tenants:read")
		@GetMapping("/api/v1/tenants/fixture")
		public void annotated() {
		}

		@GetMapping("/api/v1/merchant/fixture")
		public void notAdmin() {
		}

		@PostMapping("/api/v1/tenant/me")
		public void futureTenantPortal() {
		}
	}

	static class LookAlikeFixture {
		@GetMapping("/api/v1/tenantsX/deep")
		public void tenantsLookAlike() {
		}

		@GetMapping("/api/v1/admin-not/reports")
		public void adminLookAlike() {
		}

		@GetMapping("/API/V1/Platform-Users")
		public void upperCase() {
		}

		@GetMapping("/api/v1/{area}/anything")
		public void wildcardSegment() {
		}

		@GetMapping("/api/**")
		public void doubleStar() {
		}

		@GetMapping("/**")
		public void catchAll() {
		}

		@GetMapping("/api/v1/gate*/x")
		public void partialWildcard() {
		}
	}

	private static Map<RequestMappingInfo, HandlerMethod> mappingsOf(Object bean) {
		Map<RequestMappingInfo, HandlerMethod> map = new LinkedHashMap<>();
		for (java.lang.reflect.Method m : bean.getClass().getDeclaredMethods()) {
			if (!m.isAnnotationPresent(PostMapping.class) && !m.isAnnotationPresent(GetMapping.class)) {
				continue; // synthetic members (coverage agents)
			}
			String path = m.isAnnotationPresent(PostMapping.class) ? m.getAnnotation(PostMapping.class).value()[0]
					: m.getAnnotation(GetMapping.class).value()[0];
			HttpMethod method = m.isAnnotationPresent(PostMapping.class) ? HttpMethod.POST : HttpMethod.GET;
			map.put(RequestMappingInfo.paths(path).methods(org.springframework.web.bind.annotation.RequestMethod.valueOf(method.name()))
					.build(), new HandlerMethod(bean, m));
		}
		return map;
	}

	// ---------------------------------------------------------------------------------------------- the real application

	@Test
	void everyAdminHandlerOfTheRealApplicationCarriesAValidPlatformPermission() {
		Map<RequestMappingInfo, HandlerMethod> real = mapping.getHandlerMethods();
		assertThat(real).as("the real mappings are visible to the guard").isNotEmpty();
		assertThat(AdminPermissionGuard.violations(real, platformCodes())).isEmpty();
	}

	@Test
	void theGuardReallySeesTheAdminControllers() {
		long admin = mapping.getHandlerMethods().keySet().stream().map(AdminPermissionGuard::patternsOf)
				.filter(p -> p.stream().anyMatch(AdminPermissionGuard::mayFallUnderAnAdminPrefix)).count();
		assertThat(admin).as("handlers under the admin prefixes that the guard checks").isGreaterThanOrEqualTo(60);
		// and it does not claim the merchant, checkout, login or webhook handlers
		long other = mapping.getHandlerMethods().keySet().stream().map(AdminPermissionGuard::patternsOf)
				.filter(p -> p.stream().anyMatch(s -> s.startsWith("/api/v1/merchant") || s.startsWith("/api/v1/checkout")
						|| s.startsWith("/api/v1/auth") || s.startsWith("/api/v1/webhooks")))
				.filter(p -> p.stream().anyMatch(AdminPermissionGuard::mayFallUnderAnAdminPrefix)).count();
		assertThat(other).isZero();
	}

	@Test
	void everyCodeInUseIsAPlatformCatalogCode() {
		Set<String> used = AdminPermissionGuard.codesUsed(mapping.getHandlerMethods());
		assertThat(used).isNotEmpty();
		assertThat(platformCodes()).containsAll(used);
		used.forEach(code -> assertThat(PermissionDef.CODE_PATTERN.matcher(code).matches()).as(code).isTrue());
	}

	@Test
	void theDefaultCatalogCodesUsedHaveNoTenantOnlyCode() {
		// a code that exists only for TENANT (webhooks:*) must never (refunds:* became a PLATFORM code too in T35b) guard an admin handler
		Set<String> used = AdminPermissionGuard.codesUsed(mapping.getHandlerMethods());
		assertThat(used).doesNotContain("webhooks:read", "webhooks:write");
	}

	// ---------------------------------------------------------------------------------------------- the fixtures prove the guard

	@Test
	void anUnannotatedFixtureUnderAnAdminPrefixIsReported() {
		List<String> violations = AdminPermissionGuard.violations(mappingsOf(new UnannotatedFixture()), platformCodes());
		assertThat(violations).hasSize(1);
		assertThat(violations.get(0)).contains("missing @RequiresPermission").contains("UnannotatedFixture#forgotten")
				.contains("/api/v1/admin/fixture");
	}

	@Test
	void aCodeThatIsNotInThePlatformCatalogIsReported() {
		List<String> violations = AdminPermissionGuard.violations(mappingsOf(new WrongCodeFixture()), platformCodes());
		assertThat(violations).hasSize(2);
		assertThat(violations).anyMatch(v -> v.contains("'webhooks:read'")).anyMatch(v -> v.contains("'nonsense:read'"));
	}

	@Test
	void aCompliantFixtureAndNonAdminHandlersAreNotReported() {
		assertThat(AdminPermissionGuard.violations(mappingsOf(new CompliantFixture()), platformCodes())).isEmpty();
	}

	@Test
	void lookAlikeAndWildcardMappingsAreTreatedAsAdminHandlers() {
		List<String> violations = AdminPermissionGuard.violations(mappingsOf(new LookAlikeFixture()), platformCodes());
		assertThat(violations).hasSize(7);
		assertThat(violations).allMatch(v -> v.startsWith("missing @RequiresPermission"));
	}

	@Test
	void theGuardAgreesWithTheAuthenticationFilterOnLiteralSpellings() {
		List<String> literals = List.of("/api/v1/tenants", "/api/v1/tenants/x", "/api/v1/tenantsx", "/api/v1/tenants-not",
				"/API/V1/Tenants/x", "/api/v1/gateways", "/api/v1/gatewaysx/y", "/api/v1/platform-users/1",
				"/api/v1/admin", "/api/v1/admin/reports/summary", "/api/v1/admin-not/reports", "/api/v1/administrator",
				"/api/v1/auth/platform/login", "/api/v1/merchant/transactions", "/api/v1/checkout/session",
				"/api/v1/tenant/me", "/api/v1/webhooks/payphone/x", "/api/v1", "/api/v1/", "/", "/v3/api-docs/admin");
		for (String path : literals) {
			boolean filter = PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream()
					.anyMatch(prefix -> RequestPaths.isUnderOrPrefixedBy(new MockHttpServletRequest("GET", path), prefix));
			assertThat(AdminPermissionGuard.mayFallUnderAnAdminPrefix(path)).as(path).isEqualTo(filter);
		}
	}

	@Test
	void theCatalogOfThisApplicationHasPlatformCodesSoTheGuardIsMeaningful() {
		assertThat(PermissionCatalog.defaults().permissions().stream().filter(p -> p.scope() == PermissionScope.PLATFORM))
				.isNotEmpty();
	}
}
