package com.kodicia.billing.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;

/** The default test context runs with the limiter OFF, so no existing test can ever be rate limited. */
@SpringBootTest
class RateLimitTestDefaultsTest {

	@Autowired
	Environment environment;
	@Autowired
	ApplicationContext context;

	@Test
	void theTestPropertiesSwitchTheLimiterOffAndNoLimiterBeanExists() {
		assertThat(environment.getProperty("kodicia.ratelimit.enabled")).isEqualTo("false");
		assertThat(context.getBeanNamesForType(RateLimiterRegistry.class)).isEmpty();
		assertThat(context.getBeanNamesForType(RateLimitSweeper.class)).isEmpty();
	}
}
