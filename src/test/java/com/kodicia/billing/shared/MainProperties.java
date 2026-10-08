package com.kodicia.billing.shared;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.StandardEnvironment;

/**
 * The test classpath shadows {@code src/main/resources/application.properties} with the test file, so the production
 * values are read from the file system here. This lets tests assert the REAL main settings without touching the test
 * resources.
 */
public final class MainProperties {

	static final Path FILE = Path.of("src", "main", "resources", "application.properties");

	private MainProperties() {
	}

	public static Properties load() {
		Properties properties = new Properties();
		try (InputStream in = Files.newInputStream(FILE)) {
			properties.load(in);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot read " + FILE.toAbsolutePath(), e);
		}
		return properties;
	}

	/** An environment that resolves the main file's own {@code ${VAR:default}} placeholders with their defaults. */
	public static StandardEnvironment environment() {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addFirst(new PropertiesPropertySource("main-application-properties", load()));
		return environment;
	}

	/**
	 * Applies ONLY the production {@code management.*} settings of the main file to a test context, except the management
	 * server port and address: a MockMvc context has no second server, so with a separate port the actuator would not
	 * exist at all there. Tests of the real port topology set those two themselves (see ManagementPortTest).
	 */
	public static final class ManagementInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

		@Override
		public void initialize(ConfigurableApplicationContext context) {
			Properties main = load();
			String[] pairs = main.stringPropertyNames().stream()
					.filter(k -> k.startsWith("management.") && !k.startsWith("management.server."))
					.map(k -> k + "=" + main.getProperty(k)).toArray(String[]::new);
			TestPropertyValues.of(pairs).applyTo(context);
		}
	}
}
