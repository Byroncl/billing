package com.kodicia.billing.transactions.webhook;

import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.util.Optional;
import java.util.Set;

/**
 * The webhook events: one {@code transaction.<status>} per FINAL transaction status (approved, declined, canceled, expired,
 * failed); the in-flight states (PENDING, QUEUED, AWAITING_PAYMENT) emit nothing. Plus, since T35a, {@code refund.completed} and
 * {@code refund.failed} per FINAL refund status.
 */
public final class WebhookEvent {

	public static final Set<String> TYPES = Set.of("transaction.approved", "transaction.declined",
			"transaction.canceled", "transaction.expired", "transaction.failed");

	/** The refund events (T35a): one per FINAL refund status. Kept apart from {@link #TYPES}, which is the transaction list. */
	public static final Set<String> REFUND_TYPES = Set.of("refund.completed", "refund.failed");

	private WebhookEvent() {
	}

	/** {@code refund.completed} or {@code refund.failed} for a final refund status; nothing for REQUESTED and PROCESSING. */
	public static Optional<String> typeFor(RefundStatus status) {
		return switch (status) {
			case COMPLETED -> Optional.of("refund.completed");
			case FAILED -> Optional.of("refund.failed");
			case REQUESTED, PROCESSING -> Optional.empty();
		};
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
