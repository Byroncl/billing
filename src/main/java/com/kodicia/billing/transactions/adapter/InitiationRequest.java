package com.kodicia.billing.transactions.adapter;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * What a LINK adapter needs to create a payment link. {@code clientRef} is the transaction's short gateway reference
 * (at most 15 chars, unique). {@code credentials} is the tenant's decrypted gateway credentials; it is excluded from
 * {@link #toString()} and must never be logged. The tenant's metadata is deliberately not part of the request.
 */
public record InitiationRequest(UUID transactionPublicId, String clientRef, BigDecimal amount, String currency,
		String description, String credentials) {

	@Override
	public String toString() {
		return "InitiationRequest[transactionPublicId=" + transactionPublicId + ", clientRef=" + clientRef
				+ ", amount=" + amount + ", currency=" + currency + "]";
	}
}
