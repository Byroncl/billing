package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class LockoutPropertiesTest {

	private static LockoutProperties bind(Map<String, String> values) {
		Map<String, Object> source = new LinkedHashMap<>(values);
		return new Binder(new MapConfigurationPropertySource(source)).bindOrCreate("kodicia.ratelimit.lockout",
				LockoutProperties.class);
	}

	@Test
	void theDefaultsAreTheDocumentedPolicy() {
		LockoutProperties p = bind(Map.of());

		assertThat(p).isEqualTo(LockoutProperties.defaults());
		assertThat(p.enabled()).isTrue();
		assertThat(p.maxFailures()).isEqualTo(5);
		assertThat(p.window()).isEqualTo(Duration.ofMinutes(15));
		assertThat(p.duration()).isEqualTo(Duration.ofMinutes(15));
		assertThat(p.maxDuration()).isEqualTo(Duration.ofHours(1));
		assertThat(p.retention()).isEqualTo(Duration.ofHours(24));
		assertThat(p.cleanupEnabled()).isTrue();
		assertThat(p.cleanupIntervalMs()).isEqualTo(3_600_000L);
	}

	@Test
	void everyValueCanBeConfigured() {
		LockoutProperties p = bind(Map.of("kodicia.ratelimit.lockout.enabled", "false",
				"kodicia.ratelimit.lockout.max-failures", "3", "kodicia.ratelimit.lockout.window", "5m",
				"kodicia.ratelimit.lockout.duration", "1m", "kodicia.ratelimit.lockout.max-duration", "10m",
				"kodicia.ratelimit.lockout.retention", "2h", "kodicia.ratelimit.lockout.cleanup-enabled", "false",
				"kodicia.ratelimit.lockout.cleanup-interval-ms", "60000"));

		assertThat(p.enabled()).isFalse();
		assertThat(p.maxFailures()).isEqualTo(3);
		assertThat(p.window()).isEqualTo(Duration.ofMinutes(5));
		assertThat(p.duration()).isEqualTo(Duration.ofMinutes(1));
		assertThat(p.maxDuration()).isEqualTo(Duration.ofMinutes(10));
		assertThat(p.retention()).isEqualTo(Duration.ofHours(2));
		assertThat(p.cleanupEnabled()).isFalse();
		assertThat(p.cleanupIntervalMs()).isEqualTo(60_000L);
	}

	@Test
	void nonsensicalValuesAreRefusedAtStartup() {
		for (Map<String, String> bad : java.util.List.of(Map.of("max-failures", "0"), Map.of("window", "0s"),
				Map.of("duration", "0s"), Map.of("max-duration", "1m"), Map.of("retention", "10m"),
				Map.of("cleanup-interval-ms", "5"))) {
			Map<String, String> values = new LinkedHashMap<>();
			bad.forEach((k, v) -> values.put("kodicia.ratelimit.lockout." + k, v));
			assertThatThrownBy(() -> bind(values)).as(bad.toString()).hasRootCauseInstanceOf(IllegalArgumentException.class);
		}
	}
}
