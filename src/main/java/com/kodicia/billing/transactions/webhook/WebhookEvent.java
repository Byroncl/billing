package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.Optional;
import java.util.Set;

/** The webhook events: one per final transaction status. PENDING emits nothing. */
public final class WebhookEvent {

	public static final Set<String> TYPES = Set.of("transaction.approved", "transaction.declined",
			"transaction.failed");

	private WebhookEvent() {
	}

	public static Optional<String> typeFor(TransactionStatus status) {
		return switch (status) {
			case APPROVED -> Optional.of("transaction.approved");
			case DECLINED -> Optional.of("transaction.declined");
			case FAILED -> Optional.of("transaction.failed");
			case PENDING -> Optional.empty();
		};
	}
}
