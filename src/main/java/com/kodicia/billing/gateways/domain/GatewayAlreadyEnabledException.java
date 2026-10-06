package com.kodicia.billing.gateways.domain;


public class GatewayAlreadyEnabledException extends RuntimeException {

	public GatewayAlreadyEnabledException(String code) {
		super("Gateway already enabled for tenant: " + code);
	}
}
