package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One row of the cross-tenant transaction list: the transaction fields the platform shows plus its tenant, read in ONE
 * statement. {@code internalId} is the transaction's own key, kept only to load its timeline: it is never exposed.
 * The payment URL, the gateway client reference and the metadata are not selected at all; only whether a link exists.
 */
public record AdminTransactionRow(Long internalId, UUID publicId, UUID checkoutSessionPublicId, UUID tenantPublicId,
		String tenantName, String tenantSlug, String externalId, BigDecimal amount, String description, String gatewayCode,
		TransactionStatus status, String gatewayReference, boolean hasPaymentLink, Instant createdAt, Instant updatedAt,
		BigDecimal refundedAmount) {
}
