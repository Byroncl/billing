package com.kodicia.billing.transactions.dto;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.GatewayCapabilities;
import com.kodicia.billing.gateways.domain.TenantGateway;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What the widget may know about the session's gateway: three booleans derived from the tenant's EFFECTIVE
 * capabilities (the gateway's document minus what the tenant disabled). No numbers, parameters, currencies or tenant
 * data ever; a gateway without a capability document has every feature false.
 */
@Schema(description = "Safe booleans about what the session's gateway offers this tenant, so the widget can adapt. "
		+ "Nothing else is exposed: no limits, parameters or tenant data.")
public record CheckoutFeatures(
		@Schema(description = "The customer can choose a bank from the gateway's bank catalog.", example = "false") boolean bankSelection,
		@Schema(description = "The customer pays on the provider's own page opened through a link.", example = "true") boolean linkPayment,
		@Schema(description = "The backend charges the customer directly (no provider page).", example = "false") boolean directCharge) {

	public static CheckoutFeatures of(TenantGateway gateway) {
		GatewayCapabilities effective = gateway.effectiveCapabilities().orElse(null);
		return new CheckoutFeatures(has(effective, Capability.BANK_CATALOG), has(effective, Capability.LINK_PAYMENT),
				has(effective, Capability.DIRECT_CHARGE));
	}

	private static boolean has(GatewayCapabilities effective, Capability capability) {
		return effective != null && effective.supports(capability);
	}
}
