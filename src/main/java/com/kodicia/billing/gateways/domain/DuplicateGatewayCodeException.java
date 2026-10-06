package com.kodicia.billing.gateways.domain;


public class DuplicateGatewayCodeException extends RuntimeException {

	public DuplicateGatewayCodeException(String code) {
		super("Gateway code already exists: " + code);
	}
}
