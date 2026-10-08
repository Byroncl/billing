package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.transactions.domain.RefundReason;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;

/**
 * Body of the merchant refund call. The tenant, the transaction and the requester are never part of it (they come from the
 * authenticated key and the path); unknown properties are ignored. The amount is validated by the refund service (422), not here,
 * so every amount problem answers the same status.
 */
public record CreateRefundRequest(
		@Schema(description = "Amount to refund in USD, positive with at most 2 decimals. Omit it to refund everything that can "
				+ "still be refunded. A gateway that only reverses whole payments refuses any other amount (409).",
				nullable = true, example = "10.00") BigDecimal amount,
		@Schema(description = "Why the refund is asked for. Free text is not accepted.", example = "CUSTOMER_REQUEST",
				requiredMode = Schema.RequiredMode.REQUIRED) @NotNull RefundReason reasonCode) {
}
