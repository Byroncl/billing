package com.kodicia.billing.ratelimit;

import java.util.Base64;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code kodicia.ratelimit.*}. Every property has a safe, generous default; the main {@code application.properties}
 * lists them all.
 *
 * <p>Every limit is {@code <name>.per-minute} (the sustained rate) plus {@code <name>.burst} (the bucket size: how many
 * requests may arrive at once). {@code burst} defaults to {@code per-minute} (except {@code merchant-key}, whose default
 * burst is 100). {@code per-minute=0} DISABLES that one limit; negative or above {@value #MAX_RATE} is refused at
 * startup, as is an explicit {@code burst} below 1. All limits are per application instance.
 *
 * @param pepper optional base64 secret (at least 16 bytes) that keys the in-memory subject hashes; checked by
 *               {@link #pepperBytes()} when the hasher is built (still at startup) and never part of any message or
 *               {@link #toString()}
 */
@ConfigurationProperties(prefix = "kodicia.ratelimit")
public record RateLimitProperties(
		/* Master switch: false creates no limiter bean at all (the stats bean stays). */
		@DefaultValue("true") boolean enabled, @DefaultValue("") String pepper,
		/* Hard cap on live buckets: the memory bound against unique-key floods (about 250 bytes per bucket). */
		@DefaultValue("50000") int maxBuckets, @DefaultValue("true") boolean sweepEnabled,
		@DefaultValue("30000") long sweepIntervalMs, @DefaultValue Limit ip, @DefaultValue Limit loginIp,
		@DefaultValue Limit merchantKey, @DefaultValue Limit merchantCreateSession,
		@DefaultValue Limit merchantInvalidIp, @DefaultValue Limit widgetToken, @DefaultValue Limit widgetIp,
		@DefaultValue Limit webhookKey, @DefaultValue Limit webhookIp, @DefaultValue Limit adminUser,
		@DefaultValue Limit tenantUser) {

	static final int MAX_RATE = 1_000_000;
	static final int MIN_BUCKETS = 100;
	static final int MIN_SWEEP_INTERVAL_MS = 10;
	private static final int MIN_PEPPER_BYTES = 16;

	/** A sustained rate and a burst; both resolved (never null) once the properties are built. */
	public record Limit(Integer perMinute, Integer burst) {

		/** False when {@code per-minute=0}: the limit is switched off. */
		public boolean active() {
			return perMinute != null && perMinute > 0;
		}
	}

	public RateLimitProperties {
		pepper = pepper == null ? "" : pepper;
		if (maxBuckets < MIN_BUCKETS || maxBuckets > 10_000_000) {
			throw new IllegalArgumentException("kodicia.ratelimit.max-buckets must be between " + MIN_BUCKETS
					+ " and 10000000");
		}
		if (sweepIntervalMs < MIN_SWEEP_INTERVAL_MS) {
			throw new IllegalArgumentException("kodicia.ratelimit.sweep-interval-ms must be at least "
					+ MIN_SWEEP_INTERVAL_MS);
		}
		ip = resolve("ip", ip, 600, 0);
		loginIp = resolve("login-ip", loginIp, 20, 0);
		merchantKey = resolve("merchant-key", merchantKey, 600, 100);
		merchantCreateSession = resolve("merchant-create-session", merchantCreateSession, 120, 0);
		merchantInvalidIp = resolve("merchant-invalid-ip", merchantInvalidIp, 60, 0);
		widgetToken = resolve("widget-token", widgetToken, 120, 0);
		widgetIp = resolve("widget-ip", widgetIp, 300, 0);
		webhookKey = resolve("webhook-key", webhookKey, 120, 0);
		webhookIp = resolve("webhook-ip", webhookIp, 300, 0);
		adminUser = resolve("admin-user", adminUser, 600, 0);
		tenantUser = resolve("tenant-user", tenantUser, 600, 0);
	}

	private static Limit resolve(String name, Limit given, int defaultPerMinute, int defaultBurst) {
		Integer configuredRate = given == null ? null : given.perMinute();
		Integer configuredBurst = given == null ? null : given.burst();
		int perMinute = configuredRate == null ? defaultPerMinute : configuredRate;
		if (perMinute < 0 || perMinute > MAX_RATE) {
			throw new IllegalArgumentException("kodicia.ratelimit." + name + ".per-minute must be between 0 and "
					+ MAX_RATE + " (0 disables the limit)");
		}
		int burst;
		if (configuredBurst == null) {
			burst = defaultBurst > 0 ? defaultBurst : Math.max(1, perMinute);
		}
		else {
			burst = configuredBurst;
			if (burst < 1 || burst > MAX_RATE) {
				throw new IllegalArgumentException("kodicia.ratelimit." + name + ".burst must be between 1 and "
						+ MAX_RATE);
			}
		}
		return new Limit(perMinute, burst);
	}

	/**
	 * The decoded pepper, or an empty array when none is configured.
	 *
	 * @throws IllegalArgumentException when it is not base64 or decodes to fewer than 16 bytes (the message never
	 *                                  contains the value)
	 */
	public byte[] pepperBytes() {
		if (pepper.isBlank()) {
			return new byte[0];
		}
		byte[] decoded;
		try {
			decoded = Base64.getDecoder().decode(pepper.strip());
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("kodicia.ratelimit.pepper must be a base64 value");
		}
		if (decoded.length < MIN_PEPPER_BYTES) {
			throw new IllegalArgumentException("kodicia.ratelimit.pepper must decode to at least " + MIN_PEPPER_BYTES
					+ " bytes");
		}
		return decoded;
	}

	/** Everything but the pepper: a secret never shows up in a log line or an actuator dump of the properties. */
	@Override
	public String toString() {
		return "RateLimitProperties[enabled=" + enabled + ", pepper=" + (pepper.isBlank() ? "unset" : "set")
				+ ", maxBuckets=" + maxBuckets + ", sweepEnabled=" + sweepEnabled + ", sweepIntervalMs="
				+ sweepIntervalMs + ", ip=" + ip + ", loginIp=" + loginIp + ", merchantKey=" + merchantKey
				+ ", merchantCreateSession=" + merchantCreateSession + ", merchantInvalidIp=" + merchantInvalidIp
				+ ", widgetToken=" + widgetToken + ", widgetIp=" + widgetIp + ", webhookKey=" + webhookKey
				+ ", webhookIp=" + webhookIp + ", adminUser=" + adminUser + ", tenantUser=" + tenantUser + "]";
	}
}
