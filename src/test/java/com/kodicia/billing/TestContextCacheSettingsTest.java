package com.kodicia.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Guards the protection against the H2 context-eviction failure (see "Test context budget" in odd/HANDOFF.md): the test
 * classpath must carry a {@code spring.properties} that raises the Spring test context cache above its default of 32.
 * The file is read directly (not through {@code SpringProperties}) so the check does not depend on a {@code -D} override.
 */
class TestContextCacheSettingsTest {

	@Test
	void theTestClasspathRaisesTheSpringContextCacheAboveItsDefault() throws IOException {
		Properties properties = new Properties();
		try (InputStream in = getClass().getResourceAsStream("/spring.properties")) {
			assertThat(in).as("src/test/resources/spring.properties must exist").isNotNull();
			properties.load(in);
		}
		int size = Integer.parseInt(properties.getProperty("spring.test.context.cache.maxSize", "32").trim());
		assertThat(size).as("spring.test.context.cache.maxSize").isGreaterThan(32);
	}
}
