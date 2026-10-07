package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Health endpoints with the PRODUCTION management settings (read from the main file): public, no details, only
 * {@code health} exposed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = MainProperties.ManagementInitializer.class)
class HealthEndpointsTest {

	@Autowired
	MockMvc mvc;

	@Test
	void healthLivenessAndReadinessAreUpWithoutCredentialsAndWithoutDetails() throws Exception {
		for (String path : new String[] { "/actuator/health", "/actuator/health/liveness",
				"/actuator/health/readiness" }) {
			String body = mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"))
					.andReturn().getResponse().getContentAsString();
			assertThat(body).doesNotContain("components").doesNotContain("details").doesNotContain("jdbc")
					.doesNotContain("H2").doesNotContain("database");
		}
	}

	@Test
	void otherActuatorEndpointsAreNotExposed() throws Exception {
		for (String path : new String[] { "/actuator/env", "/actuator/beans", "/actuator/metrics", "/actuator/info",
				"/actuator/configprops", "/actuator/mappings", "/actuator/loggers", "/actuator/heapdump" }) {
			mvc.perform(get(path)).andExpect(status().isNotFound());
		}
	}

	@Test
	void actuatorNeverAsksForAuthorization() throws Exception {
		mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith("application/vnd.spring-boot.actuator.v3+json"));
		mvc.perform(get("/actuator/health").header("Authorization", "Bearer not-a-token")).andExpect(status().isOk());
	}
}
