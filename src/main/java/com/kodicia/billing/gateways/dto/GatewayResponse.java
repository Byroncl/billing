package com.kodicia.billing.gateways.dto;

import com.kodicia.billing.gateways.domain.Gateway;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

/** API view of a catalog gateway. Never exposes the internal numeric id. */
public record GatewayResponse(UUID publicId, String code, String name, String description, boolean active,
		Instant createdAt, Instant updatedAt, Long version,
		@Schema(description = "What the gateway's adapter can do, mirrored at startup. READ-ONLY: the code is the source of "
				+ "truth. Null when no adapter exists for this gateway (capabilities unknown).", nullable = true) GatewayCapabilitiesView capabilities,
		@Schema(description = "When the adapter's declaration was last written into `capabilities`; null while it never was. "
				+ "Read-only.", nullable = true) Instant capabilitiesSyncedAt) {

	public static GatewayResponse from(Gateway g) {
		return new GatewayResponse(g.getPublicId(), g.getCode(), g.getName(), g.getDescription(), g.isActive(),
				g.getCreatedAt(), g.getUpdatedAt(), g.getVersion(),
				GatewayCapabilitiesView.from(g.capabilities().orElse(null)), g.getCapabilitiesSyncedAt());
	}
}
