package com.kodicia.billing.reports.dto;

import com.kodicia.billing.reports.domain.StatusTotal;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

@Schema(description = "Number and USD sum of the transactions in one status.")
public record StatusTotalResponse(
		@Schema(description = "Number of transactions.", example = "12") long count,
		@Schema(description = "Sum in USD with 2 decimals.", example = "345.50") BigDecimal amount) {

	public static StatusTotalResponse from(StatusTotal t) {
		return new StatusTotalResponse(t.count(), t.amount());
	}
}
