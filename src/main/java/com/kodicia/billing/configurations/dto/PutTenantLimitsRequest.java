package com.kodicia.billing.configurations.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import java.math.BigDecimal;

/** Full replacement body in USD; a null (or absent) field clears the limit. */
public record PutTenantLimitsRequest(
		@DecimalMin(value = "0", inclusive = false) @Digits(integer = 10, fraction = 2) BigDecimal maxTransactionAmount,
		@Min(1) @Digits(integer = 9, fraction = 0) BigDecimal monthlyTransactionCountLimit,
		@DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2) BigDecimal monthlyTransactionAmountLimit) {

	/**
	 * The count is bound as a BigDecimal because Jackson silently truncates 1.5 to 1 for Integer fields; the
	 * {@code @Digits} constraint rejects fractions and values that would overflow an int.
	 */
	public Integer countLimit() {
		return monthlyTransactionCountLimit == null ? null : monthlyTransactionCountLimit.intValueExact();
	}
}
