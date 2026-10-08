package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.TenantContext;
import com.kodicia.billing.auth.TenantPrincipal;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.transactions.TenantPortalTestSupport;
import com.kodicia.billing.users.domain.User;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The tenant permission enforcement on the real stack (H2; PostgreSQL through {@code PgTenantPortalHttpTest} and the Pg
 * contexts): ONE statement per request, no cache, fail closed, empty permission tables, and deny by default proved with a
 * handler registered at run time under the tenant prefix that carries no annotation. Same Spring context as every other
 * {@code TransactionsTestSupport} class (no new context).
 */
public class TenantPermissionEnforcementHttpTest extends TenantPortalTestSupport {

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mapping;
	@Autowired
	RoleService roleService;
	@Autowired
	DataSource dataSource;

	/** Deliberately WRONG handlers, registered only for the duration of one test. */
	static class RuntimeFixtures {
		@ResponseBody
		public String forgotten() {
			return "the handler ran";
		}

		@ResponseBody
		@AuthenticatedOnly
		public String openToAnyone() {
			return "authenticated only";
		}
	}

	private void register(String path, String method) throws Exception {
		Method m = RuntimeFixtures.class.getMethod(method);
		RequestMappingInfo info = RequestMappingInfo.paths(path).methods(org.springframework.web.bind.annotation.RequestMethod.GET)
				.options(mapping.getBuilderConfiguration()).build();
		mapping.registerMapping(info, new RuntimeFixtures(), m);
	}

	private void unregister(String path) {
		RequestMappingInfo info = RequestMappingInfo.paths(path).methods(org.springframework.web.bind.annotation.RequestMethod.GET)
				.options(mapping.getBuilderConfiguration()).build();
		mapping.unregisterMapping(info);
	}

	private TenantPermissionEnforcementFilter filterOver(CountingJdbcTemplate template) {
		EffectivePermissionService counting = new EffectivePermissionService(new RoleAssignmentRepository(template));
		return new TenantPermissionEnforcementFilter(() -> mapping, () -> counting);
	}

	private MockHttpServletRequest authenticated(Tenant tenant, User user, String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setAttribute(TenantContext.ATTRIBUTE,
				new TenantPrincipal(user.getPublicId(), tenant.getPublicId(), user.getId(), tenant.getId()));
		return request;
	}

	@Test
	void anUnannotatedHandlerUnderTheTenantPrefixIsDeniedByDefaultAndNeverRuns() throws Exception {
		Account acme = account();
		User owner = tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER);
		String path = PORTAL + "/fixture-forgotten";
		register(path, "forgotten");
		try {
			http.perform(get(path).header("Authorization", bearerOf(owner, acme.tenant()))).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.detail").value("The required permission is missing."))
					.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		}
		finally {
			unregister(path);
		}
		// and once it is gone the path is simply unmapped again
		http.perform(get(path).header("Authorization", bearerOf(owner, acme.tenant()))).andExpect(status().isNotFound());
	}

	@Test
	void theExplicitAuthenticatedOnlyMarkerLetsAnyAuthenticatedUserThroughEvenWithNoRole() throws Exception {
		Account acme = account();
		User nobody = tenantUser(acme.tenant());
		String path = PORTAL + "/fixture-open";
		register(path, "openToAnyone");
		try {
			http.perform(get(path).header("Authorization", bearerOf(nobody, acme.tenant()))).andExpect(status().isOk());
			http.perform(get(path)).andExpect(status().isUnauthorized());
		}
		finally {
			unregister(path);
		}
	}

	@Test
	void theLookupIsOneStatementPerRequestForTwoRolesAndTwentyRoles() throws Exception {
		Account acme = account();
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		TenantPermissionEnforcementFilter filter = filterOver(template);

		User two = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER, SystemRoles.TENANT_FINANCE);
		template.reset();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(authenticated(acme.tenant(), two, PORTAL + "/transactions"), new MockHttpServletResponse(), chain);
		assertThat(chain.getRequest()).as("two roles: allowed").isNotNull();
		assertThat(template.statements()).as("two roles").hasSize(1);

		User twenty = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);
		for (int i = 0; i < 19; i++) {
			Role role = roleService.createCustomRole(PermissionScope.TENANT, acme.tenant().getId(), "bulk-" + i + "-" + UUID.randomUUID(),
					null, Set.of("transactions:read", "reports:read"));
			roleAssignments.assignTenantUserRole(twenty.getId(), role.publicId());
		}
		assertThat(roleAssignments.rolesOfTenantUser(twenty.getId())).hasSize(20);
		template.reset();
		chain = new MockFilterChain();
		filter.doFilter(authenticated(acme.tenant(), twenty, PORTAL + "/transactions"), new MockHttpServletResponse(), chain);
		assertThat(chain.getRequest()).as("twenty roles: allowed").isNotNull();
		assertThat(template.statements()).as("twenty roles").hasSize(1);

		// a denied request costs the same one statement; an unmapped path and an authenticated-only one cost none
		User nobody = tenantUser(acme.tenant());
		template.reset();
		MockHttpServletResponse denied = new MockHttpServletResponse();
		filter.doFilter(authenticated(acme.tenant(), nobody, PORTAL + "/transactions"), denied, new MockFilterChain());
		assertThat(denied.getStatus()).isEqualTo(403);
		assertThat(template.statements()).hasSize(1);
		template.reset();
		filter.doFilter(authenticated(acme.tenant(), nobody, PORTAL + "/nothing-here"), new MockHttpServletResponse(), new MockFilterChain());
		assertThat(template.statements()).isEmpty();
		filter.doFilter(authenticated(acme.tenant(), nobody, PORTAL + "/me"), new MockHttpServletResponse(), new MockFilterChain());
		assertThat(template.statements()).as("/me needs authentication only").isEmpty();
	}

	@Test
	void theLookupIsNeverCachedARemovalIsSeenByTheVeryNextCall() throws Exception {
		Account acme = account();
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		TenantPermissionEnforcementFilter filter = filterOver(template);
		User user = tenantUser(acme.tenant(), SystemRoles.TENANT_VIEWER);

		for (int i = 0; i < 3; i++) {
			MockFilterChain chain = new MockFilterChain();
			filter.doFilter(authenticated(acme.tenant(), user, PORTAL + "/transactions"), new MockHttpServletResponse(), chain);
			assertThat(chain.getRequest()).isNotNull();
		}
		roleAssignments.unassignTenantUserRole(user.getId(), SystemRoles.TENANT_VIEWER);
		MockHttpServletResponse denied = new MockHttpServletResponse();
		filter.doFilter(authenticated(acme.tenant(), user, PORTAL + "/transactions"), denied, new MockFilterChain());
		assertThat(denied.getStatus()).isEqualTo(403);
	}

	@Test
	void aDatabaseOutageOnTheLookupIs503AndNeverAllows() throws Exception {
		Account acme = account();
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		TenantPermissionEnforcementFilter filter = filterOver(template);
		User owner = tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER);
		template.failWith(new DataAccessResourceFailureException("connection refused: jdbc:postgresql://secret-host/billing"));

		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(authenticated(acme.tenant(), owner, PORTAL + "/transactions"), response, chain);

		assertThat(chain.getRequest()).isNull();
		assertThat(response.getStatus()).isEqualTo(503);
		assertThat(response.getHeader("Retry-After")).isEqualTo("5");
		assertThat(response.getContentAsString()).doesNotContain("secret-host");

		template.recover();
		chain = new MockFilterChain();
		filter.doFilter(authenticated(acme.tenant(), owner, PORTAL + "/transactions"), new MockHttpServletResponse(), chain);
		assertThat(chain.getRequest()).as("recovers with the database").isNotNull();
	}

	@Test
	void withEveryPermissionAndRoleTableEmptyEveryPermissionedEndpointIs403ButMeStillAnswers() throws Exception {
		Account acme = account();
		User owner = tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER);
		String auth = bearerOf(owner, acme.tenant());
		sql.update("delete from platform_user_roles");
		sql.update("delete from user_roles");
		sql.update("delete from role_permissions");
		sql.update("delete from roles");
		sql.update("delete from permissions");

		for (String uri : new String[] { PORTAL + "/transactions", PORTAL + "/reports/summary",
				PORTAL + "/transactions/" + UUID.randomUUID(), PORTAL + "/transactions/" + UUID.randomUUID() + "/events" }) {
			http.perform(get(uri).header("Authorization", auth)).andExpect(status().isForbidden());
		}
		http.perform(get(PORTAL + "/me").header("Authorization", auth)).andExpect(status().isOk())
				.andExpect(jsonPath("$.permissions").isEmpty()).andExpect(jsonPath("$.roles").isEmpty());
	}

	@Test
	void whileTheCatalogSyncHasNotRunNobodyIsAllowed() throws Exception {
		Account acme = account();
		User owner = tenantUser(acme.tenant(), SystemRoles.TENANT_OWNER);
		String auth = bearerOf(owner, acme.tenant());
		http.perform(get(PORTAL + "/transactions").header("Authorization", auth)).andExpect(status().isOk());

		sql.update("delete from role_permissions");
		sql.update("delete from permissions");

		http.perform(get(PORTAL + "/transactions").header("Authorization", auth)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("transactions:read"));
	}
}
