package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.LimitsUsage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

@Schema(description = "Usage of the tenant's configured limits in the current Guayaquil calendar month. Only in-flight "
		+ "(PENDING, QUEUED, AWAITING_PAYMENT) and APPROVED transactions count, exactly as when a charge is checked against the limits.")
public record LimitsUsageResponse(
		@Schema(description = "Start of the current month (inclusive).") Instant periodStart,
		@Schema(description = "End of the current month (exclusive).") Instant periodEnd,
		@Schema(description = "Maximum amount of a single transaction in USD; null when not configured.",
				nullable = true, example = "500.00") BigDecimal maxTransactionAmount,
		CountUsageResponse monthlyCount, AmountUsageResponse monthlyAmount) {

	@Schema(name = "MonthlyCountUsage", description = "Monthly transaction count limit and its usage.")
	public record CountUsageResponse(
			@Schema(description = "Configured limit; null when not configured.", nullable = true, example = "1000") Integer limit,
			@Schema(description = "Transactions counted this month.", example = "250") long used,
			@Schema(description = "limit - used, never below 0; null without a limit.", nullable = true, example = "750") Long remaining,
			@Schema(description = "used / limit as a percentage with 2 decimals (may exceed 100); null without a limit.",
					nullable = true, example = "25.00") BigDecimal percentUsed) {
	}

	@Schema(name = "MonthlyAmountUsage", description = "Monthly transaction amount limit (USD) and its usage.")
	public record AmountUsageResponse(
			@Schema(description = "Configured limit in USD; null when not configured.", nullable = true, example = "10000.00") BigDecimal limit,
			@Schema(description = "USD counted this month.", example = "2500.00") BigDecimal used,
			@Schema(description = "limit - used in USD, never below 0; null without a limit.", nullable = true, example = "7500.00") BigDecimal remaining,
			@Schema(description = "used / limit as a percentage with 2 decimals (may exceed 100); null without a limit.",
					nullable = true, example = "25.00") BigDecimal percentUsed) {
	}

	public static LimitsUsageResponse from(LimitsUsage u) {
		return new LimitsUsageResponse(u.periodStart(), u.periodEnd(), u.maxTransactionAmount(),
				new CountUsageResponse(u.monthlyCount().limit(), u.monthlyCount().used(), u.monthlyCount().remaining(),
						u.monthlyCount().percentUsed()),
				new AmountUsageResponse(u.monthlyAmount().limit(), u.monthlyAmount().used(),
						u.monthlyAmount().remaining(), u.monthlyAmount().percentUsed()));
	}
}
