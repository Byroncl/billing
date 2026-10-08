package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.auth.PlatformContext;
import com.kodicia.billing.auth.PlatformPrincipal;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoleDef;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.repository.RoleAssignmentRepository;
import com.kodicia.billing.roles.service.EffectivePermissionService;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.transactions.TransactionsTestSupport;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The platform permission enforcement end to end on the real stack (H2; the PostgreSQL group runs the same filter through
 * the existing Pg contexts of the admin tests). Reuses the {@link TransactionsTestSupport} context: no new Spring
 * context. Users are created with their roles through the role services and get plain tokens ({@code plainTokenFor}), so
 * the seeded-admin convenience of the older tests never masks a missing permission.
 */
@ExtendWith(OutputCaptureExtension.class)
public class PermissionEnforcementHttpTest extends TransactionsTestSupport {

	private static final String DENIED = "The required permission is missing.";

	@Autowired
	MockMvc http;
	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mapping;
	@Autowired
	PlatformUserRepository platformUsers;
	@Autowired
	AccessTokenService accessTokens;
	@Autowired
	PasswordEncoder encoder;
	@Autowired
	RoleAssignmentService assignments;
	@Autowired
	RoleService roleService;
	@Autowired
	EffectivePermissionService effective;
	@Autowired
	PermissionCatalog catalog;
	@Autowired
	DataSource dataSource;
	// TransactionsTestSupport keeps its fields package-private (another package): this class's own handle
	@Autowired
	org.springframework.jdbc.core.JdbcTemplate jdbc;

	private final ObjectMapper json = new ObjectMapper();
	private AdminTokens tokens;

	@BeforeEach
	void helpers() {
		tokens = new AdminTokens(platformUsers, accessTokens, encoder, assignments);
	}

	// ---------------------------------------------------------------------------------------------- helpers

	private PlatformUser newUser(UUID... systemRoles) {
		PlatformUser user = platformUsers
				.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		for (UUID role : systemRoles) {
			assignments.assignPlatformRole(user.getId(), role);
		}
		return user;
	}

	private String bearer(PlatformUser user) {
		return "Bearer " + tokens.plainTokenFor(user);
	}

	private record Endpoint(HttpMethod method, String uri, String required) {
		@Override
		public String toString() {
			return method + " " + uri + " [" + required + "]";
		}
	}

	/** Every handler under an admin prefix of the REAL application, one entry per (path pattern, HTTP method). */
	private List<Endpoint> adminEndpoints() {
		List<Endpoint> endpoints = new ArrayList<>();
		for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mapping.getHandlerMethods().entrySet()) {
			RequiresPermission annotation = e.getValue().getMethodAnnotation(RequiresPermission.class);
			for (String pattern : AdminPermissionGuard.patternsOf(e.getKey())) {
				if (!AdminPermissionGuard.mayFallUnderAnAdminPrefix(pattern)) {
					continue;
				}
				assertThat(annotation).as(pattern).isNotNull();
				String uri = pattern.replaceAll("\\{[^/]+}", UUID.randomUUID().toString());
				for (org.springframework.web.bind.annotation.RequestMethod m : e.getKey().getMethodsCondition().getMethods()) {
					endpoints.add(new Endpoint(HttpMethod.valueOf(m.name()), uri, annotation.value()));
				}
			}
		}
		assertThat(endpoints).hasSizeGreaterThanOrEqualTo(60);
		return endpoints;
	}

	private ResultActions call(Endpoint endpoint, String authorization) throws Exception {
		MockHttpServletRequestBuilder builder = request(endpoint.method(), endpoint.uri()).header("Authorization", authorization);
		return http.perform(builder);
	}

	private JsonNode bodyOf(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private Set<String> codesOf(UUID systemRole) {
		SystemRoleDef def = catalog.systemRoles().stream().filter(r -> r.publicId().equals(systemRole)).findFirst().orElseThrow();
		return catalog.codesGrantedTo(def);
	}

	// ---------------------------------------------------------------------------------------------- the required scenarios

	@Test
	void supportReadsOpsButCannotWriteTenants() throws Exception {
		PlatformUser support = newUser(SystemRoles.PLATFORM_SUPPORT);

		http.perform(get("/api/v1/admin/ops/outbox/summary").header("Authorization", bearer(support)))
				.andExpect(status().isOk());

		http.perform(post("/api/v1/tenants").header("Authorization", bearer(support)).contentType(MediaType.APPLICATION_JSON)
				.content("{}")).andExpect(status().isForbidden())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value(DENIED)).andExpect(jsonPath("$.requiredPermission").value("tenants:write"));
	}

	@Test
	void readOnlyGetsTenantsButEveryWriteMethodClassIs403WithItsOwnCode() throws Exception {
		PlatformUser readOnly = newUser(SystemRoles.PLATFORM_READ_ONLY);
		String auth = bearer(readOnly);
		String tenant = UUID.randomUUID().toString();

		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isOk());
		assertThat(http.perform(head("/api/v1/tenants").header("Authorization", auth)).andReturn().getResponse().getStatus())
				.isEqualTo(200);
		http.perform(post("/api/v1/tenants").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("tenants:write"));
		http.perform(patch("/api/v1/tenants/" + tenant).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
				.content("{}")).andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("tenants:write"));
		http.perform(put("/api/v1/tenants/" + tenant + "/limits").header("Authorization", auth)
				.contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("limits:write"));
		http.perform(post("/api/v1/admin/crypto/reencrypt").header("Authorization", auth)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("crypto:rotate"));
	}

	@Test
	void aUserWithNoRolesIsForbiddenOnEveryAdminEndpointAndTheCodeIsTheOnlyHint() throws Exception {
		PlatformUser nobody = newUser();
		String auth = bearer(nobody);
		for (Endpoint endpoint : adminEndpoints()) {
			ResultActions result = call(endpoint, auth);
			int status = result.andReturn().getResponse().getStatus();
			assertThat(status).as(endpoint.toString()).isEqualTo(403);
			if (endpoint.method() != HttpMethod.HEAD) {
				JsonNode body = bodyOf(result);
				assertThat(body.get("detail").asString()).as(endpoint.toString()).isEqualTo(DENIED);
				assertThat(body.get("requiredPermission").asString()).as(endpoint.toString()).isEqualTo(endpoint.required());
				assertThat(body.propertyNames()).as(endpoint.toString())
						.containsExactlyInAnyOrder("type", "title", "status", "detail", "instance", "requiredPermission");
			}
		}
	}

	@Test
	void everySystemRoleIsAllowedExactlyWhatItsCatalogSetSaysOnEveryEndpoint() throws Exception {
		Map<String, UUID> rolesByName = new LinkedHashMap<>();
		rolesByName.put("SUPPORT", SystemRoles.PLATFORM_SUPPORT);
		rolesByName.put("FINANCE", SystemRoles.PLATFORM_FINANCE);
		rolesByName.put("READ_ONLY", SystemRoles.PLATFORM_READ_ONLY);
		rolesByName.put("SUPER_ADMIN", SystemRoles.PLATFORM_SUPER_ADMIN);
		List<Endpoint> endpoints = adminEndpoints();
		for (Map.Entry<String, UUID> role : rolesByName.entrySet()) {
			String auth = bearer(newUser(role.getValue()));
			Set<String> held = codesOf(role.getValue());
			int allowed = 0;
			for (Endpoint endpoint : endpoints) {
				int status = call(endpoint, auth).andReturn().getResponse().getStatus();
				if (held.contains(endpoint.required())) {
					allowed++;
					assertThat(status).as(role.getKey() + " " + endpoint).isNotIn(401, 403);
				}
				else {
					assertThat(status).as(role.getKey() + " " + endpoint).isEqualTo(403);
				}
			}
			assertThat(allowed).as(role.getKey() + " reaches some endpoints").isPositive();
		}
	}

	@Test
	void aRoleChangeTakesEffectOnTheNextRequestWithTheSameToken() throws Exception {
		PlatformUser user = newUser();
		String auth = bearer(user);
		String tenants = "/api/v1/tenants";

		http.perform(get(tenants).header("Authorization", auth)).andExpect(status().isForbidden());
		assignments.assignPlatformRole(user.getId(), SystemRoles.PLATFORM_READ_ONLY);
		http.perform(get(tenants).header("Authorization", auth)).andExpect(status().isOk());
		http.perform(post(tenants).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isForbidden());
		assignments.assignPlatformRole(user.getId(), SystemRoles.PLATFORM_SUPER_ADMIN);
		http.perform(post(tenants).header("Authorization", auth).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isBadRequest()); // allowed now: the handler ran and rejected the empty body
		assignments.unassignPlatformRole(user.getId(), SystemRoles.PLATFORM_SUPER_ADMIN);
		assignments.unassignPlatformRole(user.getId(), SystemRoles.PLATFORM_READ_ONLY);
		http.perform(get(tenants).header("Authorization", auth)).andExpect(status().isForbidden());
	}

	@Test
	void aCustomRoleGrantsExactlyItsPermissionsAndEditingItTakesEffectNext() throws Exception {
		PlatformUser user = newUser();
		Role role = roleService.createCustomRole(PermissionScope.PLATFORM, null, "auditor-" + UUID.randomUUID(), null,
				Set.of("audit:read"));
		assignments.assignPlatformRole(user.getId(), role.publicId());
		String auth = bearer(user);

		http.perform(get("/api/v1/admin/ops/audit").header("Authorization", auth)).andExpect(status().isOk());
		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isForbidden());

		roleService.updateCustomRole(role.publicId(), role.name(), null, Set.of("tenants:read"));
		http.perform(get("/api/v1/admin/ops/audit").header("Authorization", auth)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("audit:read"));
		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isOk());
	}

	@Test
	void anInactivePermissionCodeIsNotGranted() throws Exception {
		PlatformUser user = newUser(SystemRoles.PLATFORM_READ_ONLY);
		String auth = bearer(user);
		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isOk());

		jdbc.update("update permissions set active = false where code = 'tenants:read' and scope = 'PLATFORM'");

		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("tenants:read"));
	}

	@Test
	void superAdminPassesTheEndpointsOfEveryResource() throws Exception {
		String auth = bearer(newUser(SystemRoles.PLATFORM_SUPER_ADMIN));
		for (Endpoint endpoint : adminEndpoints()) {
			assertThat(call(endpoint, auth).andReturn().getResponse().getStatus()).as(endpoint.toString()).isNotIn(401, 403);
		}
	}

	// ---------------------------------------------------------------------------------------------- early startup

	@Test
	void whileTheCatalogSyncHasNotRunSuperAdminHasNoPermissionsAndIsDeniedNeverAllowed() throws Exception {
		PlatformUser admin = newUser(SystemRoles.PLATFORM_SUPER_ADMIN);
		String auth = bearer(admin);
		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isOk());

		// the state between "Flyway created the role rows" and "the sync wrote the grants": roles and assignments exist
		jdbc.update("delete from role_permissions");
		jdbc.update("delete from permissions");

		http.perform(get("/api/v1/tenants").header("Authorization", auth)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(DENIED)).andExpect(jsonPath("$.requiredPermission").value("tenants:read"));
		http.perform(post("/api/v1/admin/crypto/reencrypt").header("Authorization", auth)).andExpect(status().isForbidden());
	}

	@Test
	void withEveryPermissionAndRoleTableEmptyEverythingIsDenied() throws Exception {
		PlatformUser admin = newUser(SystemRoles.PLATFORM_SUPER_ADMIN);
		String auth = bearer(admin);
		jdbc.update("delete from platform_user_roles");
		jdbc.update("delete from user_roles");
		jdbc.update("delete from role_permissions");
		jdbc.update("delete from roles");
		jdbc.update("delete from permissions");

		for (Endpoint endpoint : adminEndpoints()) {
			assertThat(call(endpoint, auth).andReturn().getResponse().getStatus()).as(endpoint.toString()).isEqualTo(403);
		}
	}

	// ---------------------------------------------------------------------------------------------- unchanged answers

	@Test
	void noTokenIs401AndATenantTokenIs403WithTheirOwnTextsAndNoPermissionHint() throws Exception {
		http.perform(get("/api/v1/tenants")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.detail").value("Missing or invalid access token."))
				.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		http.perform(post("/api/v1/tenants").header("Authorization", "Bearer " + tokens.tenantToken()))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value("This endpoint requires a platform access token."))
				.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		for (Endpoint endpoint : adminEndpoints()) {
			assertThat(call(endpoint, "Bearer " + tokens.tenantToken()).andReturn().getResponse().getStatus())
					.as(endpoint.toString()).isEqualTo(403);
		}
	}

	@Test
	void pathsWithNoHandlerKeepTheirOwnAnswerForAUserWithoutRoles() throws Exception {
		String auth = bearer(newUser());
		for (String path : List.of("/api/v1/admin/nothing-here", "/api/v1/admin", "/api/v1/tenantsx", "/api/v1/gatewaysx/y",
				"/api/v1/admin-not/reports", "/api/v1/tenants/", "/api/v1/platform-users/a/b/c/d")) {
			http.perform(get(path).header("Authorization", auth)).andExpect(status().isNotFound());
		}
	}

	@Test
	void aMethodThatHasNoHandlerOnAnExistingPathIsSpringsOwn405NotAPermissionAnswer() throws Exception {
		String auth = bearer(newUser());
		http.perform(request(HttpMethod.DELETE, "/api/v1/tenants/" + UUID.randomUUID()).header("Authorization", auth))
				.andExpect(status().isMethodNotAllowed());
	}

	@Test
	void everySpellingThatStillReachesAnAdminHandlerIsEnforcedAndNoneOpensAnything() throws Exception {
		String auth = bearer(newUser());
		// matrix parameters and a case-insensitive scheme are resolved by Spring MVC: they must be denied, not served
		for (String uri : List.of("/api/v1/tenants;a=b", "/api/v1/tenants;a=b/", "/api/v1;x=y/tenants",
				"/api/v1/admin/reports;x=1/summary", "/api/v1/gateways;jsessionid=1", "/api/v1/platform-users;x")) {
			int status = http.perform(withRawUri(get("/x"), uri).header("Authorization", auth)).andReturn().getResponse()
					.getStatus();
			assertThat(status).as(uri).isIn(403, 404);
		}
		for (String uri : List.of("//api/v1/tenants", "/api/v1/tenants//", "/api//v1/tenants", "/api/v1/./tenants",
				"/api/v1/auth/../tenants", "/API/V1/TENANTS", "/api/v1/%74enants", "/api/v1/ten%61nts", "/api/v1/tenants%2f",
				"/api/v1/tenants%00", "/api/v1/tenants/%2e%2e/tenants", "/api/v1/admin/../admin/reports/summary",
				"/api/v1/x/../admin/reports/summary", "/api/v1/ADMIN/reports/summary", "/api/v1/admin/reports/summary/",
				"/api/v1/admin//reports/summary", "/api/v1/admin/reports/%73ummary")) {
			int status = http.perform(withRawUri(get("/x"), uri).header("Authorization", auth)).andReturn().getResponse()
					.getStatus();
			assertThat(status).as(uri).isIn(400, 403, 404);
		}
	}

	private static MockHttpServletRequestBuilder withRawUri(MockHttpServletRequestBuilder builder, String rawUri) {
		return builder.with(request -> {
			request.setRequestURI(rawUri);
			return request;
		});
	}

	// ---------------------------------------------------------------------------------------------- one query per request

	private PermissionEnforcementFilter filterOver(CountingJdbcTemplate template) {
		EffectivePermissionService counting = new EffectivePermissionService(new RoleAssignmentRepository(template));
		return new PermissionEnforcementFilter(() -> mapping, () -> counting);
	}

	private MockHttpServletRequest authenticated(PlatformUser user, String uri) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
		request.setAttribute(PlatformContext.ATTRIBUTE, new PlatformPrincipal(user.getPublicId()));
		return request;
	}

	@Test
	void theLookupIsOneStatementPerRequestForTwoRolesAndForTwentyRoles() throws Exception {
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		PermissionEnforcementFilter filter = filterOver(template);

		PlatformUser two = newUser(SystemRoles.PLATFORM_READ_ONLY, SystemRoles.PLATFORM_SUPPORT);
		template.reset();
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(authenticated(two, "/api/v1/tenants"), response, chain);
		assertThat(chain.getRequest()).as("two roles: allowed").isNotNull();
		assertThat(template.statements()).as("two roles").hasSize(1);

		PlatformUser twenty = newUser(SystemRoles.PLATFORM_READ_ONLY);
		for (int i = 0; i < 19; i++) {
			Role role = roleService.createCustomRole(PermissionScope.PLATFORM, null, "bulk-" + i + "-" + UUID.randomUUID(), null,
					Set.of("tenants:read", "audit:read"));
			assignments.assignPlatformRole(twenty.getId(), role.publicId());
		}
		assertThat(assignments.rolesOfPlatformUser(twenty.getId())).hasSize(20);
		template.reset();
		response = new MockHttpServletResponse();
		chain = new MockFilterChain();
		filter.doFilter(authenticated(twenty, "/api/v1/tenants"), response, chain);
		assertThat(chain.getRequest()).as("twenty roles: allowed").isNotNull();
		assertThat(template.statements()).as("twenty roles").hasSize(1);

		// a denied request costs the same single statement, and an unmapped one none
		PlatformUser nobody = newUser();
		template.reset();
		response = new MockHttpServletResponse();
		filter.doFilter(authenticated(nobody, "/api/v1/tenants"), response, new MockFilterChain());
		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(template.statements()).hasSize(1);
		template.reset();
		filter.doFilter(authenticated(nobody, "/api/v1/admin/nothing-here"), new MockHttpServletResponse(), new MockFilterChain());
		assertThat(template.statements()).isEmpty();
	}

	@Test
	void theLookupIsNeverCachedARemovalIsSeenByTheVeryNextCall() throws Exception {
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		PermissionEnforcementFilter filter = filterOver(template);
		PlatformUser user = newUser(SystemRoles.PLATFORM_READ_ONLY);

		for (int i = 0; i < 3; i++) {
			MockFilterChain chain = new MockFilterChain();
			filter.doFilter(authenticated(user, "/api/v1/tenants"), new MockHttpServletResponse(), chain);
			assertThat(chain.getRequest()).isNotNull();
		}
		assignments.unassignPlatformRole(user.getId(), SystemRoles.PLATFORM_READ_ONLY);
		MockHttpServletResponse denied = new MockHttpServletResponse();
		filter.doFilter(authenticated(user, "/api/v1/tenants"), denied, new MockFilterChain());
		assertThat(denied.getStatus()).isEqualTo(403);
	}

	@Test
	void aDatabaseOutageOnTheLookupIs503AndNeverAllowsOnTheRealStack() throws Exception {
		CountingJdbcTemplate template = new CountingJdbcTemplate(dataSource);
		PermissionEnforcementFilter filter = filterOver(template);
		PlatformUser user = newUser(SystemRoles.PLATFORM_SUPER_ADMIN);
		template.failWith(new DataAccessResourceFailureException("connection refused: jdbc:postgresql://secret-host/billing"));

		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();
		filter.doFilter(authenticated(user, "/api/v1/tenants"), response, chain);

		assertThat(chain.getRequest()).isNull();
		assertThat(response.getStatus()).isEqualTo(503);
		assertThat(response.getHeader("Retry-After")).isEqualTo("5");
		assertThat(response.getContentAsString()).doesNotContain("secret-host");

		template.recover();
		chain = new MockFilterChain();
		filter.doFilter(authenticated(user, "/api/v1/tenants"), new MockHttpServletResponse(), chain);
		assertThat(chain.getRequest()).as("recovers with the database").isNotNull();
	}

	// ---------------------------------------------------------------------------------------------- hygiene

	@Test
	void deniedRequestsLeaveNoPersonalValueOrTokenInTheLogsAndNoInternalIdInTheBody(CapturedOutput output) throws Exception {
		PlatformUser user = newUser();
		String token = tokens.plainTokenFor(user);
		for (Endpoint endpoint : adminEndpoints().subList(0, 12)) {
			ResultActions result = call(endpoint, "Bearer " + token);
			String body = result.andReturn().getResponse().getContentAsString();
			assertThat(body).doesNotContain(user.getEmail()).doesNotContain(user.getPublicId().toString())
					.doesNotContain(String.valueOf(user.getId() == null ? "" : "\"id\""));
		}
		assertThat(output.getAll()).doesNotContain(token).doesNotContain(user.getEmail())
				.doesNotContain(user.getPublicId().toString());
		assertThat(new HashSet<>(effective.effectivePermissionsOfPlatformUserByPublicId(user.getPublicId()))).isEmpty();
	}
}
