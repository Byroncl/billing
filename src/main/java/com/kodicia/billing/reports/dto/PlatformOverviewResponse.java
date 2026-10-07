package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.PlatformOverview;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

@Schema(description = "Platform health: tenants by flag, the current Guayaquil month's totals over all tenants, "
		+ "today's totals (Guayaquil day) and the payments stuck in flight (PENDING, QUEUED, AWAITING_PAYMENT).")
public record PlatformOverviewResponse(
		TenantCountsResponse tenants,
		@Schema(description = "Start of the current Guayaquil month (inclusive).") Instant periodStart,
		@Schema(description = "End of the current Guayaquil month (exclusive).") Instant periodEnd,
		@Schema(description = "Transactions of the current month over all tenants, in any status.", example = "1250") long totalCount,
		@Schema(description = "Approved transactions of the current month.", example = "1000") long approvedCount,
		@Schema(description = "Sum in USD of the approved transactions of the current month.", example = "45210.50") BigDecimal approvedAmount,
		@Schema(description = "approved / (approved + declined + failed) of the month by count; null when no settled "
				+ "transaction.", nullable = true, example = "0.9200") BigDecimal approvalRate,
		@Schema(description = "Transactions created today (Guayaquil day), in any status.", example = "42") long todayCount,
		@Schema(description = "Sum in USD of the approved transactions created today.", example = "1520.00") BigDecimal todayApprovedAmount,
		@Schema(description = "Transactions still in flight (PENDING, QUEUED, AWAITING_PAYMENT) after more than `pendingThresholdMinutes` minutes, of any "
				+ "period: a health signal for stuck charges.", example = "3") long pendingOlderThanMinutes,
		@Schema(description = "The age in minutes after which an in-flight transaction is counted as stuck "
				+ "(`kodicia.outbox.reconcile-after-minutes`).", example = "10") int pendingThresholdMinutes) {

	@Schema(name = "TenantCounts", description = "Tenants by flag. `inactive` is not active; `blocked` is independent "
			+ "of `active`, so a tenant can be both.")
	public record TenantCountsResponse(
			@Schema(description = "All tenants.", example = "25") long total,
			@Schema(description = "Active tenants.", example = "22") long active,
			@Schema(description = "Deactivated tenants.", example = "3") long inactive,
			@Schema(description = "Blocked tenants.", example = "1") long blocked) {
	}

	public static PlatformOverviewResponse from(PlatformOverview o) {
		return new PlatformOverviewResponse(
				new TenantCountsResponse(o.tenants().total(), o.tenants().active(), o.tenants().inactive(),
						o.tenants().blocked()),
				o.periodStart(), o.periodEnd(), o.totalCount(), o.approvedCount(), o.approvedAmount(),
				o.approvalRate(), o.todayCount(), o.todayApprovedAmount(), o.pendingOlderThanMinutes(),
				o.pendingThresholdMinutes());
	}
}
