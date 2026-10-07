package com.kodicia.billing.reports.domain;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Platform health numbers: tenants by flag, the current Guayaquil month's totals over all tenants, today's
 * (Guayaquil day) totals and the number of payments stuck in flight (any in-flight status) for more than {@code pendingThresholdMinutes}.
 * {@code approvalRate} is {@code null} when the month has no settled transaction.
 */
public record PlatformOverview(TenantCounts tenants, Instant periodStart, Instant periodEnd, long totalCount,
		long approvedCount, BigDecimal approvedAmount, BigDecimal approvalRate, long todayCount,
		BigDecimal todayApprovedAmount, long pendingOlderThanMinutes, int pendingThresholdMinutes) {

	/** {@code inactive} is {@code !active}; {@code blocked} is independent of {@code active}. */
	public record TenantCounts(long total, long active, long inactive, long blocked) {
	}
}
