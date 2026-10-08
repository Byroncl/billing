package com.kodicia.billing.transactions.webhook;

import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Removes the delivery log rows older than the retention ({@code kodicia.webhooks.deliveries-retention}, 90 days). */
@Service
public class WebhookDeliveryCleanup {

	private final WebhookDeliveryRepository deliveries;
	private final Clock clock;
	private final Duration retention;

	public WebhookDeliveryCleanup(WebhookDeliveryRepository deliveries, Clock clock,
			@Value("${kodicia.webhooks.deliveries-retention:90d}") Duration retention) {
		if (retention == null || retention.isZero() || retention.isNegative()) {
			throw new IllegalArgumentException("kodicia.webhooks.deliveries-retention must be positive");
		}
		this.deliveries = deliveries;
		this.clock = clock;
		this.retention = retention;
	}

	public Duration retention() {
		return retention;
	}

	/** @return how many rows were deleted */
	@Transactional
	public int deleteExpired() {
		return deliveries.deleteOccurredBefore(clock.instant().minus(retention));
	}
}
