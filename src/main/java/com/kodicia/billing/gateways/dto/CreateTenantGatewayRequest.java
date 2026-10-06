package com.kodicia.billing.gateways.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import java.util.UUID;

public record CreateTenantGatewayRequest(@NotNull UUID gatewayPublicId,
		@NotEmpty Map<String, Object> credentials) {

	/** Never print the credentials. */
	@Override
	public String toString() {
		return "CreateTenantGatewayRequest[gatewayPublicId=" + gatewayPublicId + "]";
	}
}
