package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import com.kodicia.billing.transactions.service.RefundQueries.Figures;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Merchant view of a transaction. Never carries internal ids. */
public record TransactionResponse(UUID publicId, UUID checkoutSessionPublicId, String externalId, BigDecimal amount,
		String currency, String description, String gatewayCode, TransactionStatus status, String gatewayReference,
		Map<String, Object> metadata, Instant createdAt, Instant updatedAt,
		@Schema(description = "USD already given back to the customer by COMPLETED refunds, 2 decimals. The status of the "
				+ "transaction does not change when it is refunded.", example = "10.00") BigDecimal refundedAmount,
		@Schema(description = "USD that can still be refunded: `amount` minus `refundedAmount` minus the refunds still in flight, "
				+ "2 decimals; 0.00 unless the transaction is APPROVED. It does not look at the gateway's refund window or "
				+ "capabilities: a request those do not allow is refused with a 409.", example = "15.50") BigDecimal refundableAmount) {

	public static TransactionResponse from(PaymentService.Detail d, Figures figures) {
		Transaction t = d.transaction();
		return new TransactionResponse(t.getPublicId(), d.checkoutSessionPublicId(), t.getExternalId(), t.getAmount(),
				BillingConstants.CURRENCY, t.getDescription(), d.gateway().getGateway().getCode(), t.getStatus(),
				t.getGatewayReference(), t.getMetadata(), t.getCreatedAt(), t.getUpdatedAt(), figures.refunded(),
				figures.refundable());
	}
}
