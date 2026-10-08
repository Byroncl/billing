package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The Idempotency-Key header is documented on the merchant create-session operation (and only there). */
@SpringBootTest
@AutoConfigureMockMvc
class IdempotencyApiDocsTest {

	private static final String CREATE = "/paths/~1api~1v1~1merchant~1checkout-sessions/post";

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode merchant() throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/merchant")).andExpect(status().isOk()).andReturn()
				.getResponse().getContentAsString());
	}

	private JsonNode idempotencyParameter(JsonNode op) {
		for (JsonNode p : op.path("parameters")) {
			if ("Idempotency-Key".equals(p.path("name").asString())) {
				return p;
			}
		}
		return null;
	}

	@Test
	void createSessionDocumentsTheOptionalHeaderWithItsFormat() throws Exception {
		JsonNode p = idempotencyParameter(merchant().at(CREATE));
		assertThat(p).as("Idempotency-Key parameter").isNotNull();
		assertThat(p.path("in").asString()).isEqualTo("header");
		assertThat(p.path("required").asBoolean(false)).isFalse();
		assertThat(p.path("schema").path("type").asString()).isEqualTo("string");
		assertThat(p.path("schema").path("minLength").asInt()).isEqualTo(1);
		assertThat(p.path("schema").path("maxLength").asInt()).isEqualTo(128);
		assertThat(p.path("schema").path("pattern").asString()).contains("A-Za-z0-9_-");
		assertThat(p.path("description").asString()).containsIgnoringCase("24 hours")
				.containsIgnoringCase("Idempotent-Replayed");
	}

	@Test
	void theIdempotencyScopeIsDocumentedAsPerApiKeyEverywhere() throws Exception {
		JsonNode doc = merchant();
		JsonNode op = doc.at(CREATE);
		assertThat(op.path("description").asString()).containsIgnoringCase("scoped per API key");
		assertThat(idempotencyParameter(op).path("description").asString())
				.containsIgnoringCase("scoped to the API key that sends them").containsIgnoringCase("independent")
				.doesNotContainIgnoringCase("scoped to your tenant");
		assertThat(op.at("/responses/409/description").asString()).containsIgnoringCase("same API key");
		assertThat(op.at("/responses/422/description").asString()).containsIgnoringCase("same API key");
		assertThat(doc.at("/info/description").asString()).containsIgnoringCase("scoped per API key")
				.doesNotContainIgnoringCase("keeps the original key");
	}

	@Test
	void createdResponseDocumentsTheReplayHeaderAndTheBodyStillCarriesTheToken() throws Exception {
		JsonNode created = merchant().at(CREATE + "/responses/201");
		assertThat(created.at("/headers/Idempotent-Replayed").isMissingNode()).isFalse();
		assertThat(created.at("/headers/Idempotent-Replayed/description").asString()).containsIgnoringCase("replay");
		assertThat(created.at("/content/application~1json/schema").toString())
				.contains("CreatedCheckoutSessionResponse");
	}

	@Test
	void errorResponsesExplainTheIdempotencyOutcomes() throws Exception {
		JsonNode responses = merchant().at(CREATE + "/responses");
		assertThat(responses.at("/400/description").asString()).containsIgnoringCase("Idempotency-Key");
		assertThat(responses.at("/409/description").asString()).containsIgnoringCase("Idempotency-Key");
		assertThat(responses.at("/422/description").asString()).containsIgnoringCase("Idempotency-Key");
		assertThat(responses.at("/409/content/application~1problem+json").isMissingNode()).isFalse();
		assertThat(responses.at("/422/content/application~1problem+json").isMissingNode()).isFalse();
	}

	@Test
	void otherOperationsDoNotGetTheHeader() throws Exception {
		JsonNode paths = merchant().get("paths");
		paths.propertyNames().forEach(path -> paths.get(path).propertyNames().forEach(method -> {
			// The refund request (T35a) takes the same optional header, with the same per-API-key rules.
			boolean takesTheHeader = (path.equals("/api/v1/merchant/checkout-sessions") || path.equals("/api/v1/merchant/transactions/{publicId}/refunds"))
					&& method.equals("post");
			if (!takesTheHeader) {
				assertThat(idempotencyParameter(paths.get(path).get(method))).as(method + " " + path).isNull();
			}
		}));
	}
}
