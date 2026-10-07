package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;

/** What the widget may see: no tenant data, no metadata, no external id, no ids at all. */
public record CheckoutSessionPublicView(BigDecimal amount, String currency, String description, String gatewayCode,
		String gatewayName, String status, Instant expiresAt,
		@Schema(description = "What the session's gateway offers this tenant (safe booleans only). The widget does not render "
				+ "anything from it yet.") CheckoutFeatures features) {

	public static CheckoutSessionPublicView from(CheckoutSession s, TenantGateway gateway) {
		return new CheckoutSessionPublicView(s.getAmount(), BillingConstants.CURRENCY, s.getDescription(),
				gateway.getGateway().getCode(), gateway.getGateway().getName(), s.getStatus().name(),
				s.getExpiresAt(), CheckoutFeatures.of(gateway));
	}
}
