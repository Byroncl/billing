package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
 * Every admin operation shows the permission it requires, GENERATED from {@code @RequiresPermission} (never typed by
 * hand), and documents the 403 whose body carries {@code requiredPermission}. Same context as the other docs tests.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AdminPermissionDocsTest {

	static final String EXTENSION = "x-required-permission";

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

	private static Set<String> platformCodes() {
		return PermissionCatalog.defaults().permissions().stream().filter(p -> p.scope() == PermissionScope.PLATFORM)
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
	void everyOperationOfTheAdminGroupListsAValidPlatformPermission() throws Exception {
		List<Op> ops = operations(doc("admin"));
		assertThat(ops).hasSizeGreaterThanOrEqualTo(60);
		for (Op op : ops) {
			JsonNode permission = op.op().get(EXTENSION);
			assertThat(permission).as(op + " has " + EXTENSION).isNotNull();
			assertThat(platformCodes()).as(op.toString()).contains(permission.asString());
			assertThat(op.op().get("description").asString()).as(op.toString()).contains("`" + permission.asString() + "`")
					.contains("Required permission");
		}
	}

	@Test
	void theDocumentedPermissionIsExactlyTheAnnotationOfTheHandler() throws Exception {
		JsonNode admin = doc("admin");
		int checked = 0;
		for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mapping.getHandlerMethods().entrySet()) {
			RequiresPermission annotation = e.getValue().getMethodAnnotation(RequiresPermission.class);
			if (annotation == null || e.getKey().getPathPatternsCondition() == null) {
				continue;
			}
			for (String pattern : e.getKey().getPathPatternsCondition().getPatternValues()) {
				if (pattern.startsWith("/api/v1/tenant/")) {
					continue; // the tenant portal (T40c) has its own group and its own test: TenantPortalDocsTest
				}
				for (var method : e.getKey().getMethodsCondition().getMethods()) {
					JsonNode op = admin.at("/paths/" + pattern.replace("/", "~1") + "/" + method.name().toLowerCase());
					assertThat(op.isMissingNode()).as(method + " " + pattern).isFalse();
					assertThat(op.get(EXTENSION).asString()).as(method + " " + pattern).isEqualTo(annotation.value());
					checked++;
				}
			}
		}
		assertThat(checked).isGreaterThanOrEqualTo(60);
	}

	@Test
	void everyAdminOperationDocuments403WithTheRequiredPermissionProperty() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode schema = admin.at("/components/schemas/PermissionDenied");
		assertThat(schema.isMissingNode()).isFalse();
		assertThat(schema.at("/properties/requiredPermission/type").asString()).isEqualTo("string");
		assertThat(schema.at("/properties/requiredPermission/description").asString()).isNotBlank();
		for (String property : List.of("type", "title", "status", "detail", "instance")) {
			assertThat(schema.at("/properties/" + property).isMissingNode()).as(property).isFalse();
		}
		for (Op op : operations(admin)) {
			JsonNode forbidden = op.op().at("/responses/403");
			assertThat(forbidden.isMissingNode()).as(op + " 403").isFalse();
			assertThat(forbidden.at("/content/application~1problem+json/schema/$ref").asString()).as(op.toString())
					.isEqualTo("#/components/schemas/PermissionDenied");
			String permission = op.op().get(EXTENSION).asString();
			assertThat(forbidden.get("description").asString()).as(op.toString()).contains("`" + permission + "`")
					.contains("requiredPermission");
		}
	}

	@Test
	void theAdminGroupDescriptionExplainsPermissionsAndTheDenyByDefaultRule() throws Exception {
		String description = doc("admin").at("/info/description").asString();
		assertThat(description).contains("permission").contains("requiredPermission").contains("The required permission is missing.")
				.contains("x-required-permission");
	}

	@Test
	void otherGroupsDocumentNoPermissionExtensionAndKeepTheirOwn403() throws Exception {
		for (String group : List.of("merchant", "widget", "auth", "webhooks")) {
			JsonNode other = doc(group);
			assertThat(other.toString()).as(group).doesNotContain(EXTENSION).doesNotContain("PermissionDenied")
					.doesNotContain("requiredPermission");
		}
	}

	@Test
	void sampleOperationsShowTheExpectedCodes() throws Exception {
		JsonNode admin = doc("admin");
		assertThat(admin.at("/paths/~1api~1v1~1tenants/post/" + EXTENSION).asString()).isEqualTo("tenants:write");
		assertThat(admin.at("/paths/~1api~1v1~1tenants/get/" + EXTENSION).asString()).isEqualTo("tenants:read");
		assertThat(admin.at("/paths/~1api~1v1~1admin~1crypto~1reencrypt/post/" + EXTENSION).asString()).isEqualTo("crypto:rotate");
		assertThat(admin.at("/paths/~1api~1v1~1admin~1crypto~1status/get/" + EXTENSION).asString()).isEqualTo("crypto:read");
		assertThat(admin.at("/paths/~1api~1v1~1admin~1ops~1audit/get/" + EXTENSION).asString()).isEqualTo("audit:read");
		assertThat(admin.at("/paths/~1api~1v1~1admin~1ops~1outbox~1jobs~1{publicId}~1retry/post/" + EXTENSION).asString())
				.isEqualTo("ops:write");
	}

	@Test
	void theDocumentsStayFreeOfInternalFieldsAndSecrets() throws Exception {
		String admin = doc("admin").toString();
		assertThat(admin).doesNotContain("passwordHash").doesNotContain("credentialsEncrypted").doesNotContain("tokenEncrypted");
	}
}
