package com.kodicia.billing.transactions.webhook;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code kodicia.webhooks.*}. Every property has a safe default. */
@ConfigurationProperties(prefix = "kodicia.webhooks")
public record WebhookProperties(
		/* Development only: skips the loopback/private/link-local address guard. Never enable in production. */
		@DefaultValue("false") boolean allowPrivateAddresses,
		@DefaultValue("8") int maxAttempts,
		@DefaultValue("3s") Duration connectTimeout,
		/* Total budget for one delivery attempt (connect, TLS, write and reading the status line). */
		@DefaultValue("5s") Duration requestTimeout,
		/* Upper bound on response bytes read (only the status line is used; the body is never read). */
		@DefaultValue("8192") int maxResponseBytes) {

	public WebhookProperties {
		if (maxAttempts < 1 || maxResponseBytes < 64 || connectTimeout == null || requestTimeout == null
				|| connectTimeout.isZero() || connectTimeout.isNegative() || requestTimeout.isZero()
				|| requestTimeout.isNegative()) {
			throw new IllegalArgumentException("kodicia.webhooks sizes, attempts and timeouts must be positive");
		}
	}

	public static WebhookProperties defaults() {
		return new WebhookProperties(false, 8, Duration.ofSeconds(3), Duration.ofSeconds(5), 8192);
	}
}
