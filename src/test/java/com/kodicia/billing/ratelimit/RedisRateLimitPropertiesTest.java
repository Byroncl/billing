package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kodicia.billing.ratelimit.RedisRateLimitProperties.FailurePolicy;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RedisRateLimitPropertiesTest {

	@EnableConfigurationProperties(RedisRateLimitProperties.class)
	static class Config {
	}

	private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

	@Test
	void theDefaultsAreFastToFailAndLocal() {
		runner.run(context -> {
			RedisRateLimitProperties p = context.getBean(RedisRateLimitProperties.class);
			assertThat(p.url()).isEqualTo("redis://localhost:6379");
			assertThat(p.password()).isEmpty();
			assertThat(p.commandTimeout()).isEqualTo(Duration.ofMillis(100));
			assertThat(p.connectTimeout()).isEqualTo(Duration.ofMillis(500));
			assertThat(p.backoff()).isEqualTo(Duration.ofSeconds(5));
			assertThat(p.keyPrefix()).isEqualTo("kodicia:rl");
			assertThat(p.failurePolicy()).isEmpty();
			assertThat(p.policyFor("login-ip")).isEqualTo(FailurePolicy.LOCAL);
		});
	}

	@Test
	void theFailurePolicyIsBoundPerBucketFamily() {
		runner.withPropertyValues("kodicia.ratelimit.redis.failure-policy.login-ip=closed",
				"kodicia.ratelimit.redis.backoff=2s").run(context -> {
					RedisRateLimitProperties p = context.getBean(RedisRateLimitProperties.class);
					assertThat(p.policyFor("login-ip")).isEqualTo(FailurePolicy.CLOSED);
					assertThat(p.policyFor("ip")).isEqualTo(FailurePolicy.LOCAL);
					assertThat(p.backoff()).isEqualTo(Duration.ofSeconds(2));
				});
	}

	@Test
	void nonsenseIsRefusedAtStartup() {
		assertThatThrownBy(() -> new RedisRateLimitProperties("redis://h:1", "", Duration.ZERO, Duration.ofSeconds(1),
				Duration.ofSeconds(1), "p", Map.of())).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("command-timeout");
		assertThatThrownBy(() -> new RedisRateLimitProperties("", "", Duration.ofMillis(5), Duration.ofSeconds(1),
				Duration.ofSeconds(1), "p", Map.of())).isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("url");
	}

	@Test
	void thePasswordNeverShowsInToString() {
		RedisRateLimitProperties p = new RedisRateLimitProperties("redis://h:1", "hunter2-secret",
				Duration.ofMillis(100), Duration.ofSeconds(1), Duration.ofSeconds(5), "kodicia:rl", Map.of());

		assertThat(p.toString()).doesNotContain("hunter2-secret").contains("password=set");
	}
}
