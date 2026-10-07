package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.Summary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

@Schema(description = "Transaction figures of the period [from, to).")
public record SummaryResponse(
		@Schema(description = "Start of the period (inclusive).") Instant from,
		@Schema(description = "End of the period (exclusive).") Instant to,
		StatusTotalResponse pending, StatusTotalResponse approved, StatusTotalResponse declined,
		StatusTotalResponse failed,
		@Schema(description = "Transactions in the period, in any status.", example = "18") long totalCount,
		@Schema(description = "Sum in USD of the approved transactions.", example = "345.50") BigDecimal approvedAmount,
		@Schema(description = "approved / (approved + declined + failed) by count, as a fraction (0.6667 = 66.67%). "
				+ "null when there is no settled transaction.", nullable = true, example = "0.6667") BigDecimal approvalRate,
		@Schema(description = "approvedAmount / approved count in USD with 2 decimals. null when nothing was approved.",
				nullable = true, example = "28.79") BigDecimal averageApprovedTicket) {

	public static SummaryResponse from(Instant from, Instant to, Summary s) {
		return new SummaryResponse(from, to, StatusTotalResponse.from(s.pending()),
				StatusTotalResponse.from(s.approved()), StatusTotalResponse.from(s.declined()),
				StatusTotalResponse.from(s.failed()), s.totalCount(), s.approvedAmount(), s.approvalRate(),
				s.averageApprovedTicket());
	}
}
