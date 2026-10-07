package com.kodicia.billing.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Creation response: the only one that carries the one-time {@code token}. */
public record CreatedCheckoutSessionResponse(UUID publicId, String externalId, BigDecimal amount, String currency,
		String description, String gatewayCode, String status, Map<String, Object> metadata, Instant expiresAt,
		@Schema(description = "One-time checkout token for the widget (X-Checkout-Token). Returned only once, at creation; store it nowhere else.", example = "cst_EXAMPLE0000000000000000") String token, Instant createdAt) {

	public static CreatedCheckoutSessionResponse from(CheckoutSession s, String gatewayCode, String token) {
		return new CreatedCheckoutSessionResponse(s.getPublicId(), s.getExternalId(), s.getAmount(),
				BillingConstants.CURRENCY, s.getDescription(), gatewayCode, s.getStatus().name(), s.getMetadata(),
				s.getExpiresAt(), token, s.getCreatedAt());
	}

	/** The response as it was sent at creation: a session is always OPEN then, whatever became of it since. */
	public CreatedCheckoutSessionResponse asOriginal() {
		return new CreatedCheckoutSessionResponse(publicId, externalId, amount, currency, description, gatewayCode,
				"OPEN", metadata, expiresAt, token, createdAt);
	}

	/** Never print the token. */
	@Override
	public String toString() {
		return "CreatedCheckoutSessionResponse[publicId=" + publicId + "]";
	}
}
