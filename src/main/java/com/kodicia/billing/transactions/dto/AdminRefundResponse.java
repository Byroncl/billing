package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.RefundFailureCode;
import com.kodicia.billing.transactions.domain.RefundReason;
import com.kodicia.billing.transactions.domain.RefundStatus;
import com.kodicia.billing.transactions.domain.RequesterKind;
import com.kodicia.billing.transactions.repository.AdminRefundRow;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A refund of any tenant as staff see it: every field of the merchant resource ({@link RefundResponse}) plus the owning tenant
 * (public id, name, slug) and WHO asked as a fixed kind. Public ids and fixed codes only: never an internal id, the requester's id,
 * idempotency data, a token or provider text.
 */
@Schema(name = "AdminRefund", description = "A refund of any tenant, for the platform dashboard: the merchant refund resource plus "
		+ "the owning tenant and the kind of requester.")
public record AdminRefundResponse(
		@Schema(description = "Public id of the refund.", example = "6b0d2a83-3e1c-4e0e-8d52-6c1a4b6f9a10") UUID publicId,
		@Schema(description = "Public id of the refunded transaction.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID transactionId,
		@Schema(description = "Amount refunded in USD, 2 decimals.", example = "25.50") BigDecimal amount,
		@Schema(description = "Currency, always USD.", example = "USD") String currency,
		@Schema(description = "REQUESTED, PROCESSING, COMPLETED or FAILED (the last two are final).", example = "REQUESTED") RefundStatus status,
		@Schema(description = "Why the refund was asked for.", example = "CUSTOMER_REQUEST") RefundReason reasonCode,
		@Schema(description = "Why a FAILED refund failed; null in every other status.", nullable = true) RefundFailureCode failureCode,
		@Schema(description = "When the refund was requested (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant createdAt,
		@Schema(description = "When it last changed (ISO-8601, UTC).", example = "2026-02-10T15:00:20Z") Instant updatedAt,
		@Schema(description = "Public id of the owning tenant.", example = "3f2504e0-4f89-41d3-9a0c-0305e82c3301") UUID tenantPublicId,
		@Schema(description = "Name of the owning tenant.", example = "Acme Store") String tenantName,
		@Schema(description = "Slug of the owning tenant.", example = "acme-store") String tenantSlug,
		@Schema(description = "Who asked: API_KEY (the tenant's own key), TENANT_USER (a user of the tenant portal) or PLATFORM_USER (staff). "
				+ "Which key or user is not exposed here; a staff request is in the audit trail.", example = "PLATFORM_USER") RequesterKind requestedByKind) {

	public static AdminRefundResponse from(AdminRefundRow r) {
		return new AdminRefundResponse(r.publicId(), r.transactionPublicId(), r.amount(), BillingConstants.CURRENCY, r.status(),
				r.reasonCode(), r.failureCode(), r.createdAt(), r.updatedAt(), r.tenantPublicId(), r.tenantName(), r.tenantSlug(),
				r.requestedByKind());
	}
}
