package com.kodicia.billing.docs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Every rate limited surface documents the 429 and its Retry-After; the group descriptions explain the limits. */
@SpringBootTest
@AutoConfigureMockMvc
class RateLimitApiDocsTest {

	private static final List<String> GROUPS = List.of("merchant", "widget", "admin", "auth", "webhooks");

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		String body = mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString();
		return json.readTree(body);
	}

	@Test
	void everyOperationOfEveryAffectedGroupDocumentsTheRetryable429() throws Exception {
		int operations = 0;
		for (String group : GROUPS) {
			JsonNode paths = doc(group).get("paths");
			assertThat(paths.size()).as(group).isGreaterThan(0);
			for (String path : paths.propertyNames()) {
				for (String method : paths.get(path).propertyNames()) {
					operations++;
					String label = group + " " + method + " " + path;
					JsonNode response = paths.get(path).get(method).at("/responses/429");
					assertThat(response.isMissingNode()).as(label).isFalse();
					assertThat(response.path("description").asString()).as(label).contains("Too many requests");
					assertThat(response.at("/content/application~1problem+json/schema/$ref").asString()).as(label)
							.isEqualTo("#/components/schemas/ProblemDetail");
					JsonNode retryAfter = response.at("/headers/Retry-After");
					assertThat(retryAfter.isMissingNode()).as(label + " Retry-After").isFalse();
					assertThat(retryAfter.at("/schema/type").asString()).as(label).isEqualTo("integer");
					assertThat(retryAfter.path("description").asString()).as(label).contains("seconds");
				}
			}
		}
		assertThat(operations).isGreaterThan(40);
	}

	@Test
	void theFixedDetailAndTheRetryDelayAreDocumented() throws Exception {
		JsonNode response = doc("merchant").at("/paths/~1api~1v1~1merchant~1transactions/get/responses/429");

		assertThat(response.toString()).contains("Too many requests. Please retry later.");
		assertThat(response.at("/headers/Retry-After/schema/example").asInt()).isEqualTo(30);
	}

	@Test
	void the429SitsBesideTheExistingAnswersWithoutReplacingAnyOfThem() throws Exception {
		JsonNode responses = doc("auth").at("/paths/~1api~1v1~1auth~1platform~1login/post/responses");

		assertThat(responses.propertyNames()).contains("200", "400", "401", "429", "503");
	}

	@Test
	void theGroupDescriptionsExplainTheLimits() throws Exception {
		for (String group : GROUPS) {
			String description = doc(group).at("/info/description").asString();
			assertThat(description).as(group).contains("Rate limits").contains("429").contains("Retry-After");
		}
		assertThat(doc("merchant").at("/info/description").asString()).contains("per API key").contains("X-API-Key");
		assertThat(doc("widget").at("/info/description").asString()).contains("per checkout session token");
		assertThat(doc("auth").at("/info/description").asString()).contains("per IP address").contains("20 per minute");
		assertThat(doc("admin").at("/info/description").asString()).contains("per platform user");
		assertThat(doc("webhooks").at("/info/description").asString()).contains("per endpoint key");
	}

	@Test
	void theHealthEndpointAndTheDocsThemselvesAreNotPartOfAnyGroupSoNothingClaimsALimitThere() throws Exception {
		for (String group : GROUPS) {
			for (String path : doc(group).get("paths").propertyNames()) {
				assertThat(path).doesNotStartWith("/actuator").doesNotStartWith("/v3").doesNotStartWith("/scalar");
			}
		}
	}
}
