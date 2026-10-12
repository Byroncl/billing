package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.users.domain.User;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The assignment APIs of platform users and tenant users, the default roles of new users and the {@code roles} field of
 * the user resources (T40b2). H2 here, PostgreSQL in the Pg subclass; rolled back per test; no new Spring context.
 * Isolation note: these tests never deactivate, block or demote a SUPER_ADMIN, so the other holders of the shared
 * database cannot change their outcome (the last SUPER_ADMIN rule has its own tests).
 */
public class UserRoleApiTest extends RolesApiSupport {

	private String admin;

	private String admin() {
		if (admin == null) {
			admin = superAdminBearer();
		}
		return admin;
	}

	private static String platformUserBody(String email, String roleIdsJson) {
		return "{\"email\":\"" + email + "\",\"password\":\"a-long-enough-password\",\"firstName\":\"Pat\",\"lastName\":\"Staff\""
				+ (roleIdsJson == null ? "" : ",\"roleIds\":" + roleIdsJson) + "}";
	}

	private static String tenantUserBody(String email, String roleIdsJson) {
		return "{\"email\":\"" + email + "\",\"password\":\"a-long-enough-password\",\"firstName\":\"Ana\",\"lastName\":\"Lopez\""
				+ (roleIdsJson == null ? "" : ",\"roleIds\":" + roleIdsJson) + "}";
	}

	private static List<String> names(JsonNode array) {
		List<String> names = new ArrayList<>();
		array.forEach(n -> names.add(n.asString()));
		return names;
	}

	private static List<String> roleNames(JsonNode roleRefs) {
		List<String> names = new ArrayList<>();
		roleRefs.forEach(r -> names.add(r.get("name").asString()));
		return names;
	}

	private String uniqueEmail() {
		return "new-" + UUID.randomUUID() + "@kodicia.com";
	}

	// ---------------------------------------------------------------------------------------------- platform users: assignment

	@Test
	void getListsTheRolesOfAPlatformUserAsPublicIdAndName() throws Exception {
		PlatformUser user = newUser(SystemRoles.PLATFORM_SUPPORT, SystemRoles.PLATFORM_READ_ONLY);
		JsonNode roles = bodyOf(get(PLATFORM_USERS + "/" + user.getPublicId() + "/roles", admin()).andExpect(status().isOk()));
		assertThat(roles.isArray()).isTrue();
		assertThat(roleNames(roles)).containsExactlyInAnyOrder("SUPPORT", "READ_ONLY");
		roles.forEach(r -> {
			Set<String> fields = new TreeSet<>();
			r.propertyNames().forEach(fields::add);
			assertThat(fields).containsExactlyInAnyOrder("publicId", "name");
		});
		get(PLATFORM_USERS + "/" + UUID.randomUUID() + "/roles", admin()).andExpect(status().isNotFound());
		get(PLATFORM_USERS + "/not-a-uuid/roles", admin()).andExpect(status().isBadRequest());
	}

	@Test
	void putReplacesTheWholeSetAndTheNewRolesApplyToTheNextRequestWithTheSameToken() throws Exception {
		PlatformUser user = newUser(SystemRoles.PLATFORM_READ_ONLY);
		String auth = bearer(user);
		String uri = PLATFORM_USERS + "/" + user.getPublicId() + "/roles";
		get("/api/v1/admin/ops/outbox/summary", auth).andExpect(status().isOk());

		JsonNode finance = bodyOf(put(uri, admin(), roleIds(SystemRoles.PLATFORM_FINANCE)).andExpect(status().isOk()));
		assertThat(roleNames(finance)).containsExactly("FINANCE");
		get("/api/v1/admin/ops/outbox/summary", auth).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("ops:read"));

		JsonNode two = bodyOf(put(uri, admin(), roleIds(SystemRoles.PLATFORM_SUPPORT, SystemRoles.PLATFORM_READ_ONLY))
				.andExpect(status().isOk()));
		assertThat(roleNames(two)).containsExactlyInAnyOrder("SUPPORT", "READ_ONLY");
		get("/api/v1/admin/ops/outbox/summary", auth).andExpect(status().isOk());

		JsonNode none = bodyOf(put(uri, admin(), "{\"roleIds\":[]}").andExpect(status().isOk()));
		assertThat(none.size()).isZero();
		get("/api/v1/admin/ops/outbox/summary", auth).andExpect(status().isForbidden());
		assertThat(assignments.rolesOfPlatformUser(user.getId())).isEmpty();
	}

	@Test
	void putAcceptsCustomPlatformRolesAndDeduplicatesTheIds() throws Exception {
		PlatformUser user = newUser();
		Role custom = customPlatformRole("custom", "audit:read");
		String uri = PLATFORM_USERS + "/" + user.getPublicId() + "/roles";

		JsonNode roles = bodyOf(put(uri, admin(), roleIds(custom.publicId(), custom.publicId(), SystemRoles.PLATFORM_FINANCE))
				.andExpect(status().isOk()));
		assertThat(roles.size()).isEqualTo(2);
		assertThat(assignments.rolesOfPlatformUser(user.getId())).extracting(Role::publicId)
				.containsExactlyInAnyOrder(custom.publicId(), SystemRoles.PLATFORM_FINANCE);
		// the same set again is a no-op
		put(uri, admin(), roleIds(SystemRoles.PLATFORM_FINANCE, custom.publicId())).andExpect(status().isOk());
		assertThat(assignments.rolesOfPlatformUser(user.getId())).hasSize(2);
	}

	@Test
	void putRejectsUnknownWrongScopeAndMalformedInputAndChangesNothing() throws Exception {
		PlatformUser user = newUser(SystemRoles.PLATFORM_READ_ONLY);
		String uri = PLATFORM_USERS + "/" + user.getPublicId() + "/roles";
		Tenant tenant = newTenant();
		Role tenantRole = customTenantRole(tenant.getId(), "tenant-role", "reports:read");

		put(uri, admin(), roleIds(UUID.randomUUID())).andExpect(status().isNotFound())
				.andExpect(jsonPath("$.detail").value("Role not found."));
		put(uri, admin(), roleIds(SystemRoles.PLATFORM_FINANCE, UUID.randomUUID())).andExpect(status().isNotFound());
		put(uri, admin(), roleIds(SystemRoles.TENANT_VIEWER)).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("Platform users can only receive platform roles."));
		put(uri, admin(), roleIds(SystemRoles.PLATFORM_FINANCE, tenantRole.publicId())).andExpect(status().isUnprocessableEntity());
		put(uri, admin(), "{\"roleIds\":[\"nope\"]}").andExpect(status().isBadRequest());
		put(uri, admin(), "{\"roleIds\":null}").andExpect(status().isBadRequest());
		put(uri, admin(), "{}").andExpect(status().isBadRequest());
		put(uri, admin(), "not json").andExpect(status().isBadRequest());
		put(uri, admin(), null).andExpect(status().is4xxClientError());
		put(PLATFORM_USERS + "/" + UUID.randomUUID() + "/roles", admin(), roleIds(SystemRoles.PLATFORM_FINANCE))
				.andExpect(status().isNotFound());
		put(PLATFORM_USERS + "/not-a-uuid/roles", admin(), roleIds(SystemRoles.PLATFORM_FINANCE)).andExpect(status().isBadRequest());

		assertThat(assignments.rolesOfPlatformUser(user.getId())).extracting(Role::publicId)
				.containsExactly(SystemRoles.PLATFORM_READ_ONLY);
	}

	@Test
	void platformAssignmentEndpointsNeedPlatformUsersReadAndWrite() throws Exception {
		PlatformUser target = newUser(SystemRoles.PLATFORM_READ_ONLY);
		String uri = PLATFORM_USERS + "/" + target.getPublicId() + "/roles";
		String finance = bearer(newUser(SystemRoles.PLATFORM_FINANCE));
		String support = bearer(newUser(SystemRoles.PLATFORM_SUPPORT));

		get(uri, finance).andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(DENIED))
				.andExpect(jsonPath("$.requiredPermission").value("platform-users:read"));
		get(uri, support).andExpect(status().isOk());
		put(uri, support, roleIds(SystemRoles.PLATFORM_SUPPORT)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("platform-users:write"));
		put(uri, "Bearer garbage", roleIds()).andExpect(status().isUnauthorized());
		put(uri, "Bearer " + tokens().tenantToken(), roleIds()).andExpect(status().isForbidden());
		assertThat(assignments.rolesOfPlatformUser(target.getId())).hasSize(1);
	}

	// ---------------------------------------------------------------------------------------------- tenant users: assignment

	private String tenantRolesUri(Tenant tenant, User user) {
		return "/api/v1/tenants/" + tenant.getPublicId() + "/users/" + user.getPublicId() + "/roles";
	}

	@Test
	void tenantUserGetAndPutWithGlobalAndOwnTenantRoles() throws Exception {
		Tenant tenant = newTenant();
		User user = newTenantUser(tenant);
		assignments.assignTenantUserRole(user.getId(), SystemRoles.TENANT_VIEWER);
		Role own = customTenantRole(tenant.getId(), "own", "reports:read");
		Role global = roleService.createCustomRole(com.kodicia.billing.roles.domain.PermissionScope.TENANT, null,
				"global-" + UUID.randomUUID(), null, Set.of("transactions:read"));
		String uri = tenantRolesUri(tenant, user);

		assertThat(roleNames(bodyOf(get(uri, admin()).andExpect(status().isOk())))).containsExactly("VIEWER");
		JsonNode roles = bodyOf(put(uri, admin(), roleIds(SystemRoles.TENANT_OWNER, own.publicId(), global.publicId()))
				.andExpect(status().isOk()));
		assertThat(roles.size()).isEqualTo(3);
		assertThat(assignments.rolesOfTenantUser(user.getId())).extracting(Role::publicId)
				.containsExactlyInAnyOrder(SystemRoles.TENANT_OWNER, own.publicId(), global.publicId());
		// the user is now an OWNER: with another active owner in the tenant (the last-OWNER rule, T2) it may lose every role
		assignments.assignTenantUserRole(newTenantUser(tenant).getId(), SystemRoles.TENANT_OWNER);
		put(uri, admin(), "{\"roleIds\":[]}").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
		assertThat(assignments.rolesOfTenantUser(user.getId())).isEmpty();
	}

	@Test
	void tenantUserAssignmentRefusesOtherTenantsRolesPlatformRolesAndUnknownIds() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		User user = newTenantUser(tenant);
		assignments.assignTenantUserRole(user.getId(), SystemRoles.TENANT_VIEWER);
		Role foreign = customTenantRole(other.getId(), "foreign", "reports:read");
		String uri = tenantRolesUri(tenant, user);

		put(uri, admin(), roleIds(foreign.publicId())).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("The role belongs to another tenant."));
		put(uri, admin(), roleIds(SystemRoles.TENANT_OWNER, foreign.publicId())).andExpect(status().isUnprocessableEntity());
		put(uri, admin(), roleIds(SystemRoles.PLATFORM_SUPPORT)).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("Tenant users can only receive tenant roles."));
		put(uri, admin(), roleIds(UUID.randomUUID())).andExpect(status().isNotFound());
		put(uri, admin(), "{}").andExpect(status().isBadRequest());
		assertThat(assignments.rolesOfTenantUser(user.getId())).extracting(Role::publicId)
				.containsExactly(SystemRoles.TENANT_VIEWER);
	}

	@Test
	void theUserMustBelongToTheTenantInThePath() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		User foreignUser = newTenantUser(other);

		get(tenantRolesUri(tenant, foreignUser), admin()).andExpect(status().isNotFound());
		put(tenantRolesUri(tenant, foreignUser), admin(), roleIds(SystemRoles.TENANT_VIEWER)).andExpect(status().isNotFound());
		get("/api/v1/tenants/" + UUID.randomUUID() + "/users/" + foreignUser.getPublicId() + "/roles", admin())
				.andExpect(status().isNotFound());
		get("/api/v1/tenants/" + tenant.getPublicId() + "/users/" + UUID.randomUUID() + "/roles", admin())
				.andExpect(status().isNotFound());
		get("/api/v1/tenants/not-a-uuid/users/" + foreignUser.getPublicId() + "/roles", admin()).andExpect(status().isBadRequest());
		assertThat(assignments.rolesOfTenantUser(foreignUser.getId())).isEmpty();
	}

	@Test
	void tenantAssignmentEndpointsNeedUsersReadAndWrite() throws Exception {
		Tenant tenant = newTenant();
		User user = newTenantUser(tenant);
		String uri = tenantRolesUri(tenant, user);
		String finance = bearer(newUser(SystemRoles.PLATFORM_FINANCE));
		String readOnly = bearer(newUser(SystemRoles.PLATFORM_READ_ONLY));

		get(uri, finance).andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("users:read"));
		get(uri, readOnly).andExpect(status().isOk());
		put(uri, readOnly, roleIds(SystemRoles.TENANT_VIEWER)).andExpect(status().isForbidden())
				.andExpect(jsonPath("$.requiredPermission").value("users:write"));
		put(uri, "Bearer garbage", roleIds()).andExpect(status().isUnauthorized());
		assertThat(assignments.rolesOfTenantUser(user.getId())).isEmpty();
	}

	// ---------------------------------------------------------------------------------------------- defaults for new platform users

	@Test
	void aNewPlatformUserGetsReadOnlyByDefaultInTheSameTransactionAndTheResponseListsIt() throws Exception {
		String email = uniqueEmail();
		JsonNode created = bodyOf(post(PLATFORM_USERS, admin(), platformUserBody(email, null)).andExpect(status().isCreated())
				.andExpect(jsonPath("$.roles.length()").value(1)).andExpect(jsonPath("$.roles[0]").value("READ_ONLY")));
		String id = created.get("publicId").asString();
		Set<String> fields = new TreeSet<>();
		created.propertyNames().forEach(fields::add);
		assertThat(fields).containsExactlyInAnyOrder("publicId", "email", "firstName", "lastName", "active", "blocked",
				"lastLoginAt", "createdAt", "updatedAt", "version", "roles");

		get(PLATFORM_USERS + "/" + id, admin()).andExpect(status().isOk()).andExpect(jsonPath("$.roles[0]").value("READ_ONLY"));
		JsonNode list = bodyOf(get(PLATFORM_USERS + "?email=" + email, admin()).andExpect(status().isOk()));
		assertThat(list.get("content").get(0).get("roles").get(0).asString()).isEqualTo("READ_ONLY");
		patch(PLATFORM_USERS + "/" + id, admin(), "{\"firstName\":\"Pia\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.roles[0]").value("READ_ONLY"));
		// READ_ONLY really works: the new user can read tenants and cannot write them
		PlatformUser stored = platformUsers.findByEmail(email).orElseThrow();
		String auth = bearer(stored);
		get("/api/v1/tenants", auth).andExpect(status().isOk());
		post("/api/v1/tenants", auth, "{}").andExpect(status().isForbidden());
	}

	@Test
	void explicitRoleIdsEmptyListAndInvalidIdsAtPlatformUserCreation() throws Exception {
		String two = uniqueEmail();
		post(PLATFORM_USERS, admin(), platformUserBody(two, quoted(List.of(SystemRoles.PLATFORM_FINANCE, SystemRoles.PLATFORM_SUPPORT))))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.roles.length()").value(2));
		assertThat(assignments.rolesOfPlatformUser(platformUsers.findByEmail(two).orElseThrow().getId())).hasSize(2);

		String empty = uniqueEmail();
		post(PLATFORM_USERS, admin(), platformUserBody(empty, "[]")).andExpect(status().isCreated())
				.andExpect(jsonPath("$.roles.length()").value(0));
		assertThat(assignments.rolesOfPlatformUser(platformUsers.findByEmail(empty).orElseThrow().getId())).isEmpty();

		Role custom = customPlatformRole("creation", "audit:read");
		String withCustom = uniqueEmail();
		post(PLATFORM_USERS, admin(), platformUserBody(withCustom, quoted(List.of(custom.publicId()))))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.roles[0]").value(custom.name()));

		long users = count("platform_users");
		long assigned = count("platform_user_roles");
		String unknown = uniqueEmail();
		post(PLATFORM_USERS, admin(), platformUserBody(unknown, quoted(List.of(UUID.randomUUID()))))
				.andExpect(status().isUnprocessableEntity());
		post(PLATFORM_USERS, admin(), platformUserBody(unknown, quoted(List.of(SystemRoles.PLATFORM_FINANCE, SystemRoles.TENANT_OWNER))))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("Platform users can only receive platform roles."));
		post(PLATFORM_USERS, admin(), platformUserBody(unknown, "[\"nope\"]")).andExpect(status().isBadRequest());
		assertThat(platformUsers.findByEmail(unknown)).as("a rejected creation creates nothing").isEmpty();
		assertThat(count("platform_users")).isEqualTo(users);
		assertThat(count("platform_user_roles")).isEqualTo(assigned);
	}

	@Test
	void aDuplicateEmailAtCreationStillAnswers409AndLeavesNoRoleRows() throws Exception {
		String email = uniqueEmail();
		post(PLATFORM_USERS, admin(), platformUserBody(email, null)).andExpect(status().isCreated());
		long assigned = count("platform_user_roles");
		post(PLATFORM_USERS, admin(), platformUserBody(email, null)).andExpect(status().isConflict());
		assertThat(count("platform_user_roles")).isEqualTo(assigned);
	}

	// ---------------------------------------------------------------------------------------------- defaults for new tenant users

	@Test
	void aNewTenantUserGetsViewerByDefaultAndEveryUserResponseListsTheRoleNames() throws Exception {
		Tenant tenant = newTenant();
		String base = "/api/v1/tenants/" + tenant.getPublicId() + "/users";
		String email = uniqueEmail();
		JsonNode created = bodyOf(post(base, admin(), tenantUserBody(email, null)).andExpect(status().isCreated())
				.andExpect(jsonPath("$.roles.length()").value(1)).andExpect(jsonPath("$.roles[0]").value("VIEWER")));
		String id = created.get("publicId").asString();
		Set<String> fields = new TreeSet<>();
		created.propertyNames().forEach(fields::add);
		assertThat(fields).containsExactlyInAnyOrder("publicId", "tenantPublicId", "email", "firstName", "lastName", "phone",
				"profilePhotoUrl", "active", "blocked", "emailVerifiedAt", "lastLoginAt", "createdAt", "updatedAt", "version",
				"roles");

		get(base + "/" + id, admin()).andExpect(jsonPath("$.roles[0]").value("VIEWER"));
		JsonNode list = bodyOf(get(base, admin()).andExpect(status().isOk()));
		assertThat(list.get("content").get(0).get("roles").get(0).asString()).isEqualTo("VIEWER");
		patch(base + "/" + id, admin(), "{\"firstName\":\"Anna\"}").andExpect(jsonPath("$.roles[0]").value("VIEWER"));
		post(base + "/" + id + "/deactivate", admin(), null).andExpect(jsonPath("$.roles[0]").value("VIEWER"));
	}

	@Test
	void explicitRoleIdsEmptyListAndInvalidIdsAtTenantUserCreation() throws Exception {
		Tenant tenant = newTenant();
		Tenant other = newTenant();
		String base = "/api/v1/tenants/" + tenant.getPublicId() + "/users";
		Role own = customTenantRole(tenant.getId(), "own", "reports:read");
		Role foreign = customTenantRole(other.getId(), "foreign", "reports:read");

		post(base, admin(), tenantUserBody(uniqueEmail(), quoted(List.of(SystemRoles.TENANT_OWNER, own.publicId()))))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.roles.length()").value(2));
		post(base, admin(), tenantUserBody(uniqueEmail(), "[]")).andExpect(status().isCreated())
				.andExpect(jsonPath("$.roles.length()").value(0));

		long users = count("users");
		long assigned = count("user_roles");
		String email = uniqueEmail();
		post(base, admin(), tenantUserBody(email, quoted(List.of(foreign.publicId())))).andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("The role belongs to another tenant."));
		post(base, admin(), tenantUserBody(email, quoted(List.of(SystemRoles.PLATFORM_SUPPORT))))
				.andExpect(status().isUnprocessableEntity());
		post(base, admin(), tenantUserBody(email, quoted(List.of(UUID.randomUUID())))).andExpect(status().isUnprocessableEntity());
		post(base, admin(), tenantUserBody(email, quoted(List.of(SystemRoles.TENANT_VIEWER, foreign.publicId()))))
				.andExpect(status().isUnprocessableEntity());
		assertThat(count("users")).as("a rejected creation creates nothing").isEqualTo(users);
		assertThat(count("user_roles")).isEqualTo(assigned);
		post("/api/v1/tenants/" + UUID.randomUUID() + "/users", admin(), tenantUserBody(email, null)).andExpect(status().isNotFound());
	}
}
