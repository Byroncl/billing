package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.Summary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

@Schema(description = "Transaction figures of the period [from, to).")
public record SummaryResponse(
		@Schema(description = "Start of the period (inclusive).") Instant from,
		@Schema(description = "End of the period (exclusive).") Instant to,
		@Schema(description = "Transactions still in flight: PENDING, QUEUED and AWAITING_PAYMENT together.") StatusTotalResponse pending,
		StatusTotalResponse approved, StatusTotalResponse declined, StatusTotalResponse failed,
		@Schema(description = "Payments reported as canceled (CANCELED). Not part of the approval rate.") StatusTotalResponse canceled,
		@Schema(description = "Payments that expired without being paid (EXPIRED). Not part of the approval rate.") StatusTotalResponse expired,
		@Schema(description = "Transactions in the period, in any status.", example = "18") long totalCount,
		@Schema(description = "Sum in USD of the approved transactions.", example = "345.50") BigDecimal approvedAmount,
		@Schema(description = "approved / (approved + declined + failed) by count, as a fraction (0.6667 = 66.67%). "
				+ "null when there is no settled transaction.", nullable = true, example = "0.6667") BigDecimal approvalRate,
		@Schema(description = "approvedAmount / approved count in USD with 2 decimals. null when nothing was approved.",
				nullable = true, example = "28.79") BigDecimal averageApprovedTicket,
		@Schema(description = "USD refunded by COMPLETED refunds out of the transactions of the period (attributed to the period of "
				+ "the ORIGINAL transaction, not of the refund). `approvedAmount` stays the gross approved sum.",
				example = "10.00") BigDecimal refundedAmount) {

	public static SummaryResponse from(Instant from, Instant to, Summary s) {
		return new SummaryResponse(from, to, StatusTotalResponse.from(s.pending()),
				StatusTotalResponse.from(s.approved()), StatusTotalResponse.from(s.declined()),
				StatusTotalResponse.from(s.failed()), StatusTotalResponse.from(s.canceled()),
				StatusTotalResponse.from(s.expired()), s.totalCount(), s.approvedAmount(), s.approvalRate(),
				s.averageApprovedTicket(), s.refundedAmount());
	}
}
