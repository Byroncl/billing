package com.kodicia.billing.configurations.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.configurations.domain.TenantLimits;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** API view of tenant limits (USD); never exposes numeric ids. updatedAt/version are null when nothing is stored yet. */
public record TenantLimitsResponse(UUID tenantPublicId, String currency, BigDecimal maxTransactionAmount,
		Integer monthlyTransactionCountLimit, BigDecimal monthlyTransactionAmountLimit, Instant updatedAt,
		Long version) {

	public static TenantLimitsResponse from(UUID tenantPublicId, Optional<TenantLimits> limits) {
		return limits
				.map(l -> new TenantLimitsResponse(tenantPublicId, BillingConstants.CURRENCY,
						l.getMaxTransactionAmount(), l.getMonthlyTransactionCountLimit(),
						l.getMonthlyTransactionAmountLimit(), l.getUpdatedAt(), l.getVersion()))
				.orElseGet(() -> new TenantLimitsResponse(tenantPublicId, BillingConstants.CURRENCY, null, null, null,
						null, null));
	}
}
