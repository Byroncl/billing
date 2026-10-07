package com.kodicia.billing.transactions.adapter;

import java.time.Duration;

/**
 * Limits a provider declares for its API, read by the shared code through {@link PaymentGatewayAdapter#rateLimits()}.
 *
 * @param linksPerMinute maximum payment-link creations per minute; 0 = unlimited
 * @param statusQueriesPerMinute maximum status queries per minute; 0 = unlimited
 * @param onDemandCheckInterval minimum time between two on-demand status checks of the same transaction (the checkout
 *        result endpoint); a null value means {@link #DEFAULT_ON_DEMAND_INTERVAL}
 */
public record GatewayRateLimits(int linksPerMinute, int statusQueriesPerMinute, Duration onDemandCheckInterval) {

	public static final Duration DEFAULT_ON_DEMAND_INTERVAL = Duration.ofSeconds(3);

	/** No per-minute counters and the default on-demand interval: what an adapter that declares nothing gets. */
	public static final GatewayRateLimits UNLIMITED = new GatewayRateLimits(0, 0, DEFAULT_ON_DEMAND_INTERVAL);

	public GatewayRateLimits {
		if (linksPerMinute < 0 || statusQueriesPerMinute < 0) {
			throw new IllegalArgumentException("Per-minute limits must not be negative (0 = unlimited)");
		}
		onDemandCheckInterval = onDemandCheckInterval == null ? DEFAULT_ON_DEMAND_INTERVAL : onDemandCheckInterval;
		if (onDemandCheckInterval.isNegative()) {
			throw new IllegalArgumentException("The on-demand check interval must not be negative");
		}
	}
}
