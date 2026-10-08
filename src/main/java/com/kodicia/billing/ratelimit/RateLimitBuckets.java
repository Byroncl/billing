package com.kodicia.billing.ratelimit;

import java.util.List;

/** The bucket names: the first half of every registry key and the label of every {@link RateLimitStats} counter. */
public final class RateLimitBuckets {

	/** Coarse per client address, every non-exempt request. */
	public static final String IP = "ip";
	/** Login endpoints ({@code /api/v1/auth/**}), per client address. Extension point of the durable login lockout. */
	public static final String LOGIN_IP = "login-ip";
	public static final String MERCHANT_KEY = "merchant-key";
	public static final String MERCHANT_CREATE_SESSION = "merchant-create-session";
	/** Per client address, charged by merchant requests whose API key turned out invalid. */
	public static final String MERCHANT_INVALID_IP = "merchant-invalid-ip";
	public static final String WIDGET_TOKEN = "widget-token";
	public static final String WIDGET_IP = "widget-ip";
	public static final String WEBHOOK_KEY = "webhook-key";
	public static final String WEBHOOK_IP = "webhook-ip";
	public static final String ADMIN_USER = "admin-user";
	/** Per authenticated tenant user ({@code /api/v1/tenant/**}), charged after the tenant authentication filter. */
	public static final String TENANT_USER = "tenant-user";

	/**
	 * Durable login lockout (T36b), not a token bucket: {@code allowed} counts login attempts whose (account, address)
	 * pair was not locked when they arrived, {@code limited} the attempts answered with the generic 401 because the pair was
	 * locked. Deliberately NOT in {@link #ALL} (that list names the in-memory buckets).
	 */
	public static final String LOGIN_LOCKOUT = "login-lockout";
	/** {@code allowed} counts the locks started (an event, not a request): how often a pair reached the failure threshold. */
	public static final String LOGIN_LOCKOUT_STARTED = "login-lockout-started";

	public static final List<String> ALL = List.of(IP, LOGIN_IP, MERCHANT_KEY, MERCHANT_CREATE_SESSION,
			MERCHANT_INVALID_IP, WIDGET_TOKEN, WIDGET_IP, WEBHOOK_KEY, WEBHOOK_IP, ADMIN_USER, TENANT_USER);

	private RateLimitBuckets() {
	}
}
