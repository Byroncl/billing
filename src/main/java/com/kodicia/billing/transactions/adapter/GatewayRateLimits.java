package com.kodicia.billing.transactions.adapter;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import java.time.Duration;

/**
 * Limits a provider declares for its API, read by the shared code through {@link PaymentGatewayAdapter#rateLimits()}.
 *
 * @param linksPerMinute maximum payment-link creations per minute; 0 = unlimited
 * @param statusQueriesPerMinute maximum status queries per minute; 0 = unlimited. Enforced by the shared status-query budget (a
 *        token bucket per tenant gateway: refill of this rate per minute, burst of 5 or this rate when smaller)
 * @param onDemandCheckInterval minimum time between two on-demand status checks of the same transaction (the checkout
 *        result endpoint); a null value means {@link #DEFAULT_ON_DEMAND_INTERVAL}
 * @param maxQueueWait the longest a payment may wait in the link creation queue before it is refused (503) instead of queued;
 *        a null value means {@link #DEFAULT_MAX_QUEUE_WAIT}. Not part of the capability document: it is a queue policy of the
 *        provider adapter, read only by the shared queue
 */
public record GatewayRateLimits(int linksPerMinute, int statusQueriesPerMinute, Duration onDemandCheckInterval,
		Duration maxQueueWait) {

	public static final Duration DEFAULT_ON_DEMAND_INTERVAL = Duration.ofSeconds(3);

	/** The queue wait a provider gets when it declares none. */
	public static final Duration DEFAULT_MAX_QUEUE_WAIT = Duration.ofSeconds(120);

	/** No per-minute counters and the default on-demand interval: what an adapter that declares nothing gets. */
	public static final GatewayRateLimits UNLIMITED = new GatewayRateLimits(0, 0, DEFAULT_ON_DEMAND_INTERVAL);

	/** The limits without a queue wait (it takes {@link #DEFAULT_MAX_QUEUE_WAIT}). */
	public GatewayRateLimits(int linksPerMinute, int statusQueriesPerMinute, Duration onDemandCheckInterval) {
		this(linksPerMinute, statusQueriesPerMinute, onDemandCheckInterval, null);
	}

	/**
	 * The limits a capability document declares: {@code linksPerMinute} of LINK_PAYMENT and {@code maxPerMinute} of
	 * STATUS_QUERY (0 when absent = unlimited), with the given on-demand interval (null = the default one).
	 */
	public static GatewayRateLimits from(GatewayCapabilities capabilities, Duration onDemandCheckInterval) {
		return from(capabilities, onDemandCheckInterval, null);
	}

	/** As {@link #from(GatewayCapabilities, Duration)} with the provider's maximum queue wait (null = the default one). */
	public static GatewayRateLimits from(GatewayCapabilities capabilities, Duration onDemandCheckInterval,
			Duration maxQueueWait) {
		return new GatewayRateLimits(capabilities.intParameter(Capability.LINK_PAYMENT, "linksPerMinute").orElse(0),
				capabilities.intParameter(Capability.STATUS_QUERY, "maxPerMinute").orElse(0), onDemandCheckInterval,
				maxQueueWait);
	}

	public GatewayRateLimits {
		if (linksPerMinute < 0 || statusQueriesPerMinute < 0) {
			throw new IllegalArgumentException("Per-minute limits must not be negative (0 = unlimited)");
		}
		onDemandCheckInterval = onDemandCheckInterval == null ? DEFAULT_ON_DEMAND_INTERVAL : onDemandCheckInterval;
		if (onDemandCheckInterval.isNegative()) {
			throw new IllegalArgumentException("The on-demand check interval must not be negative");
		}
		maxQueueWait = maxQueueWait == null ? DEFAULT_MAX_QUEUE_WAIT : maxQueueWait;
		if (maxQueueWait.isNegative()) {
			throw new IllegalArgumentException("The maximum queue wait must not be negative");
		}
	}
}
