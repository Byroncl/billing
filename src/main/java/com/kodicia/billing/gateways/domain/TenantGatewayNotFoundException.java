package com.kodicia.billing.gateways.domain;

import java.util.UUID;

public class TenantGatewayNotFoundException extends RuntimeException {

	public TenantGatewayNotFoundException(UUID id) {
		super("Tenant gateway not found: " + id);
	}
}
