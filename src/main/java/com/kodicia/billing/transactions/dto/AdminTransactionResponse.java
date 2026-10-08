package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.transactions.domain.TransactionStatus;
import com.kodicia.billing.transactions.repository.AdminTransactionRow;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Platform view of a transaction of any tenant. It carries the tenant (public id, name, slug) and the fields the merchant
 * API shows, with ONE deliberate difference: instead of the payment URL it only says whether a link exists. The client
 * reference sent to the provider and the merchant's metadata (free text the platform does not need) are not exposed, and
 * neither is any internal id.
 */
@Schema(description = "A transaction of any tenant, for the platform dashboard. The payment link itself, the provider client "
		+ "reference and the merchant metadata are never exposed: only `hasPaymentLink`.")
public record AdminTransactionResponse(
		@Schema(description = "Public id of the transaction.", example = "0b1f6a52-3c1d-4a47-9d1e-5f3a8c2e7b10") UUID publicId,
		@Schema(description = "Public id of the checkout session that created it.", example = "7c9e6679-7425-40de-944b-e07fc1f90ae7") UUID checkoutSessionPublicId,
		@Schema(description = "Public id of the owning tenant.", example = "3f2504e0-4f89-41d3-9a0c-0305e82c3301") UUID tenantPublicId,
		@Schema(description = "Name of the owning tenant.", example = "Acme Store") String tenantName,
		@Schema(description = "Slug of the owning tenant.", example = "acme-store") String tenantSlug,
		@Schema(description = "The merchant's own reference for the order.", example = "order-1001") String externalId,
		@Schema(description = "Amount in USD with 2 decimals.", example = "25.50") BigDecimal amount,
		@Schema(description = "Currency, always USD.", example = "USD") String currency,
		@Schema(description = "Free text description given by the merchant.", example = "Monthly plan", nullable = true) String description,
		@Schema(description = "Code of the gateway that processes it.", example = "ACMEPAY") String gatewayCode,
		@Schema(description = "Current status. In flight: PENDING, QUEUED, AWAITING_PAYMENT. Final: APPROVED, DECLINED, CANCELED, "
				+ "EXPIRED, FAILED.", example = "APPROVED") TransactionStatus status,
		@Schema(description = "The provider's own reference for the payment, once known.", example = "ref-123456", nullable = true) String gatewayReference,
		@Schema(description = "Whether a payment link was created for the customer. The link is never returned.", example = "true") boolean hasPaymentLink,
		@Schema(description = "When the transaction was created (ISO-8601, UTC).", example = "2026-02-10T15:00:00Z") Instant createdAt,
		@Schema(description = "When it last changed (ISO-8601, UTC).", example = "2026-02-10T15:00:20Z") Instant updatedAt,
		@Schema(description = "USD already given back by COMPLETED refunds, 2 decimals (the transaction status does not change).", example = "10.00") BigDecimal refundedAmount) {

	public static AdminTransactionResponse from(AdminTransactionRow r) {
		return new AdminTransactionResponse(r.publicId(), r.checkoutSessionPublicId(), r.tenantPublicId(), r.tenantName(),
				r.tenantSlug(), r.externalId(), r.amount(), BillingConstants.CURRENCY, r.description(), r.gatewayCode(),
				r.status(), r.gatewayReference(), r.hasPaymentLink(), r.createdAt(), r.updatedAt(), r.refundedAmount());
	}
}
