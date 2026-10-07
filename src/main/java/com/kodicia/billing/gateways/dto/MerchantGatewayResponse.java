package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.TenantGateway;
import io.swagger.v3.oas.annotations.media.Schema;

/** What a merchant sees of one of its gateways: the code, the name and the effective capabilities. Nothing else. */
@Schema(description = "A gateway the tenant can use, with what it can do for this tenant.")
public record MerchantGatewayResponse(
		@Schema(description = "Gateway code, as used in checkout sessions.", example = "PAYPHONE") String code,
		@Schema(description = "Display name.", example = "Example Gateway") String name,
		@Schema(description = "What this gateway can do for this tenant: the gateway's capabilities minus the ones disabled "
				+ "for the tenant. Null when the gateway declares no capabilities (unknown).", nullable = true) GatewayCapabilitiesView effectiveCapabilities) {

	public static MerchantGatewayResponse from(TenantGateway tg) {
		return new MerchantGatewayResponse(tg.getGateway().getCode(), tg.getGateway().getName(),
				GatewayCapabilitiesView.from(tg.effectiveCapabilities().orElse(null)));
	}
}
