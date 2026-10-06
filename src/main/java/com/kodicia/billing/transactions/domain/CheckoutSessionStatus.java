package com.kodicia.billing.transactions.domain;

/** Persisted state of a checkout session. Expiry is derived from {@code expiresAt}, never stored. */
public enum CheckoutSessionStatus {
	OPEN, COMPLETED, CANCELLED
}
