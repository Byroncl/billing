package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.Gateway;
import java.time.Instant;
import java.util.UUID;

/** API view of a catalog gateway. Never exposes the internal numeric id. */
public record GatewayResponse(UUID publicId, String code, String name, String description, boolean active,
		Instant createdAt, Instant updatedAt, Long version) {

	public static GatewayResponse from(Gateway g) {
		return new GatewayResponse(g.getPublicId(), g.getCode(), g.getName(), g.getDescription(), g.isActive(),
				g.getCreatedAt(), g.getUpdatedAt(), g.getVersion());
	}
}
