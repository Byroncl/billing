package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.Transaction;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.service.PaymentService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Merchant view of a transaction. Never carries internal ids. */
public record TransactionResponse(UUID publicId, UUID checkoutSessionPublicId, String externalId, BigDecimal amount,
		String currency, String description, String gatewayCode, TransactionStatus status, String gatewayReference,
		Map<String, Object> metadata, Instant createdAt, Instant updatedAt) {

	public static TransactionResponse from(PaymentService.Detail d) {
		Transaction t = d.transaction();
		return new TransactionResponse(t.getPublicId(), d.checkoutSessionPublicId(), t.getExternalId(), t.getAmount(),
				BillingConstants.CURRENCY, t.getDescription(), d.gateway().getGateway().getCode(), t.getStatus(),
				t.getGatewayReference(), t.getMetadata(), t.getCreatedAt(), t.getUpdatedAt());
	}
}
