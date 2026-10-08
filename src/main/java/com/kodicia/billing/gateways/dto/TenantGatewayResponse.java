package com.kodicia.billing.gateways.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kodicia.billing.gateways.domain.Capability;
import com.kodicia.billing.gateways.domain.TenantGateway;
import com.kodicia.billing.gateways.service.NotificationUrls;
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
				+ "in the same shape as the catalog. Null when the gateway has no adapter (capabilities unknown).", nullable = true) GatewayCapabilitiesView effectiveCapabilities,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present only for a gateway whose adapter declares the external notification capability, once "
				+ "a notification key exists and the property `kodicia.public-base-url` (an `https` address) is configured: the URL to register "
				+ "in the provider's portal. It is an identifier, not a secret, and it is never shown by the merchant API. Rotate it with "
				+ "`POST .../notification-key`.", example = "https://billing.example.com/api/v1/webhooks/payphone/Qm9v...AAA/NotificacionPago", nullable = true) String notificationUrl,
		@JsonInclude(JsonInclude.Include.NON_NULL) @Schema(description = "Present instead of `notificationUrl` when the gateway supports notifications but the URL "
				+ "cannot be shown yet: says whether `kodicia.public-base-url` must be configured or the key generated.", nullable = true) String notificationUrlHint) {

	public record GatewaySummary(UUID publicId, String code, String name) {
	}

	/** Without notification information (neither field is shown). */
	public static TenantGatewayResponse from(UUID tenantPublicId, TenantGateway tg) {
		return from(tenantPublicId, tg, null);
	}

	/** With the notification URL, or the hint saying why there is none, when {@code link} is given. */
	public static TenantGatewayResponse from(UUID tenantPublicId, TenantGateway tg, NotificationUrls.Link link) {
		var g = tg.getGateway();
		return new TenantGatewayResponse(tg.getPublicId(), tenantPublicId,
				new GatewaySummary(g.getPublicId(), g.getCode(), g.getName()), tg.isEnabled(), tg.getCreatedAt(),
				tg.getUpdatedAt(), tg.getVersion(),
				tg.disabledCapabilities().stream().map(Capability::name).toList(),
				GatewayCapabilitiesView.from(tg.effectiveCapabilities().orElse(null)),
				link == null ? null : link.url(), link == null ? null : link.hint());
	}
}
