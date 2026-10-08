package com.kodicia.billing.observability;

import com.kodicia.billing.shared.DatabaseFailures;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Refreshes {@link BusinessGauges} every 15 s. Not created when {@code kodicia.observability.refresh-enabled=false} (off in
 * tests); like the other schedulers it runs only while scheduling is enabled ({@code kodicia.outbox.enabled}).
 */
@Component
@ConditionalOnProperty(name = "kodicia.observability.refresh-enabled", havingValue = "true", matchIfMissing = true)
class BusinessGaugesScheduler {

	private static final Logger log = LoggerFactory.getLogger(BusinessGaugesScheduler.class);

	private final BusinessGauges gauges;

	BusinessGaugesScheduler(BusinessGauges gauges) {
		this.gauges = gauges;
	}

	@Scheduled(fixedDelayString = "${kodicia.observability.refresh-interval-ms:15000}")
	void run() {
		try {
			gauges.refresh();
		}
		catch (RuntimeException e) {
			// Never lets the scheduler thread die; the gauges keep their last values. An outage is one collapsed WARN per
			// interval, no stack trace.
			if (DatabaseFailures.isConnectionFailure(e)) {
				DatabaseFailures.report("business metrics refresh", e);
			}
			else {
				log.warn("Business metrics refresh failed: {}", e.getClass().getSimpleName());
			}
		}
	}
}
