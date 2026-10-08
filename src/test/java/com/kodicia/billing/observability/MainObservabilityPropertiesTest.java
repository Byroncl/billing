package com.kodicia.billing.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.kodicia.billing.shared.MainProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import java.util.Map;

/** The production observability settings, read from the real main file. */
class MainObservabilityPropertiesTest {

	@Test
	void theActuatorLivesOnItsOwnLoopbackPortAndExposesOnlyHealthAndPrometheus() {
		StandardEnvironment env = MainProperties.environment();
		assertThat(env.getProperty("management.server.port")).isEqualTo("8081");
		assertThat(env.getProperty("management.server.address")).isEqualTo("127.0.0.1");
		assertThat(env.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health,prometheus");
		assertThat(env.getProperty("management.endpoint.health.show-details")).isEqualTo("never");
	}

	@Test
	void theManagementPortAndAddressAreEnvOverridable() {
		String text = MainProperties.load().getProperty("management.server.port") + MainProperties.load().getProperty("management.server.address");
		assertThat(text).contains("${KODICIA_MANAGEMENT_PORT:8081}").contains("${KODICIA_MANAGEMENT_ADDRESS:127.0.0.1}");
	}

	@Test
	void textIsTheDefaultLogFormatAndJsonSelectsStructuredLogging() {
		StandardEnvironment text = MainProperties.environment();
		assertThat(text.getProperty("kodicia.log-format")).isEqualTo("text");
		assertThat(text.getProperty("logging.structured.format.console", "")).isEmpty();

		StandardEnvironment json = MainProperties.environment();
		json.getPropertySources().addFirst(new MapPropertySource("env", Map.of("KODICIA_LOG_FORMAT", "json")));
		assertThat(json.getProperty("kodicia.log-format")).isEqualTo("json");
		assertThat(json.getProperty("logging.structured.format.console")).isEqualTo("logstash");
	}
}
