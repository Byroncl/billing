package com.kodicia.billing.gateways.domain;

import java.util.UUID;

public class GatewayNotFoundException extends RuntimeException {

	public GatewayNotFoundException(UUID id) {
		super("Gateway not found: " + id);
	}
}
