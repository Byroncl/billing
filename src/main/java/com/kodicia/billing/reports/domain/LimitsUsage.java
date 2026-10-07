package com.kodicia.billing.reports.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** Usage of the tenant's configured limits in the month {@code [periodStart, periodEnd)} (Guayaquil calendar). */
public record LimitsUsage(Instant periodStart, Instant periodEnd, BigDecimal maxTransactionAmount,
		CountUsage monthlyCount, AmountUsage monthlyAmount) {

	/** {@code limit}, {@code remaining} and {@code percentUsed} are null when the limit is not configured. */
	public record CountUsage(Integer limit, long used, Long remaining, BigDecimal percentUsed) {
	}

	/** {@code limit}, {@code remaining} and {@code percentUsed} are null when the limit is not configured. */
	public record AmountUsage(BigDecimal limit, BigDecimal used, BigDecimal remaining, BigDecimal percentUsed) {
	}
}
