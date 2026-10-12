package com.kodicia.billing.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

/**
 * The small hooks business code calls to count something, so a hook stays a line or two and never needs a constructor
 * change. They record in Micrometer's global registry, which Spring Boot adds every {@code MeterRegistry} bean to; with no
 * registry (a plain unit test) they do nothing.
 *
 * <p><b>Cardinality rule (hard):</b> a label value is ALWAYS one of a small closed set defined in code (an enum name or a
 * gateway code). Never a tenant id or slug, a transaction id, an e-mail, an IP, a token or a URL. New hooks follow the same
 * rule; the metrics scan test in the transactions test package enforces it on the full scrape.
 *
 * <p>Convention for a new area (for example rate limiting): add a {@code MeterBinder} bean under this package that
 * registers its series, and call its hook from the business code the way the hooks below are called.
 */
public final class KodiciaMetrics {

	public static final String PROVIDER_CALLS = "kodicia.provider.calls";
	public static final String WEBHOOK_DELIVERIES = "kodicia.webhook.deliveries";
	public static final String LOGIN_FAILURES = "kodicia.login.failures";
	public static final String IDEMPOTENCY_REPLAYS = "kodicia.idempotency.replays";
	public static final String ADMIN_ACTIONS = "kodicia.admin.actions";
	public static final String WEBHOOK_REDELIVERIES = "kodicia.webhook.redeliveries";
	public static final String REFUNDS = "kodicia.refunds";
	public static final String TENANT_USER_ACTIONS = "kodicia.tenant.user.actions";

	private static final double[] PROVIDER_BUCKETS_SECONDS = { 0.1, 0.25, 0.5, 1, 2.5, 5, 10 };

	private KodiciaMetrics() {
	}

	/** One call to a payment provider: {@code outcome} is one of {@link ProviderOutcome}'s values. */
	public static void providerCall(String provider, String operation, String outcome, long nanos) {
		providerTimer(Metrics.globalRegistry, provider, operation, outcome).record(nanos, TimeUnit.NANOSECONDS);
	}

	/** One webhook delivery attempt: ok, http_error, timeout, blocked_address, connection_error or skipped. */
	public static void webhookDelivery(String result) {
		Metrics.counter(WEBHOOK_DELIVERIES, "result", result).increment();
	}

	/** One failed login: {@code kind} is the login kind (platform or tenant), never the e-mail. */
	public static void loginFailure(String kind) {
		Metrics.counter(LOGIN_FAILURES, "kind", kind).increment();
	}

	/** One staff action that took effect: {@code action} is the name of an {@code AdminAction} (a closed set), never a target or a user. */
	public static void adminAction(String action) {
		Metrics.counter(ADMIN_ACTIONS, "action", action).increment();
	}

	/**
	 * One change of a tenant's users or roles made from the tenant portal, or one refused attempt (there is no audit table for a
	 * tenant actor): {@code action} is a {@code TenantUserAction} name and {@code result} a {@code TenantUserResult} name, both
	 * closed sets; never a tenant, a user or an e-mail.
	 */
	public static void tenantUserAction(String action, String result) {
		Metrics.counter(TENANT_USER_ACTIONS, "action", action, "result", result).increment();
	}

	/** One webhook redelivery that was accepted (asked for by a merchant key or by staff). No labels: nothing identifies a caller. */
	public static void webhookRedelivery() {
		Metrics.counter(WEBHOOK_REDELIVERIES).increment();
	}

	/** One refund settled (T35a): {@code status} is {@code completed} or {@code failed}, nothing else. No tenant, no refund id. */
	public static void refundSettled(String status) {
		Metrics.counter(REFUNDS, "status", status).increment();
	}

	/** One checkout-session creation answered from a stored Idempotency-Key. */
	public static void idempotencyReplay() {
		Metrics.counter(IDEMPOTENCY_REPLAYS).increment();
	}

	/** Same definition for the hook and for the zero-valued pre-registration, so both resolve to one meter. */
	static Timer providerTimer(MeterRegistry registry, String provider, String operation, String outcome) {
		return Timer.builder(PROVIDER_CALLS).description("Calls to a payment provider API")
				.tags("provider", provider, "operation", operation, "outcome", outcome)
				.serviceLevelObjectives(Arrays.stream(PROVIDER_BUCKETS_SECONDS)
						.mapToObj(s -> Duration.ofNanos((long) (s * 1_000_000_000L))).toArray(Duration[]::new))
				.register(registry);
	}

	static Counter counter(MeterRegistry registry, String name, String... tags) {
		return Counter.builder(name).tags(tags).register(registry);
	}
}
