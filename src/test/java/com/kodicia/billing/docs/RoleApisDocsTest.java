package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The role, permission and assignment APIs (T40b2) in the documentation: every new path in the admin group only, with the
 * permission GENERATED from the annotation, the error codes of each, the single DELETE of the API documented as the one
 * exception, fake examples, no internal ids, and the new {@code roles} / {@code roleIds} fields of the user resources.
 * Same context as the other docs tests (no new Spring context).
 */
@SpringBootTest
@AutoConfigureMockMvc
class RoleApisDocsTest {

	private static final String EXTENSION = "x-required-permission";
	private static final String ROLES = "/api/v1/admin/roles";
	private static final String ROLE = ROLES + "/{publicId}";
	private static final String PLATFORM_ROLES = "/api/v1/platform-users/{publicId}/roles";
	private static final String TENANT_ROLES = "/api/v1/tenants/{tenantPublicId}/users/{userPublicId}/roles";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString());
	}

	private static String pointer(String path, String method) {
		return "/paths/" + path.replace("/", "~1") + "/" + method;
	}

	private record Endpoint(String path, String method, String permission, String success) {
		@Override
		public String toString() {
			return method + " " + path;
		}
	}

	private static final List<Endpoint> ENDPOINTS = List.of(
			new Endpoint("/api/v1/admin/permissions", "get", "roles:read", "200"),
			new Endpoint(ROLES, "get", "roles:read", "200"), new Endpoint(ROLES, "post", "roles:write", "201"),
			new Endpoint(ROLE, "get", "roles:read", "200"), new Endpoint(ROLE, "patch", "roles:write", "200"),
			new Endpoint(ROLE, "delete", "roles:write", "204"),
			new Endpoint(PLATFORM_ROLES, "get", "platform-users:read", "200"),
			new Endpoint(PLATFORM_ROLES, "put", "platform-users:write", "200"),
			new Endpoint(TENANT_ROLES, "get", "users:read", "200"), new Endpoint(TENANT_ROLES, "put", "users:write", "200"));

	@Test
	void everyNewOperationIsInTheAdminGroupOnlyWithItsGeneratedPermissionAndSuccessCode() throws Exception {
		JsonNode admin = doc("admin");
		for (Endpoint e : ENDPOINTS) {
			JsonNode op = admin.at(pointer(e.path(), e.method()));
			assertThat(op.isMissingNode()).as(e.toString()).isFalse();
			assertThat(op.get(EXTENSION).asString()).as(e.toString()).isEqualTo(e.permission());
			assertThat(op.get("description").asString()).as(e.toString()).contains("`" + e.permission() + "`");
			assertThat(op.get("summary").asString()).as(e.toString()).isNotBlank();
			assertThat(op.at("/responses/" + e.success()).isMissingNode()).as(e + " " + e.success()).isFalse();
			assertThat(op.at("/security/0/BearerAuth").isMissingNode()).as(e.toString()).isFalse();
			assertThat(op.at("/responses/403/content/application~1problem+json/schema/$ref").asString()).as(e.toString())
					.endsWith("/PermissionDenied");
			for (String code : List.of("401", "403", "429", "503")) {
				assertThat(op.at("/responses/" + code).isMissingNode()).as(e + " " + code).isFalse();
			}
			op.path("parameters").forEach(p -> assertThat(p.path("description").asString()).as(e + " " + p.get("name"))
					.isNotBlank());
		}
		for (String other : List.of("merchant", "widget", "auth", "webhooks")) {
			String text = doc(other).get("paths").toString();
			assertThat(text).doesNotContain("/roles").doesNotContain("/admin/permissions");
		}
	}

	@Test
	void theErrorCodesOfEachOperationAreDocumented() throws Exception {
		JsonNode admin = doc("admin");
		for (Endpoint e : ENDPOINTS) {
			JsonNode op = admin.at(pointer(e.path(), e.method()));
			boolean write = !e.method().equals("get");
			boolean byId = e.path().contains("{");
			if (write) {
				assertThat(op.at("/responses/409").isMissingNode()).as(e.toString()).isFalse();
				assertThat(op.at("/responses/400").isMissingNode()).as(e.toString()).isFalse();
			}
			if (byId || e.path().equals(ROLES)) {
				assertThat(op.at("/responses/404").isMissingNode()).as(e.toString()).isFalse();
			}
			if (write && !e.method().equals("delete") || e.path().equals(ROLES) && e.method().equals("get")) {
				assertThat(op.at("/responses/400").isMissingNode()).as(e.toString()).isFalse();
			}
			if (write && !e.method().equals("delete")) {
				assertThat(op.at("/responses/422").isMissingNode()).as(e + " 422").isFalse();
			}
		}
		assertThat(admin.at(pointer("/api/v1/admin/permissions", "get") + "/responses/400").isMissingNode()).isFalse();
		// the last SUPER_ADMIN rule answers 409 on the platform user assignment and is described there
		assertThat(admin.at(pointer(PLATFORM_ROLES, "put")).toString()).contains("SUPER_ADMIN");
		// the role-in-use and system-role conflicts of the delete are described
		assertThat(admin.at(pointer(ROLE, "delete") + "/description").asString()).contains("single").contains("DELETE");
	}

	@Test
	void theOnlyDeleteOfTheWholeApiIsTheRoleDeletionAndItIsDocumentedAsTheSingleException() throws Exception {
		List<String> deletes = new ArrayList<>();
		for (String group : List.of("admin", "merchant", "widget", "auth", "webhooks")) {
			JsonNode paths = doc(group).get("paths");
			paths.propertyNames().forEach(path -> {
				if (paths.get(path).has("delete")) {
					deletes.add(group + " " + path);
				}
			});
		}
		assertThat(deletes).containsExactly("admin " + ROLE);
		JsonNode op = doc("admin").at(pointer(ROLE, "delete"));
		assertThat(op.at("/responses/204/description").asString()).isNotBlank();
		String description = op.get("description").asString();
		assertThat(description).contains("only DELETE").contains("no deletion");
		assertThat(description).contains("system").contains("assigned");
	}

	@Test
	void newSchemasHaveFakeExamplesAndNeverExposeInternalIds() throws Exception {
		JsonNode schemas = doc("admin").at("/components/schemas");
		Set<String> forbidden = Set.of("id", "tenantId", "roleId", "permissionId", "userId", "platformUserId", "password",
				"passwordHash");
		for (String name : List.of("RoleResponse", "PermissionResponse", "RoleRef", "CreateRoleRequest", "UpdateRoleRequest",
				"ReplaceRolesRequest")) {
			JsonNode properties = schemas.at("/" + name + "/properties");
			assertThat(properties.isMissingNode()).as(name).isFalse();
			Set<String> names = new TreeSet<>();
			properties.propertyNames().forEach(names::add);
			assertThat(names).as(name).doesNotContainAnyElementsOf(forbidden);
			for (String property : names) {
				JsonNode p = properties.get(property);
				assertThat(p.has("example") || p.has("description") || p.has("$ref") || p.has("items")).as(name + "." + property)
						.isTrue();
			}
		}
		JsonNode role = schemas.at("/RoleResponse/properties");
		assertThat(role.at("/publicId/example").asString()).isNotBlank();
		assertThat(role.at("/name/example").asString()).isNotBlank();
		assertThat(role.at("/permissions/items/type").asString()).isEqualTo("string");
		assertThat(role.at("/scope/example").asString()).isEqualTo("PLATFORM");
		assertThat(schemas.at("/CreateRoleRequest/properties/permissions").isMissingNode()).isFalse();
		assertThat(schemas.at("/ReplaceRolesRequest/properties/roleIds/items/format").asString()).isEqualTo("uuid");
		assertThat(schemas.toString()).doesNotContainPattern("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}");
	}

	@Test
	void theUserResourcesGainRolesAndTheCreationRequestsGainRoleIdsWithTheirDefaults() throws Exception {
		JsonNode schemas = doc("admin").at("/components/schemas");
		for (String response : List.of("PlatformUserResponse", "UserResponse")) {
			JsonNode roles = schemas.at("/" + response + "/properties/roles");
			assertThat(roles.isMissingNode()).as(response).isFalse();
			assertThat(roles.at("/items/type").asString()).as(response).isEqualTo("string");
			assertThat(roles.get("description").asString()).as(response).contains("names");
		}
		JsonNode platform = schemas.at("/CreatePlatformUserRequest/properties/roleIds");
		JsonNode tenant = schemas.at("/CreateUserRequest/properties/roleIds");
		assertThat(platform.at("/items/format").asString()).isEqualTo("uuid");
		assertThat(tenant.at("/items/format").asString()).isEqualTo("uuid");
		assertThat(platform.get("description").asString()).contains("READ_ONLY").contains("[]");
		assertThat(tenant.get("description").asString()).contains("VIEWER").contains("[]");
		// the existing fields are all still there (additive change)
		JsonNode platformResponse = schemas.at("/PlatformUserResponse/properties");
		for (String field : List.of("publicId", "email", "firstName", "lastName", "active", "blocked", "lastLoginAt",
				"createdAt", "updatedAt", "version")) {
			assertThat(platformResponse.has(field)).as(field).isTrue();
		}
	}

	@Test
	void theAdminGroupExplainsTheRulesOfTheRoleApis() throws Exception {
		String description = doc("admin").at("/info/description").asString();
		assertThat(description).contains("SUPER_ADMIN").contains("DELETE");
	}
}
