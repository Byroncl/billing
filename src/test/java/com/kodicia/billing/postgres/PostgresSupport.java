package com.kodicia.billing.postgres;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One throwaway PostgreSQL container for the whole {@code postgres} test group (JVM singleton, random host port,
 * pinned image). Testcontainers' Ryuk sidecar removes it when the JVM ends. Nothing here is loaded by the default
 * test run: only classes tagged {@code postgres} reference it.
 */
public final class PostgresSupport {

	/** Pinned on purpose; never a floating tag and never an image another project already uses. */
	public static final String IMAGE = "postgres:16-alpine";

	private static PostgreSQLContainer container;

	private PostgresSupport() {
	}

	/** Starts the container on first use; later calls return the same running one. */
	public static synchronized PostgreSQLContainer container() {
		if (container == null) {
			PostgreSQLContainer c = new PostgreSQLContainer(IMAGE).withDatabaseName("kodicia_billing_it")
					.withUsername("kodicia").withPassword("kodicia")
					// Every distinct cached Spring context keeps its own Hikari pool (10 connections): the default of
					// 100 connections ran out once the suite had about ten contexts.
					.withCommand("postgres", "-c", "max_connections=300");
			c.start();
			container = c;
		}
		return container;
	}

	/** Points the Spring datasource at the container; Flyway and {@code ddl-auto=validate} stay as in the test file. */
	public static final class Initializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

		@Override
		public void initialize(ConfigurableApplicationContext context) {
			PostgreSQLContainer c = container();
			TestPropertyValues.of("spring.datasource.url=" + c.getJdbcUrl(), "spring.datasource.username=" + c.getUsername(),
					"spring.datasource.password=" + c.getPassword(), "spring.datasource.driver-class-name=org.postgresql.Driver",
					"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=validate").applyTo(context);
		}
	}
}
