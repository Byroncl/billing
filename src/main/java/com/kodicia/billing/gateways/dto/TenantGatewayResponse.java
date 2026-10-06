package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.TenantGateway;
import java.time.Instant;
import java.util.UUID;

/** API view of an enabled gateway. Never exposes credentials (plain or encrypted) or numeric ids. */
public record TenantGatewayResponse(UUID publicId, UUID tenantPublicId, GatewaySummary gateway, boolean enabled,
		Instant createdAt, Instant updatedAt, Long version) {

	public record GatewaySummary(UUID publicId, String code, String name) {
	}

	public static TenantGatewayResponse from(UUID tenantPublicId, TenantGateway tg) {
		var g = tg.getGateway();
		return new TenantGatewayResponse(tg.getPublicId(), tenantPublicId,
				new GatewaySummary(g.getPublicId(), g.getCode(), g.getName()), tg.isEnabled(), tg.getCreatedAt(),
				tg.getUpdatedAt(), tg.getVersion());
	}
}
