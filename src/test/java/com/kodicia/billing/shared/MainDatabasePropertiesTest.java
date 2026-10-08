package com.kodicia.billing.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;

/** The production pool and Flyway settings (read from the real main file), as bound by Spring Boot. */
class MainDatabasePropertiesTest {

	private final StandardEnvironment environment = MainProperties.environment();

	@Test
	void hikariTimeoutsAreBoundedAndTheDatabaseIsWaitedForAtBoot() {
		HikariConfig hikari = Binder.get(environment)
				.bind("spring.datasource.hikari", Bindable.ofInstance(new HikariConfig())).get();

		assertThat(hikari.getConnectionTimeout()).isEqualTo(5000);
		assertThat(hikari.getValidationTimeout()).isEqualTo(3000);
		assertThat(hikari.getKeepaliveTime()).isEqualTo(300000);
		assertThat(hikari.getMaxLifetime()).isLessThanOrEqualTo(1800000).isGreaterThan(hikari.getKeepaliveTime());
		assertThat(hikari.getInitializationFailTimeout()).isEqualTo(30000);
	}

	@Test
	void driverReceivesASocketTimeoutInSecondsAndTcpKeepAlive() throws Exception {
		HikariConfig hikari = Binder.get(environment)
				.bind("spring.datasource.hikari", Bindable.ofInstance(new HikariConfig())).get();

		// The exact keys the PostgreSQL JDBC driver reads (case-sensitive); socketTimeout is in SECONDS.
		assertThat(hikari.getDataSourceProperties().getProperty("socketTimeout")).isEqualTo("30");
		assertThat(hikari.getDataSourceProperties().getProperty("tcpKeepAlive")).isEqualTo("true");

		java.util.Properties urlless = new java.util.Properties();
		urlless.putAll(hikari.getDataSourceProperties());
		assertThat(org.postgresql.PGProperty.SOCKET_TIMEOUT.getName()).isEqualTo("socketTimeout");
		assertThat(org.postgresql.PGProperty.TCP_KEEP_ALIVE.getName()).isEqualTo("tcpKeepAlive");
		assertThat(org.postgresql.PGProperty.SOCKET_TIMEOUT.getInt(urlless)).isEqualTo(30);
		assertThat(org.postgresql.PGProperty.TCP_KEEP_ALIVE.getBoolean(urlless)).isTrue();
	}

	@Test
	void socketTimeoutAndKeepAliveAreEnvOverridable() throws Exception {
		java.nio.file.Path file = java.nio.file.Path.of("src/main/resources/application.properties");
		String text = java.nio.file.Files.readString(file);
		assertThat(text)
				.contains("spring.datasource.hikari.data-source-properties.socketTimeout=${DB_SOCKET_TIMEOUT:30}")
				.contains("spring.datasource.hikari.data-source-properties.tcpKeepAlive=${DB_TCP_KEEPALIVE:true}");
	}

	@Test
	void flywayRetriesTheConnectionAtBoot() {
		Binder binder = Binder.get(environment);
		assertThat(binder.bind("spring.flyway.connect-retries", Integer.class).orElse(0)).isEqualTo(10);
		assertThat(binder.bind("spring.flyway.connect-retries-interval", Duration.class).orElse(Duration.ZERO))
				.isEqualTo(Duration.ofSeconds(3));
	}

	@Test
	void theDefaultDatabaseIsNotAnotherProjectsPort() {
		assertThat(environment.getProperty("spring.datasource.url")).contains("localhost:5433");
	}

	@Test
	void actuatorExposesOnlyHealthAndPrometheusWithoutDetails() {
		Binder binder = Binder.get(environment);
		assertThat(environment.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health,prometheus");
		assertThat(binder.bind("management.endpoint.health.probes.enabled", Boolean.class).orElse(false)).isTrue();
		assertThat(environment.getProperty("management.endpoint.health.show-details")).isEqualTo("never");
	}

	@Test
	void readinessDependsOnTheDatabaseButLivenessDoesNot() {
		assertThat(environment.getProperty("management.endpoint.health.group.readiness.include")).contains("db");
		assertThat(environment.getProperty("management.endpoint.health.group.liveness.include", "livenessState"))
				.doesNotContain("db");
	}
}
