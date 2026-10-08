package com.kodicia.billing.transactions.webhook;

/**
 * Where the webhook job handler records each delivery attempt. An implementation must never throw: a failure to log is
 * not a failure of the delivery (the handler also shields itself, so a faulty implementation cannot break a delivery).
 */
public interface WebhookDeliveryLog {

	void record(DeliveryAttempt attempt);

	/**
	 * Whether any attempt of the transaction's event was already logged. The handler sends {@code Kodicia-Redelivery: true}
	 * only then. Must never throw (an unreadable log answers false).
	 */
	default boolean hasPreviousAttempt(Long transactionId) {
		return false;
	}
}
