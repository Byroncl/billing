package com.kodicia.billing.transactions.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs the pending-transaction reconciler periodically. Not created when {@code kodicia.outbox.enabled=false}. */
@Component
@ConditionalOnProperty(name = "kodicia.outbox.enabled", havingValue = "true", matchIfMissing = true)
class ChargeReconcileScheduler {

	private static final Logger log = LoggerFactory.getLogger(ChargeReconcileScheduler.class);

	private final PendingTransactionReconciler reconciler;

	ChargeReconcileScheduler(PendingTransactionReconciler reconciler) {
		this.reconciler = reconciler;
	}

	@Scheduled(fixedDelayString = "${kodicia.outbox.reconcile-interval-ms:60000}")
	void reconcile() {
		try {
			reconciler.reconcile();
		}
		catch (RuntimeException e) {
			log.warn("Charge reconciliation failed: {}", e.getClass().getSimpleName());
		}
	}
}
