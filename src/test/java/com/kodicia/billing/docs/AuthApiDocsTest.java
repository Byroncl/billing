package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kodicia.billing.auth.PlatformAuthenticationFilter;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Docs for platform auth: the public {@code auth} group and the BearerAuth scheme on the admin group. */
@SpringBootTest
@AutoConfigureMockMvc
class AuthApiDocsTest {

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		String body = mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString();
		return json.readTree(body);
	}

	private List<String> paths(JsonNode doc) {
		List<String> out = new ArrayList<>();
		doc.get("paths").propertyNames().forEach(out::add);
		return out;
	}

	@Test
	void authGroupHoldsExactlyTheLoginAndRefreshEndpointsWithoutAnySecurity() throws Exception {
		JsonNode auth = doc("auth");
		assertThat(auth.get("openapi").asString()).startsWith("3.");
		assertThat(auth.get("info").get("title").asString()).isEqualTo("Kodicia Billing API");
		assertThat(paths(auth)).containsExactlyInAnyOrder("/api/v1/auth/platform/login", "/api/v1/auth/tenant/login",
				"/api/v1/auth/tenant/refresh");

		for (String path : List.of("~1api~1v1~1auth~1platform~1login", "~1api~1v1~1auth~1tenant~1login",
				"~1api~1v1~1auth~1tenant~1refresh")) {
			JsonNode op = auth.at("/paths/" + path + "/post");
			assertThat(op.isMissingNode()).isFalse();
			assertThat(op.path("summary").asString()).isNotBlank();
			assertThat(op.path("tags").size()).isGreaterThan(0);
			assertThat(op.has("security")).as("login is public: no security requirement").isFalse();
			assertThat(op.at("/responses/200").isMissingNode()).isFalse();
			assertThat(op.at("/responses/400").isMissingNode()).isFalse();
			assertThat(op.at("/responses/401/content/application~1problem+json/schema").isMissingNode()).isFalse();
			assertThat(op.at("/responses/403").isMissingNode()).isTrue();
		}
		assertThat(auth.at("/components/securitySchemes").isMissingNode() || auth.at("/components/securitySchemes").isEmpty())
				.isTrue();
		assertThat(auth.toString()).doesNotContain("BearerAuth").doesNotContain("ApiKeyAuth")
				.doesNotContain("CheckoutToken");
	}

	@Test
	void loginSchemasExposeOnlyTheDocumentedFields() throws Exception {
		JsonNode schemas = doc("auth").at("/components/schemas");
		List<String> response = new ArrayList<>();
		schemas.at("/LoginResponse/properties").propertyNames().forEach(response::add);
		assertThat(response).containsExactlyInAnyOrder("accessToken", "tokenType", "expiresIn", "kind", "subject", "refreshToken",
				"refreshExpiresIn");
		List<String> request = new ArrayList<>();
		schemas.at("/LoginRequest/properties").propertyNames().forEach(request::add);
		assertThat(request).containsExactlyInAnyOrder("email", "password");
		List<String> refresh = new ArrayList<>();
		schemas.at("/RefreshRequest/properties").propertyNames().forEach(refresh::add);
		assertThat(refresh).containsExactly("refreshToken");
		assertThat(schemas.at("/ProblemDetail").isMissingNode()).isFalse();
	}

	@Test
	void tenantTokensAreDocumentedAsNotConsumedYet() throws Exception {
		JsonNode op = doc("auth").at("/paths/~1api~1v1~1auth~1tenant~1login/post");
		assertThat(op.path("description").asString()).containsIgnoringCase("not accepted")
				.containsIgnoringCase("admin");
	}

	@Test
	void adminGroupDeclaresBearerAuthOnEveryOperationAndNoOtherScheme() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode scheme = admin.at("/components/securitySchemes/BearerAuth");
		assertThat(scheme.get("type").asString()).isEqualTo("http");
		assertThat(scheme.get("scheme").asString()).isEqualTo("bearer");
		assertThat(scheme.get("bearerFormat").asString()).isEqualTo("JWT");

		JsonNode paths = admin.get("paths");
		paths.propertyNames().forEach(p -> paths.get(p).propertyNames().forEach(method -> {
			JsonNode op = paths.get(p).get(method);
			assertThat(op.at("/security/0/BearerAuth").isMissingNode()).as(method + " " + p).isFalse();
			assertThat(op.at("/responses/401/content/application~1problem+json/schema").isMissingNode())
					.as(method + " " + p + " 401").isFalse();
			assertThat(op.at("/responses/403").isMissingNode()).as(method + " " + p + " 403").isFalse();
		}));
		assertThat(admin.toString()).doesNotContain("ApiKeyAuth").doesNotContain("CheckoutToken");
		assertThat(admin.at("/info/description").asString()).doesNotContain("no authentication")
				.doesNotContain("currently has no");
	}

	@Test
	void otherGroupsDoNotDeclareBearerAuth() throws Exception {
		assertThat(doc("merchant").toString()).doesNotContain("BearerAuth");
		assertThat(doc("widget").toString()).doesNotContain("BearerAuth");
	}

	@Test
	void platformUsersPathsLiveInTheAdminGroupAndMatchTheProtectedPrefixes() throws Exception {
		List<String> admin = paths(doc("admin"));
		assertThat(admin).contains("/api/v1/platform-users", "/api/v1/platform-users/{publicId}",
				"/api/v1/platform-users/{publicId}/activate", "/api/v1/platform-users/{publicId}/deactivate",
				"/api/v1/platform-users/{publicId}/block", "/api/v1/platform-users/{publicId}/unblock",
				"/api/v1/platform-users/{publicId}/password");
		// Every admin path is under a protected prefix and the auth group is under none of them.
		assertThat(admin).allMatch(p -> PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream()
				.anyMatch(prefix -> p.equals(prefix) || p.startsWith(prefix + "/")));
		assertThat(paths(doc("auth"))).noneMatch(p -> PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream()
				.anyMatch(prefix -> p.equals(prefix) || p.startsWith(prefix + "/")));
		assertThat(paths(doc("merchant"))).noneMatch(p -> p.contains("platform-users") || p.contains("/auth/"));
	}

	@Test
	void platformUserSchemasNeverExposeHashesOrInternalIds() throws Exception {
		JsonNode schemas = doc("admin").at("/components/schemas");
		JsonNode response = schemas.at("/PlatformUserResponse/properties");
		assertThat(response.isMissingNode()).isFalse();
		for (String forbidden : List.of("password", "passwordHash", "id", "newPassword")) {
			assertThat(response.has(forbidden)).as(forbidden).isFalse();
		}
		assertThat(schemas.at("/CreatePlatformUserRequest/properties/password").isMissingNode()).isFalse();
		assertThat(schemas.at("/ChangePlatformUserPasswordRequest/properties/newPassword").isMissingNode()).isFalse();
		assertThat(doc("admin").toString()).doesNotContainPattern("eyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}");
	}

	@Test
	void scalarListsTheAuthDocument() throws Exception {
		String body = mvc.perform(get("/scalar")).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString();
		assertThat(body).contains("/v3/api-docs/auth");
	}
}
