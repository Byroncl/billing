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

/**
 * Docs of the public provider notification endpoint: the small {@code webhooks} group (no security scheme, only the path
 * the provider calls, the exact answers) and the admin documentation of the new fields and the rotation endpoint.
 */
@SpringBootTest
@AutoConfigureMockMvc
class WebhooksApiDocsTest {

	static final String PATH = "/api/v1/webhooks/payphone/{endpointKey}/NotificacionPago";
	static final String PATH_POINTER = "~1api~1v1~1webhooks~1payphone~1{endpointKey}~1NotificacionPago";
	static final String ROTATE = "/api/v1/tenants/{tenantPublicId}/gateways/{publicId}/notification-key";
	static final String ROTATE_POINTER = "~1api~1v1~1tenants~1{tenantPublicId}~1gateways~1{publicId}~1notification-key";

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

	private List<String> names(JsonNode node) {
		List<String> out = new ArrayList<>();
		node.propertyNames().forEach(out::add);
		return out;
	}

	@Test
	void theWebhooksGroupHoldsExactlyTheNotificationPathWithoutAnySecurity() throws Exception {
		JsonNode webhooks = doc("webhooks");

		assertThat(webhooks.get("openapi").asString()).startsWith("3.");
		assertThat(webhooks.get("info").get("title").asString()).isEqualTo("Kodicia Billing API");
		assertThat(paths(webhooks)).containsExactly(PATH);
		JsonNode op = webhooks.at("/paths/" + PATH_POINTER + "/post");
		assertThat(op.isMissingNode()).isFalse();
		assertThat(op.path("summary").asString()).isNotBlank();
		assertThat(op.path("tags").size()).isGreaterThan(0);
		assertThat(op.has("security")).as("public by Payphone's design: no security requirement").isFalse();
		assertThat(webhooks.at("/components/securitySchemes").isMissingNode() || webhooks.at("/components/securitySchemes").isEmpty())
				.isTrue();
		assertThat(webhooks.toString()).doesNotContain("BearerAuth").doesNotContain("ApiKeyAuth")
				.doesNotContain("CheckoutToken").doesNotContain("PublicKey");
		assertThat(op.at("/responses/401").isMissingNode()).isTrue();
		assertThat(op.at("/responses/403").isMissingNode()).isTrue();
		assertThat(op.at("/responses/200").isMissingNode()).isFalse();
		assertThat(op.at("/responses/503/content/application~1problem+json/schema").isMissingNode()).isFalse();
	}

	@Test
	void theDescriptionExplainsTheHintTheCodesAndTheLimits() throws Exception {
		JsonNode webhooks = doc("webhooks");
		String text = webhooks.at("/info/description").asString() + " "
				+ webhooks.at("/paths/" + PATH_POINTER + "/post/description").asString() + " "
				+ webhooks.at("/paths/" + PATH_POINTER + "/post/summary").asString();

		assertThat(text).containsIgnoringCase("hint").containsIgnoringCase("unauthenticated")
				.containsIgnoringCase("never trusted").contains("NotificacionPago").containsIgnoringCase("https");
		for (String code : List.of("000", "111", "222", "444", "666", "777")) {
			assertThat(text).as("code " + code).contains(code);
		}
		assertThat(text).doesNotContain("333");
		assertThat(text).containsIgnoringCase("polling");
	}

	@Test
	void theAnswerSchemaHasExactlyTheDocumentedKeysAndTheRequestOnlyWhatIsRead() throws Exception {
		JsonNode webhooks = doc("webhooks");
		JsonNode schemas = webhooks.at("/components/schemas");
		List<String> all = names(schemas);
		assertThat(all).doesNotContain("Email", "PhoneNumber", "Document", "Bin");

		JsonNode op = webhooks.at("/paths/" + PATH_POINTER + "/post");
		String ok = op.at("/responses/200").toString();
		assertThat(ok).contains("application/json").contains("Response").contains("ErrorCode").contains("000");

		List<String> properties = new ArrayList<>();
		schemas.propertyNames().forEach(name -> {
			if (!name.equals("ProblemDetail")) {
				schemas.get(name).path("properties").propertyNames().forEach(properties::add);
			}
		});
		assertThat(properties).as("only what the endpoint reads or answers").containsExactlyInAnyOrder("ClientTransactionId",
				"StatusCode", "Response", "ErrorCode");
		String raw = schemas.toString().toLowerCase();
		for (String personal : List.of("email", "phonenumber", "document\"", "\"bin\"", "authorizationcode", "cardbrand",
				"lastdigits", "\"reference\"", "additionaldata")) {
			assertThat(raw).as(personal).doesNotContain(personal);
		}
	}

	@Test
	void thePathLivesOnlyInTheWebhooksGroupAndOutsideEveryProtectedPrefix() throws Exception {
		assertThat(paths(doc("webhooks"))).noneMatch(p -> PlatformAuthenticationFilter.PROTECTED_PREFIXES.stream()
				.anyMatch(prefix -> p.equals(prefix) || p.startsWith(prefix + "/")));
		for (String group : List.of("merchant", "widget", "admin", "auth")) {
			// T38b: the redelivery of a transaction's webhook (merchant and admin) legitimately ends in /webhooks/redeliver (so do the staff views of a refund's webhook, webhook-log-audit T1); the
			// provider notification endpoint (/api/v1/webhooks/...) must still be in the webhooks group only.
			assertThat(paths(doc(group))).as(group).noneMatch(p -> p.contains("/webhooks/")
					&& !p.matches("/api/v1/(merchant|admin)/transactions/\\{publicId\\}/webhooks/redeliver")
					&& !p.matches("/api/v1/admin/refunds/\\{publicId\\}/webhooks(/redeliver)?"));
			assertThat(doc(group).get("paths").toString()).as(group).doesNotContain("NotificacionPago");
		}
	}

	@Test
	void theAdminGroupDocumentsTheRotationEndpointAndTheNewFields() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode op = admin.at("/paths/" + ROTATE_POINTER + "/post");

		assertThat(paths(admin)).contains(ROTATE);
		assertThat(op.isMissingNode()).isFalse();
		assertThat(op.at("/security/0/BearerAuth").isMissingNode()).isFalse();
		assertThat(op.path("summary").asString()).isNotBlank();
		assertThat(op.path("description").asString()).contains("kodicia.public-base-url").containsIgnoringCase("rotat")
				.containsIgnoringCase("old");
		assertThat(op.at("/responses/200").isMissingNode()).isFalse();
		assertThat(op.at("/responses/401").isMissingNode()).isFalse();
		assertThat(op.at("/responses/403").isMissingNode()).isFalse();
		assertThat(op.at("/responses/404").isMissingNode()).isFalse();
		assertThat(op.at("/responses/422/content/application~1problem+json/schema").isMissingNode()).isFalse();

		JsonNode response = admin.at("/components/schemas/TenantGatewayResponse/properties");
		assertThat(response.has("notificationUrl")).isTrue();
		assertThat(response.has("notificationUrlHint")).isTrue();
		assertThat(response.at("/notificationUrl/description").asString()).containsIgnoringCase("https")
				.contains("kodicia.public-base-url");
		assertThat(response.has("notificationKey")).as("the key is only ever part of the URL").isFalse();
	}

	@Test
	void theMerchantAndWidgetDocumentsNeverMentionTheNotificationUrl() throws Exception {
		for (String group : List.of("merchant", "widget")) {
			String text = doc(group).toString();
			assertThat(text).as(group).doesNotContain("notificationUrl").doesNotContain("notification-key")
					.doesNotContain("notificationKey").doesNotContain("kodicia.public-base-url");
		}
	}
}
