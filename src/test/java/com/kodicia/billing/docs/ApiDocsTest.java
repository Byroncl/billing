package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The OpenAPI documents (one per audience) and the Scalar page are served without any credential. */
@SpringBootTest
@AutoConfigureMockMvc
class ApiDocsTest {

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
	void everyGroupIsValidOpenApi3WithTitle() throws Exception {
		for (String group : List.of("admin", "merchant", "widget")) {
			JsonNode d = doc(group);
			assertThat(d.get("openapi").asString()).startsWith("3.");
			assertThat(d.get("info").get("title").asString()).isEqualTo("Kodicia Billing API");
			assertThat(d.get("info").get("version").asString()).isNotBlank();
		}
	}

	@Test
	void pathsLiveInExactlyTheirGroup() throws Exception {
		List<String> admin = paths(doc("admin"));
		List<String> merchant = paths(doc("merchant"));
		List<String> widget = paths(doc("widget"));

		assertThat(merchant).isNotEmpty().allMatch(p -> p.startsWith("/api/v1/merchant/"));
		assertThat(merchant).contains("/api/v1/merchant/checkout-sessions", "/api/v1/merchant/transactions");
		assertThat(widget).containsExactlyInAnyOrder("/api/v1/checkout/session", "/api/v1/checkout/session/pay",
				"/api/v1/checkout/session/result");
		assertThat(merchant).doesNotContain("/api/v1/checkout/session/result");
		assertThat(admin).doesNotContain("/api/v1/checkout/session/result");
		assertThat(admin).isNotEmpty().noneMatch(p -> p.startsWith("/api/v1/merchant/") || p.startsWith("/api/v1/checkout/"));
		assertThat(admin).contains("/api/v1/tenants", "/api/v1/gateways");
		assertThat(admin).anyMatch(p -> p.endsWith("/api-keys")).anyMatch(p -> p.endsWith("/users"))
				.anyMatch(p -> p.endsWith("/settings")).anyMatch(p -> p.endsWith("/limits"));
	}

	@Test
	void securitySchemesAppliedToTheRightGroupOnly() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode apiKey = merchant.at("/components/securitySchemes/ApiKeyAuth");
		assertThat(apiKey.get("type").asString()).isEqualTo("apiKey");
		assertThat(apiKey.get("in").asString()).isEqualTo("header");
		assertThat(apiKey.get("name").asString()).isEqualTo("X-API-Key");
		assertThat(merchant.at("/paths/~1api~1v1~1merchant~1transactions/get/security/0/ApiKeyAuth").isMissingNode()).isFalse();
		assertThat(merchant.toString()).doesNotContain("CheckoutToken");

		JsonNode widget = doc("widget");
		JsonNode token = widget.at("/components/securitySchemes/CheckoutToken");
		assertThat(token.get("type").asString()).isEqualTo("apiKey");
		assertThat(token.get("in").asString()).isEqualTo("header");
		assertThat(token.get("name").asString()).isEqualTo("X-Checkout-Token");
		assertThat(widget.at("/paths/~1api~1v1~1checkout~1session~1pay/post/security/0/CheckoutToken").isMissingNode())
				.isFalse();
		assertThat(widget.toString()).doesNotContain("ApiKeyAuth");

		// The public key scheme sits next to the token on the widget group, as ONE requirement (both are needed).
		JsonNode publicKey = widget.at("/components/securitySchemes/PublicKey");
		assertThat(publicKey.get("type").asString()).isEqualTo("apiKey");
		assertThat(publicKey.get("in").asString()).isEqualTo("header");
		assertThat(publicKey.get("name").asString()).isEqualTo("X-Public-Key");
		assertThat(publicKey.get("description").asString()).containsIgnoringCase("not a secret");
		for (String path : List.of("~1api~1v1~1checkout~1session", "~1api~1v1~1checkout~1session~1pay",
				"~1api~1v1~1checkout~1session~1result")) {
			JsonNode security = widget.at("/paths/" + path).iterator().next().path("security");
			assertThat(security.size()).as(path).isEqualTo(1);
			assertThat(security.get(0).has("CheckoutToken")).as(path).isTrue();
			assertThat(security.get(0).has("PublicKey")).as(path).isTrue();
		}
		assertThat(merchant.at("/components/securitySchemes/PublicKey").isMissingNode()).isTrue();
		assertThat(doc("admin").at("/components/securitySchemes/PublicKey").isMissingNode()).isTrue();

		String admin = doc("admin").toString();
		assertThat(admin).doesNotContain("ApiKeyAuth").doesNotContain("CheckoutToken");
	}

	@Test
	void theKeyPairIsExplainedWithTheHonestCaveatAndTheRotationEndpointIsAdminOnly() throws Exception {
		String merchant = doc("merchant").at("/info/description").asString();
		assertThat(merchant).contains("X-Public-Key").contains("kod_pk_").containsIgnoringCase("not a secret")
				.containsIgnoringCase("one-time").containsIgnoringCase("allowed origins");
		String widget = doc("widget").at("/info/description").asString();
		assertThat(widget).contains("X-Public-Key").contains("X-Checkout-Token").containsIgnoringCase("same");

		JsonNode admin = doc("admin");
		JsonNode rotate = admin.at("/paths/~1api~1v1~1tenants~1{tenantPublicId}~1api-keys~1{publicId}~1public-key/post");
		assertThat(rotate.isMissingNode()).isFalse();
		assertThat(rotate.path("summary").asString()).containsIgnoringCase("public key");
		assertThat(rotate.path("tags").get(0).asString()).isEqualTo("API keys");
		assertThat(rotate.at("/security/0/BearerAuth").isMissingNode()).isFalse();
		for (String code : List.of("200", "401", "403", "404", "503")) {
			assertThat(rotate.at("/responses/" + code).isMissingNode()).as(code).isFalse();
		}
		assertThat(rotate.at("/responses/200/content").iterator().next().at("/schema/$ref").asString())
				.endsWith("/ApiKeyResponse");
		assertThat(admin.at("/components/schemas/ApiKeyResponse/properties/publicKey").isMissingNode()).isFalse();
		assertThat(admin.at("/components/schemas/CreatedApiKeyResponse/properties/publicKey").isMissingNode()).isFalse();
		assertThat(admin.at("/components/schemas/ApiKeyResponse/properties/publicKey/description").asString())
				.containsIgnoringCase("not a secret");
		assertThat(doc("merchant").toString()).doesNotContain("/public-key\"");
	}

	@Test
	void resultEndpointIsDocumentedWithPollingGuidanceAndOnlyThreeFields() throws Exception {
		JsonNode widget = doc("widget");
		JsonNode op = widget.at("/paths/~1api~1v1~1checkout~1session~1result/get");
		assertThat(op.isMissingNode()).isFalse();
		assertThat(op.path("summary").asString()).isNotBlank();
		assertThat(op.path("tags").get(0).asString()).isEqualTo("Checkout widget");
		assertThat(op.path("description").asString()).contains("2 seconds").contains("60 seconds")
				.containsIgnoringCase("webhook");
		assertThat(op.at("/security/0/CheckoutToken").isMissingNode()).isFalse();
		assertThat(op.at("/responses/200/content/*~1*/schema/$ref").asString())
				.endsWith("/CheckoutResultResponse");
		for (String code : List.of("401", "403", "410")) {
			assertThat(op.at("/responses/" + code).isMissingNode()).as(code).isFalse();
		}
		JsonNode props = widget.at("/components/schemas/CheckoutResultResponse/properties");
		List<String> names = new ArrayList<>();
		props.propertyNames().forEach(names::add);
		assertThat(names).containsExactlyInAnyOrder("sessionStatus", "paymentStatus", "completedAt", "action", "phase", "queue");
		assertThat(doc("merchant").toString()).doesNotContain("CheckoutResultResponse");
	}

	@Test
	void everyOperationHasTagAndSummary()throws Exception {
		for (String group : List.of("admin", "merchant", "widget")) {
			JsonNode paths = doc(group).get("paths");
			paths.propertyNames().forEach(p -> paths.get(p).propertyNames().forEach(method -> {
				JsonNode op = paths.get(p).get(method);
				assertThat(op.path("summary").asString()).as(group + " " + method + " " + p + " summary").isNotBlank();
				assertThat(op.path("tags").size()).as(group + " " + method + " " + p + " tags").isGreaterThan(0);
				assertThat(op.path("tags").get(0).asString()).doesNotEndWith("-controller");
			}));
		}
	}

	@Test
	void problemDetailComponentAndErrorResponses() throws Exception {
		JsonNode merchant = doc("merchant");
		assertThat(merchant.at("/components/schemas/ProblemDetail").isMissingNode()).isFalse();
		JsonNode get = merchant.at("/paths/~1api~1v1~1merchant~1transactions~1{publicId}/get/responses");
		assertThat(get.has("401")).isTrue();
		assertThat(get.has("403")).isTrue();
		assertThat(get.has("404")).isTrue();
		assertThat(get.at("/404/content/application~1problem+json/schema").isMissingNode()).isFalse();
		// Not blanket: a read-only GET by id never conflicts.
		assertThat(get.has("409")).isFalse();
	}

	@Test
	void checkoutSessionTokenDocumentedOnlyInTheCreateResponse() throws Exception {
		JsonNode schemas = doc("merchant").at("/components/schemas");
		assertThat(schemas.at("/CreatedCheckoutSessionResponse/properties/token").isMissingNode()).isFalse();
		assertThat(schemas.at("/CreatedCheckoutSessionResponse/properties/token/description").asString())
				.containsIgnoringCase("only once");
		assertThat(schemas.at("/CheckoutSessionResponse/properties/token").isMissingNode()).isTrue();
		assertThat(doc("widget").at("/components/schemas/CheckoutSessionPublicView/properties/token").isMissingNode())
				.isTrue();
	}

	@Test
	void noSecretsOrInternalIdsInAnySchema() throws Exception {
		for (String group : List.of("admin", "merchant", "widget")) {
			JsonNode d = doc(group);
			JsonNode schemas = d.at("/components/schemas");
			schemas.propertyNames().forEach(name -> {
				JsonNode props = schemas.get(name).path("properties");
				assertThat(props.has("keyHash")).as(name + ".keyHash").isFalse();
				assertThat(props.has("tokenHash")).as(name + ".tokenHash").isFalse();
				assertThat(props.has("passwordHash")).as(name + ".passwordHash").isFalse();
				if (!name.endsWith("Request")) { // credentials are write-only: accepted on requests, never returned
					assertThat(props.has("credentials")).as(name + ".credentials").isFalse();
				}
				assertThat(props.has("id")).as(name + ".id (numeric internal id)").isFalse();
				assertThat(props.has("tenantId")).as(name + ".tenantId").isFalse();
			});
		}
	}

	@Test
	void examplesNeverContainRealLookingSecrets() throws Exception {
		for (String group : List.of("admin", "merchant", "widget")) {
			String all = doc(group).toString();
			assertThat(all).as(group).doesNotContainPattern("kod_(live|test)_[A-Za-z0-9]{16,}");
			assertThat(all).as(group).doesNotContainPattern("whsec_[A-Za-z0-9]{20,}");
		}
		String merchant = doc("merchant").toString();
		assertThat(merchant).contains("EXAMPLE");
	}

	@Test
	void docsAreReachableWithoutCredentials() throws Exception {
		mvc.perform(get("/v3/api-docs/merchant")).andExpect(status().isOk());
		mvc.perform(get("/v3/api-docs/widget")).andExpect(status().isOk());
		mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
	}

	@Test
	void scalarPageIsServedAsHtml() throws Exception {
		String body = mvc.perform(get("/scalar")).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString();
		assertThat(body).containsIgnoringCase("<html");
		assertThat(body).contains("/v3/api-docs/merchant");
	}
}
