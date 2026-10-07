package com.kodicia.billing.shared;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Which indicators each probe group contains, with the PRODUCTION group settings (read from the main file). Components
 * are shown here ONLY to inspect the groups; production keeps {@code show-details=never}. Readiness must include the
 * database and liveness must not: a database outage must never restart the application.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = MainProperties.ManagementInitializer.class)
@TestPropertySource(properties = "management.endpoint.health.show-components=always")
class HealthGroupsTest {

	@Autowired
	MockMvc mvc;

	@Test
	void readinessIncludesTheDatabase() throws Exception {
		mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
				.andExpect(jsonPath("$.components.db.status").value("UP"));
	}

	@Test
	void livenessDoesNotDependOnTheDatabase() throws Exception {
		mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk())
				.andExpect(jsonPath("$.components.livenessState.status").value("UP"))
				.andExpect(jsonPath("$.components.db").doesNotExist());
	}
}
