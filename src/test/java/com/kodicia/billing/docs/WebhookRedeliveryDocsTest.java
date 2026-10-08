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

/** T38b: the webhook delivery views and the redelivery are documented in the merchant and admin groups, without leaks. */
@SpringBootTest
@AutoConfigureMockMvc
class WebhookRedeliveryDocsTest {

	static final String M_VIEW = "/api/v1/merchant/transactions/{publicId}/webhooks";
	static final String M_REDELIVER = "/api/v1/merchant/transactions/{publicId}/webhooks/redeliver";
	static final String A_VIEW = "/api/v1/admin/transactions/{publicId}/webhooks";
	static final String A_REDELIVER = "/api/v1/admin/transactions/{publicId}/webhooks/redeliver";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString());
	}

	private static JsonNode op(JsonNode doc, String path, String method) {
		return doc.at("/paths/" + path.replace("/", "~1") + "/" + method);
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.propertyNames().forEach(names::add);
		return names;
	}

	private static void assertResponses(JsonNode op, String label, String... codes) {
		for (String code : codes) {
			assertThat(op.at("/responses/" + code).isMissingNode()).as(label + " " + code).isFalse();
		}
	}

	@Test
	void theNewPathsLiveInTheirGroupOnly() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode admin = doc("admin");
		assertThat(names(merchant.get("paths"))).contains(M_VIEW, M_REDELIVER).noneMatch(p -> p.startsWith("/api/v1/admin"));
		assertThat(names(admin.get("paths"))).contains(A_VIEW, A_REDELIVER).doesNotContain(M_VIEW, M_REDELIVER);
		for (String other : List.of("widget", "auth", "webhooks")) {
			assertThat(doc(other).get("paths").toString()).doesNotContain("/webhooks/redeliver")
					.doesNotContain("/transactions/{publicId}/webhooks");
		}
	}

	@Test
	void theMerchantEndpointsNameTheirScopesTheEventIdTheHeaderAndTheLimit() throws Exception {
		JsonNode merchant = doc("merchant");
		JsonNode view = op(merchant, M_VIEW, "get");
		JsonNode redeliver = op(merchant, M_REDELIVER, "post");
		for (JsonNode o : List.of(view, redeliver)) {
			assertThat(o.isMissingNode()).isFalse();
			assertThat(o.at("/tags/0").asString()).isEqualTo("Webhook deliveries");
			assertThat(o.get("summary").asString()).isNotBlank();
			assertThat(o.at("/security/0/ApiKeyAuth").isMissingNode()).isFalse();
			assertThat(o.at("/security/0/BearerAuth").isMissingNode()).isTrue();
			assertThat(o.at("/parameters/0/name").asString()).isEqualTo("publicId");
			assertThat(o.at("/parameters/0/description").asString()).isNotBlank();
		}
		assertThat(view.get("description").asString()).contains("transactions:read").contains("attemptNo")
				.contains("outcome").contains("BLOCKED_ADDRESS").contains("404");
		String text = redeliver.get("description").asString();
		assertThat(text).contains("webhooks:write").contains("Kodicia-Event-Id").contains("Kodicia-Redelivery")
				.contains("24 hours").contains("final").contains("DONE").contains("DEAD").contains("409")
				.contains("never granted");
		assertResponses(view, "view", "200", "400", "401", "403", "404", "429", "503");
		assertResponses(redeliver, "redeliver", "202", "400", "401", "403", "404", "409", "429", "503");
		assertThat(redeliver.at("/responses/422").isMissingNode()).as("the generic limit-exceeded 422 does not apply").isTrue();
		assertThat(view.at("/responses/409").isMissingNode()).isTrue();
		assertThat(redeliver.at("/responses/409/description").asString()).contains("limit").contains("final");
		assertThat(view.at("/responses/200/content/*~1*/schema/$ref").asString()).endsWith("/WebhookAttemptsResponse");
		assertThat(redeliver.at("/responses/202/content/*~1*/schema/$ref").asString()).endsWith("/WebhookRedeliveryResponse");
	}

	@Test
	void theAdminEndpointsAreBearerSecuredAuditedAndListTheirErrors() throws Exception {
		JsonNode admin = doc("admin");
		JsonNode view = op(admin, A_VIEW, "get");
		JsonNode redeliver = op(admin, A_REDELIVER, "post");
		for (JsonNode o : List.of(view, redeliver)) {
			assertThat(o.isMissingNode()).isFalse();
			assertThat(o.at("/tags/0").asString()).isEqualTo("Admin ops: webhooks");
			assertThat(o.get("summary").asString()).isNotBlank();
			assertThat(o.get("description").asString()).isNotBlank();
			assertThat(o.at("/security/0/BearerAuth").isMissingNode()).isFalse();
			assertThat(o.at("/security/0/ApiKeyAuth").isMissingNode()).isTrue();
			assertThat(o.at("/parameters/0/description").asString()).isNotBlank();
		}
		assertResponses(view, "view", "200", "400", "401", "403", "404", "429", "503");
		assertResponses(redeliver, "redeliver", "202", "400", "401", "403", "404", "409", "429", "503");
		String text = redeliver.get("description").asString();
		assertThat(text).contains("audit").contains("WEBHOOK_REDELIVER").contains("TRANSACTION_NOT_FINAL")
				.contains("JOB_IN_FLIGHT").contains("RATE_LIMITED").contains("24 hours").contains("Kodicia-Redelivery");
	}

	@Test
	void theResponseSchemasListTheFieldsDescribeThemAndNeverHoldAUrlBodySecretOrInternalId() throws Exception {
		for (String group : List.of("merchant", "admin")) {
			JsonNode schemas = doc(group).at("/components/schemas");
			assertThat(names(schemas.at("/WebhookAttemptsResponse/properties"))).as(group)
					.containsExactlyInAnyOrder("transactionId", "attempts");
			assertThat(names(schemas.at("/WebhookAttemptResponse/properties"))).as(group).containsExactlyInAnyOrder("eventId",
					"attemptNo", "eventType", "outcome", "httpStatus", "durationMs", "occurredAt");
			assertThat(names(schemas.at("/WebhookRedeliveryResponse/properties"))).as(group)
					.containsExactlyInAnyOrder("transactionId", "eventId", "status");
			for (String schema : List.of("WebhookAttemptsResponse", "WebhookAttemptResponse", "WebhookRedeliveryResponse")) {
				assertThat(schemas.at("/" + schema + "/description").asString()).as(group + " " + schema).isNotBlank();
				JsonNode props = schemas.at("/" + schema + "/properties");
				props.propertyNames().forEach(p -> assertThat(props.get(p).path("description").asString())
						.as(group + " " + schema + "." + p).isNotBlank());
				for (String forbidden : List.of("url", "webhookUrl", "body", "headers", "signature", "secret", "id",
						"tenantId", "jobId", "publicId")) {
					assertThat(props.has(forbidden)).as(group + " " + schema + "." + forbidden).isFalse();
				}
			}
			assertThat(schemas.at("/WebhookAttemptResponse/properties/outcome/description").asString())
					.contains("BLOCKED_ADDRESS").contains("SKIPPED_NO_URL").contains("OK");
		}
	}

	@Test
	void theNewScopeIsInTheCatalogsThatListScopes() throws Exception {
		assertThat(doc("admin").toString()).contains("webhooks:write");
	}
}
