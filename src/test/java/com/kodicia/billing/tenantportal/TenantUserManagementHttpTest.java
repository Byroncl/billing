package com.kodicia.billing.tenantportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.roles.service.RoleService;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.users.domain.User;
import io.micrometer.core.instrument.Metrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * Users and roles managed from the tenant portal (tenant-portal-v1 T2): the permission of every operation, strict tenant
 * scoping, that only an OWNER can touch an OWNER or the OWNER role, the effect of role changes on the very next request, and the
 * trail that replaces audit rows (a structured log line and a counter per change and per refused attempt). Same Spring context
 * as every other {@code TransactionsTestSupport}; H2 here, PostgreSQL in the Pg subclass.
 */
@ExtendWith(OutputCaptureExtension.class)
public class TenantUserManagementHttpTest extends TenantUsersTestSupport {

	static final List<String> USER_FIELDS = List.of("publicId", "email", "firstName", "lastName", "phone", "profilePhotoUrl", "active",
			"blocked", "lastLoginAt", "createdAt", "updatedAt", "roles");
	static final String NEW_USER = "{\"email\":\"%s\",\"password\":\"a-long-password-123\",\"firstName\":\"Nia\",\"lastName\":\"New\"}";

	static final String UUID_TEXT = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

	@Autowired
	RoleService roleService;

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	private double count(String action, String result) {
		var counter = Metrics.globalRegistry.find("kodicia.tenant.user.actions").tag("action", action).tag("result", result).counter();
		return counter == null ? 0 : counter.count();
	}

	// ---------------------------------------------------------------------------------------------- permissions

	@Test
	void everyOperationNeedsItsPermissionAndTheCodeIsNamedInTheRefusal() throws Exception {
		Tenant tenant = newTenant();
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		User viewer = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		User nobody = tenantUser(tenant);
		String id = USERS + "/" + target.getPublicId();

		for (String auth : new String[] { bearerOf(nobody, tenant) }) {
			send("GET", USERS, auth, null).andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("users:read"));
			send("GET", id, auth, null).andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("users:read"));
			send("GET", id + "/roles", auth, null).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").value("users:read"));
			send("GET", PORTAL + "/roles", auth, null).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").value("roles:read"));
		}
		String auth = bearerOf(viewer, tenant);
		send("GET", USERS, auth, null).andExpect(status().isOk());
		send("GET", id, auth, null).andExpect(status().isOk());
		send("GET", PORTAL + "/roles", auth, null).andExpect(status().isOk());
		send("POST", USERS, auth, NEW_USER.formatted("x@acme.test")).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(DENIED)).andExpect(jsonPath("$.requiredPermission").value("users:write"));
		send("PATCH", id, auth, "{\"firstName\":\"Z\"}").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("users:write"));
		for (String op : new String[] { "activate", "deactivate", "block", "unblock" }) {
			send("POST", id + "/" + op, auth, null).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").value("users:write"));
		}
		send("PUT", id + "/roles", auth, roleIds(SystemRoles.TENANT_ADMIN)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("roles:write"));
	}

	@Test
	void anAdminManagesUsersButCannotAssignRolesBecauseThatNeedsRolesWrite() throws Exception {
		Tenant tenant = newTenant();
		String admin = bearerOf(tenantUser(tenant, SystemRoles.TENANT_ADMIN), tenant);
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);

		send("PUT", USERS + "/" + target.getPublicId() + "/roles", admin, roleIds(SystemRoles.TENANT_ADMIN)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("roles:write"));
		send("POST", USERS + "/" + target.getPublicId() + "/deactivate", admin, null).andExpect(status().isOk());
	}

	// ---------------------------------------------------------------------------------------------- the user resource

	@Test
	void creatingAUserGives201TheDefaultViewerRoleAndAUserThatCanLogIn() throws Exception {
		Tenant tenant = newTenant();
		String owner = bearerOf(tenantUser(tenant, SystemRoles.TENANT_OWNER), tenant);
		String email = "nia-" + UUID.randomUUID() + "@acme.test";

		ResultActions created = send("POST", USERS, owner, NEW_USER.formatted(email)).andExpect(status().isCreated())
				.andExpect(header().exists("Location")).andExpect(jsonPath("$.email").value(email))
				.andExpect(jsonPath("$.active").value(true)).andExpect(jsonPath("$.blocked").value(false))
				.andExpect(jsonPath("$.roles[0]").value("VIEWER"));
		JsonNode node = body(created);
		assertThat(names(node)).containsExactlyInAnyOrderElementsOf(USER_FIELDS);
		String raw = created.andReturn().getResponse().getContentAsString();
		assertThat(raw).doesNotContain("password").doesNotContain("$2a$").doesNotContain("tenantId").doesNotContain("\"version\"")
				.doesNotContain("\"id\"");
		assertThat(created.andReturn().getResponse().getHeader("Location")).endsWith(USERS + "/" + node.get("publicId").asString());

		http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/auth/tenant/login")
				.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
				.content("{\"email\":\"" + email + "\",\"password\":\"a-long-password-123\"}")).andExpect(status().isOk());
		// the same e-mail twice is refused like on the staff API
		send("POST", USERS, owner, NEW_USER.formatted(email)).andExpect(status().isConflict());
		// invalid input
		send("POST", USERS, owner, "{\"email\":\"nope\",\"password\":\"short\",\"firstName\":\"\",\"lastName\":\"\"}")
				.andExpect(status().isBadRequest());
	}

	@Test
	void aPortalUserIsAlwaysCreatedInTheCallersTenantAndNeverGetsRolesAtCreation() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		String owner = bearerOf(tenantUser(tenant, SystemRoles.TENANT_OWNER), tenant);
		String email = "nia-" + UUID.randomUUID() + "@acme.test";
		// a smuggled tenant or roleIds in the body is ignored: the user is in the caller's tenant with the default role only
		String body = NEW_USER.formatted(email).replace("}", ",\"tenantId\":1,\"tenantPublicId\":\"" + other.getPublicId()
				+ "\",\"roleIds\":[\"" + SystemRoles.TENANT_OWNER + "\"]}");

		send("POST", USERS, owner, body).andExpect(status().isCreated()).andExpect(jsonPath("$.roles[0]").value("VIEWER"));

		assertThat(sql.queryForObject("select count(*) from users where email = ? and tenant_id = ?", Long.class, email, tenant.getId()))
				.isEqualTo(1L);
	}

	@Test
	void listAndGetShowOnlyTheCallersTenantAndAnotherTenantsUserIs404EverywhereWithTheBodyOfAMissingOne() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		User mine = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User mineToo = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		User foreign = tenantUser(other, SystemRoles.TENANT_VIEWER);
		String owner = bearerOf(mine, tenant);
		String foreignId = USERS + "/" + foreign.getPublicId();

		String list = send("GET", USERS, owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
				.andReturn().getResponse().getContentAsString();
		assertThat(list).contains(mine.getPublicId().toString()).contains(mineToo.getPublicId().toString())
				.doesNotContain(foreign.getPublicId().toString());
		String missing = send("GET", USERS + "/" + UUID.randomUUID(), owner, null).andExpect(status().isNotFound()).andReturn()
				.getResponse().getContentAsString();
		for (String[] call : new String[][] { { "GET", foreignId }, { "GET", foreignId + "/roles" }, { "PATCH", foreignId },
				{ "POST", foreignId + "/activate" }, { "POST", foreignId + "/deactivate" }, { "POST", foreignId + "/block" },
				{ "POST", foreignId + "/unblock" }, { "PUT", foreignId + "/roles" } }) {
			String content = call[0].equals("PUT") ? roleIds(SystemRoles.TENANT_VIEWER) : call[0].equals("PATCH") ? "{\"firstName\":\"Z\"}" : null;
			ResultActions result = send(call[0], call[1], owner, content);
			result.andExpect(status().isNotFound());
			assertThat(body(result).get("detail").asString().replaceAll(UUID_TEXT, "X")).as(call[0] + " " + call[1])
					.isEqualTo(json.readTree(missing).get("detail").asString().replaceAll(UUID_TEXT, "X"));
		}
		assertThat(activeAndNotBlocked(foreign.getId())).isTrue();
	}

	@Test
	void updateChangesOnlyTheGivenFieldsAndTheStateOperationsWork() throws Exception {
		Tenant tenant = newTenant();
		String owner = bearerOf(tenantUser(tenant, SystemRoles.TENANT_OWNER), tenant);
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		String id = USERS + "/" + target.getPublicId();

		send("PATCH", id, owner, "{\"firstName\":\"Zed\",\"phone\":\"+593999\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.firstName").value("Zed")).andExpect(jsonPath("$.lastName").value("User"))
				.andExpect(jsonPath("$.phone").value("+593999"));
		send("POST", id + "/deactivate", owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
		send("POST", id + "/activate", owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
		send("POST", id + "/block", owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.blocked").value(true));
		// a blocked user's token is cut off at once
		send("GET", PORTAL + "/me", bearerOf(target, tenant), null).andExpect(status().isUnauthorized());
		send("POST", id + "/unblock", owner, null).andExpect(status().isOk()).andExpect(jsonPath("$.blocked").value(false));
		send("GET", PORTAL + "/me", bearerOf(target, tenant), null).andExpect(status().isOk());
	}

	// ---------------------------------------------------------------------------------------------- roles

	@Test
	void anOwnerListsTheAssignableRolesAndAssignsThemWithTheEffectOnTheNextRequest() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		Role mineCustom = roleService.createCustomRole(PermissionScope.TENANT, tenant.getId(), "ops-" + UUID.randomUUID(), null,
				Set.of("transactions:read"));
		Role foreignCustom = roleService.createCustomRole(PermissionScope.TENANT, other.getId(), "foreign-" + UUID.randomUUID(), null,
				Set.of("transactions:read"));
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		String ownerAuth = bearerOf(owner, tenant);

		String roles = send("GET", PORTAL + "/roles", ownerAuth, null).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString();
		assertThat(roles).contains("\"OWNER\"").contains("\"VIEWER\"").contains(mineCustom.publicId().toString())
				.doesNotContain(foreignCustom.publicId().toString()).doesNotContain("\"PLATFORM\"").doesNotContain("SUPER_ADMIN")
				.doesNotContain("tenantId").doesNotContain("\"id\"");

		send("PUT", USERS + "/" + target.getPublicId() + "/roles", ownerAuth, roleIds(SystemRoles.TENANT_FINANCE, mineCustom.publicId()))
				.andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
		send("GET", USERS + "/" + target.getPublicId() + "/roles", ownerAuth, null).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2));
		send("GET", USERS + "/" + target.getPublicId(), ownerAuth, null).andExpect(jsonPath("$.roles.length()").value(2));
		// FINANCE can now request refunds, with the very same token
		send("GET", PORTAL + "/transactions", bearerOf(target, tenant), null).andExpect(status().isOk());
		send("PUT", USERS + "/" + target.getPublicId() + "/roles", ownerAuth, roleIds()).andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(0));
		send("GET", PORTAL + "/transactions", bearerOf(target, tenant), null).andExpect(status().isForbidden());
	}

	@Test
	void aRoleThatDoesNotFitIsRefusedAndNothingChanges() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		Role foreignCustom = roleService.createCustomRole(PermissionScope.TENANT, other.getId(), "foreign-" + UUID.randomUUID(), null,
				Set.of("transactions:read"));
		String owner = bearerOf(tenantUser(tenant, SystemRoles.TENANT_OWNER), tenant);
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		String uri = USERS + "/" + target.getPublicId() + "/roles";

		send("PUT", uri, owner, roleIds(SystemRoles.PLATFORM_SUPER_ADMIN)).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("Tenant users can only receive tenant roles."));
		send("PUT", uri, owner, roleIds(foreignCustom.publicId())).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("The role belongs to another tenant."));
		send("PUT", uri, owner, roleIds(UUID.randomUUID())).andExpect(status().isNotFound());
		send("PUT", uri, owner, "{}").andExpect(status().isBadRequest());
		send("GET", uri, owner, null).andExpect(jsonPath("$[0].name").value("VIEWER")).andExpect(jsonPath("$.length()").value(1));
	}

	// ---------------------------------------------------------------------------------------------- OWNER protection

	@Test
	void onlyAnOwnerCanTouchAnOwnerOrGiveOrRemoveTheOwnerRole() throws Exception {
		Tenant tenant = newTenant();
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User otherOwner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User admin = tenantUser(tenant, SystemRoles.TENANT_ADMIN);
		User viewer = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		// a custom role that may assign roles but is not OWNER
		Role roleManager = roleService.createCustomRole(PermissionScope.TENANT, tenant.getId(), "rm-" + UUID.randomUUID(), null,
				Set.of("roles:write", "users:read", "users:write"));
		User manager = tenantUser(tenant, roleManager.publicId());
		String adminAuth = bearerOf(admin, tenant);
		String managerAuth = bearerOf(manager, tenant);
		String onOwner = USERS + "/" + otherOwner.getPublicId();

		for (String op : new String[] { "activate", "deactivate", "block", "unblock" }) {
			send("POST", onOwner + "/" + op, adminAuth, null).andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(OWNER_ONLY));
		}
		send("PATCH", onOwner, adminAuth, "{\"firstName\":\"Z\"}").andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(OWNER_ONLY));
		send("PUT", onOwner + "/roles", managerAuth, roleIds(SystemRoles.TENANT_VIEWER)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(OWNER_ONLY));
		// handing out OWNER needs an OWNER, even with roles:write
		send("PUT", USERS + "/" + viewer.getPublicId() + "/roles", managerAuth, roleIds(SystemRoles.TENANT_OWNER)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.detail").value(OWNER_ONLY));
		assertThat(holdsOwner(viewer.getId())).isFalse();
		assertThat(activeAndNotBlocked(otherOwner.getId())).isTrue();
		// an owner can do all of it
		send("PUT", USERS + "/" + viewer.getPublicId() + "/roles", bearerOf(owner, tenant), roleIds(SystemRoles.TENANT_OWNER))
				.andExpect(status().isOk());
		assertThat(holdsOwner(viewer.getId())).isTrue();
		send("POST", onOwner + "/deactivate", bearerOf(owner, tenant), null).andExpect(status().isOk());
	}

	// ---------------------------------------------------------------------------------------------- the trail

	@Test
	void everyChangeAndEveryRefusedLastOwnerAttemptIsLoggedAndCounted(CapturedOutput output) throws Exception {
		Tenant tenant = newTenant();
		User owner = tenantUser(tenant, SystemRoles.TENANT_OWNER);
		User target = tenantUser(tenant, SystemRoles.TENANT_VIEWER);
		String auth = bearerOf(owner, tenant);
		double deactivated = count("USER_DEACTIVATE", "OK");
		double refused = count("USER_DEACTIVATE", "LAST_OWNER_REFUSED");
		double assigned = count("ROLE_ASSIGN", "OK");
		double created = count("USER_CREATE", "OK");

		send("POST", USERS + "/" + target.getPublicId() + "/deactivate", auth, null).andExpect(status().isOk());
		send("POST", USERS + "/" + owner.getPublicId() + "/deactivate", auth, null).andExpect(status().isConflict());
		send("PUT", USERS + "/" + target.getPublicId() + "/roles", auth, roleIds(SystemRoles.TENANT_FINANCE)).andExpect(status().isOk());
		send("POST", USERS, auth, NEW_USER.formatted("log-" + UUID.randomUUID() + "@acme.test")).andExpect(status().isCreated());

		assertThat(count("USER_DEACTIVATE", "OK")).isEqualTo(deactivated + 1);
		assertThat(count("USER_DEACTIVATE", "LAST_OWNER_REFUSED")).isEqualTo(refused + 1);
		assertThat(count("ROLE_ASSIGN", "OK")).isEqualTo(assigned + 1);
		assertThat(count("USER_CREATE", "OK")).isEqualTo(created + 1);
		String log = output.getAll();
		assertThat(log).contains("tenant=" + tenant.getPublicId()).contains("actor=" + owner.getPublicId())
				.contains("action=USER_DEACTIVATE").contains("target=" + target.getPublicId()).contains("result=OK")
				.contains("result=LAST_OWNER_REFUSED").contains("action=ROLE_ASSIGN");
		// never a secret or an e-mail in the trail
		assertThat(log).doesNotContain("a-long-password-123").doesNotContain(owner.getEmail());
	}
}
