package com.kodicia.billing.outbox;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code kodicia.outbox.*}. Every property has a safe default. */
@ConfigurationProperties(prefix = "kodicia.outbox")
public record OutboxProperties(
		/* Master switch for the schedulers (worker poller and reconcilers). Beans stay available for direct use. */
		@DefaultValue("true") boolean enabled,
		@DefaultValue("2000") long pollIntervalMs,
		@DefaultValue("20") int batchSize,
		@DefaultValue("8") int maxAttempts,
		@DefaultValue("5") int staleLockMinutes,
		@DefaultValue("60000") long reconcileIntervalMs,
		@DefaultValue("10") int reconcileAfterMinutes,
		@DefaultValue({ "5s", "30s", "2m", "10m", "1h", "3h", "6h", "12h" }) List<Duration> backoff) {

	public OutboxProperties {
		if (batchSize < 1 || maxAttempts < 1 || staleLockMinutes < 1 || reconcileAfterMinutes < 1) {
			throw new IllegalArgumentException("kodicia.outbox sizes and timeouts must be positive");
		}
	}

	public OutboxBackoff backoffSchedule() {
		return new OutboxBackoff(backoff);
	}
}
