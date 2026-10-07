package com.kodicia.billing.gateways.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record CreateTenantGatewayRequest(@NotNull UUID gatewayPublicId,
		@NotEmpty Map<String, Object> credentials,
		@Schema(description = "Optional. Capabilities to switch OFF for this tenant on this gateway. Names come from the closed "
				+ "vocabulary (LINK_PAYMENT, DIRECT_CHARGE, STATUS_QUERY, EXTERNAL_NOTIFICATION, BANK_CATALOG, REVERSAL, "
				+ "PARTIAL_REFUND, TOKENIZATION, INSTALLMENTS) and must be supported by the gateway: an unknown name, a "
				+ "capability the gateway does not support, or a gateway without a capability declaration answers 400. "
				+ "A tenant can only restrict, never add.", example = "[\"PARTIAL_REFUND\"]", nullable = true) List<String> disabledCapabilities) {

	/** Never print the credentials. */
	@Override
	public String toString() {
		return "CreateTenantGatewayRequest[gatewayPublicId=" + gatewayPublicId + "]";
	}
}
