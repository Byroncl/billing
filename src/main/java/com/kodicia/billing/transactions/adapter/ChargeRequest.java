package com.kodicia.billing.transactions.adapter;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * What an adapter needs to charge. {@code idempotencyKey} is the transaction's public id and is identical on every
 * attempt for the same transaction, so the gateway can deduplicate a charge that was already received.
 * {@code credentials} is the tenant's decrypted gateway credentials; it is excluded from {@link #toString()} and
 * must never be logged.
 */
public record ChargeRequest(UUID transactionPublicId, String externalId, BigDecimal amount, String currency,
		String description, Map<String, Object> metadata, String idempotencyKey, String credentials) {

	@Override
	public String toString() {
		return "ChargeRequest[transactionPublicId=" + transactionPublicId + ", amount=" + amount + ", currency="
				+ currency + ", idempotencyKey=" + idempotencyKey + "]";
	}
}
