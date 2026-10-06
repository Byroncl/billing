package com.kodicia.billing.auth;

import java.time.Instant;
import java.util.UUID;

/** Minimal view of a checkout session needed to authenticate a widget request. */
public record CheckoutSessionAccess(Long id, UUID publicId, Long tenantId, State state, Instant expiresAt) {

	public enum State {
		OPEN, COMPLETED, CANCELLED
	}

	public boolean isExpired(Instant now) {
		return !expiresAt.isAfter(now);
	}
}
