package com.kodicia.billing.gateways.service;

import com.kodicia.billing.gateways.domain.InvalidGatewayCredentialsException;
import java.util.Map;

/**
 * Gateway-specific checks of the credentials a tenant sends when enabling a gateway or replacing its credentials. Only
 * gateways with a known shape are checked; every other gateway keeps accepting any credentials. The offending values
 * are never echoed in the error.
 */
public final class GatewayCredentialsValidator {

	private GatewayCredentialsValidator() {
	}

	/** @throws InvalidGatewayCredentialsException when the credentials lack what the gateway needs */
	public static void validate(String gatewayCode, Map<String, Object> credentials) {
		if ("PAYPHONE".equalsIgnoreCase(gatewayCode)) {
			requireText(gatewayCode, credentials, "token");
			requireText(gatewayCode, credentials, "storeId");
		}
	}

	private static void requireText(String gatewayCode, Map<String, Object> credentials, String key) {
		Object value = credentials == null ? null : credentials.get(key);
		if (!(value instanceof String text) || text.isBlank()) {
			throw new InvalidGatewayCredentialsException(gatewayCode);
		}
	}
}
