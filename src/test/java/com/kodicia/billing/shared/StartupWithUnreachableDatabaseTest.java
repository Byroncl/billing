package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.KodiciaBillingApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Real application startup against a database that cannot be reached (loopback port 1: refused at once, no Docker
 * needed): it fails, says so ONCE in clear words (host:port, no credentials) and never prints the password.
 */
@ExtendWith(OutputCaptureExtension.class)
class StartupWithUnreachableDatabaseTest {

	static final String PASSWORD = "SuperSecret99xyz";

	@Test
	void anUnreachableDatabaseAtBootLogsOneClearLineWithoutCredentials(CapturedOutput output) {
		assertThatThrownBy(() -> new SpringApplicationBuilder(KodiciaBillingApplication.class)
				.web(WebApplicationType.NONE)
				.run("--spring.main.banner-mode=off",
						"--spring.datasource.url=jdbc:postgresql://admin:" + PASSWORD
								+ "@127.0.0.1:1/billing_it?password=" + PASSWORD,
						"--spring.datasource.username=admin", "--spring.datasource.password=" + PASSWORD,
						"--spring.datasource.driver-class-name=org.postgresql.Driver",
						"--spring.datasource.hikari.initialization-fail-timeout=1000",
						"--spring.datasource.hikari.connection-timeout=500", "--spring.flyway.connect-retries=0",
						"--kodicia.outbox.enabled=false")).isInstanceOf(RuntimeException.class);

		String log = output.getAll();
		assertThat(log).contains("Cannot reach the database");
		assertThat(log.split("Cannot reach the database", -1).length - 1).as("the clear message appears once")
				.isEqualTo(1);
		assertThat(log).contains("127.0.0.1:1");
		assertThat(log).doesNotContain(PASSWORD);
	}
}
