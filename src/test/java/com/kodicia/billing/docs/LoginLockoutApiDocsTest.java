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

/** The auth group documents the temporary block without revealing it in responses or publishing the thresholds. */
@SpringBootTest
@AutoConfigureMockMvc
class LoginLockoutApiDocsTest {

	@Autowired
	MockMvc mvc;

	private final ObjectMapper json = new ObjectMapper();

	private JsonNode auth() throws Exception {
		return json.readTree(mvc.perform(get("/v3/api-docs/auth")).andExpect(status().isOk()).andReturn().getResponse()
				.getContentAsString());
	}

	@Test
	void theGroupDescriptionExplainsTheTemporaryBlockWithoutTheThresholds() throws Exception {
		String description = auth().at("/info/description").asString();

		assertThat(description).contains("temporarily blocked").contains("same 401").contains("even if the password is correct");
		assertThat(description).as("the thresholds are an operator detail").doesNotContain("5 failed")
				.doesNotContain("five failed").doesNotContain("15 minutes").doesNotContain("login_attempts");
		// the existing rate limit paragraph is still there
		assertThat(description).contains("per IP address").contains("20 per minute");
	}

	@Test
	void bothLoginOperationsStillDocumentTheOneGeneric401() throws Exception {
		for (String path : new String[] { "/api/v1/auth/platform/login", "/api/v1/auth/tenant/login" }) {
			JsonNode responses = auth().at("/paths/" + path.replace("/", "~1") + "/post/responses");
			assertThat(responses.at("/401").isMissingNode()).as(path).isFalse();
			assertThat(responses.at("/401/description").asString()).as(path).contains("Invalid credentials");
		}
	}
}
