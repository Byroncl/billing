package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.configurations.domain.BillingConstants;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.transactions.domain.CheckoutSession;
import java.math.BigDecimal;
import java.time.Instant;

/** What the widget may see: no tenant data, no metadata, no external id, no ids at all. */
public record CheckoutSessionPublicView(BigDecimal amount, String currency, String description, String gatewayCode,
		String gatewayName, String status, Instant expiresAt) {

	public static CheckoutSessionPublicView from(CheckoutSession s, TenantGateway gateway) {
		return new CheckoutSessionPublicView(s.getAmount(), BillingConstants.CURRENCY, s.getDescription(),
				gateway.getGateway().getCode(), gateway.getGateway().getName(), s.getStatus().name(),
				s.getExpiresAt());
	}
}
