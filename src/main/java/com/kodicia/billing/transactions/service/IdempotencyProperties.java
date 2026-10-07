package com.kodicia.billing.transactions.service;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code kodicia.idempotency.*}. {@code ttl} is how long an Idempotency-Key (and the encrypted token kept to replay
 * the original response) is retained. The cleanup schedule is configured with {@code cleanup-enabled} and
 * {@code cleanup-interval-ms} (read directly by the scheduler).
 */
@ConfigurationProperties(prefix = "kodicia.idempotency")
public record IdempotencyProperties(@DefaultValue("24h") Duration ttl) {

	public IdempotencyProperties {
		if (ttl == null || ttl.isZero() || ttl.isNegative()) {
			throw new IllegalArgumentException("kodicia.idempotency.ttl must be positive");
		}
	}
}
