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

/** Every documented operation touches the database, so every one of them documents the 503 outage answer. */
@SpringBootTest
@AutoConfigureMockMvc
class DatabaseUnavailableApiDocsTest {

	private static final List<String> GROUPS = List.of("merchant", "widget", "admin", "auth");

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode doc(String group) throws Exception {
		String body = mvc.perform(get("/v3/api-docs/" + group)).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString();
		return json.readTree(body);
	}

	@Test
	void everyOperationOfEveryGroupDocumentsTheRetryable503() throws Exception {
		int operations = 0;
		for (String group : GROUPS) {
			JsonNode paths = doc(group).get("paths");
			assertThat(paths.size()).as(group).isGreaterThan(0);
			for (String path : paths.propertyNames()) {
				for (String method : paths.get(path).propertyNames()) {
					operations++;
					String label = group + " " + method + " " + path;
					JsonNode response = paths.get(path).get(method).at("/responses/503");
					assertThat(response.isMissingNode()).as(label).isFalse();
					assertThat(response.path("description").asString()).as(label)
							.contains("temporarily unavailable");
					assertThat(response.at("/content/application~1problem+json/schema/$ref").asString()).as(label)
							.isEqualTo("#/components/schemas/ProblemDetail");
					JsonNode retryAfter = response.at("/headers/Retry-After");
					assertThat(retryAfter.isMissingNode()).as(label + " Retry-After").isFalse();
					assertThat(retryAfter.at("/schema/type").asString()).as(label).isEqualTo("integer");
					assertThat(retryAfter.path("description").asString()).as(label).isNotBlank();
				}
			}
		}
		assertThat(operations).isGreaterThan(40);
	}

	@Test
	void theFixedDetailAndTheRetryDelayAreDocumented() throws Exception {
		JsonNode response = doc("merchant").at("/paths/~1api~1v1~1merchant~1transactions/get/responses/503");
		assertThat(response.toString()).contains("The service is temporarily unavailable. Please retry.");
		assertThat(response.at("/headers/Retry-After/schema/example").asInt()).isEqualTo(5);
	}
}
