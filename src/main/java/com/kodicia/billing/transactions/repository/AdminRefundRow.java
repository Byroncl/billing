package com.kodicia.billing.transactions.repository;

import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One row of the cross-tenant refund views: the refund, its transaction's public id and its tenant, read in ONE statement. */
public record AdminRefundRow(UUID publicId, UUID transactionPublicId, UUID tenantPublicId, String tenantName, String tenantSlug,
		BigDecimal amount, RefundStatus status, RefundReason reasonCode, RefundFailureCode failureCode,
		RequesterKind requestedByKind, Instant createdAt, Instant updatedAt) {
}
