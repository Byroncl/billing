package com.kodicia.billing.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;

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
		@Schema(description = "Your own order/reference id.", example = "order-1042") @NotBlank @Size(max = 100) String externalId,
		@Schema(description = "Amount in USD, up to 2 decimals.", example = "25.50") @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 10, fraction = 2) BigDecimal amount,
		@Schema(description = "Shown to the customer.", example = "Order #1042") @Size(max = 255) String description,
		@Schema(description = "Code of one of the tenant's enabled gateways.", example = "payphone") @NotBlank @Size(max = 50) String gatewayCode,
		@Schema(description = "Free-form JSON object, at most 4 KB serialized.", example = "{\"customerRef\": \"cus_EXAMPLE\"}") Map<String, Object> metadata,
		@Schema(description = "Session lifetime in seconds (60-3600).", example = "900") @Min(60) @Max(3600) Integer expiresInSeconds) {

	public static final int DEFAULT_EXPIRES_IN_SECONDS = 900;

	public int effectiveExpiresInSeconds() {
		return expiresInSeconds == null ? DEFAULT_EXPIRES_IN_SECONDS : expiresInSeconds;
	}
}
