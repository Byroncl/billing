package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.GatewaySummary;
import com.kodicia.billing.reports.domain.Summary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Schema(description = "The summary of the period [from, to) grouped by gateway; only gateways with transactions appear.")
public record ByGatewayResponse(
		@Schema(description = "Start of the period (inclusive).") Instant from,
		@Schema(description = "End of the period (exclusive).") Instant to,
		@Schema(description = "One entry per gateway code, ordered by code.") List<GatewayEntry> gateways) {

	@Schema(name = "GatewaySummary", description = "Transaction figures of one gateway.")
	public record GatewayEntry(
			@Schema(description = "Gateway catalog code.", example = "PAYPHONE") String gatewayCode,
			@Schema(description = "Transactions still in flight: PENDING, QUEUED and AWAITING_PAYMENT together.") StatusTotalResponse pending,
			StatusTotalResponse approved, StatusTotalResponse declined, StatusTotalResponse failed,
			@Schema(description = "Payments reported as canceled (CANCELED). Not part of the approval rate.") StatusTotalResponse canceled,
			@Schema(description = "Payments that expired without being paid (EXPIRED). Not part of the approval rate.") StatusTotalResponse expired,
			@Schema(description = "Transactions of this gateway in the period.", example = "9") long totalCount,
			@Schema(description = "Sum in USD of the approved transactions.", example = "120.00") BigDecimal approvedAmount,
			@Schema(description = "approved / (approved + declined + failed) by count; null when no settled "
					+ "transaction.", nullable = true, example = "0.8000") BigDecimal approvalRate,
			@Schema(description = "Average approved ticket in USD; null when nothing was approved.", nullable = true,
					example = "30.00") BigDecimal averageApprovedTicket,
			@Schema(description = "USD refunded (COMPLETED refunds) out of the transactions of this gateway in the period, attributed to "
					+ "the period of the ORIGINAL transaction. `approvedAmount` stays the gross approved sum.", example = "10.00") BigDecimal refundedAmount) {

		static GatewayEntry from(GatewaySummary g) {
			Summary s = g.summary();
			return new GatewayEntry(g.gatewayCode(), StatusTotalResponse.from(s.pending()),
					StatusTotalResponse.from(s.approved()), StatusTotalResponse.from(s.declined()),
					StatusTotalResponse.from(s.failed()), StatusTotalResponse.from(s.canceled()),
					StatusTotalResponse.from(s.expired()), s.totalCount(), s.approvedAmount(), s.approvalRate(),
					s.averageApprovedTicket(),
					s.refundedAmount());
		}
	}

	public static ByGatewayResponse from(Instant from, Instant to, List<GatewaySummary> rows) {
		return new ByGatewayResponse(from, to, rows.stream().map(GatewayEntry::from).toList());
	}
}
