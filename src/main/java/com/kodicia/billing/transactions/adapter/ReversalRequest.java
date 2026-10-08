package com.kodicia.billing.transactions.adapter;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Asks a gateway to reverse (refund) an approved payment. {@code credentials} is the tenant's OWN decrypted gateway credentials
 * (a reversal must be made with the credentials that created the payment); it is excluded from {@link #toString()} and must
 * never be logged. Only passed to an adapter whose effective capabilities include REVERSAL.
 *
 * @param refundPublicId public id of the refund (a stable identifier the adapter may use as idempotency key)
 * @param transactionPublicId public id of the refunded transaction
 * @param gatewayReference the gateway's own id of the payment, or null when it never stored one
 * @param gatewayClientRef the short client reference sent to the gateway when the payment was created, or null when none
 * @param amount the amount to give back (positive, at most 2 decimals)
 * @param transactionAmount the full amount of the payment (so an adapter can tell a partial from a full refund)
 * @param currency ISO 4217 code
 * @param credentials the decrypted gateway credentials
 */
public record ReversalRequest(UUID refundPublicId, UUID transactionPublicId, String gatewayReference,
		String gatewayClientRef, BigDecimal amount, BigDecimal transactionAmount, String currency, String credentials) {

	/** Whether this refund gives back less than the whole payment. */
	public boolean isPartial() {
		return amount.compareTo(transactionAmount) != 0;
	}

	@Override
	public String toString() {
		return "ReversalRequest[refundPublicId=" + refundPublicId + ", transactionPublicId=" + transactionPublicId
				+ ", amount=" + amount + "]";
	}
}
