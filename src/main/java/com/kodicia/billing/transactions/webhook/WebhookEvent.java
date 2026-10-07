package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.Optional;
import java.util.Set;

/**
 * The webhook events: one {@code transaction.<status>} per FINAL transaction status (approved, declined, canceled, expired,
 * failed). The in-flight states (PENDING, QUEUED, AWAITING_PAYMENT) emit nothing.
 */
public final class WebhookEvent {

	public static final Set<String> TYPES = Set.of("transaction.approved", "transaction.declined",
			"transaction.canceled", "transaction.expired", "transaction.failed");

	private WebhookEvent() {
	}

	public static Optional<String> typeFor(TransactionStatus status) {
		return switch (status) {
			case APPROVED -> Optional.of("transaction.approved");
			case DECLINED -> Optional.of("transaction.declined");
			case CANCELED -> Optional.of("transaction.canceled");
			case EXPIRED -> Optional.of("transaction.expired");
			case FAILED -> Optional.of("transaction.failed");
			case PENDING, QUEUED, AWAITING_PAYMENT -> Optional.empty();
		};
	}
}
