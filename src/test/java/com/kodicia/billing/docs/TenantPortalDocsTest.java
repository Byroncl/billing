package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.roles.AuthenticatedOnly;
import com.kodicia.billing.roles.RequiresPermission;
import com.kodicia.billing.roles.domain.PermissionCatalog;
import com.kodicia.billing.roles.domain.PermissionDef;
import com.kodicia.billing.roles.domain.PermissionScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The {@code tenant} group of the API documentation (T40c): the bearer scheme for tenant tokens, the permission of EVERY
 * operation GENERATED from {@code @RequiresPermission} (or the explicit authenticated-only note generated from
 * {@code @AuthenticatedOnly}), the documented 401, 403, 429 and 503, and that the other groups did not change. Same Spring
 * context as the other docs tests.
 */
@SpringBootTest
@AutoConfigureMockMvc
class TenantPortalDocsTest {

	static final String EXTENSION = "x-required-permission";
	static final String AUTHENTICATED_ONLY = "x-authenticated-only";

	@Autowired
	MockMvc mvc;
	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mapping;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString());
	}

	private static Set<String> tenantCodes() {
		return PermissionCatalog.defaults().permissions().stream().filter(p -> p.scope() == PermissionScope.TENANT)
				.map(PermissionDef::code).collect(Collectors.toSet());
	}

	private record Op(String path, String method, JsonNode op) {
		@Override
		public String toString() {
			return method + " " + path;
		}
	}

	private static List<Op> operations(JsonNode doc) {
		List<Op> ops = new ArrayList<>();
		doc.get("paths").properties().forEach(path -> path.getValue().properties().forEach(m -> {
			if (List.of("get", "post", "put", "patch", "delete", "head", "options").contains(m.getKey())) {
				ops.add(new Op(path.getKey(), m.getKey(), m.getValue()));
			}
		}));
		return ops;
	}

	@Test
	void theTenantGroupDocumentsEveryPortalPathAndNothingElse() throws Exception {
		List<Op> ops = operations(doc("tenant"));
		assertThat(ops).extracting(Op::toString).contains("get /api/v1/tenant/me", "get /api/v1/tenant/transactions",
				"get /api/v1/tenant/transactions/{publicId}", "get /api/v1/tenant/transactions/{publicId}/events",
				"get /api/v1/tenant/reports/summary", "post /api/v1/tenant/transactions/{publicId}/refunds",
				"get /api/v1/tenant/transactions/{publicId}/refunds", "get /api/v1/tenant/refunds/{publicId}");
		assertThat(ops).allMatch(op -> op.path().startsWith("/api/v1/tenant/"));
	}

	@Test
	void everyOperationListsAValidTenantPermissionOrTheExplicitAuthenticatedOnlyNote() throws Exception {
		List<Op> ops = operations(doc("tenant"));
		assertThat(ops).hasSizeGreaterThanOrEqualTo(5);
		int authenticatedOnly = 0;
		for (Op op : ops) {
			JsonNode permission = op.op().get(EXTENSION);
			JsonNode only = op.op().get(AUTHENTICATED_ONLY);
			assertThat(permission != null ^ only != null).as(op + " has exactly one of the two extensions").isTrue();
			String description = op.op().get("description").asString();
			if (permission != null) {
				assertThat(tenantCodes()).as(op.toString()).contains(permission.asString());
				assertThat(description).as(op.toString()).contains("`" + permission.asString() + "`").contains("Required permission");
			}
			else {
				authenticatedOnly++;
				assertThat(only.asBoolean()).as(op.toString()).isTrue();
				assertThat(description).as(op.toString()).contains("Authenticated only").contains("no permission");
			}
		}
		assertThat(authenticatedOnly).as("only /me is authenticated-only").isEqualTo(1);
	}

	@Test
	void theDocumentedPermissionIsExactlyTheAnnotationOfTheHandler() throws Exception {
		JsonNode tenant = doc("tenant");
		int checked = 0;
		for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mapping.getHandlerMethods().entrySet()) {
			if (e.getKey().getPathPatternsCondition() == null) {
				continue;
			}
			for (String pattern : e.getKey().getPathPatternsCondition().getPatternValues()) {
				if (!pattern.startsWith("/api/v1/tenant/")) {
					continue;
				}
				RequiresPermission permission = e.getValue().getMethodAnnotation(RequiresPermission.class);
				boolean only = e.getValue().hasMethodAnnotation(AuthenticatedOnly.class);
				for (var method : e.getKey().getMethodsCondition().getMethods()) {
					JsonNode op = tenant.at("/paths/" + pattern.replace("/", "~1") + "/" + method.name().toLowerCase());
					if (op.isMissingNode()) {
						continue; // a test-only probe handler of another context is not part of this document
					}
					if (permission != null) {
						assertThat(op.get(EXTENSION).asString()).as(method + " " + pattern).isEqualTo(permission.value());
					}
					else {
						assertThat(only).as(method + " " + pattern).isTrue();
						assertThat(op.get(AUTHENTICATED_ONLY).asBoolean()).isTrue();
					}
					checked++;
				}
			}
		}
		assertThat(checked).isGreaterThanOrEqualTo(5);
	}

	@Test
	void theCodesOfTheSampleOperationsAreTheMappedOnes() throws Exception {
		JsonNode tenant = doc("tenant");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1transactions/get/" + EXTENSION).asString()).isEqualTo("transactions:read");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1transactions~1{publicId}/get/" + EXTENSION).asString())
				.isEqualTo("transactions:read");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1transactions~1{publicId}~1events/get/" + EXTENSION).asString())
				.isEqualTo("transactions:read");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1reports~1summary/get/" + EXTENSION).asString()).isEqualTo("reports:read");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1transactions~1{publicId}~1refunds/post/" + EXTENSION).asString())
				.isEqualTo("refunds:write");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1transactions~1{publicId}~1refunds/get/" + EXTENSION).asString())
				.isEqualTo("refunds:read");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1refunds~1{publicId}/get/" + EXTENSION).asString()).isEqualTo("refunds:read");
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1me/get/" + AUTHENTICATED_ONLY).asBoolean()).isTrue();
		assertThat(tenant.at("/paths/~1api~1v1~1tenant~1me/get/" + EXTENSION).isMissingNode()).isTrue();
	}

	@Test
	void theBearerSchemeForTenantTokensIsDeclaredOnEveryOperation() throws Exception {
		JsonNode tenant = doc("tenant");
		JsonNode scheme = tenant.at("/components/securitySchemes/BearerAuth");
		assertThat(scheme.at("/type").asString()).isEqualTo("http");
		assertThat(scheme.at("/scheme").asString()).isEqualTo("bearer");
		assertThat(scheme.at("/bearerFormat").asString()).isEqualTo("JWT");
		assertThat(scheme.at("/description").asString()).contains("tenant").contains("/api/v1/auth/tenant/login");
		for (Op op : operations(tenant)) {
			assertThat(op.op().at("/security/0/BearerAuth").isMissingNode()).as(op.toString()).isFalse();
		}
	}

	@Test
	void every401403429And503AreDocumentedAndThePermissionBodyCarriesRequiredPermission() throws Exception {
		JsonNode tenant = doc("tenant");
		JsonNode schema = tenant.at("/components/schemas/PermissionDenied");
		assertThat(schema.isMissingNode()).isFalse();
		assertThat(schema.at("/properties/requiredPermission/type").asString()).isEqualTo("string");
		for (String property : List.of("type", "title", "status", "detail", "instance")) {
			assertThat(schema.at("/properties/" + property).isMissingNode()).as(property).isFalse();
		}
		for (Op op : operations(tenant)) {
			for (String code : List.of("401", "403", "429", "503")) {
				assertThat(op.op().at("/responses/" + code).isMissingNode()).as(op + " " + code).isFalse();
			}
			assertThat(op.op().at("/responses/429/headers/Retry-After").isMissingNode()).as(op.toString()).isFalse();
			JsonNode forbidden = op.op().at("/responses/403");
			assertThat(forbidden.at("/content/application~1problem+json/schema/$ref").asString()).as(op.toString())
					.isEqualTo("#/components/schemas/PermissionDenied");
			assertThat(forbidden.get("description").asString()).as(op.toString()).contains("tenant");
			JsonNode permission = op.op().get(EXTENSION);
			if (permission != null) {
				assertThat(forbidden.get("description").asString()).as(op.toString()).contains("`" + permission.asString() + "`")
						.contains("requiredPermission");
			}
			assertThat(op.op().at("/responses/401/description").asString()).as(op.toString()).contains("tenant");
		}
	}

	@Test
	void theGroupDescriptionExplainsTheTokenThePermissionsAndTheRateLimit() throws Exception {
		String description = doc("tenant").at("/info/description").asString();
		assertThat(description).contains("tenant").contains("/api/v1/auth/tenant/login").contains("platform token")
				.contains("The required permission is missing.").contains("requiredPermission").contains("x-required-permission")
				.contains("x-authenticated-only").contains("Rate limits").contains("600 requests per minute");
	}

	@Test
	void theTenantGroupIsListedAmongTheDocumentsOfTheScalarPage() throws Exception {
		String page = mvc.perform(get("/scalar")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		assertThat(page).contains("/v3/api-docs/tenant").contains("/v3/api-docs/merchant").contains("/v3/api-docs/admin");
	}

	@Test
	void otherGroupsDocumentNoTenantPortalOperationAndTheAdminGroupIsUnchanged() throws Exception {
		for (String group : List.of("merchant", "widget", "auth", "webhooks", "admin")) {
			JsonNode other = doc(group);
			assertThat(other.get("paths").toString()).as(group).doesNotContain("/api/v1/tenant/\"").doesNotContain("/api/v1/tenant/me")
					.doesNotContain("/api/v1/tenant/transactions");
			assertThat(other.toString()).as(group).doesNotContain(AUTHENTICATED_ONLY);
			if (!group.equals("admin")) {
				assertThat(other.toString()).as(group).doesNotContain(EXTENSION);
			}
		}
		// the admin 403 text still speaks of platform users
		assertThat(doc("admin").at("/paths/~1api~1v1~1tenants/get/description").asString()).contains("a platform user whose roles");
	}

	@Test
	void theDocumentStaysFreeOfInternalFieldsAndSecrets() throws Exception {
		String tenant = doc("tenant").toString();
		assertThat(tenant).doesNotContain("passwordHash").doesNotContain("credentialsEncrypted").doesNotContain("tokenEncrypted")
				.doesNotContain("webhookSecret").doesNotContain("\"tenantId\"").doesNotContain("apiKeyHash");
		JsonNode me = doc("tenant").at("/components/schemas/TenantMeResponse");
		assertThat(me.isMissingNode()).isFalse();
		assertThat(me.at("/properties").propertyNames()).containsExactlyInAnyOrder("publicId", "email", "firstName", "lastName",
				"phone", "profilePhotoUrl", "tenant", "roles", "permissions");
	}
}
