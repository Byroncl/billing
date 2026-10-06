package com.kodicia.billing.gateways.domain;


public class GatewayInactiveException extends RuntimeException {

	public GatewayInactiveException(String code) {
		super("Gateway is inactive in the catalog: " + code);
	}
}
