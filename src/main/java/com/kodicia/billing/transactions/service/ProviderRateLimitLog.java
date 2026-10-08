package com.kodicia.billing.transactions.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Logs "the provider rate limited us" as ONE short WARN line per {@link #WINDOW} per tenant gateway, so a provider that keeps
 * answering 429 does not flood the log; the next line says how many answers were suppressed meanwhile. The line carries only the
 * operation, the internal tenant gateway id and fixed text: never the credentials, the store, the URL or anything the provider
 * answered. Like {@code DatabaseFailureReporter}, a small collapsing helper; the clock is the application's (tests move it).
 */
@Component
public class ProviderRateLimitLog {

	/** At most one line per gateway per this long. */
	public static final Duration WINDOW = Duration.ofSeconds(60);

	private static final Logger log = LoggerFactory.getLogger(ProviderRateLimitLog.class);

	private static final class Window {
		Instant lastLogged;
		long suppressed;
	}

	private final Clock clock;
	private final Map<Long, Window> windows = new ConcurrentHashMap<>();

	public ProviderRateLimitLog(Clock clock) {
		this.clock = clock;
	}

	/** Reports one rate limit answer for {@code operation} (for example "link creation" or "status query") of the gateway. */
	public void report(Long tenantGatewayId, String operation) {
		Instant now = clock.instant();
		Window window = windows.computeIfAbsent(tenantGatewayId, id -> new Window());
		long suppressed;
		synchronized (window) {
			if (window.lastLogged != null && Duration.between(window.lastLogged, now).compareTo(WINDOW) < 0) {
				window.suppressed++;
				return;
			}
			suppressed = window.suppressed;
			window.suppressed = 0;
			window.lastLogged = now;
		}
		if (suppressed > 0) {
			log.warn("Payment provider rate limit: the provider asked to slow down on {} for tenant gateway {} "
					+ "[{} similar answer(s) suppressed since the last line]", operation, tenantGatewayId, suppressed);
		}
		else {
			log.warn("Payment provider rate limit: the provider asked to slow down on {} for tenant gateway {}", operation,
					tenantGatewayId);
		}
	}
}
