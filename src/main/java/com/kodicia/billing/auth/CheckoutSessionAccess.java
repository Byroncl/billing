package com.kodicia.billing.auth;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Minimal view of a checkout session needed to authenticate a widget request. {@code completedAt} is null unless the
 * session is COMPLETED (and for sessions completed before it was recorded). {@code apiKeyId} is the API key that
 * created the session; null for sessions created before T24, which the widget rejects.
 */
public record CheckoutSessionAccess(Long id, UUID publicId, Long tenantId, State state, Instant expiresAt,
		Instant completedAt, Long apiKeyId) {

	public enum State {
		OPEN, COMPLETED, CANCELLED
	}

	public CheckoutSessionAccess(Long id, UUID publicId, Long tenantId, State state, Instant expiresAt) {
		this(id, publicId, tenantId, state, expiresAt, null, null);
	}

	public CheckoutSessionAccess(Long id, UUID publicId, Long tenantId, State state, Instant expiresAt,
			Instant completedAt) {
		this(id, publicId, tenantId, state, expiresAt, completedAt, null);
	}

	public boolean isExpired(Instant now) {
		return !expiresAt.isAfter(now);
	}

	/** True while a COMPLETED session is still within {@code window} after it completed (end exclusive). */
	public boolean isCompletedWithin(Duration window, Instant now) {
		return state == State.COMPLETED && completedAt != null && !window.isNegative() && !window.isZero()
				&& now.isBefore(completedAt.plus(window));
	}
}
