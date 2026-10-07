package com.kodicia.billing.gateways.domain;

/** The credentials sent for a gateway do not have the shape that gateway needs. Never carries the credentials. */
public class InvalidGatewayCredentialsException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public InvalidGatewayCredentialsException(String gatewayCode) {
		super("The credentials for gateway " + gatewayCode
				+ " must include non-blank text values for 'token' and 'storeId'");
	}
}
