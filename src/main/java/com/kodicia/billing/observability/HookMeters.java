package com.kodicia.billing.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Registers the series the {@link KodiciaMetrics} hooks write to at zero, so a rate or an absence alert has a series from
 * the first scrape instead of from the first event. Every value below is from a closed set in code.
 */
@Component
public class HookMeters implements MeterBinder {

	static final List<String> PROVIDERS = List.of("payphone");
	static final List<String> OPERATIONS = List.of("create_link", "lookup_sale", "reverse");
	static final List<String> OUTCOMES = List.of(ProviderOutcome.OK, ProviderOutcome.HTTP_4XX, ProviderOutcome.HTTP_5XX,
			ProviderOutcome.TIMEOUT, ProviderOutcome.RATE_LIMITED, ProviderOutcome.ERROR);
	static final List<String> WEBHOOK_RESULTS = List.of("ok", "http_error", "timeout", "blocked_address",
			"connection_error", "skipped");
	/** The final statuses of a refund, lower case (the hook is {@code KodiciaMetrics.refundSettled}). */
	static final List<String> REFUND_STATUSES = List.of("completed", "failed");
	static final List<String> LOGIN_KINDS = List.of("platform", "tenant");
	/** The names of {@code AdminAction} (a test keeps the two in step). */
	static final List<String> ADMIN_ACTIONS = List.of("OUTBOX_RETRY", "OUTBOX_CANCEL", "WEBHOOK_REDELIVER", "ROLE_CREATE",
			"ROLE_UPDATE", "ROLE_DELETE", "ROLE_ASSIGN", "ROLE_UNASSIGN", "REFUND_REQUEST");

	/** The names of {@code TenantUserAction} and {@code TenantUserResult} (a test keeps them in step). */
	static final List<String> TENANT_USER_ACTIONS = List.of("USER_CREATE", "USER_UPDATE", "USER_ACTIVATE", "USER_DEACTIVATE",
			"USER_BLOCK", "USER_UNBLOCK", "ROLE_ASSIGN", "ROLE_UNASSIGN");
	static final List<String> TENANT_USER_RESULTS = List.of("OK", "LAST_OWNER_REFUSED", "OWNER_ONLY_REFUSED");

	@Override
	public void bindTo(MeterRegistry registry) {
		for (String provider : PROVIDERS) {
			for (String operation : OPERATIONS) {
				for (String outcome : OUTCOMES) {
					KodiciaMetrics.providerTimer(registry, provider, operation, outcome);
				}
			}
		}
		for (String result : WEBHOOK_RESULTS) {
			KodiciaMetrics.counter(registry, KodiciaMetrics.WEBHOOK_DELIVERIES, "result", result);
		}
		for (String status : REFUND_STATUSES) {
			KodiciaMetrics.counter(registry, KodiciaMetrics.REFUNDS, "status", status);
		}
		for (String kind : LOGIN_KINDS) {
			KodiciaMetrics.counter(registry, KodiciaMetrics.LOGIN_FAILURES, "kind", kind);
		}
		for (String action : ADMIN_ACTIONS) {
			KodiciaMetrics.counter(registry, KodiciaMetrics.ADMIN_ACTIONS, "action", action);
		}
		for (String action : TENANT_USER_ACTIONS) {
			for (String result : TENANT_USER_RESULTS) {
				KodiciaMetrics.counter(registry, KodiciaMetrics.TENANT_USER_ACTIONS, "action", action, "result", result);
			}
		}
		KodiciaMetrics.counter(registry, KodiciaMetrics.IDEMPOTENCY_REPLAYS);
		KodiciaMetrics.counter(registry, KodiciaMetrics.WEBHOOK_REDELIVERIES);
	}
}
