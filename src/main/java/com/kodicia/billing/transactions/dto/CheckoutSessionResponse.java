package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import com.kodicia.billing.transactions.domain.CheckoutSessionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Merchant view of a session. Never carries internal ids, the token or its hash. */
public record CheckoutSessionResponse(UUID publicId, String externalId, BigDecimal amount, String currency,
		String description, String gatewayCode, String status, Map<String, Object> metadata, Instant expiresAt,
		Instant createdAt) {

	/** Status is OPEN, COMPLETED, CANCELLED, or EXPIRED (an OPEN session past its expiry). */
	public static String effectiveStatus(CheckoutSession s, Instant now) {
		if (s.getStatus() == CheckoutSessionStatus.OPEN && !s.getExpiresAt().isAfter(now)) {
			return "EXPIRED";
		}
		return s.getStatus().name();
	}

	public static CheckoutSessionResponse from(CheckoutSession s, String gatewayCode, Instant now) {
		return new CheckoutSessionResponse(s.getPublicId(), s.getExternalId(), s.getAmount(),
				BillingConstants.CURRENCY, s.getDescription(), gatewayCode, effectiveStatus(s, now), s.getMetadata(),
				s.getExpiresAt(), s.getCreatedAt());
	}
}
