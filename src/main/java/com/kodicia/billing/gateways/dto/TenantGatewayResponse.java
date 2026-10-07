package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.TenantGateway;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API view of an enabled gateway. Never exposes credentials (plain or encrypted) or numeric ids. */
public record TenantGatewayResponse(UUID publicId, UUID tenantPublicId, GatewaySummary gateway, boolean enabled,
		Instant createdAt, Instant updatedAt, Long version,
		@Schema(description = "Capabilities this tenant switched OFF for the gateway (a tenant can only restrict, never add), "
				+ "in vocabulary order. Empty when nothing is restricted.", example = "[\"PARTIAL_REFUND\"]") List<String> disabledCapabilities,
		@Schema(description = "What the tenant effectively has: the gateway's capability document minus `disabledCapabilities`, "
				+ "in the same shape as the catalog. Null when the gateway has no adapter (capabilities unknown).", nullable = true) GatewayCapabilitiesView effectiveCapabilities) {

	public record GatewaySummary(UUID publicId, String code, String name) {
	}

	public static TenantGatewayResponse from(UUID tenantPublicId, TenantGateway tg) {
		var g = tg.getGateway();
		return new TenantGatewayResponse(tg.getPublicId(), tenantPublicId,
				new GatewaySummary(g.getPublicId(), g.getCode(), g.getName()), tg.isEnabled(), tg.getCreatedAt(),
				tg.getUpdatedAt(), tg.getVersion(),
				tg.disabledCapabilities().stream().map(Capability::name).toList(),
				GatewayCapabilitiesView.from(tg.effectiveCapabilities().orElse(null)));
	}
}
