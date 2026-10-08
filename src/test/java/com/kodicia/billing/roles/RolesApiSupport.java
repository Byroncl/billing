package com.kodicia.billing.roles;

import com.kodicia.billing.auth.AdminTokens;
import com.kodicia.billing.login.AccessTokenService;
import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.platform.repository.PlatformUserRepository;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleAssignmentService;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.tenants.repository.TenantRepository;
import com.kodicia.billing.transactions.TransactionsTestSupport;
import com.kodicia.billing.users.domain.User;
import com.kodicia.billing.users.repository.UserRepository;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Shared helpers of the T40b2 tests (role APIs, assignment APIs, the last SUPER_ADMIN rule, audit). Reuses the
 * {@link TransactionsTestSupport} context: NO new Spring context. Subclasses are rolled back per test (the support
 * class is {@code @Transactional}); the committed (real thread) ones re-declare {@code NOT_SUPPORTED} and clean up.
 * Users get PLAIN tokens: a seeded-admin convenience would hide a missing permission.
 */
public abstract class RolesApiSupport extends TransactionsTestSupport {

	protected static final String ADMIN_ROLES = "/api/v1/admin/roles";
	protected static final String ADMIN_PERMISSIONS = "/api/v1/admin/permissions";
	protected static final String PLATFORM_USERS = "/api/v1/platform-users";
	protected static final String DENIED = "The required permission is missing.";

	// TransactionsTestSupport keeps its fields package-private (another package): these are this class's own handles
	@Autowired
	protected MockMvc http;
	@Autowired
	protected JdbcTemplate jdbc;
	@Autowired
	protected PlatformUserRepository platformUsers;
	@Autowired
	protected UserRepository tenantUsers;
	@Autowired
	protected TenantRepository tenantRepository;
	@Autowired
	protected AccessTokenService accessTokens;
	@Autowired
	protected PasswordEncoder encoder;
	@Autowired
	protected RoleAssignmentService assignments;
	@Autowired
	protected RoleService roleService;

	protected final ObjectMapper json = new ObjectMapper();

	protected AdminTokens tokens() {
		return new AdminTokens(platformUsers, accessTokens, encoder, assignments);
	}

	protected PlatformUser newUser(UUID... systemRoles) {
		PlatformUser user = platformUsers
				.saveAndFlush(PlatformUser.create("staff-" + UUID.randomUUID() + "@kodicia.com", "HASH", "Sta", "Ff"));
		for (UUID role : systemRoles) {
			assignments.assignPlatformRole(user.getId(), role);
		}
		return user;
	}

	protected String bearer(PlatformUser user) {
		return "Bearer " + tokens().plainTokenFor(user);
	}

	/** A fresh SUPER_ADMIN user and its bearer (it is one more holder of SUPER_ADMIN: tests of the rule isolate it). */
	protected String superAdminBearer() {
		return bearer(newUser(SystemRoles.PLATFORM_SUPER_ADMIN));
	}

	protected Tenant newTenant() {
		return tenantRepository.saveAndFlush(Tenant.create("T", "slug-" + UUID.randomUUID(), null, null,
				UUID.randomUUID() + "@t.com"));
	}

	protected User newTenantUser(Tenant tenant) {
		return tenantUsers.saveAndFlush(
				User.create(tenant.getId(), UUID.randomUUID() + "@u.com", "hash", "A", "B", null, null));
	}

	protected Role customPlatformRole(String name, String... codes) {
		return roleService.createCustomRole(PermissionScope.PLATFORM, null, name + "-" + UUID.randomUUID(), null, Set.of(codes));
	}

	protected Role customTenantRole(Long tenantId, String name, String... codes) {
		return roleService.createCustomRole(PermissionScope.TENANT, tenantId, name + "-" + UUID.randomUUID(), null, Set.of(codes));
	}

	// ---------------------------------------------------------------------------------------------- requests

	protected ResultActions get(String uri, String auth) throws Exception {
		return http.perform(MockMvcRequestBuilders.get(uri).header("Authorization", auth));
	}

	protected ResultActions send(org.springframework.http.HttpMethod method, String uri, String auth, String body)
			throws Exception {
		var builder = MockMvcRequestBuilders.request(method, uri).header("Authorization", auth);
		if (body != null) {
			builder.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return http.perform(builder);
	}

	protected ResultActions post(String uri, String auth, String body) throws Exception {
		return send(org.springframework.http.HttpMethod.POST, uri, auth, body);
	}

	protected ResultActions put(String uri, String auth, String body) throws Exception {
		return send(org.springframework.http.HttpMethod.PUT, uri, auth, body);
	}

	protected ResultActions patch(String uri, String auth, String body) throws Exception {
		return send(org.springframework.http.HttpMethod.PATCH, uri, auth, body);
	}

	protected ResultActions delete(String uri, String auth) throws Exception {
		return send(org.springframework.http.HttpMethod.DELETE, uri, auth, null);
	}

	protected JsonNode bodyOf(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	protected int statusOf(ResultActions result) {
		return result.andReturn().getResponse().getStatus();
	}

	// ---------------------------------------------------------------------------------------------- JSON builders

	protected static String quoted(Iterable<?> values) {
		StringBuilder out = new StringBuilder("[");
		for (Object value : values) {
			if (out.length() > 1) {
				out.append(',');
			}
			out.append('"').append(value).append('"');
		}
		return out.append(']').toString();
	}

	protected static String roleIds(UUID... ids) {
		return "{\"roleIds\":" + quoted(List.of(ids)) + "}";
	}

	protected static String createRoleBody(String scope, String tenantPublicId, String name, String description,
			String... codes) {
		return "{\"scope\":\"" + scope + "\"" + (tenantPublicId == null ? "" : ",\"tenantPublicId\":\"" + tenantPublicId + "\"")
				+ ",\"name\":\"" + name + "\"" + (description == null ? "" : ",\"description\":\"" + description + "\"")
				+ ",\"permissions\":" + quoted(List.of(codes)) + "}";
	}

	protected long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	protected long auditRows() {
		return count("admin_audit_log");
	}

	/** Every property name that appears anywhere in the document. */
	protected static void collectNames(JsonNode node, Set<String> names) {
		if (node.isObject()) {
			node.propertyNames().forEach(name -> {
				names.add(name);
				collectNames(node.get(name), names);
			});
		}
		else if (node.isArray()) {
			node.forEach(child -> collectNames(child, names));
		}
	}
}
