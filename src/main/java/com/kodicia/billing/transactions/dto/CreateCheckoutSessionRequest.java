package com.kodicia.billing.transactions.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Map;

/**
 * Body of the merchant create-session call. The tenant is never part of it (derived from the API key); unknown
 * properties are ignored. {@code metadata} must be a JSON object (any other shape fails deserialization: 400).
 */
public record CreateCheckoutSessionRequest(
		@NotBlank @Size(max = 100) String externalId,
		@NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 10, fraction = 2) BigDecimal amount,
		@Size(max = 255) String description,
		@NotBlank @Size(max = 50) String gatewayCode,
		Map<String, Object> metadata,
		@Min(60) @Max(3600) Integer expiresInSeconds) {

	public static final int DEFAULT_EXPIRES_IN_SECONDS = 900;

	public int effectiveExpiresInSeconds() {
		return expiresInSeconds == null ? DEFAULT_EXPIRES_IN_SECONDS : expiresInSeconds;
	}
}
