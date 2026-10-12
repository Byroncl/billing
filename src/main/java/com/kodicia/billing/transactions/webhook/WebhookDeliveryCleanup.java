package com.kodicia.billing.transactions.webhook;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Removes the delivery log rows (transaction and refund webhooks) older than the retention ({@code kodicia.webhooks.deliveries-retention}, 90 days). */
@Service
public class WebhookDeliveryCleanup {

	private final WebhookDeliveryRepository deliveries;
	private final RefundWebhookDeliveryRepository refundDeliveries;
	private final Clock clock;
	private final Duration retention;

	public WebhookDeliveryCleanup(WebhookDeliveryRepository deliveries, RefundWebhookDeliveryRepository refundDeliveries,
			Clock clock,
			@Value("${kodicia.webhooks.deliveries-retention:90d}") Duration retention) {
		if (retention == null || retention.isZero() || retention.isNegative()) {
			throw new IllegalArgumentException("kodicia.webhooks.deliveries-retention must be positive");
		}
		this.deliveries = deliveries;
		this.refundDeliveries = refundDeliveries;
		this.clock = clock;
		this.retention = retention;
	}

	public Duration retention() {
		return retention;
	}

	/** @return how many rows were deleted, from the transaction log and the refund log together */
	@Transactional
	public int deleteExpired() {
		Instant cutoff = clock.instant().minus(retention);
		return deliveries.deleteOccurredBefore(cutoff) + refundDeliveries.deleteOccurredBefore(cutoff);
	}
}
