package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.tenants.domain.Tenant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/**
 * The role and permission APIs (T40b2) over the real stack: H2 here, PostgreSQL through the Pg subclass; rolled back per
 * test; no new Spring context. Covers the success paths, every error code with its FIXED text, the permissions of each
 * operation and the "no internal ids" rule.
 */
public class RoleApiTest extends RolesApiSupport {

	@Autowired
	PermissionCatalog catalog;

	private static final Set<String> ROLE_FIELDS = Set.of("publicId", "scope", "tenantPublicId", "name", "description",
			"system", "permissions", "createdAt", "updatedAt", "version");

	private String admin;

	private String admin() {
		if (admin == null) {
			admin = superAdminBearer();
		}
		return admin;
	}

	private JsonNode createPlatform(String name, String... codes) throws Exception {
		return bodyOf(post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, name, "Some text", codes))
				.andExpect(status().isCreated()));
	}

	// ---------------------------------------------------------------------------------------------- permissions

	@Test
	void theCatalogListsEveryPermissionWithCodeScopeDescriptionAndActive() throws Exception {
		JsonNode all = bodyOf(get(ADMIN_PERMISSIONS, admin()).andExpect(status().isOk()));
		assertThat(all.isArray()).isTrue();
		assertThat(all.size()).isEqualTo(catalog.permissions().size());
		for (JsonNode item : all) {
			Set<String> names = new TreeSet<>();
			item.propertyNames().forEach(names::add);
			assertThat(names).containsExactlyInAnyOrder("code", "scope", "description", "active");
			assertThat(item.get("active").asBoolean()).isTrue();
			assertThat(item.get("description").asString()).isNotBlank();
		}
		JsonNode platform = bodyOf(get(ADMIN_PERMISSIONS + "?scope=PLATFORM", admin()).andExpect(status().isOk()));
		long expectedPlatform = catalog.permissions().stream().filter(p -> p.scope() == PermissionScope.PLATFORM).count();
		assertThat(platform.size()).isEqualTo(expectedPlatform);
		platform.forEach(item -> assertThat(item.get("scope").asString()).isEqualTo("PLATFORM"));
		JsonNode tenant = bodyOf(get(ADMIN_PERMISSIONS + "?scope=TENANT", admin()).andExpect(status().isOk()));
		assertThat(tenant.size()).isEqualTo(all.size() - expectedPlatform);
		tenant.forEach(item -> assertThat(item.get("scope").asString()).isEqualTo("TENANT"));
		assertThat(platform.toString()).contains("\"code\":\"tenants:write\"");
		assertThat(tenant.toString()).contains("\"code\":\"webhooks:read\"");
	}

	@Test
	void anInactiveCodeIsListedAsInactive() throws Exception {
		jdbc.update("update permissions set active = false where code = 'audit:read' and scope = 'PLATFORM'");
		JsonNode platform = bodyOf(get(ADMIN_PERMISSIONS + "?scope=PLATFORM", admin()).andExpect(status().isOk()));
		boolean found = false;
		for (JsonNode item : platform) {
			if (item.get("code").asString().equals("audit:read")) {
				found = true;
				assertThat(item.get("active").asBoolean()).isFalse();
			}
		}
		assertThat(found).isTrue();
	}

	@Test
	void anInvalidScopeIs400() throws Exception {
		for (String scope : List.of("ALL", "platform", "TENANTS", "1")) {
			get(ADMIN_PERMISSIONS + "?scope=" + scope, admin()).andExpect(status().isBadRequest());
		}
	}

	// ---------------------------------------------------------------------------------------------- list roles

	@Test
	void theRoleListShowsTheEightSystemRolesWithTheirPermissionCodesAndNoInternalIds() throws Exception {
		JsonNode roles = bodyOf(get(ADMIN_ROLES, admin()).andExpect(status().isOk()));
		List<String> systemNames = new ArrayList<>();
		Set<String> names = new TreeSet<>();
		collectNames(roles, names);
		assertThat(names).doesNotContain("id", "tenantId", "roleId", "permissionId", "platformUserId", "userId");
		for (JsonNode role : roles) {
			Set<String> fields = new TreeSet<>();
			role.propertyNames().forEach(fields::add);
			assertThat(fields).isEqualTo(new TreeSet<>(ROLE_FIELDS));
			if (role.get("system").asBoolean()) {
				systemNames.add(role.get("scope").asString() + ":" + role.get("name").asString());
				assertThat(role.get("tenantPublicId").isNull()).isTrue();
			}
		}
		assertThat(systemNames).contains("PLATFORM:SUPER_ADMIN", "PLATFORM:SUPPORT", "PLATFORM:FINANCE", "PLATFORM:READ_ONLY",
				"TENANT:OWNER", "TENANT:ADMIN", "TENANT:FINANCE", "TENANT:VIEWER");
		for (JsonNode role : roles) {
			if ("SUPER_ADMIN".equals(role.get("name").asString())) {
				Set<String> codes = new TreeSet<>();
				role.get("permissions").forEach(c -> codes.add(c.asString()));
				Set<String> expected = catalog.permissions().stream().filter(p -> p.scope() == PermissionScope.PLATFORM)
						.map(PermissionDef::code).collect(Collectors.toCollection(TreeSet::new));
				assertThat(codes).isEqualTo(expected);
				assertThat(role.get("publicId").asString()).isEqualTo(SystemRoles.PLATFORM_SUPER_ADMIN.toString());
			}
		}
	}

	@Test
	void theScopeFilterReturnsOnlyThatScope() throws Exception {
		JsonNode platform = bodyOf(get(ADMIN_ROLES + "?scope=PLATFORM", admin()).andExpect(status().isOk()));
		platform.forEach(role -> assertThat(role.get("scope").asString()).isEqualTo("PLATFORM"));
		JsonNode tenant = bodyOf(get(ADMIN_ROLES + "?scope=TENANT", admin()).andExpect(status().isOk()));
		tenant.forEach(role -> assertThat(role.get("scope").asString()).isEqualTo("TENANT"));
		assertThat(platform.size()).isGreaterThanOrEqualTo(4);
		assertThat(tenant.size()).isGreaterThanOrEqualTo(4);
		get(ADMIN_ROLES + "?scope=NOPE", admin()).andExpect(status().isBadRequest());
	}

	@Test
	void theTenantFilterReturnsGlobalTenantRolesPlusThatTenantsOwnAndNothingOfAnotherTenant() throws Exception {
		Tenant a = newTenant();
		Tenant b = newTenant();
		Role own = customTenantRole(a.getId(), "billing-a", "transactions:read");
		Role other = customTenantRole(b.getId(), "billing-b", "transactions:read");

		JsonNode roles = bodyOf(get(ADMIN_ROLES + "?tenantPublicId=" + a.getPublicId(), admin()).andExpect(status().isOk()));
		List<String> ids = new ArrayList<>();
		roles.forEach(role -> {
			ids.add(role.get("publicId").asString());
			assertThat(role.get("scope").asString()).isEqualTo("TENANT");
			if (!role.get("tenantPublicId").isNull()) {
				assertThat(role.get("tenantPublicId").asString()).isEqualTo(a.getPublicId().toString());
			}
		});
		assertThat(ids).contains(own.publicId().toString(), SystemRoles.TENANT_OWNER.toString(),
				SystemRoles.TENANT_VIEWER.toString());
		assertThat(ids).doesNotContain(other.publicId().toString(), SystemRoles.PLATFORM_SUPER_ADMIN.toString());

		get(ADMIN_ROLES + "?scope=TENANT&tenantPublicId=" + a.getPublicId(), admin()).andExpect(status().isOk());
		get(ADMIN_ROLES + "?tenantPublicId=" + UUID.randomUUID(), admin()).andExpect(status().isNotFound());
		get(ADMIN_ROLES + "?tenantPublicId=not-a-uuid", admin()).andExpect(status().isBadRequest());
		get(ADMIN_ROLES + "?scope=PLATFORM&tenantPublicId=" + a.getPublicId(), admin()).andExpect(status().isBadRequest());
	}

	// ---------------------------------------------------------------------------------------------- create / get

	@Test
	void createsAPlatformRoleWith201LocationAndTheFullBodyAndItCanBeRead() throws Exception {
		var created = post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "Auditor", "Reads audit", "audit:read", "ops:read"))
				.andExpect(status().isCreated()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.scope").value("PLATFORM")).andExpect(jsonPath("$.name").value("Auditor"))
				.andExpect(jsonPath("$.description").value("Reads audit")).andExpect(jsonPath("$.system").value(false))
				.andExpect(jsonPath("$.tenantPublicId").value((Object) null)).andExpect(jsonPath("$.version").value(0))
				.andExpect(jsonPath("$.permissions[0]").value("audit:read"))
				.andExpect(jsonPath("$.permissions[1]").value("ops:read"));
		String location = created.andReturn().getResponse().getHeader("Location");
		JsonNode body = bodyOf(created);
		assertThat(location).isEqualTo(ADMIN_ROLES + "/" + body.get("publicId").asString());
		Set<String> fields = new TreeSet<>();
		body.propertyNames().forEach(fields::add);
		assertThat(fields).isEqualTo(new TreeSet<>(ROLE_FIELDS));
		assertThat(body.get("createdAt").asString()).isNotBlank();

		JsonNode again = bodyOf(get(location, admin()).andExpect(status().isOk()));
		assertThat(again).isEqualTo(body);
		get(ADMIN_ROLES + "/" + UUID.randomUUID(), admin()).andExpect(status().isNotFound());
		get(ADMIN_ROLES + "/not-a-uuid", admin()).andExpect(status().isBadRequest());
	}

	@Test
	void createsAGlobalTenantRoleAndATenantOwnedRole() throws Exception {
		JsonNode global = bodyOf(post(ADMIN_ROLES, admin(), createRoleBody("TENANT", null, "Cashier", null, "transactions:read"))
				.andExpect(status().isCreated()).andExpect(jsonPath("$.tenantPublicId").value((Object) null))
				.andExpect(jsonPath("$.description").value((Object) null)));
		assertThat(global.get("scope").asString()).isEqualTo("TENANT");

		Tenant tenant = newTenant();
		post(ADMIN_ROLES, admin(), createRoleBody("TENANT", tenant.getPublicId().toString(), "Cashier", null, "reports:read"))
				.andExpect(status().isConflict()); // a tenant-owned role cannot reuse the name of a global role of its scope
		post(ADMIN_ROLES, admin(), createRoleBody("TENANT", tenant.getPublicId().toString(), "Tenant cashier", "own",
				"reports:read")).andExpect(status().isCreated())
				.andExpect(jsonPath("$.tenantPublicId").value(tenant.getPublicId().toString()));
	}

	@Test
	void createRejectsEveryBrokenDefinitionWithItsStatusAndFixedTextAndCreatesNothing() throws Exception {
		long before = count("roles");
		long audit = auditRows();
		createPlatform("Dup");
		before++;
		audit++;

		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "dup", null, "audit:read")).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value("A role with this name already exists."));
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "super_admin", null, "audit:read"))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("A role with this name already exists."));
		// a PLATFORM role with a TENANT-only code, a TENANT role with a PLATFORM-only code
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "X1", null, "webhooks:read"))
				.andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.detail")
						.value("Every permission must exist, be active and belong to the scope of the role."));
		post(ADMIN_ROLES, admin(), createRoleBody("TENANT", null, "X2", null, "tenants:write"))
				.andExpect(status().isUnprocessableEntity());
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "X3", null, "no-such:code"))
				.andExpect(status().isUnprocessableEntity());
		jdbc.update("update permissions set active = false where code = 'audit:read' and scope = 'PLATFORM'");
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "X4", null, "audit:read"))
				.andExpect(status().isUnprocessableEntity());
		jdbc.update("update permissions set active = true where code = 'audit:read' and scope = 'PLATFORM'");
		Tenant tenant = newTenant();
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", tenant.getPublicId().toString(), "X5", null, "audit:read"))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("Platform roles are global and cannot belong to a tenant."));
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "   ", null, "audit:read"))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("The name must have between 1 and 64 characters."));
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "n".repeat(65), null, "audit:read"))
				.andExpect(status().isUnprocessableEntity());
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "bad\\u0007name", null, "audit:read"))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("The name cannot contain control characters."));
		post(ADMIN_ROLES, admin(), createRoleBody("PLATFORM", null, "X6", "d".repeat(256), "audit:read"))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.detail").value("The description can have at most 255 characters."));
		// 400: shape problems
		post(ADMIN_ROLES, admin(), "{\"name\":\"X7\",\"permissions\":[]}").andExpect(status().isBadRequest());
		post(ADMIN_ROLES, admin(), "{\"scope\":\"PLATFORM\",\"permissions\":[]}").andExpect(status().isBadRequest());
		post(ADMIN_ROLES, admin(), "{\"scope\":\"PLATFORM\",\"name\":\"X8\"}").andExpect(status().isBadRequest());
		post(ADMIN_ROLES, admin(), "{\"scope\":\"GALAXY\",\"name\":\"X9\",\"permissions\":[]}").andExpect(status().isBadRequest());
		post(ADMIN_ROLES, admin(), "{\"scope\":\"TENANT\",\"tenantPublicId\":\"nope\",\"name\":\"X10\",\"permissions\":[]}")
				.andExpect(status().isBadRequest());
		post(ADMIN_ROLES, admin(), "not json").andExpect(status().isBadRequest());
		post(ADMIN_ROLES, admin(), createRoleBody("TENANT", UUID.randomUUID().toString(), "X11", null, "reports:read"))
				.andExpect(status().isNotFound());

		assertThat(count("roles")).isEqualTo(before);
		assertThat(auditRows()).as("a rejected request writes no audit row").isEqualTo(audit);
	}

	// ---------------------------------------------------------------------------------------------- update

	@Test
	void patchRenamesDescribesAndReplacesThePermissionSet() throws Exception {
		JsonNode role = createPlatform("Patchable", "audit:read", "ops:read");
		String uri = ADMIN_ROLES + "/" + role.get("publicId").asString();

		patch(uri, admin(), "{\"name\":\"Renamed\"}").andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Renamed"))
				.andExpect(jsonPath("$.description").value("Some text")).andExpect(jsonPath("$.permissions.length()").value(2))
				.andExpect(jsonPath("$.version").value(1));
		patch(uri, admin(), "{\"permissions\":[\"tenants:read\"]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("Renamed")).andExpect(jsonPath("$.permissions.length()").value(1))
				.andExpect(jsonPath("$.permissions[0]").value("tenants:read"));
		patch(uri, admin(), "{\"description\":\"\"}").andExpect(status().isOk())
				.andExpect(jsonPath("$.description").value((Object) null));
		patch(uri, admin(), "{\"name\":\"All\",\"description\":\"d\",\"permissions\":[]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value("All")).andExpect(jsonPath("$.description").value("d"))
				.andExpect(jsonPath("$.permissions.length()").value(0));
		JsonNode current = bodyOf(get(uri, admin()).andExpect(status().isOk()));

		// the same values again change nothing (no version bump, no audit row)
		long audit = auditRows();
		patch(uri, admin(), "{\"name\":\"All\",\"description\":\"d\",\"permissions\":[]}").andExpect(status().isOk())
				.andExpect(jsonPath("$.version").value(current.get("version").asLong()));
		assertThat(auditRows()).isEqualTo(audit);
	}

	@Test
	void patchRefusesSystemRolesUnknownRolesAndBrokenInput() throws Exception {
		JsonNode role = createPlatform("Target", "audit:read");
		JsonNode other = createPlatform("Other", "audit:read");
		String uri = ADMIN_ROLES + "/" + role.get("publicId").asString();
		long audit = auditRows();

		patch(ADMIN_ROLES + "/" + SystemRoles.PLATFORM_SUPER_ADMIN, admin(), "{\"name\":\"Hacked\"}")
				.andExpect(status().isConflict()).andExpect(jsonPath("$.detail").value("System roles cannot be changed or deleted."));
		patch(ADMIN_ROLES + "/" + SystemRoles.TENANT_VIEWER, admin(), "{\"permissions\":[]}").andExpect(status().isConflict());
		patch(ADMIN_ROLES + "/" + UUID.randomUUID(), admin(), "{\"name\":\"x\"}").andExpect(status().isNotFound())
				.andExpect(jsonPath("$.detail").value("Role not found."));
		patch(ADMIN_ROLES + "/not-a-uuid", admin(), "{\"name\":\"x\"}").andExpect(status().isBadRequest());
		patch(uri, admin(), "{}").andExpect(status().isBadRequest());
		patch(uri, admin(), "not json").andExpect(status().isBadRequest());
		patch(uri, admin(), "{\"name\":\"" + other.get("name").asString() + "\"}").andExpect(status().isConflict());
		patch(uri, admin(), "{\"name\":\"   \"}").andExpect(status().isUnprocessableEntity());
		patch(uri, admin(), "{\"permissions\":[\"webhooks:read\"]}").andExpect(status().isUnprocessableEntity());
		patch(uri, admin(), "{\"permissions\":[\"nope:nope\"]}").andExpect(status().isUnprocessableEntity());
		jdbc.update("update permissions set active = false where code = 'ops:read' and scope = 'PLATFORM'");
		patch(uri, admin(), "{\"permissions\":[\"ops:read\"]}").andExpect(status().isUnprocessableEntity());

		assertThat(auditRows()).as("rejected requests write no audit row").isEqualTo(audit);
		// the role is untouched
		jdbc.update("update permissions set active = true where code = 'ops:read' and scope = 'PLATFORM'");
		get(uri, admin()).andExpect(jsonPath("$.name").value(role.get("name").asString()))
				.andExpect(jsonPath("$.permissions[0]").value("audit:read")).andExpect(jsonPath("$.version").value(0));
	}

	// ---------------------------------------------------------------------------------------------- delete

	@Test
	void deleteRemovesAnUnassignedCustomRoleWith204AndItIsGoneAfterwards() throws Exception {
		JsonNode role = createPlatform("Disposable", "audit:read");
		String uri = ADMIN_ROLES + "/" + role.get("publicId").asString();

		delete(uri, admin()).andExpect(status().isNoContent()).andExpect(content().string(""));
		get(uri, admin()).andExpect(status().isNotFound());
		delete(uri, admin()).andExpect(status().isNotFound());
		assertThat(jdbc.queryForObject("select count(*) from roles where public_id = ?", Long.class,
				UUID.fromString(role.get("publicId").asString()))).isZero();
	}

	@Test
	void deleteRefusesAssignedRolesSystemRolesAndBadIds() throws Exception {
		Role platformRole = customPlatformRole("assigned", "audit:read");
		PlatformUser holder = newUser();
		assignments.assignPlatformRole(holder.getId(), platformRole.publicId());
		Tenant tenant = newTenant();
		Role tenantRole = customTenantRole(tenant.getId(), "assigned-tenant", "reports:read");
		assignments.assignTenantUserRole(newTenantUser(tenant).getId(), tenantRole.publicId());
		long audit = auditRows();

		delete(ADMIN_ROLES + "/" + platformRole.publicId(), admin()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value("The role is assigned to users and cannot be deleted."));
		delete(ADMIN_ROLES + "/" + tenantRole.publicId(), admin()).andExpect(status().isConflict());
		delete(ADMIN_ROLES + "/" + SystemRoles.PLATFORM_READ_ONLY, admin()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.detail").value("System roles cannot be changed or deleted."));
		delete(ADMIN_ROLES + "/" + UUID.randomUUID(), admin()).andExpect(status().isNotFound());
		delete(ADMIN_ROLES + "/not-a-uuid", admin()).andExpect(status().isBadRequest());
		assertThat(auditRows()).isEqualTo(audit);
		get(ADMIN_ROLES + "/" + platformRole.publicId(), admin()).andExpect(status().isOk());

		// once unassigned it can go
		assignments.unassignPlatformRole(holder.getId(), platformRole.publicId());
		delete(ADMIN_ROLES + "/" + platformRole.publicId(), admin()).andExpect(status().isNoContent());
	}

	// ---------------------------------------------------------------------------------------------- permissions

	@Test
	void everyOperationHasItsPermissionAndTheOtherAnswersKeepTheirShape() throws Exception {
		JsonNode role = createPlatform("Guarded", "audit:read");
		String roleUri = ADMIN_ROLES + "/" + role.get("publicId").asString();
		String finance = bearer(newUser(SystemRoles.PLATFORM_FINANCE));
		String support = bearer(newUser(SystemRoles.PLATFORM_SUPPORT));
		String readOnly = bearer(newUser(SystemRoles.PLATFORM_READ_ONLY));

		// roles:read: FINANCE lacks it, SUPPORT and READ_ONLY hold it
		for (String uri : List.of(ADMIN_PERMISSIONS, ADMIN_ROLES, roleUri)) {
			get(uri, finance).andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(DENIED))
					.andExpect(jsonPath("$.requiredPermission").value("roles:read"));
			get(uri, support).andExpect(status().isOk());
			get(uri, readOnly).andExpect(status().isOk());
			get(uri, "Bearer garbage").andExpect(status().isUnauthorized());
			get(uri, "Bearer " + tokens().tenantToken()).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").doesNotExist());
		}
		// roles:write: nobody but SUPER_ADMIN
		for (String auth : List.of(support, readOnly, finance)) {
			post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, "Nope", null)).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").value("roles:write"));
			patch(roleUri, auth, "{\"name\":\"Nope\"}").andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").value("roles:write"));
			delete(roleUri, auth).andExpect(status().isForbidden())
					.andExpect(jsonPath("$.requiredPermission").value("roles:write"))
					.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		}
		get(roleUri, admin()).andExpect(status().isOk()).andExpect(jsonPath("$.name").value(role.get("name").asString()));
		delete(roleUri, admin()).andExpect(status().isNoContent());
	}

	@Test
	void aCustomRoleWithRolesWriteCanManageRolesAndOnlyThat() throws Exception {
		Role manager = customPlatformRole("role-manager", "roles:read", "roles:write");
		PlatformUser user = newUser();
		assignments.assignPlatformRole(user.getId(), manager.publicId());
		String auth = bearer(user);

		post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, "Made by manager-" + UUID.randomUUID(), null, "audit:read"))
				.andExpect(status().isCreated()).andExpect(header().exists("Location"));
		get("/api/v1/tenants", auth).andExpect(status().isForbidden()).andExpect(jsonPath("$.requiredPermission").value("tenants:read"));
	}
}
