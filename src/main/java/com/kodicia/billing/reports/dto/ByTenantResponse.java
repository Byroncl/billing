package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.Summary;
import com.kodicia.billing.reports.domain.TenantSummary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Schema(description = "The top tenants of the period [from, to) by approved USD amount (then by name). Only tenants "
		+ "with transactions in the period appear; at most `limit` of them.")
public record ByTenantResponse(
		@Schema(description = "Start of the period (inclusive).") Instant from,
		@Schema(description = "End of the period (exclusive).") Instant to,
		@Schema(description = "Maximum number of tenants returned (the request's `limit`).", example = "10") int limit,
		@Schema(description = "Ranked tenants: highest approved amount first, ties by tenant name.") List<TenantRanking> tenants) {

	@Schema(name = "TenantRanking", description = "Transaction figures of one tenant in the period.")
	public record TenantRanking(
			@Schema(description = "Public identifier of the tenant.", example = "7c9e6679-7425-40de-944b-e07fc1f90ae7") UUID tenantPublicId,
			@Schema(description = "Tenant name.", example = "Acme") String tenantName,
			@Schema(description = "Tenant slug.", example = "acme") String tenantSlug,
			@Schema(description = "Transactions still in flight: PENDING, QUEUED and AWAITING_PAYMENT together.") StatusTotalResponse pending,
			StatusTotalResponse approved, StatusTotalResponse declined, StatusTotalResponse failed,
			@Schema(description = "Payments reported as canceled (CANCELED). Not part of the approval rate.") StatusTotalResponse canceled,
			@Schema(description = "Payments that expired without being paid (EXPIRED). Not part of the approval rate.") StatusTotalResponse expired,
			@Schema(description = "Transactions of the tenant in the period, in any status.", example = "9") long totalCount,
			@Schema(description = "Sum in USD of the approved transactions (the ranking key).", example = "120.00") BigDecimal approvedAmount,
			@Schema(description = "approved / (approved + declined + failed) by count; null when no settled "
					+ "transaction.", nullable = true, example = "0.8000") BigDecimal approvalRate,
			@Schema(description = "USD refunded by COMPLETED refunds out of the tenant's transactions of the period (by the period of the "
					+ "ORIGINAL transaction).", example = "10.00") BigDecimal refundedAmount) {

		static TenantRanking from(TenantSummary t) {
			Summary s = t.summary();
			return new TenantRanking(t.tenantPublicId(), t.tenantName(), t.tenantSlug(),
					StatusTotalResponse.from(s.pending()), StatusTotalResponse.from(s.approved()),
					StatusTotalResponse.from(s.declined()), StatusTotalResponse.from(s.failed()),
					StatusTotalResponse.from(s.canceled()), StatusTotalResponse.from(s.expired()), s.totalCount(),
					s.approvedAmount(), s.approvalRate(), s.refundedAmount());
		}
	}

	public static ByTenantResponse from(Instant from, Instant to, int limit, List<TenantSummary> rows) {
		return new ByTenantResponse(from, to, limit, rows.stream().map(TenantRanking::from).toList());
	}
}
