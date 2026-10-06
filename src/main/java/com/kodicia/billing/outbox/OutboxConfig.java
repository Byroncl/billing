package com.kodicia.billing.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxConfig {

	/** Scheduling infrastructure exists only while the outbox is enabled (off in tests). */
	@Configuration(proxyBeanMethods = false)
	@EnableScheduling
	@ConditionalOnProperty(name = "kodicia.outbox.enabled", havingValue = "true", matchIfMissing = true)
	static class SchedulingConfig {
	}
}
