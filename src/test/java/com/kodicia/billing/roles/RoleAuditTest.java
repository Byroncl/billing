package com.kodicia.billing.roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.platform.domain.PlatformUser;
import com.kodicia.billing.roles.domain.PermissionScope;
import com.kodicia.billing.roles.domain.Role;
import com.kodicia.billing.roles.domain.SystemRoles;
import com.kodicia.billing.tenants.domain.Tenant;
import com.kodicia.billing.users.domain.User;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The audit rows of the role and assignment changes (T40b2), through the HTTP API: action, actor, target, related id and
 * result as stored, one row per added or removed role, none for rejected or no-op requests, and nothing but ids and fixed
 * codes in the table. H2 here, PostgreSQL in the Pg subclass; rolled back per test. The rollback semantics (a failure
 * after the change leaves neither change nor row) need real commits and are in {@link RoleAuditRollbackTest}.
 */
public class RoleAuditTest extends RolesApiSupport {

	private PlatformUser actor;
	private String auth;

	private void actor() {
		if (actor == null) {
			actor = newUser(SystemRoles.PLATFORM_SUPER_ADMIN);
			auth = bearer(actor);
		}
	}

	private List<Map<String, Object>> rowsOf(String action) {
		return jdbc.queryForList("select * from admin_audit_log where action = ? and platform_user_id = ? order by id", action,
				actor.getId());
	}

	private List<Map<String, Object>> rows() {
		return jdbc.queryForList("select * from admin_audit_log where platform_user_id = ? order by id", actor.getId());
	}

	@Test
	void creatingAnUpdatingAndDeletingARoleWriteOneRowEachWithTheRoleAsTarget() throws Exception {
		actor();
		JsonNode role = bodyOf(post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, "Audited", "d", "audit:read"))
				.andExpect(status().isCreated()));
		UUID publicId = UUID.fromString(role.get("publicId").asString());

		List<Map<String, Object>> created = rowsOf("ROLE_CREATE");
		assertThat(created).hasSize(1);
		Map<String, Object> row = created.get(0);
		assertThat(row.get("target_type")).isEqualTo("ROLE");
		assertThat(row.get("target_public_id")).isEqualTo(publicId);
		assertThat(row.get("related_public_id")).isNull();
		assertThat(row.get("result_code")).isEqualTo("OK");
		assertThat(row.get("occurred_at")).isNotNull();

		// a PATCH that changes name, description and permissions is ONE row
		patch(ADMIN_ROLES + "/" + publicId, auth, "{\"name\":\"Audited 2\",\"description\":\"e\",\"permissions\":[\"ops:read\"]}")
				.andExpect(status().isOk());
		assertThat(rowsOf("ROLE_UPDATE")).hasSize(1);
		assertThat(rowsOf("ROLE_UPDATE").get(0).get("target_public_id")).isEqualTo(publicId);
		assertThat(rowsOf("ROLE_UPDATE").get(0).get("target_type")).isEqualTo("ROLE");

		delete(ADMIN_ROLES + "/" + publicId, auth).andExpect(status().isNoContent());
		assertThat(rowsOf("ROLE_DELETE")).hasSize(1);
		assertThat(rowsOf("ROLE_DELETE").get(0).get("target_public_id")).as("the row outlives the role").isEqualTo(publicId);
		assertThat(rows()).hasSize(3);
	}

	@Test
	void aPutThatReplacesTheSetWritesOneAssignPerAddedRoleAndOneUnassignPerRemovedRole() throws Exception {
		actor();
		PlatformUser target = newUser(SystemRoles.PLATFORM_READ_ONLY, SystemRoles.PLATFORM_FINANCE);
		String uri = PLATFORM_USERS + "/" + target.getPublicId() + "/roles";

		put(uri, auth, roleIds(SystemRoles.PLATFORM_SUPPORT, SystemRoles.PLATFORM_FINANCE)).andExpect(status().isOk());
		// SUPPORT added, READ_ONLY removed, FINANCE untouched
		List<Map<String, Object>> assigned = rowsOf("ROLE_ASSIGN");
		List<Map<String, Object>> unassigned = rowsOf("ROLE_UNASSIGN");
		assertThat(assigned).hasSize(1);
		assertThat(unassigned).hasSize(1);
		Map<String, Object> row = assigned.get(0);
		assertThat(row.get("platform_user_id")).isEqualTo(actor.getId());
		assertThat(row.get("target_type")).isEqualTo("PLATFORM_USER");
		assertThat(row.get("target_public_id")).isEqualTo(target.getPublicId());
		assertThat(row.get("related_public_id")).isEqualTo(SystemRoles.PLATFORM_SUPPORT);
		assertThat(row.get("result_code")).isEqualTo("OK");
		assertThat(unassigned.get(0).get("target_public_id")).isEqualTo(target.getPublicId());
		assertThat(unassigned.get(0).get("related_public_id")).isEqualTo(SystemRoles.PLATFORM_READ_ONLY);

		// three added at once: three rows
		PlatformUser empty = newUser();
		put(PLATFORM_USERS + "/" + empty.getPublicId() + "/roles", auth,
				roleIds(SystemRoles.PLATFORM_SUPPORT, SystemRoles.PLATFORM_FINANCE, SystemRoles.PLATFORM_READ_ONLY))
				.andExpect(status().isOk());
		assertThat(rowsOf("ROLE_ASSIGN")).hasSize(4);
		assertThat(rowsOf("ROLE_UNASSIGN")).hasSize(1);
	}

	@Test
	void tenantUserAssignmentsAreAuditedWithTheTenantUserAsTarget() throws Exception {
		actor();
		Tenant tenant = newTenant();
		User user = newTenantUser(tenant);
		assignments.assignTenantUserRole(user.getId(), SystemRoles.TENANT_VIEWER);
		String uri = "/api/v1/tenants/" + tenant.getPublicId() + "/users/" + user.getPublicId() + "/roles";

		put(uri, auth, roleIds(SystemRoles.TENANT_ADMIN)).andExpect(status().isOk());

		Map<String, Object> assigned = rowsOf("ROLE_ASSIGN").get(0);
		assertThat(assigned.get("target_type")).isEqualTo("TENANT_USER");
		assertThat(assigned.get("target_public_id")).isEqualTo(user.getPublicId());
		assertThat(assigned.get("related_public_id")).isEqualTo(SystemRoles.TENANT_ADMIN);
		Map<String, Object> unassigned = rowsOf("ROLE_UNASSIGN").get(0);
		assertThat(unassigned.get("target_type")).isEqualTo("TENANT_USER");
		assertThat(unassigned.get("related_public_id")).isEqualTo(SystemRoles.TENANT_VIEWER);
	}

	@Test
	void rejectedAndNoOpRequestsWriteNoAuditRow() throws Exception {
		actor();
		PlatformUser target = newUser(SystemRoles.PLATFORM_READ_ONLY);
		Tenant tenant = newTenant();
		Role foreign = customTenantRole(newTenant().getId(), "foreign", "reports:read");
		Role custom = customPlatformRole("custom", "audit:read");
		String uri = PLATFORM_USERS + "/" + target.getPublicId() + "/roles";

		// 404 / 409 / 422 / 400 on every operation
		post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, "x", null, "webhooks:read")).andExpect(status().isUnprocessableEntity());
		post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, custom.name(), null)).andExpect(status().isConflict());
		patch(ADMIN_ROLES + "/" + SystemRoles.PLATFORM_FINANCE, auth, "{\"name\":\"y\"}").andExpect(status().isConflict());
		patch(ADMIN_ROLES + "/" + UUID.randomUUID(), auth, "{\"name\":\"y\"}").andExpect(status().isNotFound());
		delete(ADMIN_ROLES + "/" + SystemRoles.PLATFORM_FINANCE, auth).andExpect(status().isConflict());
		delete(ADMIN_ROLES + "/" + UUID.randomUUID(), auth).andExpect(status().isNotFound());
		put(uri, auth, roleIds(UUID.randomUUID())).andExpect(status().isNotFound());
		put(uri, auth, roleIds(SystemRoles.TENANT_OWNER)).andExpect(status().isUnprocessableEntity());
		put(uri, auth, "{}").andExpect(status().isBadRequest());
		put(PLATFORM_USERS + "/" + UUID.randomUUID() + "/roles", auth, roleIds(SystemRoles.PLATFORM_FINANCE))
				.andExpect(status().isNotFound());
		User user = newTenantUser(tenant);
		put("/api/v1/tenants/" + tenant.getPublicId() + "/users/" + user.getPublicId() + "/roles", auth, roleIds(foreign.publicId()))
				.andExpect(status().isUnprocessableEntity());
		// no-ops
		put(uri, auth, roleIds(SystemRoles.PLATFORM_READ_ONLY)).andExpect(status().isOk());
		patch(ADMIN_ROLES + "/" + custom.publicId(), auth, "{\"name\":\"" + custom.name() + "\"}").andExpect(status().isOk());
		// reads and user creation are not audited
		get(ADMIN_ROLES, auth).andExpect(status().isOk());
		post(PLATFORM_USERS, auth, "{\"email\":\"" + UUID.randomUUID() + "@kodicia.com\",\"password\":\"a-long-enough-password\","
				+ "\"firstName\":\"P\",\"lastName\":\"S\"}").andExpect(status().isCreated());

		assertThat(rows()).as("nothing audited").isEmpty();
	}

	@Test
	void theTrailListsTheRoleActionsThroughTheExistingAuditEndpoint() throws Exception {
		actor();
		post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, "Visible", null, "audit:read")).andExpect(status().isCreated());
		get("/api/v1/admin/ops/audit?action=ROLE_CREATE&platformUserPublicId=" + actor.getPublicId(), auth)
				.andExpect(status().isOk()).andExpect(jsonPath("$.content[0].action").value("ROLE_CREATE"))
				.andExpect(jsonPath("$.content[0].targetType").value("ROLE")).andExpect(jsonPath("$.content[0].resultCode").exists());
	}

	@Test
	void theAuditTableHoldsOnlyIdsAndFixedCodesNeverPersonalValuesOrPermissionTexts() throws Exception {
		actor();
		PlatformUser target = newUser();
		post(ADMIN_ROLES, auth, createRoleBody("PLATFORM", null, "Secret-looking name", "a description", "audit:read"))
				.andExpect(status().isCreated());
		put(PLATFORM_USERS + "/" + target.getPublicId() + "/roles", auth, roleIds(SystemRoles.PLATFORM_FINANCE))
				.andExpect(status().isOk());

		Set<String> columns = new TreeSet<>(jdbc.queryForList("select lower(column_name) from information_schema.columns "
				+ "where lower(table_name) = 'admin_audit_log'", String.class));
		assertThat(columns).containsExactlyInAnyOrder("id", "platform_user_id", "action", "target_type", "target_public_id",
				"related_public_id", "result_code", "occurred_at");
		String dump = rows().toString();
		assertThat(dump).doesNotContain("Secret-looking name").doesNotContain("a description").doesNotContain("audit:read")
				.doesNotContain(target.getEmail()).doesNotContain(actor.getEmail()).doesNotContain("HASH");
		assertThat(PermissionScope.values()).isNotEmpty();
	}
}
